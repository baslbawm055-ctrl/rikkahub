package me.rerere.opencode

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.workspace.RootfsInstallProgress
import me.rerere.workspace.RootfsInstallStage
import me.rerere.workspace.RootfsInstaller
import me.rerere.workspace.WorkspaceManager
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 把官方 Alpine minirootfs 与 OpenCode musl 二进制装进一个专用工作区。
 *
 * 与 AndCode 的做法一致: 不修改 OpenCode, 只下载官方产物并用固定 SHA-256 校验,
 * 然后在 PRoot 内解压、安装最小依赖并验证 `opencode --version`。
 * 所有耗时操作都在 IO 线程执行, [onProgress] 供界面显示步骤。
 */
class OpenCodeInstaller(
    private val manager: WorkspaceManager,
    private val rootfsInstaller: RootfsInstaller,
    private val abi: String,
    private val manifest: OpenCodeRuntimeManifest = OpenCodeRuntimeManifest.Default,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    fun isInstalled(): Boolean = versionFile().isFile && manager.hasRootfs(ROOT) && binaryFile().isFile

    fun installedVersion(): String? =
        versionFile().takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    fun isCurrentVersion(): Boolean = installedVersion() == manifest.openCodeVersion

    suspend fun install(
        onProgress: (step: String, progress: Float?) -> Unit = { _, _ -> },
    ): InstalledRuntime = withContext(Dispatchers.IO) {
        manager.ensureWorkspace(ROOT)
        val architecture = manifest.architecture(abi)

        if (!manager.hasRootfs(ROOT)) {
            onProgress("Downloading Alpine ${manifest.alpineVersion}", 0.02f)
            rootfsInstaller.install(
                root = ROOT,
                url = architecture.alpineUrl,
                onProgress = { progress ->
                    onProgress(
                        progress.describe(),
                        progress.fraction(0.02f, 0.42f),
                    )
                },
                expectedSha256 = architecture.alpineSha256,
            )
        }

        onProgress("Installing runtime packages", 0.45f)
        run(
            command = "apk add --no-cache bash curl ca-certificates libstdc++ ripgrep git && update-ca-certificates",
            timeoutMillis = 10 * 60_000L,
            action = "apk add",
        )

        if (!isCurrentVersion() || !binaryFile().isFile) {
            onProgress("Downloading OpenCode ${manifest.openCodeVersion}", 0.55f)
            val archive = File(manager.filesDir(ROOT), ARCHIVE_NAME)
            download(architecture.openCodeUrl, archive, architecture.openCodeSha256) { fraction ->
                onProgress(
                    "Downloading OpenCode ${manifest.openCodeVersion}",
                    0.55f + 0.30f * fraction.coerceIn(0f, 1f),
                )
            }

            onProgress("Installing OpenCode", 0.88f)
            run(
                command = """
                    rm -rf /tmp/opencode-install &&
                    mkdir -p /tmp/opencode-install &&
                    tar -xzf /workspace/$ARCHIVE_NAME -C /tmp/opencode-install &&
                    mkdir -p /usr/local/bin &&
                    cp "$(find /tmp/opencode-install -type f -name opencode | head -n 1)" /usr/local/bin/opencode &&
                    chmod 755 /usr/local/bin/opencode &&
                    rm -rf /tmp/opencode-install
                """.trimIndent().replace("\n", " "),
                timeoutMillis = 2 * 60_000L,
                action = "extract OpenCode",
            )
            archive.delete()
        }

        onProgress("Verifying installation", 0.94f)
        val reported = run(
            command = "/usr/local/bin/opencode --version",
            timeoutMillis = 60_000L,
            action = "opencode --version",
        ).stdout
        val version = reported.lineSequence()
            .map { it.trim() }
            .firstOrNull { VERSION_REGEX.containsMatchIn(it) }
            ?: manifest.openCodeVersion
        versionFile().writeText(version)

        InstalledRuntime(
            root = ROOT,
            binary = "/usr/local/bin/opencode",
            version = version,
            port = manifest.port,
        ).also { onProgress("Installed OpenCode $version", 1f) }
    }

    fun deleteInstall() {
        manager.deleteWorkspace(ROOT)
    }

    private fun versionFile(): File = File(manager.workspaceDir(ROOT), VERSION_FILE)

    private fun binaryFile(): File = File(manager.linuxDir(ROOT), "usr/local/bin/opencode")

    private fun run(
        command: String,
        timeoutMillis: Long,
        action: String,
    ): me.rerere.workspace.WorkspaceCommandResult {
        val result = manager.executeCommand(
            root = ROOT,
            command = command,
            cwd = "",
            timeoutMillis = timeoutMillis,
        )
        if (result.timedOut) error("$action timed out")
        if (result.truncated) error("$action produced too much output")
        if (result.exitCode != 0) {
            val message = result.stderr.ifBlank { result.stdout }.trim()
            error(if (message.isBlank()) "$action failed with exit code ${result.exitCode}" else message)
        }
        return result
    }

    private fun download(
        url: String,
        destination: File,
        expectedSha256: String,
        onProgress: (Float) -> Unit,
    ) {
        destination.parentFile?.mkdirs()
        val partial = File(destination.parentFile, "${destination.name}.part").apply { delete() }
        val request = Request.Builder().url(url).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("OpenCode download failed: HTTP ${response.code}")
            }
            val body = response.body
            val total = body.contentLength().takeIf { it > 0 }
            val digest = MessageDigest.getInstance("SHA-256")
            partial.outputStream().use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var readTotal = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        readTotal += read
                        if (total != null) onProgress(readTotal.toFloat() / total)
                    }
                }
            }
        }

        val actual = partial.inputStream().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
            digest.digest().toHex()
        }
        if (actual != expectedSha256.lowercase(Locale.ROOT)) {
            partial.delete()
            throw IOException("OpenCode SHA-256 mismatch: expected $expectedSha256, got $actual")
        }
        if (!partial.renameTo(destination)) {
            partial.copyTo(destination, overwrite = true)
            partial.delete()
        }
        onProgress(1f)
    }

    data class InstalledRuntime(
        val root: String,
        val binary: String,
        val version: String,
        val port: Int,
    )

    companion object {
        const val ROOT = "opencode"
        private const val VERSION_FILE = "opencode-version"
        private const val ARCHIVE_NAME = ".opencode-download.tar.gz"
        private const val BUFFER_SIZE = 64 * 1024
        private val VERSION_REGEX = Regex("""\d+\.\d+\.\d+""")
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun RootfsInstallProgress.describe(): String = when (stage) {
    RootfsInstallStage.DOWNLOADING -> "Downloading Alpine ${totalBytes?.let { "(${bytesRead / 1024 / 1024} / ${it / 1024 / 1024} MB)" }.orEmpty()}"
    RootfsInstallStage.EXTRACTING -> "Extracting Alpine"
    RootfsInstallStage.INSTALLED -> "Alpine installed"
}

private fun RootfsInstallProgress.fraction(start: Float, end: Float): Float {
    val local = when (stage) {
        RootfsInstallStage.DOWNLOADING -> {
            val total = totalBytes
            if (total != null && total > 0) (bytesRead.toFloat() / total).coerceIn(0f, 1f) * 0.9f else 0.1f
        }
        RootfsInstallStage.EXTRACTING -> 0.95f
        RootfsInstallStage.INSTALLED -> 1f
    }
    return start + (end - start) * local
}

private fun defaultHttpClient(): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .callTimeout(30, TimeUnit.MINUTES)
        .followRedirects(true)
        .build()
