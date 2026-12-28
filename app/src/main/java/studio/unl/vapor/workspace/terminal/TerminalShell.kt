// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

import java.io.File
import studio.unl.vapor.workspace.linux.LinuxProot
import studio.unl.vapor.workspace.linux.LinuxSandboxPaths

/**
 * 终端后端：默认拉起 Android 的 `/system/bin/sh`，Linux 沙盒则通过 proot 拉起 Ubuntu 的
 * `/bin/bash --login`，两者共用同一套 PTY + xterm.js 管线。
 */
internal interface TerminalShell {
    /** 启动前准备（例如刷新沙盒内的 DNS / 目录）。 */
    fun prepare() {}

    /** 终端启动时默认打印的一行自检横幅：写明当前接的是哪条 shell 管线（终端自己的实现在这一行里）。 */
    val welcomeLine: String
        get() = ""

    data class Spec(
        val args: List<String>,
        val env: Map<String, String>,
        val cwd: File,
    )

    fun spec(workDir: File, nativeLibraryDir: File?): Spec
}

/** Android 本机 mksh：用 ENV 启动文件把提示符缩成 "$ "，避免窄网格折行。 */
internal class AndroidShell : TerminalShell {
    override val welcomeLine: String = "libvapor_pty → /system/bin/sh · Android mksh"

    override fun spec(workDir: File, nativeLibraryDir: File?): TerminalShell.Spec {
        workDir.mkdirs()
        val rcFile = File(workDir.parentFile ?: workDir, ".vapor_mkshrc")
        runCatching {
            if (!rcFile.isFile || rcFile.readText() != SHELL_RC) rcFile.writeText(SHELL_RC)
        }
        val env = mutableMapOf(
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "HOME" to workDir.absolutePath,
        )
        if (rcFile.isFile) env["ENV"] = rcFile.absolutePath
        System.getenv("PATH")?.let { env["PATH"] = it }
        return TerminalShell.Spec(args = listOf(SHELL_PATH), env = env, cwd = workDir)
    }

    private companion object {
        const val SHELL_PATH = "/system/bin/sh"
        const val SHELL_RC = "PS1='\\$ '\n"
    }
}

/** proot Ubuntu 沙盒：登录 shell 直接进入 /root/workspace。 */
internal class ProotLinuxShell(
    private val rootfs: File,
    private val tmpDir: File,
    private val l2sDir: File,
    private val onPrepare: () -> Unit,
    /**
     * 当前会话的 /root/workspace 对应的宿主机目录：项目会话传项目文件夹（单独一套沙盒工作区），
     * 普通会话传全局共用的沙盒工作区目录；null 时退回 rootfs 自带的默认工作目录。
     */
    private val workspaceDir: (() -> File?)? = null,
) : TerminalShell {
    override val welcomeLine: String = "libvapor_pty → proot → Ubuntu · /bin/bash"

    override fun prepare() {
        onPrepare()
    }

    override fun spec(workDir: File, nativeLibraryDir: File?): TerminalShell.Spec {
        val nativeDir = nativeLibraryDir ?: error("缺少 nativeLibraryDir")
        val workspace = runCatching {
            workspaceDir?.invoke()?.let { dir ->
                if (!dir.exists()) dir.mkdirs()
                dir.takeIf { it.isDirectory }?.canonicalFile
            }
        }.getOrNull()
        if (workspace != null) {
            runCatching { File(rootfs, LinuxSandboxPaths.WORK_DIR).mkdirs() }
        }
        val args = LinuxProot.args(
            rootfs = rootfs,
            nativeLibraryDir = nativeDir,
            cwd = "/root/workspace",
            guestCommand = listOf("/bin/bash", "--login"),
            extraBinds = if (workspace != null) listOf(workspace.path to "/root/workspace") else emptyList(),
            guestEnv = if (workspace != null) listOf("HOME=/root/workspace") else emptyList(),
        )
        val env = LinuxProot.environment(nativeDir, tmpDir, l2sDir) + mapOf(
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
        )
        return TerminalShell.Spec(args = args, env = env, cwd = workDir)
    }
}
