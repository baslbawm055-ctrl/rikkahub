package me.rerere.opencode

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

class OpenCodeApiException(
    message: String,
    val statusCode: Int? = null,
) : IOException(message)

/**
 * 回环地址上的 OpenCode V1 HTTP/SSE 客户端。
 *
 * 端点与 AndCode 使用的完全一致: `/global/health`、`/session`、`/session/{id}/message`、
 * `/session/{id}/prompt_async`、`/global/event`。Basic auth 的用户名固定为 `opencode`,
 * 密码由 [OpenCodeRuntime] 生成并持久化, 与服务端启动参数共用。
 */
class OpenCodeApiClient(
    baseUrl: String,
    username: String,
    password: String,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val json: Json = defaultJson,
    private val parser: OpenCodeEventParser = OpenCodeEventParser(json),
) {
    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val authorization = Credentials.basic(username, password)
    private val sseClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun health(): OpenCodeHealth =
        getValue("global/health", OpenCodeHealth.serializer())

    suspend fun sessions(): List<OpenCodeSession> =
        getList("session", OpenCodeSession.serializer())
            .filter { it.time.archived == null }

    suspend fun createSession(title: String? = null): OpenCodeSession {
        val body = buildJsonObject {
            title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
        }
        return postValue("session", body, OpenCodeSession.serializer())
    }

    suspend fun messages(sessionId: String): List<OpenCodeMessage> =
        getList("session/$sessionId/message", OpenCodeMessage.serializer())

    suspend fun promptAsync(
        sessionId: String,
        text: String,
        agent: String? = null,
        providerId: String? = null,
        modelId: String? = null,
    ) {
        val body = buildJsonObject {
            agent?.takeIf { it.isNotBlank() }?.let { put("agent", it) }
            if (!providerId.isNullOrBlank() && !modelId.isNullOrBlank()) {
                put(
                    "model",
                    buildJsonObject {
                        put("providerID", providerId)
                        put("modelID", modelId)
                    },
                )
            }
            put(
                "parts",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("type", "text")
                            put("text", text)
                        },
                    )
                },
            )
        }
        postWithoutResponse("session/$sessionId/prompt_async", body)
    }

    suspend fun abort(sessionId: String) {
        postWithoutResponse("session/$sessionId/abort", JsonObject(emptyMap()))
    }

    suspend fun respondPermission(
        sessionId: String,
        permissionId: String,
        response: String,
        remember: Boolean = false,
    ) {
        val effective = if (remember && response == "once") "always" else response
        postWithoutResponse(
            "session/$sessionId/permissions/$permissionId",
            buildJsonObject { put("response", effective) },
        )
    }

    suspend fun answerQuestion(
        requestId: String,
        answers: List<List<String>>,
        directory: String? = null,
    ) {
        val body = buildJsonObject {
            put(
                "answers",
                buildJsonArray {
                    answers.forEach { group ->
                        add(buildJsonArray { group.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                    }
                },
            )
        }
        postWithoutResponse("question/$requestId/reply", body, directory)
    }

    suspend fun rejectQuestion(requestId: String, directory: String? = null) {
        postWithoutResponse("question/$requestId/reject", JsonObject(emptyMap()), directory)
    }

    /** 重连或新开会话时补拉仍待回答的问题, 否则等待中的 turn 会一直卡住。 */
    suspend fun pendingQuestions(directory: String? = null): List<QuestionRequest> =
        getList("question", QuestionRequest.serializer(), directory)

    suspend fun providers(): ProviderCatalog =
        getValue("provider", ProviderCatalog.serializer())

    suspend fun agents(): List<OpenCodeAgent> =
        getList("agent", OpenCodeAgent.serializer())

    suspend fun setProviderApiKey(providerId: String, apiKey: String) {
        val body = buildJsonObject {
            put("type", "api")
            put("key", apiKey)
        }
        putWithoutResponse("auth/$providerId", body)
    }

    /**
     * `/global/event` 覆盖所有实例; 老版本没有该路由时回退到 `/event`。
     * 事件流断开由调用方重连, 这里只把错误交给收集者。
     */
    fun events(): Flow<OpenCodeEvent> =
        eventStream("global/event").catch { error ->
            if (error is OpenCodeApiException && error.statusCode == 404) {
                emitAll(eventStream("event"))
            } else {
                throw error
            }
        }

    private fun eventStream(path: String): Flow<OpenCodeEvent> = callbackFlow {
        val request = requestBuilder(path)
            .header("Accept", "text/event-stream")
            .build()
        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                trySend(parser.parse(data))
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                close(OpenCodeApiException("Event stream failed: ${t?.message ?: "HTTP ${response?.code}"}", response?.code))
            }

            override fun onClosed(eventSource: EventSource) {
                close()
            }
        }
        val source = EventSources.createFactory(sseClient).newEventSource(request, listener)
        awaitClose { source.cancel() }
    }

    private fun urlBuilder(path: String, directory: String? = null): HttpUrl.Builder {
        val builder = base.newBuilder()
        path.split('/').filter { it.isNotBlank() }.forEach { builder.addPathSegment(it) }
        directory?.takeIf { it.isNotBlank() }?.let { builder.addQueryParameter("directory", it) }
        return builder
    }

    private fun requestBuilder(path: String, directory: String? = null): Request.Builder =
        Request.Builder()
            .url(urlBuilder(path, directory).build())
            .header("Authorization", authorization)

    private suspend fun <T> getValue(
        path: String,
        deserializer: DeserializationStrategy<T>,
        directory: String? = null,
    ): T = execute(requestBuilder(path, directory).get().build()) { body ->
        json.decodeFromString(deserializer, body)
    }

    private suspend fun <T> getList(
        path: String,
        element: KSerializer<T>,
        directory: String? = null,
    ): List<T> = getValue(path, ListSerializer(element), directory)

    private suspend fun <T> postValue(
        path: String,
        body: JsonObject,
        deserializer: DeserializationStrategy<T>,
        directory: String? = null,
    ): T = execute(
        requestBuilder(path, directory)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build(),
    ) { text -> json.decodeFromString(deserializer, text) }

    private suspend fun postWithoutResponse(
        path: String,
        body: JsonObject,
        directory: String? = null,
    ) = execute(
        requestBuilder(path, directory)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build(),
    ) { }

    private suspend fun putWithoutResponse(path: String, body: JsonObject) = execute(
        requestBuilder(path)
            .put(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build(),
    ) { }

    private suspend fun <T> execute(request: Request, decode: (String) -> T): T =
        withContext(Dispatchers.IO) {
            httpClient.newCall(request).execute().use { response ->
                val text = response.body.string()
                if (!response.isSuccessful) {
                    throw OpenCodeApiException(
                        "OpenCode request failed: HTTP ${response.code} ${text.take(512)}",
                        response.code,
                    )
                }
                decode(text)
            }
        }

    companion object {
        const val USERNAME = "opencode"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val defaultJson: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }

        private fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .build()
    }
}
