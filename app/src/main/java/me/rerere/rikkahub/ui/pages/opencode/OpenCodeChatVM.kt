package me.rerere.rikkahub.ui.pages.opencode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.opencode.OpenCodeAgent
import me.rerere.opencode.OpenCodeApiClient
import me.rerere.opencode.OpenCodeEvent
import me.rerere.opencode.OpenCodeMessageInfo
import me.rerere.opencode.OpenCodePart
import me.rerere.opencode.OpenCodeRuntime
import me.rerere.opencode.OpenCodeRuntimeState
import me.rerere.opencode.OpenCodeSession
import me.rerere.opencode.PermissionRequest
import me.rerere.opencode.QuestionRequest
import me.rerere.opencode.selectablePrimaryAgents

data class OpenCodeUiMessage(
    val info: OpenCodeMessageInfo,
    val parts: List<OpenCodePart>,
) {
    val isAssistant: Boolean get() = info.role == "assistant"
    val text: String
        get() = parts.filter { it.type == "text" }.mapNotNull { it.text }.joinToString("")
}

data class OpenCodeChatUiState(
    val sessionId: String? = null,
    val title: String = "",
    val messages: List<OpenCodeUiMessage> = emptyList(),
    val permissions: List<PermissionRequest> = emptyList(),
    val questions: List<QuestionRequest> = emptyList(),
    val agents: List<OpenCodeAgent> = emptyList(),
    val selectedAgent: String? = null,
    val streaming: Boolean = false,
    val loading: Boolean = true,
    val error: String? = null,
)

class OpenCodeChatVM(
    private val runtime: OpenCodeRuntime,
) : ViewModel() {
    private val _uiState = MutableStateFlow(OpenCodeChatUiState())
    val uiState: StateFlow<OpenCodeChatUiState> = _uiState.asStateFlow()

    private val lock = Any()
    private val infos = LinkedHashMap<String, OpenCodeMessageInfo>()
    private val parts = LinkedHashMap<String, LinkedHashMap<String, OpenCodePart>>()

    private var initialized = false
    private var api: OpenCodeApiClient? = null
    private var sessionId: String? = null
    private var eventJob: Job? = null

    fun open(requestedSessionId: String?) {
        if (initialized) return
        initialized = true
        viewModelScope.launch {
            _uiState.update { it.copy(loading = true, sessionId = requestedSessionId) }
            try {
                if (!runtime.isInstalled()) {
                    _uiState.update {
                        it.copy(loading = false, error = "OpenCode runtime is not installed")
                    }
                    return@launch
                }
                if (runtime.state.value !is OpenCodeRuntimeState.Running) {
                    if (!runtime.start()) {
                        val message = (runtime.state.value as? OpenCodeRuntimeState.Error)?.message
                            ?: "Unable to start OpenCode"
                        _uiState.update { it.copy(loading = false, error = message) }
                        return@launch
                    }
                }

                val client = runtime.client()
                api = client
                val session = if (requestedSessionId != null) {
                    runCatching {
                        client.sessions().firstOrNull { it.id == requestedSessionId }
                    }.getOrNull() ?: OpenCodeSession(id = requestedSessionId)
                } else {
                    client.createSession()
                }
                sessionId = session.id
                _uiState.update {
                    it.copy(
                        sessionId = session.id,
                        title = session.title,
                        loading = false,
                        error = null,
                    )
                }
                subscribe(client, session.id)
                reloadMessages(client, session.id)
                loadAgents(client)
                recoverQuestions(client, session.id)
            } catch (error: Throwable) {
                _uiState.update {
                    it.copy(loading = false, error = error.message ?: "Unable to open session")
                }
            }
        }
    }

    fun send(text: String) {
        val client = api ?: return
        val sid = sessionId ?: return
        val content = text.trim()
        if (content.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(streaming = true, error = null) }
            runCatching {
                client.promptAsync(
                    sessionId = sid,
                    text = content,
                    agent = _uiState.value.selectedAgent,
                )
            }.onFailure { error ->
                _uiState.update {
                    it.copy(streaming = false, error = error.message ?: "Unable to send message")
                }
            }
        }
    }

    fun abort() {
        val client = api ?: return
        val sid = sessionId ?: return
        viewModelScope.launch {
            runCatching { client.abort(sid) }
                .onFailure { error ->
                    _uiState.update { it.copy(error = error.message ?: "Unable to abort run") }
                }
        }
    }

    fun selectAgent(name: String?) {
        _uiState.update { it.copy(selectedAgent = name) }
    }

    fun respondPermission(request: PermissionRequest, response: String, remember: Boolean = false) {
        val client = api ?: return
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(permissions = state.permissions.filterNot { it.id == request.id })
            }
            runCatching {
                client.respondPermission(request.sessionId, request.id, response, remember)
            }.onFailure { error ->
                _uiState.update { it.copy(error = error.message ?: "Unable to answer permission") }
            }
        }
    }

    fun answerQuestion(request: QuestionRequest, answers: List<List<String>>) {
        val client = api ?: return
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(questions = state.questions.filterNot { it.id == request.id })
            }
            runCatching {
                client.answerQuestion(request.id, answers, request.directory)
            }.onFailure { error ->
                _uiState.update { it.copy(error = error.message ?: "Unable to answer question") }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    fun rejectQuestion(request: QuestionRequest) {
        val client = api ?: return
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(questions = state.questions.filterNot { it.id == request.id })
            }
            runCatching { client.rejectQuestion(request.id, request.directory) }
                .onFailure { error ->
                    _uiState.update { it.copy(error = error.message ?: "Unable to dismiss question") }
                }
        }
    }

    private fun subscribe(client: OpenCodeApiClient, sid: String) {
        eventJob?.cancel()
        eventJob = viewModelScope.launch {
            var attempt = 0
            while (isActive) {
                try {
                    client.events().collect { event -> onEvent(event, sid) }
                    attempt = 0
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    attempt += 1
                    delay(minOf(15_000L, 500L shl (attempt - 1).coerceAtMost(5)))
                }
            }
        }
    }

    private fun onEvent(event: OpenCodeEvent, sid: String) {
        var reload = false
        synchronized(lock) {
            when (event) {
                is OpenCodeEvent.MessageUpdated -> {
                    if (event.info.sessionId == sid) {
                        infos[event.info.id] = event.info
                        publishLocked()
                    }
                }

                is OpenCodeEvent.MessagePartUpdated -> {
                    if (event.part.sessionId == sid) {
                        upsertPartLocked(event.part)
                        publishLocked()
                    }
                }

                is OpenCodeEvent.MessagePartDelta -> {
                    if (event.sessionId == sid && event.field == "text") {
                        appendDeltaLocked(event)
                        publishLocked()
                    }
                }

                is OpenCodeEvent.PermissionAsked -> if (event.request.sessionId == sid) {
                    _uiState.update { state ->
                        state.copy(
                            permissions = (state.permissions + event.request).distinctBy { it.id },
                        )
                    }
                }

                is OpenCodeEvent.PermissionReplied -> _uiState.update { state ->
                    state.copy(permissions = state.permissions.filterNot { it.id == event.requestId })
                }

                is OpenCodeEvent.QuestionAsked -> if (event.request.sessionId == sid) {
                    _uiState.update { state ->
                        state.copy(
                            questions = (state.questions + event.request).distinctBy { it.id },
                        )
                    }
                }

                is OpenCodeEvent.SessionIdle -> if (event.sessionId == sid) {
                    _uiState.update { it.copy(streaming = false) }
                    reload = true
                }

                is OpenCodeEvent.SessionStatusChanged -> if (event.sessionId == sid) {
                    _uiState.update { it.copy(streaming = event.status != "idle") }
                }

                is OpenCodeEvent.SessionError -> {
                    if (event.sessionId == null || event.sessionId == sid) {
                        _uiState.update {
                            it.copy(
                                streaming = false,
                                error = event.message ?: "OpenCode run failed",
                            )
                        }
                    }
                }

                is OpenCodeEvent.SessionUpdated -> if (event.session.id == sid) {
                    _uiState.update { it.copy(title = event.session.title) }
                }

                else -> Unit
            }
        }
        if (reload) {
            api?.let { client -> viewModelScope.launch { reloadMessages(client, sid) } }
        }
    }

    private fun upsertPartLocked(part: OpenCodePart) {
        val messageId = part.messageId ?: return
        val partId = part.id ?: return
        parts.getOrPut(messageId) { LinkedHashMap() }[partId] = part
    }

    private fun appendDeltaLocked(event: OpenCodeEvent.MessagePartDelta) {
        val messageParts = parts.getOrPut(event.messageId) { LinkedHashMap() }
        val existing = messageParts[event.partId]
        messageParts[event.partId] = existing?.copy(text = (existing.text ?: "") + event.delta)
            ?: OpenCodePart(
                id = event.partId,
                sessionId = event.sessionId,
                messageId = event.messageId,
                type = "text",
                text = event.delta,
            )
    }

    private fun publishLocked() {
        val messages = infos.values
            .sortedBy { it.time.created }
            .map { info -> OpenCodeUiMessage(info, parts[info.id]?.values?.toList().orEmpty()) }
        _uiState.update { it.copy(messages = messages) }
    }

    private suspend fun reloadMessages(client: OpenCodeApiClient, sid: String) =
        withContext(Dispatchers.IO) {
            val messages = client.messages(sid)
            synchronized(lock) {
                infos.clear()
                parts.clear()
                messages.forEach { message ->
                    infos[message.info.id] = message.info
                    if (message.parts.isNotEmpty()) {
                        val map = LinkedHashMap<String, OpenCodePart>()
                        message.parts.forEachIndexed { index, part ->
                            map[part.id ?: "part-$index"] = part
                        }
                        parts[message.info.id] = map
                    }
                }
                publishLocked()
            }
        }

    private suspend fun recoverQuestions(client: OpenCodeApiClient, sid: String) {
        runCatching { client.pendingQuestions() }
            .onSuccess { pending ->
                val forSession = pending.filter { it.sessionId == sid }
                if (forSession.isNotEmpty()) {
                    _uiState.update { state ->
                        state.copy(questions = (state.questions + forSession).distinctBy { it.id })
                    }
                }
            }
    }

    private suspend fun loadAgents(client: OpenCodeApiClient) {
        runCatching { client.agents().selectablePrimaryAgents() }
            .onSuccess { agents ->
                _uiState.update { state ->
                    state.copy(
                        agents = agents,
                        selectedAgent = state.selectedAgent ?: agents.firstOrNull()?.name,
                    )
                }
            }
    }
}
