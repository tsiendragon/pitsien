package com.sam.pidash.domain.model

/**
 * One `subagent-workbench-completion` record from the transcript.
 *
 * The extension publishes result *metadata* only (`workId / kind / status` and, when it has
 * them, `workflowId / sessionId / runId`); a body is kept only when the record really carries
 * one, so a reader is told that no output was provided instead of being shown an invented result.
 */
data class LiveWorkCompletion(
    val workId: String,
    val kind: String? = null,
    val status: String,
    val workflowId: String? = null,
    val sessionId: String? = null,
    val runId: String? = null,
    val output: String? = null,
)
