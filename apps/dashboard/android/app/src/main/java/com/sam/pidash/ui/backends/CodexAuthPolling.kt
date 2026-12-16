package com.sam.pidash.ui.backends

import com.sam.pidash.domain.model.CodexAuthAttempt
import com.sam.pidash.domain.model.CodexAuthStatus
import kotlinx.coroutines.delay

internal data class CodexAuthPollResult(
    val attempt: CodexAuthAttempt,
    val refreshedStatus: CodexAuthStatus? = null,
)

/** Polls one host attempt to a terminal state and refreshes account metadata after success. */
internal suspend fun pollCodexAuthAttempt(
    readAttempt: suspend () -> Result<CodexAuthAttempt>,
    readStatus: suspend () -> Result<CodexAuthStatus>,
    onAttempt: (CodexAuthAttempt) -> Unit = {},
): Result<CodexAuthPollResult> {
    while (true) {
        val next = readAttempt().getOrElse { return Result.failure(it) }
        onAttempt(next)
        if (!next.terminal) {
            delay(next.pollIntervalMillis())
            continue
        }
        val refreshedStatus = if (next.status == "done") readStatus().getOrNull() else null
        return Result.success(CodexAuthPollResult(next, refreshedStatus))
    }
}
