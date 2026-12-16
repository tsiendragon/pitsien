package com.sam.pidash.domain.model

/** One glyph per thinking block; empty when the message had none. */
internal fun thinkingBadge(count: Int): String = if (count <= 0) "" else "🤔".repeat(count)

/** One quiet label for every visible thinking summary; never repeats an emoji per block. */
internal fun thinkingLabel(count: Int): String = if (count <= 0) "" else "思考 $count 次"
