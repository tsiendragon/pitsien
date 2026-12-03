package com.sam.pidash.domain.model

/** One glyph per thinking block; empty when the message had none. */
internal fun thinkingBadge(count: Int): String = if (count <= 0) "" else "🤔".repeat(count)
