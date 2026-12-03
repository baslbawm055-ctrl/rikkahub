package me.rerere.rikkahub.ui.pages.opencode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.rerere.opencode.OpenCodeProvider
import me.rerere.opencode.OpenCodeRuntime
import me.rerere.opencode.OpenCodeRuntimeState
import me.rerere.opencode.OpenCodeSession

data class OpenCodeUiState(
    val runtime: OpenCodeRuntimeState = OpenCodeRuntimeState.NotInstalled,
    val sessions: List<OpenCodeSession> = emptyList(),
    val loadingSessions: Boolean = false,
    val providers: List<OpenCodeProvider> = emptyList(),
    val connectedProviders: Set<String> = emptySet(),
    val log: String = "",
    val showLog: Boolean = false,
    val error: String? = null,
) {
    val busy: Boolean
        get() = runtime is OpenCodeRuntimeState.Installing ||
            runtime is OpenCodeRuntimeState.Starting

    val running: Boolean get() = runtime is OpenCodeRuntimeState.Running
}

class OpenCodeVM(
    private val runtime: OpenCodeRuntime,
) : ViewModel() {
    private val _uiState = MutableStateFlow(OpenCodeUiState(runtime = runtime.state.value))
    val uiState: StateFlow<OpenCodeUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            runtime.state.collect { state ->
                _uiState.update { it.copy(runtime = state) }
                when (state) {
                    is OpenCodeRuntimeState.Running -> {
                        refreshSessionsInternal()
                        refreshProvidersInternal()
                    }
                    is OpenCodeRuntimeState.Error -> _uiState.update { it.copy(error = state.message) }
                    else -> Unit
                }
            }
        }
        viewModelScope.launch { refreshSessionsInternal() }
    }

    fun refresh() {
        viewModelScope.launch {
            if (runtime.state.value is OpenCodeRuntimeState.Running) {
                refreshSessionsInternal()
                refreshProvidersInternal()
            }
            _uiState.update { it.copy(log = runtime.logTail()) }
        }
    }

    fun install() {
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            if (runtime.install()) {
                refreshSessionsInternal()
            } else {
                reportFailure()
            }
        }
    }

    fun start() {
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            if (runtime.start()) {
                refreshSessionsInternal()
                refreshProvidersInternal()
            } else {
                reportFailure()
            }
        }
    }

    fun stop() {
        viewModelScope.launch { runtime.stop() }
    }

    fun uninstall() {
        viewModelScope.launch {
            runtime.uninstall()
            _uiState.update {
                it.copy(
                    sessions = emptyList(),
                    providers = emptyList(),
                    connectedProviders = emptySet(),
                    log = "",
                )
            }
        }
    }

    fun toggleLog() {
        val next = !_uiState.value.showLog
        _uiState.update { it.copy(showLog = next, log = if (next) runtime.logTail() else it.log) }
        if (next) {
            viewModelScope.launch { _uiState.update { it.copy(log = runtime.logTail()) } }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    fun saveProviderApiKey(providerId: String, apiKey: String) {
        if (apiKey.isBlank()) return
        if (runtime.state.value !is OpenCodeRuntimeState.Running) return
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            runCatching { runtime.client().setProviderApiKey(providerId, apiKey.trim()) }
                .onSuccess { refreshProvidersInternal() }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(error = error.message ?: "Unable to save API key")
                    }
                }
        }
    }

    private suspend fun refreshSessionsInternal() {
        if (runtime.state.value !is OpenCodeRuntimeState.Running) return
        _uiState.update { it.copy(loadingSessions = true) }
        runCatching { runtime.client().sessions() }
            .onSuccess { sessions ->
                _uiState.update { it.copy(sessions = sessions, loadingSessions = false) }
            }
            .onFailure { error ->
                _uiState.update {
                    it.copy(loadingSessions = false, error = error.message ?: "Unable to load sessions")
                }
            }
    }

    private suspend fun refreshProvidersInternal() {
        if (runtime.state.value !is OpenCodeRuntimeState.Running) return
        runCatching { runtime.client().providers() }
            .onSuccess { catalog ->
                _uiState.update {
                    it.copy(
                        providers = catalog.all,
                        connectedProviders = catalog.connected.toSet(),
                    )
                }
            }
    }

    private fun reportFailure() {
        val message = (runtime.state.value as? OpenCodeRuntimeState.Error)?.message
            ?: "OpenCode is not available"
        _uiState.update { it.copy(error = message, log = runtime.logTail()) }
    }
}
