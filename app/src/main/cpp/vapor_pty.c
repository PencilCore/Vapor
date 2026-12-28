/*
 * libvapor_pty.so —— Vapor 终端面板的 PTY 宿主进程（arm64-v8a，PIE 可执行文件，以 .so 名义随包）。
 *
 * 用法：libvapor_pty.so <rows> <cols> -- <program> [args...]
 *   例：libvapor_pty.so 24 80 -- /system/bin/sh
 *
 * 职责：为子进程分配伪终端（slave 作为其 stdin/stdout/stderr，setsid 后成为控制终端），
 * PTY master 的输出原样写到 stdout；stdin 是宿主发来的二进制帧流（Vapor 自有线协议，
 * 与 PtyWire.kt 对应）：
 *
 *   | 1 字节类型 | 4 字节大端长度 | 载荷 |
 *     类型 1：终端输入字节，写入 PTY master；
 *     类型 2：窗口尺寸，载荷 4 字节 = 大端 u16 rows + 大端 u16 cols，经 TIOCSWINSZ 触发 SIGWINCH。
 *   未知类型按长度跳过。
 *
 * 编译（NDK r26，16KB 页对齐，输出 app/src/main/jniLibs/arm64-v8a/libvapor_pty.so）：
 *   aarch64-linux-android26-clang --target=aarch64-linux-android26 -O2 -fPIE -pie \
 *     -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 \
 *     -o libvapor_pty.so vapor_pty.c
 */
#define _GNU_SOURCE

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

/* 帧类型（与 PtyWire.kt 保持一致） */
enum {
    FRAME_KIND_INPUT = 1,
    FRAME_KIND_RESIZE = 2,
};

enum {
    FRAME_HEADER_BYTES = 5,      /* 1 字节类型 + 4 字节大端长度 */
    RESIZE_PAYLOAD_BYTES = 4,    /* u16 rows + u16 cols */
    MAX_DIMENSION = 1000,
    MAX_FRAME_PAYLOAD = 4 * 1024 * 1024,
};

static volatile sig_atomic_t g_quitting = 0;

static void handle_signal(int signo) {
    if (signo == SIGTERM || signo == SIGHUP || signo == SIGINT) g_quitting = signo;
}

static void install_signal_handlers(void) {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = handle_signal;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    signal(SIGPIPE, SIG_IGN);
}

/* 写满整个缓冲区；被信号打断就重试。返回 0 成功，-1 失败。 */
static int write_fully(int fd, const unsigned char *data, size_t size) {
    while (size > 0) {
        ssize_t n = write(fd, data, size);
        if (n < 0) {
            if (errno == EINTR) {
                if (g_quitting) return -1;
                continue;
            }
            return -1;
        }
        if (n == 0) return -1;
        data += n;
        size -= (size_t)n;
    }
    return 0;
}

/* 解析十进制尺寸参数，必须在 1..MAX_DIMENSION 内。 */
static int parse_dimension(const char *text) {
    if (text == NULL || *text == '\0') return -1;
    char *end = NULL;
    errno = 0;
    long value = strtol(text, &end, 10);
    if (errno != 0 || end == text || *end != '\0') return -1;
    if (value < 1 || value > MAX_DIMENSION) return -1;
    return (int)value;
}

static int read_big_endian_u16(const unsigned char *p) {
    return ((int)p[0] << 8) | (int)p[1];
}

/* ───────────── stdin 帧解析 ───────────── */

typedef struct {
    unsigned char header[FRAME_HEADER_BYTES];
    int header_have;
    unsigned char kind;
    uint32_t remaining;
    unsigned char resize[RESIZE_PAYLOAD_BYTES];
    int resize_have;
    int unsupported;
} frame_parser;

static void reset_frame(frame_parser *p) {
    p->header_have = 0;
    p->remaining = 0;
    p->resize_have = 0;
    p->unsupported = 0;
}

/* 把一段 stdin 字节喂给帧解析器。返回 0 继续，-1 协议错误或写 master 失败。 */
static int consume_stdin_bytes(frame_parser *p, int master, const unsigned char *data, size_t size) {
    while (size > 0) {
        if (p->header_have < FRAME_HEADER_BYTES) {
            p->header[p->header_have++] = *data++;
            size--;
            if (p->header_have == FRAME_HEADER_BYTES) {
                p->kind = p->header[0];
                p->remaining = ((uint32_t)p->header[1] << 24) | ((uint32_t)p->header[2] << 16) |
                               ((uint32_t)p->header[3] << 8) | (uint32_t)p->header[4];
                p->resize_have = 0;
                p->unsupported = (p->kind != FRAME_KIND_INPUT && p->kind != FRAME_KIND_RESIZE);
                if (p->remaining > MAX_FRAME_PAYLOAD) return -1;
                if (p->remaining == 0) reset_frame(p);
            }
            continue;
        }
        size_t take = p->remaining < size ? (size_t)p->remaining : size;
        if (!p->unsupported) {
            if (p->kind == FRAME_KIND_INPUT) {
                if (write_fully(master, data, take)) return -1;
            } else {
                for (size_t i = 0; i < take; i++) {
                    if (p->resize_have < RESIZE_PAYLOAD_BYTES) p->resize[p->resize_have++] = data[i];
                }
            }
        }
        data += take;
        size -= take;
        p->remaining -= (uint32_t)take;
        if (p->remaining == 0) {
            if (p->kind == FRAME_KIND_RESIZE) {
                if (p->resize_have == RESIZE_PAYLOAD_BYTES) {
                    int rows = read_big_endian_u16(p->resize);
                    int cols = read_big_endian_u16(p->resize + 2);
                    if (rows >= 1 && rows <= MAX_DIMENSION && cols >= 1 && cols <= MAX_DIMENSION) {
                        struct winsize ws;
                        memset(&ws, 0, sizeof(ws));
                        ws.ws_row = (unsigned short)rows;
                        ws.ws_col = (unsigned short)cols;
                        ioctl(master, TIOCSWINSZ, &ws);
                    }
                }
            }
            reset_frame(p);
        }
    }
    return 0;
}

/* ───────────── 子进程与 PTY ───────────── */

static void kill_process_group(pid_t child) {
    kill(-child, SIGTERM);
    kill(child, SIGTERM);
    usleep(80 * 1000);
    kill(-child, SIGKILL);
    kill(child, SIGKILL);
}

/* 子进程里：建立新会话，把 slave 设为控制终端并接到 0/1/2，然后 exec。
 * host_pid 是 fork 前 PTY 宿主自己的 pid；子进程的 getppid() 应等于它（不是宿主的父进程）。 */
static void run_child(const char *slave_path, int master, pid_t host_pid, char **command) {
    signal(SIGTERM, SIG_DFL);
    signal(SIGHUP, SIG_DFL);
    signal(SIGINT, SIG_DFL);
    signal(SIGPIPE, SIG_DFL);
    if (prctl(PR_SET_PDEATHSIG, SIGHUP) < 0) _exit(71);
    if (getppid() != host_pid) _exit(71);
    if (setsid() < 0) _exit(71);
    int slave = open(slave_path, O_RDWR | O_NOCTTY);
    if (slave < 0) _exit(71);
    if (ioctl(slave, TIOCSCTTY, 0) < 0) _exit(71);
    if (dup2(slave, STDIN_FILENO) < 0 || dup2(slave, STDOUT_FILENO) < 0 || dup2(slave, STDERR_FILENO) < 0) {
        _exit(71);
    }
    if (slave > STDERR_FILENO) close(slave);
    if (master >= 0) close(master);
    execvp(command[0], command);
    fprintf(stderr, "vapor_pty: exec %s failed, errno=%d\n", command[0], errno);
    _exit(127);
}

int main(int argc, char **argv) {
    if (argc < 5 || strcmp(argv[3], "--") != 0) {
        fprintf(stderr, "vapor_pty: usage: libvapor_pty.so <rows> <cols> -- <program> [args...]\n");
        return 64;
    }
    int rows = parse_dimension(argv[1]);
    int cols = parse_dimension(argv[2]);
    if (rows < 1 || cols < 1) {
        fprintf(stderr, "vapor_pty: invalid terminal size\n");
        return 64;
    }

    install_signal_handlers();

    /* 宿主进程退出时，本进程跟着退出（注册后复核一次父进程，堵住注册前就已成孤儿的竞态）。 */
    pid_t parent = getppid();
    pid_t host_pid = getpid();
    if (prctl(PR_SET_PDEATHSIG, SIGTERM) < 0 || parent == 1 || getppid() != parent) return 71;

    int master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0 || grantpt(master) < 0 || unlockpt(master) < 0) {
        fprintf(stderr, "vapor_pty: cannot allocate pty\n");
        if (master >= 0) close(master);
        return 71;
    }
    char slave_path[256];
    if (ptsname_r(master, slave_path, sizeof(slave_path)) != 0) {
        close(master);
        return 71;
    }
    struct winsize initial;
    memset(&initial, 0, sizeof(initial));
    initial.ws_row = (unsigned short)rows;
    initial.ws_col = (unsigned short)cols;
    if (ioctl(master, TIOCSWINSZ, &initial) < 0) {
        close(master);
        return 71;
    }

    pid_t child = fork();
    if (child < 0) {
        close(master);
        return 71;
    }
    if (child == 0) {
        run_child(slave_path, master, host_pid, &argv[4]);
    }

    /* ── 父进程：转发 PTY 输出、把 stdin 帧送进 PTY ── */
    frame_parser parser;
    memset(&parser, 0, sizeof(parser));

    int child_status = 0;
    int child_done = 0;
    int stdin_open = 1;
    unsigned char buffer[8192];

    while (!g_quitting) {
        if (!child_done) {
            pid_t waited = waitpid(child, &child_status, WNOHANG);
            if (waited == child) child_done = 1;
        }

        struct pollfd fds[2];
        fds[0].fd = master;
        fds[0].events = POLLIN;
        fds[0].revents = 0;
        fds[1].fd = (stdin_open && !child_done) ? STDIN_FILENO : -1;
        fds[1].events = POLLIN;
        fds[1].revents = 0;

        int ready = poll(fds, 2, child_done ? 0 : 200);
        if (ready < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (ready == 0) {
            if (child_done) break;
            continue;
        }

        if (fds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            ssize_t n = read(master, buffer, sizeof(buffer));
            if (n > 0) {
                if (write_fully(STDOUT_FILENO, buffer, (size_t)n)) break;
            } else if (n < 0 && errno == EINTR) {
                /* 重试 */
            } else if (n == 0) {
                if (child_done) break;
            } else {
                /* EIO：slave 全部关闭，子进程已退出；其他错误也收尾。 */
                break;
            }
        }

        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR)) {
            ssize_t n = read(STDIN_FILENO, buffer, sizeof(buffer));
            if (n > 0) {
                if (consume_stdin_bytes(&parser, master, buffer, (size_t)n)) break;
            } else if (n == 0) {
                /* 输入管道关闭：按终端 EOF 处理（写入 VEOF），继续把剩余输出读完。 */
                const unsigned char eof = 4;
                write_fully(master, &eof, 1);
                stdin_open = 0;
            } else if (errno != EINTR) {
                stdin_open = 0;
            }
        }
    }

    close(master);
    kill_process_group(child);
    if (!child_done) {
        for (int i = 0; i < 25; i++) {
            if (waitpid(child, &child_status, WNOHANG) == child) {
                child_done = 1;
                break;
            }
            usleep(20 * 1000);
        }
    }
    if (g_quitting) return 128 + (int)g_quitting;
    if (!child_done) return 71;
    if (WIFEXITED(child_status)) return WEXITSTATUS(child_status);
    if (WIFSIGNALED(child_status)) return 128 + WTERMSIG(child_status);
    return 71;
}