// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File

/**
 * proot 启动参数与运行环境（Vapor 独立实现）。
 *
 * 思路参考 dsh-Go（AGPL-3.0）的免 Root 启动方式：以 `--root-id` 把 guest 的 root 映射为 App 自身 UID，
 * 绑定 Android 的 /dev /proc /sys 等只读目录，通过 `PROOT_LOADER` 指定随包的 loader，
 * `PROOT_TMP_DIR` / `PROOT_L2S_DIR` 指向应用私有目录。上游为 AGPL-3.0，Vapor 未复制其源码，
 * 参数表、环境变量拼装与路径处理均为自行编写。
 */
object LinuxProot {
    const val EXEC_NAME = "libproot_exec.so"
    const val LOADER_NAME = "libproot_loader.so"

    fun executable(nativeLibraryDir: File): File? =
        File(nativeLibraryDir, EXEC_NAME).takeIf { it.isFile && it.canExecute() }

    fun loader(nativeLibraryDir: File): File? =
        File(nativeLibraryDir, LOADER_NAME).takeIf { it.isFile }

    fun available(nativeLibraryDir: File): Boolean = executable(nativeLibraryDir) != null && loader(nativeLibraryDir) != null

    /**
     * 注意：proot 内部按 realpath 归一 rootfs 路径，而 `--link2symlink` 写进符号链接的
     * 是 PROOT_L2S_DIR 的字符串。应用私有目录的 `/data/user/0/...` 实际规范路径是
     * `/data/data/...`，两者不一致会让 proot 无法把 l2s 链接翻译回 guest 路径
     * （dpkg 解包硬链接时报 ENOENT → apt 退出码 100），所以这里全部传 canonicalPath。
     */
    fun environment(nativeLibraryDir: File, tmpDir: File, l2sDir: File): Map<String, String> = mapOf(
        "PROOT_LOADER" to File(nativeLibraryDir, LOADER_NAME).absolutePath,
        "PROOT_TMP_DIR" to tmpDir.canonicalPath,
        "PROOT_L2S_DIR" to l2sDir.canonicalPath,
        "LD_LIBRARY_PATH" to nativeLibraryDir.absolutePath,
    )

    /** 固定绑定表：源路径 → guest 内的挂载点（null 表示同路径绑定）。 */
    private val BASE_BIND_MOUNTS: List<Pair<String, String?>> = listOf(
        "/dev" to null,
        "/dev/urandom" to "/dev/random",
        "/proc" to null,
        "/proc/self/fd" to "/dev/fd",
        "/proc/self/fd/0" to "/dev/stdin",
        "/proc/self/fd/1" to "/dev/stdout",
        "/proc/self/fd/2" to "/dev/stderr",
        "/sys" to null,
    )

    /** 返回完整 argv：proot … /usr/bin/env -i … [guestEnv] guestCommand。 */
    fun args(
        rootfs: File,
        nativeLibraryDir: File,
        cwd: String,
        guestEnv: List<String> = emptyList(),
        guestCommand: List<String>,
        term: String = "xterm-256color",
        /** 额外绑定：宿主机源路径（canonical）→ guest 内挂载点。用于把当前会话的沙盒工作区（项目文件夹或全局共用工作区）挂到 /root/workspace。 */
        extraBinds: List<Pair<String, String>> = emptyList(),
    ): List<String> {
        val root = rootfs.canonicalPath
        val prootPath = (executable(nativeLibraryDir) ?: File(nativeLibraryDir, EXEC_NAME)).absolutePath
        val binds = ArrayList<Pair<String, String?>>(BASE_BIND_MOUNTS).apply {
            add("$root/${LinuxSandboxPaths.EMPTY_BIND_DIR}" to "/sys/fs/selinux")
            add("$root/${LinuxSandboxPaths.SHM_BIND_DIR}" to "/dev/shm")
            for ((source, target) in extraBinds) add(source to target)
        }
        val guestEnvDefaults: List<Pair<String, String>> = listOf(
            "HOME" to "/root",
            "USER" to "root",
            "LOGNAME" to "root",
            "SHELL" to "/bin/bash",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8",
            "LC_ALL" to "C.UTF-8",
            "TMPDIR" to "/tmp",
            "TERM" to term,
            "COLORTERM" to "truecolor",
            "XDG_DATA_DIRS" to "/usr/local/share:/usr/share:/system",
        )
        return buildList {
            add(prootPath)
            addAll(listOf("--kill-on-exit", "--link2symlink", "--sysvipc", "-L", "--root-id", "--rootfs=$root", "--cwd=$cwd"))
            for ((source, target) in binds) {
                add("-b")
                add(if (target == null) source else "$source:$target")
            }
            for (dir in listOf("/system", "/apex")) {
                if (File(dir).isDirectory) {
                    add("-b")
                    add(dir)
                }
            }
            add("/usr/bin/env")
            add("-i")
            for ((key, value) in guestEnvDefaults) add("$key=$value")
            addAll(guestEnv)
            addAll(guestCommand)
        }
    }
}