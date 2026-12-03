package me.rerere.opencode

import java.io.File
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.rerere.workspace.RootfsInstaller
import me.rerere.workspace.WorkspaceBackgroundCommand
import me.rerere.workspace.WorkspaceManager
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface OpenCodeRuntimeState {
    data object NotInstalled : OpenCodeRuntimeState
    data class Installing(val step: String, val progress: Float?) : OpenCodeRuntimeState
    data class Installed(val version: String?) : OpenCodeRuntimeState
    data object Starting : OpenCodeRuntimeState
    data class Running(val version: String?) : OpenCodeRuntimeState
    data class Stopped(val version: String?) : OpenCodeRuntimeState
    data class Error(val message: String, val log: String? = null) : OpenCodeRuntimeState
}

/**
 * 管理专用工作区里的 OpenCode 服务: 安装、启动、健康检查、停止与日志。
 *
 * 服务通过 [WorkspaceManager.startBackgroundCommand] 在 PRoot 内以后台命令运行,
 * 监听回环端口 (默认 4098, 避开 AndCode 的 4097) 并用 Basic auth 保护; 进程随工作区命令一起终止。
 */
class OpenCodeRuntime(
    private val manager: WorkspaceManager,
    rootfsInstaller: RootfsInstaller,
    abi: String,
    private val manifest: OpenCodeRuntimeManifest = OpenCodeRuntimeManifest.Default,
    private val installer: OpenCodeInstaller = OpenCodeInstaller(manager, rootfsInstaller, abi, manifest),
    private val healthClient: OkHttpClient = defaultHealthClient(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val initialVersion = installer.installedVersion()

    private val _state = MutableStateFlow<OpenCodeRuntimeState>(
        if (installer.isInstalled()) {
            OpenCodeRuntimeState.Installed(initialVersion)
        } else {
            OpenCodeRuntimeState.NotInstalled
        },
    )
    val state: StateFlow<OpenCodeRuntimeState> = _state.asStateFlow()

    @Volatile
    private var command: WorkspaceBackgroundCommand? = null

    val port: Int get() = manifest.port

    val baseUrl: String get() = "http://127.0.0.1:${manifest.port}/"

    init {
        // App 重启后服务可能仍在运行 (PRoot 不随 Activity 结束), 先探测一次再决定状态。
        scope.launch {
            if (installer.isInstalled() && probeHealth()) {
                _state.value = OpenCodeRuntimeState.Running(installer.installedVersion())
            }
        }
    }

    fun isInstalled(): Boolean = installer.isInstalled()

    suspend fun install(): Boolean = mutex.withLock {
        if (_state.value is OpenCodeRuntimeState.Installing) return false
        if (_state.value is OpenCodeRuntimeState.Running) return true
        _state.value = OpenCodeRuntimeState.Installing("Preparing", null)
        try {
            val installed = installer.install { step, progress ->
                _state.value = OpenCodeRuntimeState.Installing(step, progress)
            }
            _state.value = OpenCodeRuntimeState.Installed(installed.version)
            true
        } catch (error: Throwable) {
            _state.value = OpenCodeRuntimeState.Error(error.message ?: "Install failed")
            false
        }
    }

    suspend fun start(): Boolean = mutex.withLock {
        if (_state.value is OpenCodeRuntimeState.Running) return true
        if (!installer.isInstalled()) {
            _state.value = OpenCodeRuntimeState.NotInstalled
            return false
        }
        _state.value = OpenCodeRuntimeState.Starting
        return try {
            withContext(Dispatchers.IO) { manager.ensureWorkspace(OpenCodeInstaller.ROOT) }
            if (!probeHealth()) {
                val request = withContext(Dispatchers.IO) {
                    command?.kill()
                    manager.startBackgroundCommand(
                        root = OpenCodeInstaller.ROOT,
                        command = serverCommand(),
                        cwd = "",
                        id = "server",
                    )
                }
                command = request
            }
            val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                if (probeHealth()) {
                    _state.value = OpenCodeRuntimeState.Running(installer.installedVersion())
                    return true
                }
                delay(500)
            }
            _state.value = OpenCodeRuntimeState.Error(
                message = "OpenCode did not become healthy within ${START_TIMEOUT_MS / 1000}s",
                log = logTail(),
            )
            false
        } catch (error: Throwable) {
            _state.value = OpenCodeRuntimeState.Error(
                message = error.message ?: "Unable to start OpenCode",
                log = logTail(),
            )
            false
        }
    }

    suspend fun stop() = mutex.withLock {
        val version = installer.installedVersion()
        stopServerBestEffort()
        _state.value = if (installer.isInstalled()) {
            OpenCodeRuntimeState.Stopped(version)
        } else {
            OpenCodeRuntimeState.NotInstalled
        }
    }

    suspend fun uninstall(): Boolean = mutex.withLock {
        stopServerBestEffort()
        installer.deleteInstall()
        _state.value = OpenCodeRuntimeState.NotInstalled
        true
    }

    /** 进程可能来自上一个 App 进程, 没有 [command] 句柄时退回在 Rootfs 内 pkill。 */
    private suspend fun stopServerBestEffort() = withContext(Dispatchers.IO) {
        runCatching { command?.kill() }
        command = null
        if (manager.hasRootfs(OpenCodeInstaller.ROOT)) {
            runCatching {
                manager.executeCommand(
                    root = OpenCodeInstaller.ROOT,
                    command = "pkill -f 'opencode serve' 2>/dev/null || true",
                    timeoutMillis = 10_000L,
                )
            }
        }
    }

    /** 探测服务是否健康; 失败不改变状态, 只在需要时由调用方决定。 */
    suspend fun probeHealth(): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("${baseUrl}global/health")
                .header("Authorization", Credentials.basic(OpenCodeApiClient.USERNAME, password()))
                .build()
            healthClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use false
                healthJson.decodeFromString(OpenCodeHealth.serializer(), response.body.string()).healthy
            }
        }.getOrDefault(false)
    }

    fun client(): OpenCodeApiClient = OpenCodeApiClient(
        baseUrl = baseUrl,
        username = OpenCodeApiClient.USERNAME,
        password = password(),
    )

    /** 最近的服务日志 (stdout/stderr 合并); 未启动时读取上次运行留下的文件。 */
    fun logTail(maxBytes: Int = 64 * 1024): String {
        val current = command
        if (current != null) {
            val size = current.outputSize()
            val bytes = current.readOutput((size - maxBytes).coerceAtLeast(0), maxBytes)
            return String(bytes, Charsets.UTF_8)
        }
        val logFile = File(manager.linuxDir(OpenCodeInstaller.ROOT), SERVER_LOG)
        if (!logFile.isFile) return ""
        val length = logFile.length()
        val offset = (length - maxBytes).coerceAtLeast(0)
        return runCatching {
            java.io.RandomAccessFile(logFile, "r").use { file ->
                file.seek(offset)
                ByteArray((length - offset).toInt().coerceAtLeast(0)).also { file.readFully(it) }
            }.toString(Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun serverCommand(): String = buildString {
        append("OPENCODE_SERVER_PASSWORD='").append(password()).append("' ")
        append("OPENCODE_SERVER_USERNAME=").append(OpenCodeApiClient.USERNAME).append(' ')
        append("OPENCODE_CONFIG_DIR=/root/.config/opencode ")
        append("OPENCODE_DISABLE_AUTOUPDATE=true ")
        append("USE_BUILTIN_RIPGREP=0 ")
        append("HOME=/root ")
        append("/usr/local/bin/opencode serve --hostname 127.0.0.1 --port ").append(manifest.port)
    }

    private fun password(): String {
        manager.ensureWorkspace(OpenCodeInstaller.ROOT)
        val file = File(manager.workspaceDir(OpenCodeInstaller.ROOT), PASSWORD_FILE)
        file.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.length >= 16 }?.let { return it }
        val generated = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
            .lowercase(Locale.ROOT)
        file.parentFile?.mkdirs()
        file.writeText(generated)
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
        return generated
    }

    private companion object {
        val healthJson = Json { ignoreUnknownKeys = true }
        const val START_TIMEOUT_MS = 60_000L
        const val PASSWORD_FILE = "server-password"
        const val SERVER_LOG = "tmp/rikkahub/background/server.log"

        fun defaultHealthClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .callTimeout(3, TimeUnit.SECONDS)
                .build()
    }
}
