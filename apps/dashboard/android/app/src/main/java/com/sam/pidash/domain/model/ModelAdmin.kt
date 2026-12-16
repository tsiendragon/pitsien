package com.sam.pidash.domain.model

import kotlinx.serialization.Serializable

/** A models.json provider as exposed by the Dashboard; secrets never come back. */
@Serializable
data class ModelProvider(
    val id: String,
    val api: String = "",
    val baseUrl: String = "",
    val hasKey: Boolean = false,
    val keySource: String = "none",
    val models: List<ModelDefinition> = emptyList(),
    val piAuth: Boolean = false,
)

@Serializable
data class ModelDefinition(
    val id: String,
    val name: String? = null,
    val contextWindow: Long = 0,
    val maxTokens: Long = 0,
    val reasoning: Boolean = false,
    val input: List<String> = listOf("text"),
)

@Serializable
data class ModelProviderRequest(
    val api: String,
    val baseUrl: String,
    val apiKey: String? = null,
    val models: List<ModelDefinition> = emptyList(),
)

@Serializable
data class ModelProviderSaveResult(
    val provider: ModelProvider,
    val allowlistChanged: Boolean = false,
    val requiresSessionRestart: Boolean = true,
)

/** Start response for a host-side Codex OAuth flow; credentials never leave the host. */
@Serializable
data class CodexAuthAttemptStart(
    val attempt: String,
    val method: String,
)

/** One public OAuth notification. Optional fields belong to the event named by [type]. */
@Serializable
data class CodexAuthEvent(
    val type: String,
    val url: String? = null,
    val instructions: String? = null,
    val userCode: String? = null,
    val verificationUri: String? = null,
    val intervalSeconds: Int? = null,
    val expiresInSeconds: Int? = null,
    val message: String? = null,
)

@Serializable
data class CodexAuthPrompt(
    val id: String,
    val message: String,
    val placeholder: String? = null,
)

/** Pollable OAuth state; the API deliberately has no access/refresh token fields. */
@Serializable
data class CodexAuthAttempt(
    val status: String,
    val events: List<CodexAuthEvent> = emptyList(),
    val prompt: CodexAuthPrompt? = null,
    val error: String? = null,
) {
    val terminal: Boolean get() = status in setOf("done", "failed", "cancelled")
    val deviceCode: CodexAuthEvent? get() = events.lastOrNull {
        it.type == "device_code" && !it.userCode.isNullOrBlank() && !it.verificationUri.isNullOrBlank()
    }
    val authUrl: CodexAuthEvent? get() = events.lastOrNull { it.type == "auth_url" && !it.url.isNullOrBlank() }

    /** Device polling defaults to two seconds and never goes faster, even for a bad server value. */
    fun pollIntervalMillis(): Long =
        (events.lastOrNull { it.type == "device_code" }?.intervalSeconds ?: 2).coerceAtLeast(2) * 1000L
}

@Serializable
data class CodexAuthStatus(
    val signedIn: Boolean,
    val accountId: String? = null,
)
