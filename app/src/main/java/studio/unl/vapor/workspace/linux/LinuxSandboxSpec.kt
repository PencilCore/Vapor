// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File

/**
 * Linux 沙盒的静态规格：Ubuntu Base 版本、校验值、可用镜像源与常用环境包列表。
 *
 * 思路参考 dsh-Go（AGPL-3.0）的免 Root Linux 运行环境方案（Ubuntu Base + Termux proot）：
 * rootfs 不随 APK 打包，而是在设备上按来源延迟选源下载以减小安装包体积；本文件仅为静态规格表与路径布局，由 Vapor 自行编写。
 */
object LinuxSandboxSpec {
    const val UBUNTU_VERSION = "24.04.5"
    const val UBUNTU_CODENAME = "noble"
    const val DISTRO_LABEL = "Ubuntu 24.04.5 LTS"

    const val BASE_FILE_NAME = "ubuntu-base-$UBUNTU_VERSION-base-arm64.tar.gz"
    const val BASE_SHA256 = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
    const val BASE_BYTES = 29_936_675L

    /** 解压 + 安装常用环境大约需要的内部存储空间（留出余量）。 */
    const val REQUIRED_FREE_BYTES = 1_200L * 1024 * 1024

    /** 安装完成后自检的工具：命令名 → 展示名。 */
    val CHECK_TOOLS: List<Pair<String, String>> = listOf(
        "bash" to "bash",
        "git" to "git",
        "python3" to "python3",
        "pip3" to "pip3",
        "node" to "node",
        "npm" to "npm",
        "curl" to "curl",
        "unzip" to "unzip",
    )

    /** 常用环境包：版本控制、下载、Python、Node.js 与基础压缩工具。 */
    val APT_PACKAGES: List<String> = listOf(
        "ca-certificates",
        "curl",
        "git",
        "python3",
        "python3-pip",
        "python3-venv",
        "nodejs",
        "npm",
        "unzip",
        "zip",
        "less",
        "procps",
        "xz-utils",
    )

    val MIRRORS: List<LinuxMirror> = listOf(
        LinuxMirror(
            id = "tuna",
            name = "清华 TUNA",
            host = "mirrors.tuna.tsinghua.edu.cn",
            baseUrl = "https://mirrors.tuna.tsinghua.edu.cn/ubuntu-cdimage/ubuntu-base/releases/24.04/release",
            portsUrl = "http://mirrors.tuna.tsinghua.edu.cn/ubuntu-ports",
        ),
        LinuxMirror(
            id = "aliyun",
            name = "阿里云",
            host = "mirrors.aliyun.com",
            baseUrl = "https://mirrors.aliyun.com/ubuntu-cdimage/ubuntu-base/releases/24.04/release",
            portsUrl = "http://mirrors.aliyun.com/ubuntu-ports",
        ),
        LinuxMirror(
            id = "nju",
            name = "南京大学",
            host = "mirrors.nju.edu.cn",
            baseUrl = "https://mirrors.nju.edu.cn/ubuntu-cdimage/ubuntu-base/releases/24.04/release",
            portsUrl = "http://mirrors.nju.edu.cn/ubuntu-ports",
        ),
        LinuxMirror(
            id = "huawei",
            name = "华为云",
            host = "repo.huaweicloud.com",
            baseUrl = "https://repo.huaweicloud.com/ubuntu-cdimage/ubuntu-base/releases/24.04/release",
            portsUrl = "http://repo.huaweicloud.com/ubuntu-ports",
        ),
        LinuxMirror(
            id = "ubuntu",
            name = "Ubuntu 官方",
            host = "cdimage.ubuntu.com",
            baseUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release",
            portsUrl = "http://ports.ubuntu.com/ubuntu-ports",
        ),
    )

    fun mirrorById(id: String?): LinuxMirror? = MIRRORS.firstOrNull { it.id == id }

    fun aptSources(mirror: LinuxMirror): String {
        val components = "main restricted universe multiverse"
        val suites = listOf("noble", "noble-updates", "noble-security")
        return suites.joinToString(separator = "\n", postfix = "\n") { suite ->
            "deb ${mirror.portsUrl}/ $suite $components"
        }
    }
}

/** 一个可选的 Ubuntu 镜像源：rootfs 下载与 apt 软件源共用同一个镜像站。 */
data class LinuxMirror(
    val id: String,
    val name: String,
    val host: String,
    val baseUrl: String,
    val portsUrl: String,
) {
    val baseFileUrl: String get() = "$baseUrl/${LinuxSandboxSpec.BASE_FILE_NAME}"
    val aptReleaseUrl: String get() = "$portsUrl/dists/${LinuxSandboxSpec.UBUNTU_CODENAME}/InRelease"
}

/** 环境自检的单项结果。 */
data class LinuxCheckItem(
    val name: String,
    val value: String,
    val ok: Boolean,
)

/** Linux 沙盒在当前设备上的磁盘布局。 */
class LinuxSandboxPaths(private val filesDir: File, private val cacheDir: File) {
    val baseDir: File = File(filesDir, "linux/ubuntu")
    val rootfs: File = File(baseDir, "rootfs")
    val staging: File = File(baseDir, "rootfs.installing")
    val downloadDir: File = File(baseDir, "download")
    val partFile: File = File(downloadDir, "${LinuxSandboxSpec.BASE_FILE_NAME}.part")
    val metaFile: File = File(baseDir, "install.json")
    val prootTmp: File = File(cacheDir, "linux/proot-tmp")
    val baseMarker: File = File(rootfs, ".vapor-linux-base")
    val readyMarker: File = File(rootfs, ".vapor-linux-ready")
    val aptLogFile: File = File(baseDir, "install.log")

    companion object {
        const val EMPTY_BIND_DIR = "var/lib/vapor/empty"
        const val SHM_BIND_DIR = "var/lib/vapor/shm"
        const val L2S_DIR = "root/.l2s"
        const val WORK_DIR = "root/workspace"
        const val INFO_FILE = "etc/vapor-linux-info"
    }
}