package com.sam.pidash.data.repo

import com.sam.pidash.data.local.LastSession
import com.sam.pidash.data.local.LastSessionStore
import com.sam.pidash.data.local.LiveCookieStore
import com.sam.pidash.data.local.LiveCachedDetail
import com.sam.pidash.data.local.LiveDetailCache
import com.sam.pidash.data.local.LiveDetailCacheKey
import com.sam.pidash.data.local.LiveDetailCacheSource
import com.sam.pidash.data.local.NoLastSessionStore
import com.sam.pidash.data.local.NoLiveDetailCache
import com.sam.pidash.data.local.NoSessionListCache
import com.sam.pidash.data.local.SessionListCache
import com.sam.pidash.data.local.liveCookieBinding
import com.sam.pidash.data.local.liveDetailCacheKey
import com.sam.pidash.data.local.sha256
import com.sam.pidash.data.remote.*
import com.sam.pidash.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException

private const val CACHE_WRITE_DEBOUNCE_MILLIS = 2500L
private const val MODEL_OPTIONS_TTL_NANOS = 60_000_000_000L

private data class CachedModelOptions(
    val identity: LiveDetailCacheKey,
    val fetchedAtNanos: Long,
    val options: List<LiveModelOption>,
)

/** Live Pi only. Opening/listing never claims; mutations are explicit and never retried. */
class LivePiRepository(
    private val backends: StateFlow<List<Backend>>,
    private val scope: CoroutineScope,
    private val cookies: LiveCookieStore,
    private val detailCache: LiveDetailCache = NoLiveDetailCache,
    private val sessionListCache: SessionListCache = NoSessionListCache,
    private val lastSessionStore: LastSessionStore = NoLastSessionStore,
    private val cacheEnabled: () -> Boolean = { true },
    private val prefetchPolicy: () -> PrefetchPolicy = { PrefetchPolicy(false, false, false) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val clientFactory: (Backend, LiveCookieStore) -> LiveSessionClient = ::LiveSessionClient,
) {
    private val lock = Any()
    private val detailStateLock = Any()
    private val clients = mutableMapOf<String, LiveSessionClient>()
    private val modelOptions = mutableMapOf<SessionKey, CachedModelOptions>()
    private val jobs = mutableMapOf<String, Job>()
    private val cacheWrites = mutableMapOf<SessionKey, Job>()
    private val mutationLocks = mutableMapOf<SessionKey, Mutex>()
    private val cacheWriteLocks = mutableMapOf<SessionKey, Mutex>()
    /** One entry per session: a second "load older" tap returns instead of fetching again. */
    private val historyLocks = mutableMapOf<SessionKey, Mutex>()
    private val prefetcher = DetailPrefetcher(
        fetch = { key ->
            if (backendStates.value[key.backendId]?.connected != true) null
            else client(key.backendId).detail(key.slotKey, compact = true)
        },
        save = { key, detail ->
            val writeLock = synchronized(lock) { cacheWriteLocks.getOrPut(key) { Mutex() } }
            writeLock.withLock { saveDetailToCache(key, detail) }
            rows.update { current ->
                val listed = current[key.backendId] ?: return@update current
                current + (key.backendId to listed.map { summary ->
                    if (summary.processInstanceId == key.slotKey && summary.sessionId == detail.summary.sessionId &&
                        summary.revision <= detail.summary.revision) detail.summary
                    else summary
                })
            }
        },
        cachedRevision = { key ->
            val cacheKey = cacheKeyFor(key)
            if (cacheKey == null) null
            else runCatching { detailCache.load(cacheKey, clock()) }.getOrNull()?.detail?.summary?.revision
        },
        scope = scope,
        policy = prefetchPolicy,
    )
    private val listCacheLoaded = mutableSetOf<String>()
    private val starting = mutableSetOf<String>()
    /** Backends where the user explicitly requested full thinking/tool detail. */
    private val fullModeBackends = mutableSetOf<String>()
    private val organizationFetchedAt = mutableMapOf<String, Long>()
    private val _organization = MutableStateFlow<Map<String, LiveOrganization>>(emptyMap())
    val organization: StateFlow<Map<String, LiveOrganization>> = _organization
    @Volatile private var foreground = false
    /**
     * While the UI is in the background, keep the live socket open only while a turn is
     * running or a request is pending. This is what lets the notification watcher see
     * "running -> idle" and post a completion alert; idle sockets are closed immediately.
     */
    @Volatile private var backgroundWatch = false
    private var backgroundStopJob: Job? = null
    val lastSession: StateFlow<LastSession?> = lastSessionStore.last
        .stateIn(scope, SharingStarted.Eagerly, null)
    /**
     * Sessions whose transcript is still being read from the encrypted cache.
     *
     * The disk read happens off the main thread, so for a moment a focused session has neither a
     * detail nor a snapshot. Without this the screen cannot tell "about to show your cached
     * conversation" from "this session was never cached", and it flashes a sync spinner.
     */
    private val _cacheLoading = MutableStateFlow<Set<SessionKey>>(emptySet())
    val cacheLoading: StateFlow<Set<SessionKey>> = _cacheLoading
    private val focusState = MutableStateFlow<SessionKey?>(null)
    private val focused: SessionKey? get() = focusState.value
    // Animated navigation can compose the replacement before disposing the old screen.
    // Count owners per key so that old onDispose cannot unsubscribe its replacement.
    private val focusCounts = mutableMapOf<SessionKey, Int>()
    private val rows = MutableStateFlow<Map<String, List<LiveSummary>>>(emptyMap())
    // A detail/delta can populate rows before the first complete server list arrives.
    private val fullLists = MutableStateFlow<Set<String>>(emptySet())
    internal val fullyListedBackends: Set<String> get() = fullLists.value
    private val closing = MutableStateFlow<Set<SessionKey>>(emptySet())
    private val metadata = MutableStateFlow<Map<String, Map<String, LiveMeta>>>(emptyMap())
    private val _states = MutableStateFlow<Map<String, LiveBackendState>>(emptyMap())
    private val _machineLoads = MutableStateFlow<Map<String, MachineLoadState>>(emptyMap())
    private val _machineNets = MutableStateFlow<Map<String, MachineNetState>>(emptyMap())
    private val _details = MutableStateFlow<Map<SessionKey, LiveDetail>>(emptyMap())
    private val _cacheSources = MutableStateFlow<Map<SessionKey, LiveDetailCacheSource>>(emptyMap())
    private val _history = MutableStateFlow<Map<SessionKey, LiveHistoryState>>(emptyMap())
    private val _leases = MutableStateFlow<Map<SessionKey, LiveLease>>(emptyMap())
    private val _errors = MutableStateFlow<Map<SessionKey, String>>(emptyMap())
    val backendStates: StateFlow<Map<String, LiveBackendState>> = _states
    /** Host pressure per backend, refreshed by the machine list; never claims a session. */
    val machineLoads: StateFlow<Map<String, MachineLoadState>> = _machineLoads
    /** Host NIC throughput per backend, refreshed independently of machine loads. */
    val machineNets: StateFlow<Map<String, MachineNetState>> = _machineNets
    val details: StateFlow<Map<SessionKey, LiveDetail>> = _details
    /**
     * Keys present here show an offline snapshot loaded from disk, not the server's
     * latest detail. Such a snapshot is display-only: it grants no lease and every
     * mutation still revalidates with the server.
     */
    val cachedSnapshots: StateFlow<Map<SessionKey, LiveDetailCacheSource>> = _cacheSources
    /**
     * Page state of the open transcript's older history, per session.
     *
     * Present only for sessions where a page request ran or older rows were loaded; absent means
     * "nothing loaded yet", so the screen can draw the first "load older" door without guessing.
     */
    val history: StateFlow<Map<SessionKey, LiveHistoryState>> = _history
    val leases: StateFlow<Map<SessionKey, LiveLease>> = _leases
    val errors: StateFlow<Map<SessionKey, String>> = _errors
    val sessions: StateFlow<List<AggregatedLiveSession>> = combine(backends, rows, metadata) { servers, lists, meta ->
        servers.flatMap { b -> lists[b.id].orEmpty().map {
            AggregatedLiveSession(SessionKey(b.id, it.processInstanceId), b.name, it, meta[b.id]?.get(it.sessionId) ?: LiveMeta())
        } }.sortedWith(compareByDescending<AggregatedLiveSession> { it.meta.pinned }.thenByDescending { it.summary.lastActivityAt })
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch { backends.collect { sync(it) } }
        scope.launch {
            while (isActive) {
                delay(10_000)
                if (!foreground) continue
                _leases.value.toMap().forEach { (key, lease) ->
                    withSessionLock(key) {
                        if (foreground && _leases.value[key]?.leaseId == lease.leaseId) {
                            result(key) {
                                val renewed = client(key.backendId).renew(key.slotKey, lease.leaseId)
                                _leases.update { current ->
                                    if (current[key]?.leaseId == lease.leaseId) current + (key to renewed) else current
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Waits for a backend client to exist. A notification action can cold-start the
     * process, where clients are populated asynchronously from the saved backends.
     */
    suspend fun awaitBackend(id: String, timeoutMs: Long = 4_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (synchronized(lock) { clients.containsKey(id) }) return true
            delay(100)
        }
        return synchronized(lock) { clients.containsKey(id) }
    }

    private fun client(id: String): LiveSessionClient = synchronized(lock) { clients[id] }
        ?: throw IOException("服务器未配置或地址无效")
    private fun isCurrentClient(id: String, api: LiveSessionClient): Boolean = synchronized(lock) { clients[id] === api }
    private fun sync(list: List<Backend>) {
        synchronized(lock) {
            clients.keys.toList().forEach { id ->
                val previous = clients[id] ?: return@forEach
                val next = list.find { it.id == id }
                if (next == previous.backend) return@forEach
                jobs.remove(id)?.cancel()
                previous.close()
                clients.remove(id)
                val configChanged = next == null || next.baseUrl != previous.backend.baseUrl ||
                    next.token != previous.backend.token
                if (next == null) listCacheLoaded.remove(id)
                if (configChanged) {
                    // A rename keeps the paired cookie and disk snapshots; a new origin or
                    // credential invalidates both by design.
                    runCatching { cookies.save(previous.backend, null) }
                    clearBackend(id)
                }
            }
            list.forEach { backend ->
                if (clients.containsKey(backend.id)) return@forEach
                try {
                    clients[backend.id] = clientFactory(backend, cookies)
                    if (foreground) startLoop(backend.id)
                } catch (error: Exception) {
                    _states.update { it + (backend.id to LiveBackendState(message = error.message ?: "服务器地址无效")) }
                }
            }
        }
        list.forEach { backend ->
            if (synchronized(lock) { listCacheLoaded.add(backend.id) }) {
                scope.launch {
                    val cached = runCatching { sessionListCache.load(backend) }.getOrNull()
                    if (cached != null) rows.update { current ->
                        if (!current.containsKey(backend.id)) current + (backend.id to cached) else current
                    }
                }.invokeOnCompletion { synchronized(lock) { listCacheLoaded.remove(backend.id) } }
            }
        }
    }
    private fun clearBackend(id: String) {
        synchronized(lock) { fullModeBackends.remove(id) }
        fullLists.update { it - id }; closing.update { keys -> keys.filterNot { it.backendId == id }.toSet() }
        rows.update { it - id }; metadata.update { it - id }
        _organization.update { it - id }; organizationFetchedAt.remove(id)
        synchronized(detailStateLock) {
            _details.update { it.filterKeys { key -> key.backendId != id } }
            _cacheSources.update { it.filterKeys { key -> key.backendId != id } }
            _history.update { it.filterKeys { key -> key.backendId != id } }
        }
        _leases.update { it.filterKeys { key -> key.backendId != id } }
        _errors.update { it.filterKeys { key -> key.backendId != id } }
        _states.update { it - id }
        _machineLoads.update { it - id }
        _machineNets.update { it - id }
        mutationLocks.keys.removeAll { it.backendId == id }
        clearBackendCache(id)
    }

    private fun clearBackendCache(id: String) {
        synchronized(lock) {
            modelOptions.keys.removeAll { it.backendId == id }
            cacheWrites.keys.filter { it.backendId == id }.toList().forEach { cacheWrites.remove(it)?.cancel() }
        }
        synchronized(detailStateLock) {
            val cachedKeys = _cacheSources.value.keys.filter { it.backendId == id }.toSet()
            _details.update { it - cachedKeys }
            _cacheSources.update { it.filterKeys { key -> key.backendId != id } }
            _history.update { it.filterKeys { key -> key.backendId != id } }
        }
        scope.launch {
            runCatching { detailCache.clearBackend(id) }
            runCatching { sessionListCache.clear(id) }
            clearLastSessionForBackend(id)
        }
    }

    private suspend fun clearLastSessionForBackend(id: String) {
        clearLastSession { it.backendId == id }
    }

    private suspend fun clearLastSessionIfRemoved(id: String, processes: Set<String>) {
        clearLastSession { it.backendId == id && it.processInstanceId !in processes }
    }

    private suspend fun clearLastSession(matches: (LastSession) -> Boolean) {
        if (lastSessionStore.last.first()?.let(matches) == true) lastSessionStore.clear()
    }

    private fun rememberOpenedSession(key: SessionKey) {
        if (!foreground) return
        scope.launch {
            val backend = backends.value.firstOrNull { it.id == key.backendId } ?: return@launch
            val cookie = runCatching { cookies.load(backend) }.getOrNull() ?: return@launch
            val identity = runCatching { liveDetailCacheKey(backend, cookie, key.slotKey) }.getOrNull() ?: return@launch
            runCatching { lastSessionStore.save(LastSession(key.backendId, key.slotKey, clock())) }
            if (focused != key || cacheKeyFor(key) != identity) clearLastSessionForSession(key)
        }
    }

    private suspend fun clearLastSessionForSession(key: SessionKey) {
        clearLastSession { it.backendId == key.backendId && it.processInstanceId == key.slotKey }
    }

    /** Settings clears both encrypted snapshots and the navigation entry into them. */
    suspend fun clearAllCaches() {
        detailCache.clearAll()
        sessionListCache.clearAll()
        lastSessionStore.clear()
    }

    private fun sessionListIdentity(backend: Backend, cookie: String): String =
        sha256(liveCookieBinding(backend) + "\n" + cookie)

    private fun cacheKeyFor(key: SessionKey): LiveDetailCacheKey? {
        val backend = backends.value.firstOrNull { it.id == key.backendId } ?: return null
        val cookie = runCatching { cookies.load(backend) }.getOrNull() ?: return null
        return runCatching { liveDetailCacheKey(backend, cookie, key.slotKey) }.getOrNull()
    }

    /**
     * Disk is read asynchronously, but only if the server has not already supplied
     * a detail for this focus. `cachedSnapshots` stays populated until a server
     * snapshot replaces it, so callers can never mistake it for the latest detail.
     */
    private fun loadCachedDetail(key: SessionKey) {
        if (!cacheEnabled()) return
        _cacheLoading.value = _cacheLoading.value + key
        scope.launch {
            try {
            val cacheKey = cacheKeyFor(key) ?: return@launch
            val cached = runCatching { detailCache.load(cacheKey, clock()) }.getOrNull() ?: return@launch
            if (focused != key || key in closing.value) return@launch
            if (!cachedSnapshotStillMatches(key, cached)) {
                runCatching { detailCache.remove(cacheKey) }
                return@launch
            }
            synchronized(lock) {
                // The cookie or server configuration may have changed while disk I/O was pending.
                if (cacheKeyFor(key) != cacheKey) return@synchronized
                synchronized(detailStateLock) {
                    if (focused == key && key !in closing.value && cachedSnapshotStillMatches(key, cached) && !_details.value.containsKey(key)) {
                        // Publish the stale marker before the detail so observers never see it as live.
                        _cacheSources.value = _cacheSources.value + (key to LiveDetailCacheSource(
                            truncated = cached.truncated,
                        ))
                        _details.value = _details.value + (key to cached.detail)
                        rememberOpenedSession(key)
                    }
                }
            }
            } finally {
                // The placeholder ends whether the cache had something or not: an absent entry
                // means "first sync", and only the flag distinguishes it from "still reading".
                _cacheLoading.value = _cacheLoading.value - key
            }
        }
    }

    private fun cachedSnapshotStillMatches(key: SessionKey, cached: LiveCachedDetail): Boolean {
        val detail = cached.detail
        if (detail.summary.processInstanceId != key.slotKey) return false
        if (detail.pendingUi.isNotEmpty()) return false
        if (detail.summary.claim.state != "unclaimed" || detail.summary.claim.leaseId != null) return false
        val listed = rows.value[key.backendId]
        // A list that has loaded and no longer contains this process means it was closed/deleted.
        if (listed != null && key.backendId in fullLists.value) {
            val current = listed.firstOrNull { it.processInstanceId == key.slotKey } ?: return false
            if (current.sessionId != detail.summary.sessionId) return false
        }
        return true
    }

    /**
     * Debounced so a burst of live deltas produces at most one encrypted file write.
     * Cache I/O never changes `_cacheSources`: only [loadCachedDetail] sets that marker,
     * and an accepted server detail clears it before scheduling its write.
     */
    private fun scheduleCacheWrite(key: SessionKey, detail: LiveDetail, delayMillis: Long = CACHE_WRITE_DEBOUNCE_MILLIS) {
        if (detailCache === NoLiveDetailCache || !cacheEnabled()) return
        synchronized(lock) {
            cacheWrites.remove(key)?.cancel()
            val writeLock = cacheWriteLocks.getOrPut(key) { Mutex() }
            cacheWrites[key] = scope.launch {
                if (delayMillis > 0) delay(delayMillis)
                writeLock.withLock {
                    ensureActive()
                    saveDetailToCache(key, detail)
                }
            }
        }
    }

    private suspend fun saveDetailToCache(key: SessionKey, detail: LiveDetail) {
        val listed = rows.value[key.backendId]
        if (key in closing.value || (key.backendId in fullLists.value && listed != null && listed.none { it.processInstanceId == key.slotKey })) return
        val cacheKey = cacheKeyFor(key) ?: return
        try {
            detailCache.save(cacheKey, detail, clock())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Caching is optional; never interrupt a live session on disk failure.
        } finally {
            // Logout or account changes may have raced an in-flight encrypted write.
            withContext(NonCancellable) {
                if (cacheKeyFor(key) != cacheKey) runCatching { detailCache.remove(cacheKey) }
            }
        }
    }

    private fun flushCachedDetail(key: SessionKey) {
        val detail = synchronized(detailStateLock) {
            if (_cacheSources.value.containsKey(key)) null else _details.value[key]
        } ?: return
        scheduleCacheWrite(key, detail, delayMillis = 0)
    }

    internal suspend fun removeCachedSession(key: SessionKey) = removeCachedSession(key, keepDetail = false)

    private suspend fun removeCachedSession(key: SessionKey, keepDetail: Boolean) = withContext(NonCancellable) {
        val cacheKey = cacheKeyFor(key)
        val writeLock = synchronized(lock) {
            cacheWrites.remove(key)?.cancel()
            cacheWriteLocks.getOrPut(key) { Mutex() }
        }
        synchronized(detailStateLock) {
            if (!keepDetail) _details.value = _details.value - key
            _cacheSources.value = _cacheSources.value - key
        }
        // A cancelled write may already be inside its atomic move. Remove after it finishes.
        writeLock.withLock { if (cacheKey != null) runCatching { detailCache.remove(cacheKey) }; Unit }
    }

    fun close() {
        foreground = false
        backgroundWatch = false
        synchronized(lock) {
            backgroundStopJob?.cancel(); backgroundStopJob = null
            jobs.values.forEach { it.cancel() }; jobs.clear()
            cacheWrites.values.forEach { it.cancel() }; cacheWrites.clear()
            clients.values.forEach { it.close() }; clients.clear()
            _leases.value = emptyMap()
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        prefetcher.setForeground(value)
        synchronized(lock) {
            if (value) {
                backgroundWatch = false
                backgroundStopJob?.cancel(); backgroundStopJob = null
                clients.keys.forEach(::startLoop)
            } else {
                // Do not leave the focused server snapshot behind the debounce when the
                // process can be reclaimed. Disk-only snapshots must not be written back.
                focused?.let(::flushCachedDetail)
                releaseOwned()
                // A backgrounded app must still be able to notice that its current turn
                // finished; otherwise the completion notification can never be posted.
                backgroundWatch = hasActiveLiveWork()
                if (backgroundWatch) scheduleBackgroundStopLocked()
                else stopLoopsLocked()
            }
        }
    }

    /**
     * Called by the alert watcher after it has inspected a snapshot. The short delay
     * gives the notifier time to post before the socket is closed.
     */
    fun stopBackgroundWatchIfIdle() {
        synchronized(lock) {
            backgroundStopJob = null
            if (foreground || !backgroundWatch || hasActiveLiveWork()) return
            backgroundWatch = false
            stopLoopsLocked()
        }
    }

    private fun hasActiveLiveWork(): Boolean {
        val details = _details.value.values
        return shouldKeepLiveWatch(
            summaries = rows.value.values.flatten() + details.map { it.summary },
            pending = details.flatMap { it.pendingUi },
        )
    }

    private fun scheduleBackgroundStopLocked() {
        if (foreground || !backgroundWatch || backgroundStopJob?.isActive == true) return
        backgroundStopJob = scope.launch {
            delay(3_000)
            stopBackgroundWatchIfIdle()
        }
    }

    private fun stopLoopsLocked() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _states.update { states -> states.mapValues { (_, old) -> old.copy(connected = false) } }
    }

    private fun startLoop(id: String) {
        if (jobs[id]?.isActive == true) return
        jobs[id] = scope.launch {
            var backoff = 1000L
            while (isActive && (foreground || backgroundWatch)) {
                val api = client(id)
                if (!api.authorized) {
                    fullLists.update { it - id }
                    rows.update { it - id }
                    _states.update { it + (id to LiveBackendState(needsToken = true, message = "需要输入这台机器的访问令牌")) }
                    delay(1500)
                    continue
                }
                try {
                    refreshBackend(id)
                    socketSession(id, api)
                    backoff = 1000
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { backendFailure(id, error) }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000)
            }
        }
    }
    private suspend fun socketSession(id: String, api: LiveSessionClient) = coroutineScope {
        val compact = !synchronized(lock) { id in fullModeBackends }
        val closed = CompletableDeferred<Unit>()
        val queue = Channel<JsonObject>(256)
        val initial = focused?.takeIf { it.backendId == id }
        val baseline = synchronized(detailStateLock) {
            initial?.takeUnless { it in _cacheSources.value }?.let { _details.value[it] }
        }
        val consumer = launch {
            for (frame in queue) {
                if (isCurrentClient(id, api)) handleFrame(id, frame)
            }
        }
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > 16 * 1024 * 1024) { webSocket.cancel(); return }
                val frame = runCatching { pidashJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
                if (!queue.trySend(frame).isSuccess) webSocket.cancel() // reconnect + authoritative snapshots, never silently drop deltas
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.completeExceptionally(IOException("Live 实时连接断开；正在重新连接"))
            }
        }
        val socket = api.openSocket(listener, compact, initial?.slotKey, baseline)
        val subscriptions = launch {
            var subscribed = initial
            focusState.map { it?.takeIf { key -> key.backendId == id } }.distinctUntilChanged().collect { key ->
                if (key != subscribed) {
                    val message = buildJsonObject {
                        put("type", if (key == null) "unsubscribe_session" else "subscribe_session")
                        key?.let { put("processInstanceId", it.slotKey) }
                    }
                    if (!socket.send(message.toString())) socket.cancel()
                    subscribed = key
                }
            }
        }
        val reconcile = launch {
            while (isActive) {
                delay(5000)
                try {
                    refreshBackend(id)
                    focused?.takeIf { it.backendId == id }?.let { key ->
                        val listed = rows.value[id]?.find { it.processInstanceId == key.slotKey }
                        val local = _details.value[key]?.summary
                        if (listed != null && (local == null || local.sessionId != listed.sessionId ||
                                local.revision != listed.revision || local.eventSequence != listed.eventSequence || key in _cacheSources.value)) refresh(key)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { backendFailure(id, error) }
            }
        }
        try { closed.await() }
        finally { subscriptions.cancel(); socket.cancel(); queue.close(); consumer.cancel(); reconcile.cancel() }
    }
    internal suspend fun handleFrame(id: String, frame: JsonObject) {
        val data = frame["data"] as? JsonObject ?: return
        when (frame["type"]?.jsonPrimitive?.contentOrNull) {
            "live_session_attached" -> {
                if (data["sessions"] is JsonArray) applySessionList(id, pidashJson.decodeFromJsonElement(ListSerializer(LiveSummary.serializer()), data.getValue("sessions")))
                else {
                    val detail = pidashJson.decodeFromJsonElement(LiveDetail.serializer(), data)
                    acceptDetail(id, detail, reset = true)
                }
            }
            "live_session_snapshot" -> {
                val detail = pidashJson.decodeFromJsonElement(LiveDetail.serializer(), data)
                acceptDetail(id, detail, reset = true)
            }
            "live_session_event" -> {
                val process = data["processInstanceId"]?.jsonPrimitive?.contentOrNull ?: return
                val key = SessionKey(id, process)
                val old = _details.value[key]
                if (old != null && focused == key) {
                    // A cached revision is display-only and cannot be a base for live deltas.
                    if (_cacheSources.value.containsKey(key)) refresh(key)
                    else {
                        val next = reduceLiveEvent(old, data)
                        if (next == null) refresh(key) else acceptLiveEvent(id, next)
                    }
                }
            }
            "live_session_summary_changed", "live_session_claim_changed", "live_session_reconnecting" -> {
                val summary = pidashJson.decodeFromJsonElement(LiveSummary.serializer(), data)
                updateSummary(id, summary)
            }
            "live_session_goal_changed" -> {
                val process = data["processInstanceId"]?.jsonPrimitive?.contentOrNull ?: return
                val key = SessionKey(id, process)
                if (!_cacheSources.value.containsKey(key)) {
                    _details.update { map -> map[key]?.let { map + (key to it.copy(goal = data["anchor"])) } ?: map }
                }
            }
            "live_session_detached" -> {
                val process = (data["summary"] as? JsonObject)?.get("processInstanceId")?.jsonPrimitive?.contentOrNull ?: return
                rows.update { it + (id to it[id].orEmpty().filterNot { s -> s.processInstanceId == process }) }
                val key = SessionKey(id, process)
                _leases.update { it - key }
                _errors.update { it + (key to "会话已离线或关闭") }
                removeCachedSession(key)
            }
        }
        if (!foreground && backgroundWatch) scheduleBackgroundStopLocked()
    }
    private fun updateSummary(id: String, summary: LiveSummary) {
        val key = SessionKey(id, summary.processInstanceId)
        val previous = _details.value[key]?.summary
        if (previous != null && previous.sessionId != summary.sessionId) _leases.update { it - key }
        _leases.value[key]?.let { lease ->
            if (summary.claim.state != "claimed" || summary.claim.leaseId != lease.leaseId) _leases.update { it - key }
        }
        rows.update { map -> map + (id to (map[id].orEmpty().filterNot { it.processInstanceId == summary.processInstanceId } + summary)) }
    }
    private fun acceptDetail(id: String, detail: LiveDetail, reset: Boolean = false, applyHistory: Boolean = true) {
        val key = SessionKey(id, detail.summary.processInstanceId)
        if (key in closing.value) return
        val old = _details.value[key]
        if (!reset && !_cacheSources.value.containsKey(key) && old?.summary?.sessionId == detail.summary.sessionId &&
            detail.summary.revision <= old.summary.revision && detail.summary.eventSequence < old.summary.eventSequence) return
        synchronized(detailStateLock) {
            if (focused == key) {
                val published = if (applyHistory) publishWithHistory(key, detail, old) else detail
                _details.value = _details.value + (key to published)
                // From now on this is an authoritative server snapshot, not a disk display.
                _cacheSources.value = _cacheSources.value - key
            }
        }
        if (focused == key) {
            scheduleCacheWrite(key, _details.value[key] ?: detail)
            rememberOpenedSession(key)
        }
        updateSummary(id, detail.summary)
    }

    /**
     * Applies one live delta on top of the published transcript.
     *
     * `reduceLiveEvent` folds into whatever entries it is given, so the rows the reader already
     * loaded stay in front and only the delta is applied; loading a page while a turn streams
     * therefore keeps both sides. The delta's own row is counted into the server's retained total,
     * which is what keeps the next cursor correct: the server appends it to the same array it
     * windows.
     */
    private fun acceptLiveEvent(id: String, reduced: LiveDetail) {
        val key = SessionKey(id, reduced.summary.processInstanceId)
        val previous = _details.value[key]
        val appended = if (previous == null) 0 else (reduced.entries.size - previous.entries.size).coerceAtLeast(0)
        val entries = reduced.entries.takeLast(MAX_TRANSCRIPT_ENTRIES)
        val total = maxOf(previous?.totalEntries ?: 0, reduced.totalEntries) + appended
        acceptDetail(
            id,
            reduced.copy(
                entries = entries,
                totalEntries = total,
                entriesTruncated = if (total > 0) total > entries.size else reduced.entriesTruncated,
            ),
            applyHistory = false,
        )
    }

    /**
     * One authoritative window in front of the older rows this transcript already holds.
     *
     * A new snapshot or delta restates only the newest window, so the loaded pages are re-anchored
     * on the earliest row the window repeats. Updated in place, so a streaming turn never clears
     * history the reader scrolled to.
     */
    private fun publishWithHistory(key: SessionKey, window: LiveDetail, old: LiveDetail?): LiveDetail {
        val previous = _history.value[key]
        val sameSession = old != null && old.summary.sessionId == window.summary.sessionId &&
            old.replayEpoch == window.replayEpoch
        val loaded = if (sameSession && !_cacheSources.value.containsKey(key)) {
            rebaseHistory(old.entries, window.entries)
        } else emptyList()
        val published = composeTranscript(window, loaded.orEmpty())
        val retained = (published.totalEntries - published.entries.size).coerceAtLeast(0)
        _history.value = _history.value + (key to LiveHistoryState(
            loading = false,
            error = null,
            hasMore = retained > 0,
            pages = previous?.pages ?: 0,
            capped = false,
            // Null means the old rows could not be anchored in the new window: the transcript
            // is continuous from here on, but it no longer holds everything it had.
            dropped = previous?.dropped == true || (loaded == null),
        ))
        return published
    }

    /**
     * Loads one older page of the open transcript.
     *
     * Serial per session: a second tap while a request is in flight returns immediately instead of
     * queueing another page, so a double tap cannot fetch the same cursor twice. A response that
     * arrives after the reader switched session, after the session id changed (the slot was
     * restarted) or after a resync epoch change is discarded rather than prepended into another
     * transcript.
     */
    suspend fun loadOlder(key: SessionKey): Result<Unit> {
        val mutex = synchronized(lock) { historyLocks.getOrPut(key) { Mutex() } }
        if (!mutex.tryLock()) return Result.success(Unit)
        try {
            return loadOlderPage(key)
        } finally {
            mutex.unlock()
        }
    }

    private fun historyFailure(key: SessionKey, message: String): Result<Unit> {
        _history.update { current ->
            current + (key to (current[key] ?: LiveHistoryState()).copy(loading = false, error = message))
        }
        return Result.failure(IOException(message))
    }

    private suspend fun loadOlderPage(key: SessionKey): Result<Unit> {
        val published = _details.value[key] ?: return historyFailure(key, "会话详情尚未同步，请稍后再试")
        if (key in closing.value) return historyFailure(key, "会话已关闭")
        if (_cacheSources.value.containsKey(key)) return historyFailure(key, "当前是本机缓存，刷新后才能加载更早消息")
        if (published.entries.size >= MAX_TRANSCRIPT_ENTRIES) {
            _history.update { current ->
                current + (key to (current[key] ?: LiveHistoryState()).copy(loading = false, hasMore = false, capped = true))
            }
            return historyFailure(key, "已达到本机保留上限，更早的消息不再加载")
        }
        val cursor = (published.totalEntries - published.entries.size).takeIf { it > 0 }
        if (cursor == null) {
            _history.update { current ->
                current + (key to (current[key] ?: LiveHistoryState()).copy(loading = false, hasMore = false))
            }
            return Result.success(Unit)
        }
        val sessionId = published.summary.sessionId
        val epoch = published.replayEpoch
        _history.update { current ->
            current + (key to (current[key] ?: LiveHistoryState()).copy(loading = true, error = null))
        }
        val api = try {
            client(key.backendId)
        } catch (error: Exception) {
            return historyFailure(key, error.message ?: "机器未配置")
        }
        val page = try {
            api.entries(key.slotKey, cursor, LIVE_HISTORY_PAGE_SIZE)
        } catch (cancelled: CancellationException) {
            _history.update { current -> current + (key to (current[key] ?: LiveHistoryState()).copy(loading = false)) }
            throw cancelled
        } catch (error: Exception) {
            return historyFailure(key, error.message ?: "更早的消息加载失败")
        }
        // The machine may have been reconfigured, the slot restarted or the reader moved on while
        // the request was on the wire; those pages belong to nothing this list can show.
        if (!isCurrentClient(key.backendId, api)) return historyFailure(key, "机器配置已更改，请刷新会话")
        val current = _details.value[key] ?: return historyFailure(key, "会话已关闭")
        if (key in closing.value) return historyFailure(key, "会话已关闭")
        // The reader moved to another transcript while the page was on the wire. The rows are
        // dropped for real, so the caller must see a failure instead of an accepted page.
        if (focused != key) return historyFailure(key, "会话已切换，更早的消息不再加载")
        if (current.summary.sessionId != sessionId || current.replayEpoch != epoch) {
            return historyFailure(key, "会话已重新同步，请重新加载更早消息")
        }
        val merged = prependOlder(current.entries, page.entries)
        val rows = merged.takeLast(MAX_TRANSCRIPT_ENTRIES)
        val total = maxOf(current.totalEntries, rows.size)
        val next = current.copy(
            entries = rows,
            totalEntries = total,
            entriesTruncated = total > rows.size,
        )
        val state = _history.value[key] ?: LiveHistoryState()
        synchronized(detailStateLock) {
            _details.value = _details.value + (key to next)
            _history.value = _history.value + (key to state.copy(
                loading = false,
                error = null,
                pages = state.pages + 1,
                capped = rows.size < merged.size || rows.size >= MAX_TRANSCRIPT_ENTRIES,
                hasMore = rows.size == merged.size && nextHistoryCursor(page) != null,
            ))
        }
        scheduleCacheWrite(key, next)
        return Result.success(Unit)
    }

    private suspend fun applySessionList(id: String, list: List<LiveSummary>) {
        val byProcess = list.associateBy { it.processInstanceId }
        val previous = rows.value[id].orEmpty()
        rows.update { it + (id to list) }
        fullLists.update { it + id }
        submitDetails(id, list)
        val backend = backends.value.firstOrNull { it.id == id }
        val cookie = backend?.let { runCatching { cookies.load(it) }.getOrNull() }
        val identity = if (backend != null && cookie != null) sessionListIdentity(backend, cookie) else null
        if (backend != null && identity != null && synchronized(lock) { clients.containsKey(id) }) {
            runCatching { sessionListCache.save(backend, list) }
            val current = backends.value.firstOrNull { it.id == id }
            val currentCookie = current?.let { runCatching { cookies.load(it) }.getOrNull() }
            if (current != backend || currentCookie == null || sessionListIdentity(current, currentCookie) != identity) {
                runCatching { sessionListCache.clear(id) }
            }
        }
        clearLastSessionIfRemoved(id, byProcess.keys)
        val removed = previous.filter { it.processInstanceId !in byProcess }
            .mapTo(mutableSetOf()) { SessionKey(id, it.processInstanceId) }
        synchronized(detailStateLock) {
            _cacheSources.value.keys.filterTo(removed) { key ->
                key.backendId == id && byProcess[key.slotKey]?.sessionId != _details.value[key]?.summary?.sessionId
            }
            focused?.takeIf { it.backendId == id }?.let { key ->
                val current = _details.value[key]
                val listed = byProcess[key.slotKey]
                if (current != null && listed != null && listed.sessionId != current.summary.sessionId) removed += key
            }
        }
        for (key in removed) {
            val current = _details.value[key]
            // A transient list miss must not turn an already rendered focused transcript
            // back into the full-page loading state. A real session-id replacement still
            // invalidates it; explicit detached/shutdown/auth paths remove it directly.
            val keepDetail = key == focused && current != null &&
                (byProcess[key.slotKey]?.sessionId ?: current.summary.sessionId) == current.summary.sessionId
            removeCachedSession(key, keepDetail)
        }
        // Filenames are identity hashes: compare against the whole list, not just sessions
        // this app process has focused. A failed/unloaded list never reaches this path.
        if (detailCache !== NoLiveDetailCache) {
            backend ?: return
            cookie ?: return
            val keep = byProcess.keys.mapNotNullTo(mutableSetOf()) { process ->
                runCatching { liveDetailCacheKey(backend, cookie, process) }.getOrNull()
            }
            detailCache.retainListed(id, keep)
        }
        closing.update { keys -> keys.filterNot { it.backendId == id && it.slotKey !in byProcess }.toSet() }
    }

    private fun submitDetails(id: String, list: List<LiveSummary>) {
        if (backendStates.value[id]?.connected != true) return
        list.forEach { prefetcher.submit(SessionKey(id, it.processInstanceId), it.revision) }
    }

    private suspend fun refreshBackend(id: String, forceOrganization: Boolean = false) {
        val api = client(id)
        val list = api.list()
        if (!isCurrentClient(id, api)) return
        applySessionList(id, list)
        _states.update { it + (id to LiveBackendState(connected = true)) }
        submitDetails(id, list)
        if (!foreground && backgroundWatch) scheduleBackgroundStopLocked()
        _leases.value.filterKeys { it.backendId == id }.forEach { (key, lease) ->
            val live = list.find { it.processInstanceId == key.slotKey }
            if (live == null || live.claim.state != "claimed" || live.claim.leaseId != lease.leaseId) _leases.update { it - key }
        }
        val meta = api.meta()
        if (!isCurrentClient(id, api)) return
        metadata.update { it + (id to meta) }
        refreshOrganization(id, forceOrganization)
    }
    private suspend fun refreshOrganization(id: String, force: Boolean) {
        val now = System.nanoTime()
        val fresh = synchronized(lock) { organizationFetchedAt[id]?.let { now - it < 30_000_000_000L } == true }
        if (fresh && !force) return
        val api = client(id)
        synchronized(lock) {
            if (clients[id] !== api) return
            organizationFetchedAt[id] = now // Rate-limit failed reads too; an explicit refresh bypasses this cache.
        }
        try {
            val loaded = api.organization()
            if (!isCurrentClient(id, api)) return
            _organization.update { it + (id to loaded) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (!isCurrentClient(id, api)) return
            if (error is LiveApiException && error.status == 401) throw error
            _organization.update { it + (id to (it[id] ?: LiveOrganization()).copy(error = error.message ?: "分组加载失败")) }
        }
    }
    private suspend fun reconcile(id: String) {
        try { refreshBackend(id) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { backendFailure(id, error) }
    }
    private fun backendFailure(id: String, error: Exception) {
        val authorized = runCatching { client(id).authorized }.getOrDefault(false)
        _states.update { it + (id to LiveBackendState(needsToken = !authorized, message = error.message ?: "Live 连接失败")) }
        if (error is LiveApiException && error.status == 401) {
            _organization.update { it - id }
            synchronized(lock) { organizationFetchedAt.remove(id) }
            fullLists.update { it - id }
            rows.update { it - id }
            synchronized(detailStateLock) {
                _details.update { it.filterKeys { key -> key.backendId != id } }
                _cacheSources.update { it.filterKeys { key -> key.backendId != id } }
            }
            _leases.update { it.filterKeys { key -> key.backendId != id } }
            clearBackendCache(id)
        }
    }

    fun focus(key: SessionKey) {
        synchronized(detailStateLock) {
            focusCounts[key] = (focusCounts[key] ?: 0) + 1
            focusState.value = key
            // Keep only the selected transcript; other sessions' text need not stay in RAM.
            _details.value = _details.value.filterKeys { selected -> selected == key }
            _cacheSources.value = _cacheSources.value.filterKeys { selected -> selected == key }
        }
        loadCachedDetail(key)
        if (foreground) scope.launch { refresh(key) }
    }
    fun unfocus(key: SessionKey) {
        val lastOwner = synchronized(detailStateLock) {
            val count = focusCounts[key] ?: return
            if (count > 1) {
                focusCounts[key] = count - 1
                false
            } else {
                focusCounts.remove(key)
                focusState.compareAndSet(key, null)
                true
            }
        }
        if (!lastOwner) return
        flushCachedDetail(key)
        scope.launch { release(key) }
    }
    private fun releaseOwned() {
        val owned = _leases.value
        _leases.value = emptyMap()
        owned.forEach { (key, lease) -> scope.launch {
            runCatching { client(key.backendId).release(key.slotKey, lease.leaseId) }
        } }
    }
    /** Voice input availability for one backend; a missing key is a normal false, not a page error. */
    suspend fun asrConfig(backendId: String): Result<AsrConfig> = result { client(backendId).asrConfig() }

    /** Optional post-ASR cleanup; callers must fall back to the raw transcript on failure. */
    suspend fun polishVoice(backendId: String, text: String, context: VoicePolishContext?): Result<VoicePolishResult> =
        result { client(backendId).polishVoice(text, context) }

    /** Audio/text frames for one voice utterance; the caller owns the socket lifetime. */
    fun openAsrSocket(backendId: String, listener: WebSocketListener): WebSocket =
        client(backendId).openAsrSocket(listener)

    /**
     * Read host pressure from every configured Dashboard in parallel. This is
     * intentionally independent of Live authorization and leases: a machine that
     * needs a token can still tell the phone whether it has memory/CPU headroom.
     */
    suspend fun refreshMachineLoads() = coroutineScope {
        var targets = backends.value.mapNotNull { backend ->
            val api = synchronized(lock) { clients[backend.id] } ?: return@mapNotNull null
            backend.id to api
        }
        // The repository creates clients from the saved backend list asynchronously;
        // a screen opened during startup should not wait a whole poll interval.
        if (targets.size < backends.value.size) {
            delay(250)
            targets = backends.value.mapNotNull { backend ->
                val api = synchronized(lock) { clients[backend.id] } ?: return@mapNotNull null
                backend.id to api
            }
        }
        if (targets.isEmpty()) {
            _machineLoads.update { it.filterKeys { id -> backends.value.any { b -> b.id == id } } }
            return@coroutineScope
        }
        _machineLoads.update { current ->
            targets.fold(current) { map, (id, _) ->
                map + (id to (map[id] ?: MachineLoadState()).copy(loading = true, error = null))
            }
        }
        targets.map { (id, api) ->
            async {
                val result = runCatching { api.machineLoad() }
                _machineLoads.update { current ->
                    val previous = current[id]
                    current + (id to result.fold(
                        onSuccess = { MachineLoadState(load = it, loading = false) },
                        onFailure = { error ->
                            MachineLoadState(
                                load = previous?.load,
                                loading = false,
                                error = error.message ?: "无法读取机器负载",
                            )
                        },
                    ))
                }
            }
        }.awaitAll()
        _machineLoads.update { it.filterKeys { id -> backends.value.any { b -> b.id == id } } }
    }

    /** Read NIC throughput in parallel; failures retain the last reading for each backend. */
    suspend fun refreshMachineNets() = coroutineScope {
        var targets = backends.value.mapNotNull { backend ->
            val api = synchronized(lock) { clients[backend.id] } ?: return@mapNotNull null
            backend.id to api
        }
        // Match machine loads: do not miss the first poll while saved clients are created.
        if (targets.size < backends.value.size) {
            delay(250)
            targets = backends.value.mapNotNull { backend ->
                val api = synchronized(lock) { clients[backend.id] } ?: return@mapNotNull null
                backend.id to api
            }
        }
        if (targets.isEmpty()) {
            _machineNets.update { it.filterKeys { id -> backends.value.any { b -> b.id == id } } }
            return@coroutineScope
        }
        _machineNets.update { current ->
            targets.fold(current) { map, (id, _) ->
                map + (id to (map[id] ?: MachineNetState()).copy(loading = true, error = null))
            }
        }
        targets.map { (id, api) ->
            async {
                val result = runCatching { api.machineNet() }
                _machineNets.update { current ->
                    val previous = current[id]
                    current + (id to result.fold(
                        onSuccess = { MachineNetState(net = it, loading = false) },
                        onFailure = { error ->
                            MachineNetState(
                                net = previous?.net,
                                loading = false,
                                error = error.message ?: "无法读取网卡流量",
                            )
                        },
                    ))
                }
            }
        }.awaitAll()
        _machineNets.update { it.filterKeys { id -> backends.value.any { b -> b.id == id } } }
    }

    suspend fun refreshAll() = coroutineScope {
        synchronized(lock) { clients.keys.toList() }.map { id -> launch {
            try { if (client(id).authorized) refreshBackend(id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { backendFailure(id, error) }
        } }.joinAll()
    }
    suspend fun refreshMachine(id: String): Result<Unit> = result {
        try { refreshBackend(id, forceOrganization = true) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { backendFailure(id, error); throw error }
    }
    /** Monthly usage for the machine this session runs on (the ledger is per dashboard). */
    suspend fun usage(backendId: String, month: String? = null): Result<LiveUsageReport> {
        val target = client(backendId) ?: return Result.failure(IOException("机器未配置"))
        return runCatching { target.usage(month) }
    }

    /** Fork family for one session; the file path comes from the session summary. */
    suspend fun sessionTree(key: SessionKey): Result<LiveSessionTree> {
        val file = details.value[key]?.summary?.sessionFile
            ?: sessions.value.firstOrNull { it.key == key }?.summary?.sessionFile
            ?: return Result.failure(IOException("这个会话没有可读取的会话文件"))
        return client(key.backendId)?.sessionTree(file)?.let { Result.success(it) }
            ?: Result.failure(IOException("机器未配置"))
    }

    suspend fun createGroup(id: String, name: String): Result<Unit> = mutation {
        require(name.isNotBlank() && name.length <= 120) { "分组名需为 1–120 个字符" }
        val api = client(id)
        val groups = api.createGroup(name.trim())
        if (!isCurrentClient(id, api)) throw IOException("机器配置已更改，请先核对原机器的操作结果")
        _organization.update { it + (id to (it[id] ?: LiveOrganization()).copy(groups = groups, loaded = true, error = null)) }
    }
    suspend fun renameGroup(id: String, groupId: String, name: String): Result<Unit> = mutation {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 120) { "分组名需为 1–120 个字符" }
        val api = client(id)
        val groups = api.renameGroup(groupId, trimmed)
        if (!isCurrentClient(id, api)) throw IOException("机器配置已更改，请先核对原机器的操作结果")
        _organization.update { it + (id to (it[id] ?: LiveOrganization()).copy(groups = groups, loaded = true, error = null)) }
    }
    /**
     * Deletes one group. Sessions are never deleted: the server drops the group and its
     * members simply become ungrouped, so membership lives only in [LiveGroup.sessionIds]
     * and adopting the returned group list is enough.
     */
    suspend fun deleteGroup(id: String, groupId: String): Result<Unit> = mutation {
        val api = client(id)
        val groups = api.deleteGroup(groupId)
        if (!isCurrentClient(id, api)) throw IOException("机器配置已更改，请先核对原机器的操作结果")
        _organization.update { it + (id to (it[id] ?: LiveOrganization()).copy(groups = groups, loaded = true, error = null)) }
    }
    suspend fun moveSession(key: SessionKey, direction: SessionMove): Result<Unit> = mutation(key) {
        val api = client(key.backendId)
        // Refresh immediately before writing the whole order, retaining unknown ids.
        val org = api.organization()
        val list = api.list()
        val meta = api.meta()
        if (!isCurrentClient(key.backendId, api)) throw IOException("机器配置已更改，请刷新")
        val session = list.firstOrNull { it.processInstanceId == key.slotKey } ?: throw IOException("会话已离线，请刷新")
        val aggregates = list.map { AggregatedLiveSession(SessionKey(key.backendId, it.processInstanceId), "", it, meta[it.sessionId] ?: LiveMeta()) }
        val sections = machineSessionSections(key.backendId, aggregates, org)
        val next = moveMachineSession(sections, org.order.order, session.sessionId, direction)
        val saved = api.saveOrder(next)
        if (!isCurrentClient(key.backendId, api)) throw IOException("机器配置已更改，请核对原机器的排序")
        _organization.update { it + (key.backendId to org.copy(order = org.order.copy(order = saved.order))) }
    }
    suspend fun moveGroup(key: SessionKey, groupId: String?): Result<Unit> = mutation(key) {
        val org = _organization.value[key.backendId] ?: throw IOException("请先加载本机分组")
        val summary = rows.value[key.backendId]?.find { it.processInstanceId == key.slotKey } ?: throw IOException("会话已离线，请刷新")
        val previous = org.groups.find { summary.sessionId in it.sessionIds }
        if (groupId == null && previous == null) return@mutation
        if (groupId != null) require(org.groups.any { it.id == groupId }) { "分组不属于当前机器" }
        val api = client(key.backendId)
        val groups = api.moveGroup(key.slotKey, groupId ?: previous!!.id,
            if (groupId == null) summary.sessionId else null)
        if (!isCurrentClient(key.backendId, api)) throw IOException("机器配置已更改，请先核对原机器的操作结果")
        _organization.update { it + (key.backendId to (it[key.backendId] ?: org).copy(groups = groups, loaded = true, error = null)) }
    }
    suspend fun refresh(key: SessionKey): Result<Unit> = result(key) {
        val full = synchronized(lock) { key.backendId in fullModeBackends }
        acceptDetail(key.backendId, client(key.backendId).detail(key.slotKey, compact = !full))
    }
    /**
     * Opt this backend into full thinking/tool details after an explicit user action.
     * The compact WebSocket is replaced once so later snapshots cannot overwrite the
     * full detail with redacted entries.
     */
    suspend fun loadFullDetail(key: SessionKey): Result<Unit> = result(key) {
        val id = key.backendId
        synchronized(lock) { fullModeBackends.add(id); jobs.remove(id)?.cancel() }
        var loaded = false
        try {
            val full = client(id).detail(key.slotKey, compact = false)
            acceptDetail(id, full, reset = true)
            loaded = true
        } finally {
            // A failed full fetch falls back to compact sync rather than leaving the
            // session on a full-mode socket with no usable detail.
            if (!loaded) synchronized(lock) { fullModeBackends.remove(id) }
            if (foreground) startLoop(id)
        }
    }

    suspend fun connect(id: String, token: String): Result<Unit> = result {
        client(id).authenticate(token)
        // A new cookie identity must never make a prior session's snapshots readable.
        clearBackendCache(id)
        synchronized(lock) { jobs.remove(id)?.cancel(); if (foreground) startLoop(id) }
        reconcile(id)
    }
    suspend fun disconnect(id: String): Result<Unit> = result {
        try { client(id).signOut() }
        finally {
            synchronized(lock) { jobs.remove(id)?.cancel(); clearBackend(id); if (foreground) startLoop(id) }
        }
    }
    /** Read-only preview of a file the transcript already references. */
    suspend fun readFile(id: String, path: String): Result<String> = result { client(id).readTextFile(path) }
    /** Raw PDF bytes for the in-app page renderer. */
    suspend fun readFileBytes(id: String, path: String): Result<ByteArray> = result { client(id).readBinaryFile(path) }
    /** Any host file for the system save-to-document flow; the body is never decoded as text. */
    suspend fun downloadFile(id: String, path: String): Result<ByteArray> = result { client(id).downloadFile(path) }
    /** Read/write model provider metadata on the Dashboard host. */
    suspend fun modelProviders(id: String): Result<List<ModelProvider>> = result { client(id).modelProviders() }

    suspend fun saveModelProvider(id: String, providerId: String, request: ModelProviderRequest): Result<ModelProviderSaveResult> =
        result { client(id).saveModelProvider(providerId, request) }

    /** Host-side Codex OAuth only: these DTOs expose codes and status, never credentials. */
    suspend fun startCodexAuth(id: String, method: String): Result<CodexAuthAttemptStart> =
        result { client(id).startCodexAuth(method) }
    suspend fun codexAuthAttempt(id: String, attempt: String): Result<CodexAuthAttempt> =
        result { client(id).codexAuthAttempt(attempt) }
    suspend fun answerCodexAuth(id: String, attempt: String, value: String): Result<Unit> =
        result { client(id).answerCodexAuth(attempt, value) }
    suspend fun cancelCodexAuth(id: String, attempt: String): Result<Unit> =
        result { client(id).cancelCodexAuth(attempt) }
    suspend fun codexAuthStatus(id: String): Result<CodexAuthStatus> =
        result { client(id).codexAuthStatus() }
    suspend fun deleteCodexAuth(id: String): Result<Unit> =
        result { client(id).deleteCodexAuth() }

    /** Skills for the session cwd; read-only and safe without a lease. */
    suspend fun skills(id: String, cwd: String?): Result<List<LiveSkill>> = result { client(id).skills(cwd) }
    /** Upload phone-side Word documents to the host; the prompt then references their paths. */
    suspend fun uploadFiles(id: String, files: List<FileAttachments.UploadRequest>): Result<List<String>> =
        result { client(id).uploadFiles(files) }
    suspend fun candidates(id: String): Result<List<LiveRepoCandidate>> = result { client(id).candidates() }
    suspend fun startOptions(id: String): Result<LiveStartOptions> = result { client(id).startOptions() }
    /**
     * Starts a new Live Pi.
     *
     * [groupId] is optional: blank keeps the previous behaviour (the new session stays
     * ungrouped). A non-blank id is applied with the same membership endpoint the WebUI
     * uses, after the process exists — the start endpoint itself has no group parameter,
     * so the two writes stay separate and a grouping failure is reported as such instead
     * of being mistaken for a failed start.
     */
    suspend fun start(
        id: String,
        cwd: String,
        title: String = "",
        model: String = "",
        thinkingLevel: String = "",
        groupId: String = "",
    ): Result<SessionKey?> {
        if (!synchronized(lock) { starting.add(id) }) return Result.failure(IOException("已有启动请求，先刷新确认结果"))
        return try { mutation {
            val api = client(id)
            val process = api.start(cwd, title, model, thinkingLevel)
            val target = groupId.trim()
            val groups = if (process != null && target.isNotEmpty()) try {
                api.moveGroup(process, target)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // Not an IOException: `mutation` would relabel it as "结果未确认" and the user
                // would think the Pi never started. The session exists; only the group write failed.
                throw IllegalStateException("Pi 已启动，但加入分组失败：${error.message ?: "请刷新后手动移动到分组"}", error)
            } else null
            reconcile(id)
            groups?.let { saved ->
                if (isCurrentClient(id, api)) {
                    _organization.update { it + (id to (it[id] ?: LiveOrganization()).copy(groups = saved, loaded = true, error = null)) }
                }
            }
            process?.let { SessionKey(id, it) }
        } } finally { synchronized(lock) { starting.remove(id) } }
    }
    private suspend fun <T> withSessionLock(key: SessionKey, block: suspend () -> T): T =
        synchronized(lock) { mutationLocks.getOrPut(key) { Mutex() } }.withLock { block() }
    private suspend fun ensureLease(key: SessionKey): LiveLease {
        _leases.value[key]?.let {
            // Validate ownership with the server before every controlled write.
            val renewed = client(key.backendId).renew(key.slotKey, it.leaseId)
            _leases.update { current -> current + (key to renewed) }
            return renewed
        }
        val acquired = client(key.backendId).claim(key.slotKey)
        _leases.update { it + (key to acquired) }
        return acquired
    }
    suspend fun claim(key: SessionKey): Result<Unit> = withSessionLock(key) { mutation(key) { ensureLease(key); Unit } }
    suspend fun release(key: SessionKey): Result<Unit> = withSessionLock(key) { result(key) {
        val lease = _leases.value[key] ?: return@result
        try { client(key.backendId).release(key.slotKey, lease.leaseId) }
        finally { _leases.update { it - key } }
    } }
    private suspend fun controlled(key: SessionKey, command: suspend (LiveLease) -> JsonObject): Result<Unit> = withSessionLock(key) {
        mutation(key) {
            val lease = ensureLease(key)
            client(key.backendId).command(key.slotKey, command(lease))
            refresh(key)
            Unit
        }
    }
    /**
     * Commands the server accepts without a lease — the same whitelist the WebUI
     * uses for plain input, rename, model switch and reload. Two clients (phone,
     * web, TUI) can therefore type into one session; only `abort`/`compact` need
     * exclusive control, because they interrupt or rewrite running work.
     */
    private suspend fun shared(key: SessionKey, command: suspend () -> JsonObject): Result<Unit> = withSessionLock(key) {
        mutation(key) {
            client(key.backendId).command(key.slotKey, command())
            refresh(key)
            Unit
        }
    }
    suspend fun send(key: SessionKey, text: String, deliverAs: String? = null, images: List<LiveImage> = emptyList()): Result<Unit> {
        if (text.isBlank() && images.isEmpty()) return Result.failure(IOException("消息不能为空"))
        if (text.toByteArray().size > 128 * 1024) return Result.failure(IOException("消息超出大小限制"))
        if (deliverAs != null && deliverAs !in setOf("steer", "followUp")) return Result.failure(IOException("无效投递方式"))
        // Same limits as the WebUI: reject locally instead of letting the bridge refuse it.
        ImageAttachments.validate(images)?.let { return Result.failure(IOException(it)) }
        return shared(key) {
            buildJsonObject {
                put("type", "input")
                put("text", text)
                put("channel", "mobile")
                deliverAs?.let { put("deliverAs", it) }
                if (images.isNotEmpty()) put("images", buildJsonArray {
                    images.forEach { image ->
                        add(buildJsonObject {
                            put("type", "image")
                            put("mimeType", image.mimeType)
                            put("data", image.data)
                        })
                    }
                })
            }
        }
    }
    suspend fun abort(key: SessionKey): Result<Unit> = controlled(key) { buildJsonObject { put("type", "abort"); put("leaseId", it.leaseId) } }
    suspend fun rename(key: SessionKey, name: String): Result<Unit> = shared(key) { buildJsonObject { put("type", "set_session_name"); put("name", name) } }
    suspend fun models(key: SessionKey, force: Boolean = false): Result<List<LiveModelOption>> = result(key) {
        val api = client(key.backendId)
        val identity = cacheKeyFor(key)
        val now = System.nanoTime()
        val cached = synchronized(lock) {
            modelOptions[key]?.takeIf {
                !force && identity != null && it.identity == identity && clients[key.backendId] === api &&
                    now - it.fetchedAtNanos in 0 until MODEL_OPTIONS_TTL_NANOS
            }
        }
        if (cached != null) return@result cached.options
        val response = api.command(key.slotKey, buildJsonObject { put("type", "get_models") })
        val options = pidashJson.decodeFromJsonElement(ListSerializer(LiveModelOption.serializer()), response.jsonObject["models"] ?: JsonArray(emptyList()))
        if (identity != null && isCurrentClient(key.backendId, api) && cacheKeyFor(key) == identity) {
            synchronized(lock) { modelOptions[key] = CachedModelOptions(identity, System.nanoTime(), options) }
        }
        options
    }
    suspend fun setModel(key: SessionKey, provider: String, id: String): Result<Unit> = shared(key) {
        buildJsonObject { put("type", "set_model"); put("provider", provider); put("modelId", id) }
    }
    suspend fun setThinking(key: SessionKey, level: String): Result<Unit> {
        if (level !in setOf("off", "minimal", "low", "medium", "high", "xhigh", "max")) return Result.failure(IOException("无效思考级别"))
        return send(key, "/effort $level")
    }
    /**
     * Hand a still-running foreground call to the background.
     *
     * `feature_command` is lease-bound on the server (same rule as the WebUI), so this
     * takes exclusive control instead of silently steering another client's run.
     */
    suspend fun backgroundToolCall(key: SessionKey, toolCallId: String): Result<Unit> {
        if (!toolCallId.matches(Regex("[A-Za-z0-9_.:-]{1,256}"))) return Result.failure(IOException("无效工具调用标识"))
        return controlled(key) {
            buildJsonObject {
                put("type", "feature_command")
                put("leaseId", it.leaseId)
                put("feature", "background-commands")
                put("command", buildJsonObject { put("type", "background"); put("toolCallId", toolCallId) })
            }
        }
    }

    suspend fun compact(key: SessionKey): Result<Unit> = controlled(key) { buildJsonObject { put("type", "compact"); put("leaseId", it.leaseId) } }
    suspend fun reload(key: SessionKey): Result<Unit> = shared(key) { buildJsonObject { put("type", "reload") } }.also {
        if (it.isSuccess) _leases.update { map -> map - key }
    }
    /** Dedicated shared shutdown command, matching WebUI; never emulate with /exit input. */
    suspend fun shutdown(key: SessionKey): Result<Unit> = withSessionLock(key) { mutation(key) {
        val summary = _details.value[key]?.summary ?: sessions.value.firstOrNull { it.key == key }?.summary
        require(summary?.canShutdown == true) { "此会话暂不支持安全关闭，请检查连接状态和 Pi 扩展版本" }
        client(key.backendId).command(key.slotKey, buildJsonObject { put("type", "shutdown") })
        closing.update { it + key }
        _leases.update { it - key }
        removeCachedSession(key)
    } }

    /**
     * `/clear` is a registered extension command, not Pi's built-in editor command.
     * Only send it when the bridge advertises `session_clear`; otherwise the model
     * would receive a literal `/clear` prompt and that turn would clear nothing.
     */
    suspend fun clearSession(key: SessionKey): Result<Unit> = shared(key) {
        val summary = _details.value[key]?.summary ?: sessions.value.firstOrNull { it.key == key }?.summary
        require(summary?.canClear == true) { "此会话没有可用的清空命令，请先重载扩展并检查配置" }
        buildJsonObject {
            put("type", "input")
            put("text", "/clear")
            put("channel", "mobile")
        }
    }

    suspend fun patchMeta(key: SessionKey, tags: List<String>? = null, pinned: Boolean? = null, emoji: String? = null, color: String? = null): Result<Unit> = mutation(key) {
        client(key.backendId).patchMeta(key.slotKey, tags, pinned, emoji, color); reconcile(key.backendId)
    }
    suspend fun context(key: SessionKey): Result<JsonElement> = result(key) {
        require(_details.value[key]?.summary?.capabilities?.contains("context_view") == true) { "此会话扩展不支持上下文检查" }
        client(key.backendId).command(key.slotKey, buildJsonObject { put("type", "get_context") })
    }
    /** Opens an interactive command channel for this backend; the server owns the PTY. */
    fun exec(key: SessionKey): ExecClient = ExecClient(client(key.backendId))

    /** Read-only decision log; survives a dashboard restart because the server appends it. */
    suspend fun audit(key: SessionKey): Result<List<LiveAuditEntry>> = result(key) {
        val response = client(key.backendId).get("/api/live-sessions/${key.slotKey}/audit?limit=100")
        val entries = response["result"]?.jsonObject?.get("entries") ?: JsonArray(emptyList())
        pidashJson.decodeFromJsonElement(ListSerializer(LiveAuditEntry.serializer()), entries)
    }

    /** Read-only: prompts the bridge still holds, oldest first. */
    suspend fun queue(key: SessionKey): Result<LiveQueue> = result(key) {
        val summary = _details.value[key]?.summary ?: sessions.value.firstOrNull { it.key == key }?.summary
        require(summary?.capabilities?.contains("input_queue") == true) { "此会话扩展不支持队列查看" }
        pidashJson.decodeFromJsonElement<LiveQueue>(
            client(key.backendId).command(key.slotKey, buildJsonObject { put("type", "get_queue") }),
        )
    }

    /** Withdraws one still-queued prompt; a prompt already sent to pi stays out of reach. */
    suspend fun cancelQueued(key: SessionKey, id: String): Result<Int> = mutation(key) {
        require(id.isNotBlank() && id.length <= 128) { "队列标识无效" }
        val response = client(key.backendId).command(key.slotKey, buildJsonObject {
            put("type", "cancel_queue_item"); put("id", id)
        })
        response.jsonObject["remaining"]?.jsonPrimitive?.intOrNull ?: 0
    }

    suspend fun tree(key: SessionKey): Result<JsonElement> = result(key) {
        val file = _details.value[key]?.summary?.sessionFile ?: throw IOException("会话文件尚不可用")
        client(key.backendId).get("/api/session-tree?file=" + java.net.URLEncoder.encode(file, "UTF-8"))["result"] ?: JsonNull
    }
    suspend fun answer(key: SessionKey, request: LiveUiRequest, value: String? = null, cancelled: Boolean = false): Result<Unit> = mutation(key) {
        require(request.method in setOf("confirm", "select", "input", "editor", "sudo")) { "尚不支持此确认类型" }
        if (request.method == "sudo") {
            require(cancelled || (request.expiresAt ?: 0) > System.currentTimeMillis()) { "授权请求已过期" }
            require(cancelled || (value != null && value.length <= 4096 && value.none { it == '\r' || it == '\n' || it == '\u0000' })) { "密码格式不支持" }
            val response = client(key.backendId).command(key.slotKey, buildJsonObject {
                put("type", "answer_sudo"); put("id", request.id)
                if (cancelled) put("cancelled", true) else put("password", value!!)
            })
            require(response.jsonObject["accepted"]?.jsonPrimitive?.booleanOrNull == true) { "请求已失效或已在其他端处理" }
            return@mutation Unit
        }
        require(cancelled || request.method != "select" || value in request.options) { "请选择服务器提供的选项" }
        require(cancelled || request.method != "confirm" || value == "true" || value == "false") { "无效确认值" }
        require(value == null || value.toByteArray().size <= 128 * 1024) { "回答超出大小限制" }
        // Like WebUI: an explicit first answer settles this request, without taking a lease.
        client(key.backendId).command(key.slotKey, buildJsonObject {
            put("type", "answer_ui"); put("id", request.id); put("cancelled", cancelled); value?.let { put("value", it) }
        })
        Unit
    }
    suspend fun restart(key: SessionKey): Result<SessionKey?> = withSessionLock(key) { mutation(key) {
        ensureLease(key)
        val response = client(key.backendId).post(client(key.backendId).path(key.slotKey) + "/restart")
        _leases.update { it - key }; reconcile(key.backendId)
        response["result"]?.jsonObject?.get("processInstanceId")?.jsonPrimitive?.contentOrNull?.let { SessionKey(key.backendId, it) }
    } }

    /** Restarts the whole Dashboard process through its systemd supervisor. */
    suspend fun restartDashboard(backendId: String): Result<Unit> = result {
        client(backendId).restartDashboard()
    }
    suspend fun fork(key: SessionKey, entryId: String): Result<SessionKey?> = mutation(key) {
        require(entryId.isNotBlank()) { "缺少真实会话条目 ID" }
        val response = client(key.backendId).post(client(key.backendId).path(key.slotKey) + "/fork", buildJsonObject { put("entryId", entryId) })
        reconcile(key.backendId)
        response["result"]?.jsonObject?.get("processInstanceId")?.jsonPrimitive?.contentOrNull?.let { SessionKey(key.backendId, it) }
    }

    private suspend fun <T> result(key: SessionKey? = null, block: suspend () -> T): Result<T> = try {
        val value = block()
        if (key != null) _errors.update { it - key }
        Result.success(value)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) {
        if (key != null) {
            _errors.update { it + (key to (error.message ?: "Live 请求失败")) }
            if (error is LiveApiException && error.status in setOf(401, 409, 423)) _leases.update { it - key }
            if (error is LiveApiException && error.status == 401) backendFailure(key.backendId, error)
        }
        Result.failure(error)
    }
    private suspend fun <T> mutation(key: SessionKey? = null, block: suspend () -> T): Result<T> = result(key) {
        try { block() }
        catch (error: IOException) {
            if (error is LiveApiException) throw error
            throw IOException("操作结果未确认，请先刷新会话，不要直接重复提交", error)
        }
    }
}
