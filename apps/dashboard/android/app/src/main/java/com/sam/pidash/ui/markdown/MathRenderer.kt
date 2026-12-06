package com.sam.pidash.ui.markdown

import android.graphics.Bitmap

/**
 * One formula to typeset.
 *
 * [fontSizePx] is the *physical* pixel size the formula is drawn at, so the result can be handed
 * straight to a `Placeholder`/`Image` without a second scaling step. [color] is the colour the
 * formula inherits from the surrounding text (`onSurface`), and [dark] is part of the cache key
 * because KaTeX output is theme-dependent in practice: the two are kept apart so a palette change
 * can never be served a stale bitmap.
 *
 * [display] selects KaTeX's display style (`$$`/`\[…\]`) instead of the inline style. It is part
 * of the key too: the same tex typeset inline and as a block really has two different sizes, and
 * sharing one bitmap between them would put a display-height formula into a line of prose.
 */
data class MathRequest(
    val tex: String,
    val display: Boolean,
    val fontSizePx: Float,
    val dark: Boolean,
    val color: Int,
) {
    /** Identity of the typeset result. Every field that can change a pixel is in here. */
    val cacheKey: String
        get() = buildString {
            append(if (display) 'D' else 'I')
            append('|').append(if (dark) 'd' else 'l')
            append('|').append(fontSizePx)
            append('|').append(color)
            append('|').append(tex)
        }
}

/**
 * The result of typesetting one formula.
 *
 * [failed] is a first-class outcome rather than an exception: a formula KaTeX cannot parse (or a
 * typesetter that never came back) must show its own tex, not an empty rectangle or a crash.
 * [bitmap] is null when the typesetter can only report measurements (the test double) — the
 * renderer still sizes the box from [widthPx]/[heightPx], so layout stays testable without
 * pixels.
 *
 * [pending] means "not known yet": the WebView is still loading or still answering. It is never
 * cached and it makes the renderer ask again on the next frame, which is how an asynchronous
 * typesetter keeps a synchronous `render(request): MathLayout` contract without blocking.
 */
data class MathLayout(
    val request: MathRequest,
    val widthPx: Int,
    val heightPx: Int,
    val bitmap: Bitmap? = null,
    val failed: Boolean = false,
    val pending: Boolean = false,
) {
    val key: String get() = request.cacheKey
}

/** Whatever turns tex into pixels. The WebView implementation is [WebViewMathRenderer]. */
interface MathRenderer {
    fun render(request: MathRequest): MathLayout
}

/** Default bound on cached typesets: enough for a long answer, bounded for a long scroll. */
const val DefaultMathCacheSize = 128

/**
 * One typeset per distinct formula, kept for the life of the process.
 *
 * Typesetting is the expensive step (a WebView round-trip), and a transcript re-composes on every
 * scroll tick, so the cache is not an optimisation but what makes scrolling possible: a formula
 * that scrolls back into view is looked up, never re-rendered. The map is an access-ordered
 * LRU, so [maxEntries] bounds memory instead of letting a long session accumulate bitmaps.
 */
class CachingMathRenderer(
    private val delegate: MathRenderer,
    val maxEntries: Int = DefaultMathCacheSize,
) : MathRenderer {
    private val entries = object : LinkedHashMap<String, MathLayout>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MathLayout>?): Boolean =
            size > maxEntries
    }

    var hits: Int = 0
        private set
    var misses: Int = 0
        private set

    /** Number of formulas currently held; a test can watch it stay under [maxEntries]. */
    val size: Int get() = synchronized(entries) { entries.size }

    override fun render(request: MathRequest): MathLayout {
        val key = request.cacheKey
        synchronized(entries) { entries[key] }?.let {
            hits++
            return it
        }
        misses++
        val layout = delegate.render(request)
        // A failure is cached as well: retrying a formula KaTeX rejected on every recomposition
        // would spin a WebView per frame for the same broken input. A pending answer is not:
        // it is the absence of a result, and caching it would freeze the placeholder forever.
        if (!layout.pending) synchronized(entries) { entries[key] = layout }
        return layout
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }
}

/**
 * The renderer the app uses, one per process.
 *
 * A WebView is heavyweight and its KaTeX bundle is already in memory, so the renderer — and its
 * cache — outlive any single message. Compositions that need a specific typesetter (tests) inject
 * one through [LocalMathRenderer] instead of touching this singleton.
 */
object MathRenderers {
    @Volatile
    private var shared: MathRenderer? = null

    fun shared(context: android.content.Context): MathRenderer = shared ?: synchronized(this) {
        shared ?: CachingMathRenderer(WebViewMathRenderer(context.applicationContext)).also { shared = it }
    }

    /** Test hook: forget the singleton so a Robolectric test never shares state with the next. */
    internal fun reset() {
        synchronized(this) { shared = null }
    }
}