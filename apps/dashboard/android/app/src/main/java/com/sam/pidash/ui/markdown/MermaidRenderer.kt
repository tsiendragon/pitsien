package com.sam.pidash.ui.markdown

import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class MermaidRequest(
    val source: String,
    val dark: Boolean,
    val density: Float,
    val fontSizePx: Float,
)

internal sealed interface MermaidLayout {
    data object Pending : MermaidLayout
    data class Ready(val bitmap: Bitmap) : MermaidLayout
    data object Failed : MermaidLayout
}

/** Called on main. Observers share a pending result instead of polling the cache each frame. */
internal fun interface MermaidRenderer {
    fun render(request: MermaidRequest): StateFlow<MermaidLayout>
}

/** One FIFO for the single page, even while waiting for fonts, paint or bitmap validation. */
internal class CachingMermaidRenderer(
    private val rasterize: suspend (MermaidRequest) -> MermaidLayout,
) : MermaidRenderer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val page = Mutex()
    private val pending = mutableMapOf<MermaidRequest, MutableStateFlow<MermaidLayout>>()
    private val failed = MutableStateFlow<MermaidLayout>(MermaidLayout.Failed)
    private var disposed = false

    // Bound both image memory (24 MiB) and the number of small or malformed diagrams (96).
    private val cache = object : LruCache<MermaidRequest, StateFlow<MermaidLayout>>(24 * 1024 * 1024) {
        override fun sizeOf(key: MermaidRequest, value: StateFlow<MermaidLayout>): Int {
            val bitmap = (value.value as? MermaidLayout.Ready)?.bitmap
            return maxOf(256 * 1024, bitmap?.allocationByteCount ?: 0)
        }
    }

    override fun render(request: MermaidRequest): StateFlow<MermaidLayout> {
        // Mermaid otherwise silently substitutes a "maximum text size" diagram.
        if (disposed || request.source.length > 50_000 || request.source.isBlank()) return failed
        cache.get(request)?.let { return it }
        pending[request]?.let { return it }
        val result = MutableStateFlow<MermaidLayout>(MermaidLayout.Pending)
        pending[request] = result
        scope.launch {
            result.value = try {
                page.withLock { rasterize(request) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MermaidLayout.Failed
            } catch (_: OutOfMemoryError) {
                cache.evictAll()
                MermaidLayout.Failed
            }
            pending.remove(request)
            cache.put(request, result)
        }
        return result
    }

    fun dispose() {
        disposed = true
        scope.cancel()
        pending.values.forEach { it.value = MermaidLayout.Failed }
        pending.clear()
        cache.evictAll()
    }
}
