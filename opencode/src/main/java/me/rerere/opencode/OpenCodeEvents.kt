package me.rerere.opencode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * OpenCode V1 事件流上应用关心的部分。
 *
 * `/global/event` 把每个实例事件包在 `{directory, payload}` 里, `/event` 直接发事件对象;
 * 解析器两种都接受。
 */
sealed interface OpenCodeEvent {
    data object ServerConnected : OpenCodeEvent
    data class MessageUpdated(val info: OpenCodeMessageInfo) : OpenCodeEvent
    data class MessagePartUpdated(val part: OpenCodePart) : OpenCodeEvent
    data class MessagePartDelta(
        val sessionId: String,
        val messageId: String,
        val partId: String,
        val field: String,
        val delta: String,
    ) : OpenCodeEvent

    data class PermissionAsked(val request: PermissionRequest) : OpenCodeEvent
    data class PermissionReplied(val sessionId: String, val requestId: String) : OpenCodeEvent
    data class QuestionAsked(val request: QuestionRequest) : OpenCodeEvent
    data class SessionIdle(val sessionId: String) : OpenCodeEvent
    data class SessionCreated(val session: OpenCodeSession) : OpenCodeEvent
    data class SessionUpdated(val session: OpenCodeSession) : OpenCodeEvent
    data class SessionStatusChanged(
        val sessionId: String,
        val status: String,
        val retry: RunRetry? = null,
    ) : OpenCodeEvent

    data class SessionError(
        val sessionId: String?,
        val message: String?,
        val name: String? = null,
    ) : OpenCodeEvent {
        val isAbort: Boolean get() = name in ABORT_ERROR_NAMES
    }

    data class Unknown(val type: String, val raw: String) : OpenCodeEvent
}

class OpenCodeEventParser(
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    },
) {
    fun parse(raw: String): OpenCodeEvent {
        val envelope = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return OpenCodeEvent.Unknown("invalid", raw)
        val root = envelope["payload"] as? JsonObject ?: envelope
        val type = root["type"]?.jsonPrimitive?.content
            ?: return OpenCodeEvent.Unknown("missing-type", raw)
        val properties = root["properties"] as? JsonObject ?: JsonObject(emptyMap())

        return runCatching {
            when (type) {
                "server.connected" -> OpenCodeEvent.ServerConnected
                "message.updated" -> OpenCodeEvent.MessageUpdated(
                    json.decodeFromJsonElement(OpenCodeMessageInfo.serializer(), properties.requireObject("info")),
                )
                "message.part.updated" -> OpenCodeEvent.MessagePartUpdated(
                    json.decodeFromJsonElement(OpenCodePart.serializer(), properties.requireObject("part")),
                )
                "message.part.delta" -> OpenCodeEvent.MessagePartDelta(
                    sessionId = properties.requireString("sessionID"),
                    messageId = properties.requireString("messageID"),
                    partId = properties.requireString("partID"),
                    field = properties.requireString("field"),
                    delta = properties.requireString("delta"),
                )
                "permission.asked" -> OpenCodeEvent.PermissionAsked(
                    PermissionRequest(
                        id = properties.requireString("id"),
                        sessionId = properties.requireString("sessionID"),
                        permission = properties.requireString("permission"),
                        patterns = (properties["patterns"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonPrimitive)?.content }
                            .orEmpty(),
                        metadata = properties["metadata"] as? JsonObject ?: JsonObject(emptyMap()),
                    ),
                )
                "permission.replied" -> OpenCodeEvent.PermissionReplied(
                    sessionId = properties.requireString("sessionID"),
                    requestId = properties.requireString("requestID"),
                )
                "question.asked" -> OpenCodeEvent.QuestionAsked(
                    QuestionRequest(
                        id = properties.requireString("id"),
                        sessionId = properties.requireString("sessionID"),
                        questions = (properties["questions"] as? JsonArray)
                            ?.mapNotNull(::parseQuestion)
                            .orEmpty(),
                        directory = (envelope["directory"] as? JsonPrimitive)?.content,
                    ),
                )
                "session.idle" -> OpenCodeEvent.SessionIdle(properties.requireString("sessionID"))
                "session.created" -> OpenCodeEvent.SessionCreated(
                    json.decodeFromJsonElement(OpenCodeSession.serializer(), properties.requireObject("info")),
                )
                "session.updated" -> OpenCodeEvent.SessionUpdated(
                    json.decodeFromJsonElement(OpenCodeSession.serializer(), properties.requireObject("info")),
                )
                "session.status" -> {
                    val status = properties.requireObject("status")
                    val statusType = status.requireString("type")
                    OpenCodeEvent.SessionStatusChanged(
                        sessionId = properties.requireString("sessionID"),
                        status = statusType,
                        retry = if (statusType == "retry") {
                            RunRetry(
                                attempt = (status["attempt"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(1) ?: 1,
                                message = (status["message"] as? JsonPrimitive)?.contentOrNull,
                            )
                        } else {
                            null
                        },
                    )
                }
                "session.error" -> {
                    val error = properties["error"] as? JsonObject
                    OpenCodeEvent.SessionError(
                        sessionId = (properties["sessionID"] as? JsonPrimitive)?.contentOrNull,
                        message = describeError(properties["error"]),
                        name = (error?.get("name") as? JsonPrimitive)?.contentOrNull,
                    )
                }
                else -> OpenCodeEvent.Unknown(type, raw)
            }
        }.getOrElse { OpenCodeEvent.Unknown(type, raw) }
    }

    private fun parseQuestion(element: JsonElement): QuestionPrompt? = when {
        element is JsonPrimitive && element.isString -> QuestionPrompt(question = element.content)
        element is JsonObject -> {
            val question = (element["question"] as? JsonPrimitive)?.contentOrNull
            question?.let {
                QuestionPrompt(
                    question = it,
                    header = (element["header"] as? JsonPrimitive)?.contentOrNull,
                    options = (element["options"] as? JsonArray)
                        ?.mapNotNull { option ->
                            when {
                                option is JsonPrimitive && option.isString -> QuestionOption(option.content)
                                option is JsonObject -> (option["label"] as? JsonPrimitive)?.contentOrNull
                                    ?.let { label ->
                                        QuestionOption(
                                            label = label,
                                            description = (option["description"] as? JsonPrimitive)?.contentOrNull,
                                        )
                                    }
                                else -> null
                            }
                        }
                        .orEmpty(),
                    placeholder = (element["placeholder"] as? JsonPrimitive)?.contentOrNull,
                    multiple = (element["multiple"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    custom = (element["custom"] as? JsonPrimitive)?.booleanOrNull ?: true,
                )
            }
        }
        else -> null
    }

    private fun describeError(element: JsonElement?): String? {
        if (element == null) return null
        (element as? JsonPrimitive)?.let { return it.content }
        val error = element as? JsonObject ?: return element.toString()
        val message = ((error["data"] as? JsonObject)?.get("message") as? JsonPrimitive)
            ?.content
            ?.takeIf { it.isNotBlank() }
        val name = (error["name"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
        return when {
            message != null && name != null -> "$name: $message"
            message != null -> message
            name != null -> name
            else -> error.toString()
        }
    }
}

private fun JsonObject.requireObject(key: String): JsonObject =
    this[key]?.jsonObject ?: error("Missing object: $key")

private fun JsonObject.requireString(key: String): String =
    (this[key] as? JsonPrimitive)?.content ?: error("Missing string: $key")
