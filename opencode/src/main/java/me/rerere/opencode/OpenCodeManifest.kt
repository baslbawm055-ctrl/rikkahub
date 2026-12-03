package me.rerere.opencode

import kotlinx.serialization.Serializable

/**
 * 固定在应用里的 OpenCode 运行时清单, 对应 AndCode 的 local-runtime-manifest.json。
 *
 * 版本、下载地址与 SHA-256 写死在代码里而不是放在 assets 里: 构建产物不依赖额外资源,
 * 且 [Default] 就是当前发布版本, 与 AndCode 使用的 Alpine 3.24.1 / OpenCode 1.19.6 一致。
 * 端口特意避开 AndCode 的 4097, 两个 App 同时运行各自的 OpenCode 时不会争用同一回环端口。
 */
@Serializable
data class OpenCodeRuntimeManifest(
    val schemaVersion: Int = 1,
    val runtimeVersion: String,
    val openCodeVersion: String,
    val alpineVersion: String,
    val port: Int = DEFAULT_PORT,
    val architectures: Map<String, OpenCodeArchitecture>,
) {
    fun architecture(abi: String): OpenCodeArchitecture =
        architectures[abi] ?: error("Unsupported ABI: $abi")

    companion object {
        const val DEFAULT_PORT = 4098

        val Default = OpenCodeRuntimeManifest(
            runtimeVersion = "2026.11.21.1",
            openCodeVersion = "1.19.6",
            alpineVersion = "3.24.1",
            port = DEFAULT_PORT,
            architectures = mapOf(
                "arm64-v8a" to OpenCodeArchitecture(
                    alpineUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.24/releases/aarch64/alpine-minirootfs-3.24.1-aarch64.tar.gz",
                    alpineSha256 = "f55a90f69052c5bd6f92cb09a8f47065970830b194c917a006fb94028e721259",
                    openCodeUrl = "https://github.com/anomalyco/opencode/releases/download/v1.19.6/opencode-linux-arm64-musl.tar.gz",
                    openCodeSha256 = "45407388777dfc1894591c9727c169f202ad92c75757038950630a0fbb12ca97",
                ),
                "x86_64" to OpenCodeArchitecture(
                    alpineUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.24/releases/x86_64/alpine-minirootfs-3.24.1-x86_64.tar.gz",
                    alpineSha256 = "41f73e3cf5fa919b8aa5ca6b30dc48f0da2720776d7423e2a7748211456fe081",
                    openCodeUrl = "https://github.com/anomalyco/opencode/releases/download/v1.19.6/opencode-linux-x64-musl.tar.gz",
                    openCodeSha256 = "2a22da39d0b69681272f4daeb51316244eda5c3d606d9e507d61bbf5c1b868a2",
                ),
            ),
        )
    }
}

@Serializable
data class OpenCodeArchitecture(
    val alpineUrl: String,
    val alpineSha256: String,
    val openCodeUrl: String,
    val openCodeSha256: String,
)
