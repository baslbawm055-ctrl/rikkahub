package me.rerere.opencode

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class OpenCodeHealth(
    val healthy: Boolean = true,
    val version: String = "",
)

@Serializable
data class OpenCodeTime(
    val created: Long = 0L,
    val updated: Long? = null,
    val completed: Long? = null,
    /** 会话被归档的时间; null 表示仍在列表中显示 */
    val archived: Long? = null,
)

@Serializable
data class OpenCodeSession(
    val id: String,
    val slug: String? = null,
    @SerialName("projectID") val projectId: String? = null,
    @SerialName("parentID") val parentId: String? = null,
    val directory: String? = null,
    val path: String? = null,
    val title: String = "",
    val version: String? = null,
    val time: OpenCodeTime = OpenCodeTime(),
    val tokens: OpenCodeSessionTokens? = null,
)

@Serializable
data class OpenCodeSessionTokens(
    val input: Long = 0L,
    val output: Long = 0L,
    val reasoning: Long = 0L,
    val cache: OpenCodeCacheTokens? = null,
) {
    val contextUsed: Long get() = input + (cache?.read ?: 0L)
}

@Serializable
data class OpenCodeCacheTokens(
    val read: Long = 0L,
    val write: Long = 0L,
)

@Serializable
data class OpenCodeModelReference(
    @SerialName("providerID") val providerId: String,
    @SerialName("modelID") val modelId: String,
)

@Serializable
data class OpenCodeMessageInfo(
    val id: String,
    @SerialName("sessionID") val sessionId: String,
    val role: String,
    val time: OpenCodeTime = OpenCodeTime(),
    val agent: String? = null,
    val model: OpenCodeModelReference? = null,
    val tokens: OpenCodeSessionTokens? = null,
    val error: OpenCodeMessageError? = null,
)

@Serializable
data class OpenCodeMessageError(
    val name: String? = null,
    val data: Map<String, JsonElement>? = null,
) {
    val message: String?
        get() = (data?.get("message") as? JsonPrimitive)
            ?.content
            ?.takeIf { it.isNotBlank() }

    val isAbort: Boolean get() = name in ABORT_ERROR_NAMES
}

@Serializable
data class OpenCodePart(
    val id: String? = null,
    @SerialName("sessionID") val sessionId: String? = null,
    @SerialName("messageID") val messageId: String? = null,
    val type: String,
    val text: String? = null,
    val filename: String? = null,
    val mime: String? = null,
    val url: String? = null,
    val tool: String? = null,
    val callID: String? = null,
    val state: Map<String, JsonElement>? = null,
)

@Serializable
data class OpenCodeMessage(
    val info: OpenCodeMessageInfo,
    val parts: List<OpenCodePart> = emptyList(),
) {
    val text: String
        get() = parts.filter { it.type == "text" }.mapNotNull { it.text }.joinToString("")
}

@Serializable
data class OpenCodeModel(
    val id: String,
    val name: String = id,
    @SerialName("providerID") val providerId: String? = null,
)

@Serializable
data class OpenCodeProvider(
    val id: String,
    val name: String = id,
    val models: Map<String, OpenCodeModel> = emptyMap(),
)

@Serializable
data class ProviderCatalog(
    val all: List<OpenCodeProvider> = emptyList(),
    val default: Map<String, String> = emptyMap(),
    val connected: List<String> = emptyList(),
)

@Serializable
data class OpenCodeAgent(
    val name: String,
    val description: String? = null,
    val mode: String? = null,
    val native: Boolean = false,
    val hidden: Boolean? = null,
)

fun List<OpenCodeAgent>.selectablePrimaryAgents(): List<OpenCodeAgent> =
    filter { (it.mode == null || it.mode == "primary" || it.mode == "all") && it.hidden != true }

@Serializable
data class PermissionRequest(
    val id: String,
    @SerialName("sessionID") val sessionId: String,
    val permission: String,
    val patterns: List<String> = emptyList(),
    val metadata: Map<String, JsonElement> = emptyMap(),
)

@Serializable
data class QuestionOption(
    val label: String,
    val description: String? = null,
)

@Serializable
data class QuestionPrompt(
    val question: String,
    val header: String? = null,
    val options: List<QuestionOption> = emptyList(),
    val placeholder: String? = null,
    val multiple: Boolean = false,
    val custom: Boolean = true,
)

@Serializable
data class QuestionRequest(
    val id: String,
    @SerialName("sessionID") val sessionId: String,
    val questions: List<QuestionPrompt> = emptyList(),
    val directory: String? = null,
)

@Serializable
data class RunRetry(
    val attempt: Int = 1,
    val message: String? = null,
)

val ABORT_ERROR_NAMES: Set<String> = setOf("MessageAbortedError", "AbortError")
