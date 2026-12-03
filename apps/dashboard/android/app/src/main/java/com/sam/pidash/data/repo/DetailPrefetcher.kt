package com.sam.pidash.data.repo

import com.sam.pidash.domain.model.LiveDetail
import com.sam.pidash.domain.model.SessionKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Policies are sampled when work starts, so queued requests cannot bypass a later opt-out. */
data class PrefetchPolicy(
    val enabled: Boolean,
    val mobileDataAllowed: Boolean,
    val onWifi: Boolean,
    val concurrency: Int = 2,
) {
    val allowed: Boolean get() = enabled && (onWifi || mobileDataAllowed)
}

/**
 * Downloads details into a caller-owned cache without publishing them as live UI state.
 * All injected suspend functions run outside [lock]; workers merely share a FIFO queue.
 */
class DetailPrefetcher(
    private val fetch: suspend (SessionKey) -> LiveDetail?,
    private val save: suspend (SessionKey, LiveDetail) -> Unit,
    private val cachedRevision: suspend (SessionKey) -> Long?,
    private val scope: CoroutineScope,
    private val policy: () -> PrefetchPolicy,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private data class Request(val key: SessionKey, val revision: Long)

    private val lock = Any()
    private val queue = ArrayDeque<Request>()
    private val queued = mutableSetOf<SessionKey>()
    private val active = mutableSetOf<SessionKey>()
    private val workers = mutableMapOf<Int, Job>()
    private var nextWorkerId = 0
    @Volatile private var foreground = false

    fun submit(key: SessionKey, revision: Long) {
        scope.launch {
            val cached = try {
                cachedRevision(key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null // An unreadable snapshot is a cache miss; the encrypted store heals it on save.
            }
            if (cached == revision) return@launch
            val added = synchronized(lock) {
                if (key in queued || key in active) false
                else {
                    queue.addLast(Request(key, revision))
                    queued += key
                    true
                }
            }
            if (added) ensureWorkers()
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        if (value) ensureWorkers()
    }

    private fun ensureWorkers() {
        if (!foreground || !policy().allowed) return
        val concurrency = policy().concurrency.coerceAtLeast(1)
        val started = mutableListOf<Job>()
        synchronized(lock) {
            val allowed = policy().allowed
            while (foreground && allowed && queue.isNotEmpty() && workers.size < concurrency) {
                val id = nextWorkerId++
                // Lazy start avoids executing an unconfined worker while holding the state lock.
                val worker = scope.launch(start = CoroutineStart.LAZY) { runWorker(id) }
                workers[id] = worker
                started += worker
            }
        }
        started.forEach(Job::start)
    }

    private suspend fun runWorker(id: Int) {
        try {
            while (true) {
                val allowed = foreground && policy().allowed
                val request = synchronized(lock) {
                    if (!allowed) null
                    else queue.removeFirstOrNull()?.also {
                        queued -= it.key
                        active += it.key
                    }
                } ?: break
                try {
                    fetchWithRetries(request)
                } finally {
                    synchronized(lock) { active -= request.key }
                }
                // Finish the in-flight request, but do not even start the inter-task wait in background.
                if (!foreground) break
                wait(TASK_SPACING_MILLIS)
            }
        } finally {
            synchronized(lock) { workers -= id }
            // A final submit may have observed this worker just before it left the map.
            if (foreground) ensureWorkers()
        }
    }

    private suspend fun fetchWithRetries(request: Request) {
        var failures = 0
        while (failures < MAX_FAILURES) {
            try {
                val detail = fetch(request.key) ?: return
                save(request.key, detail)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failures++
                if (failures < MAX_FAILURES) {
                    if (!foreground) {
                        // The failed attempt is finished; resume with a fresh attempt in foreground.
                        val requeued = synchronized(lock) {
                            if (request.key !in queued && request.key !in active) {
                                queue.addFirst(request)
                                queued += request.key
                                true
                            } else false
                        }
                        if (!requeued) return
                        break
                    }
                    wait(RETRY_DELAY_MILLIS)
                }
            }
        }
        // Three consecutive failures skip this item until the next server-list refresh.
    }

    private companion object {
        const val RETRY_DELAY_MILLIS = 30_000L
        const val TASK_SPACING_MILLIS = 300L
        const val MAX_FAILURES = 3
    }
}
