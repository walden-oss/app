// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <linux/capability.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/signalfd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/vfs.h>
#include <sys/wait.h>
#include <unistd.h>
#include "shm_bridge.h"

static void fail(const char *what)
{
    perror(what);
    exit(EXIT_FAILURE);
}

static void require(bool ok, const char *message)
{
    if (ok) return;
    fputs(message, stderr);
    fputc('\n', stderr);
    exit(EXIT_FAILURE);
}

static int directory_at(int parent, const char *leaf)
{
    int result = openat(parent, leaf, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (result < 0) fail(leaf);
    return result;
}

static void fd_path(int fd, char (*buffer)[48])
{
    snprintf(*buffer, sizeof(*buffer), "/proc/self/fd/%d", fd);
}

static void tmp_mount(int root, const char *name, unsigned long flags, const char *options)
{
    int target = directory_at(root, name);
    char to[48];
    fd_path(target, &to);
    if (mount("tmpfs", to, "tmpfs", flags, options)) fail(name);
    close(target);
}

static void bind_character(int host, int device, const char *name)
{
    int source = openat(host, name, O_PATH | O_NOFOLLOW | O_CLOEXEC);
    struct stat st;
    if (source < 0 || fstat(source, &st)) fail(name);
    require(S_ISCHR(st.st_mode), "Unexpected host device type");
    int target = openat(device, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (target < 0) fail(name);
    char from[48], to[48];
    fd_path(source, &from);
    fd_path(target, &to);
    if (mount(from, to, NULL, MS_BIND, NULL)) fail(name);
    close(target);
    close(source);
}

static void build_device_directory(int root, bool mali, bool dma_heap)
{
    tmp_mount(root, "dev", MS_NOSUID | MS_NOEXEC, "mode=0755,size=1m");
    int device = directory_at(root, "dev");
    struct statfs fs;
    if (fstatfs(device, &fs)) fail("check device mount");
    require(fs.f_type == 0x01021994, "Device targets must be on the private tmpfs");
    static const char *const names[] = {"null", "zero", "random", "urandom", "tty"};
    int host_dev = open("/dev", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (host_dev < 0) fail("open host device directory");
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); ++i)
        bind_character(host_dev, device, names[i]);
    if (mali) bind_character(host_dev, device, "mali0");
    if (dma_heap) {
        if (mkdirat(device, "dma_heap", 0755)) fail("create DMA heap directory");
        int source = directory_at(host_dev, "dma_heap");
        int target = directory_at(device, "dma_heap");
        bind_character(source, target, "system");
        close(target);
        close(source);
    }
    close(host_dev);
    close(device);
}

static void drop_privileges(uid_t uid)
{
    const gid_t inet = 3003;
    if (setgroups(1, &inet)) fail("set Android network group");
    for (int cap = 0; ; ++cap) {
        int value = prctl(PR_CAPBSET_READ, cap, 0, 0, 0);
        if (value < 0 && errno == EINVAL) break;
        if (value < 0 || (value && prctl(PR_CAPBSET_DROP, cap, 0, 0, 0))) fail("drop capability");
    }
    struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
    struct __user_cap_data_struct empty[2] = {{0}};
    if (setresgid(uid, uid, uid) || setresuid(uid, uid, uid) ||
        syscall(SYS_capset, &header, empty) ||
        prctl(PR_CAP_AMBIENT, PR_CAP_AMBIENT_CLEAR_ALL, 0, 0, 0) ||
        prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) fail("seal session credentials");
}

struct options {
    const char *rootfs;
    const char *desktop_path;
    uid_t uid;
    bool mali;
    bool dma_heap;
    char **command;
};

static void desktop_mount(int root, const char *path, uid_t uid)
{
    int source = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    struct stat st;
    if (source < 0 || fstat(source, &st)) fail("open desktop runtime");
    require(st.st_uid == uid && (st.st_mode & 077) == 0, "Desktop runtime must be private to the application");
    int target = directory_at(root, "tmp");
    char from[48], to[48];
    fd_path(source, &from);
    fd_path(target, &to);
    if (mount(from, to, NULL, MS_BIND, NULL)) fail("mount desktop runtime");
    close(target);
    target = directory_at(root, "tmp");
    fd_path(target, &to);
    if (mount(NULL, to, NULL, MS_BIND | MS_REMOUNT | MS_NODEV | MS_NOSUID, NULL))
        fail("restrict desktop runtime");
    close(target);
    close(source);
}

static void launch_guest(int container, const struct options *options, int gate, int notification)
{
    uid_t uid = options->uid;
    const char *path = options->rootfs;
    char go;
    if (read(gate, &go, 1) != 1) _exit(EXIT_FAILURE);
    close(gate);
    if (unshare(CLONE_NEWNS | CLONE_NEWUTS) ||
        mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL)) fail("private mount namespace");

    int source = directory_at(container, "rootfs");
    struct stat st;
    if (fstat(source, &st)) fail("stat rootfs");
    require(st.st_uid == uid, "The rootfs must belong to the application UID");
    if (mount(path, path, NULL, MS_BIND, NULL)) fail("bind rootfs");

    // Reopen from the new mount namespace. The validation descriptors refer to
    // the namespace that existed before unshare().
    int root = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (root < 0) fail("open mounted rootfs");
    struct stat bound;
    if (fstat(root, &bound)) fail("stat bound rootfs");
    require(st.st_ino == bound.st_ino && st.st_dev == bound.st_dev && bound.st_uid == uid,
            "Rootfs changed during launch");
    close(source);
    char mounted[48];
    fd_path(root, &mounted);
    if (mount(NULL, mounted, NULL, MS_BIND | MS_REMOUNT | MS_NODEV | MS_NOSUID, NULL))
        fail("restrict rootfs");
    if (fchdir(root)) fail("enter mounted rootfs");
    build_device_directory(root, options->mali, options->dma_heap);
    if (options->desktop_path) desktop_mount(root, options->desktop_path, uid);
    else tmp_mount(root, "tmp", MS_NOSUID | MS_NODEV, "mode=1777,size=256m");
    if (syscall(SYS_pivot_root, ".", ".") ||
        umount2(".", MNT_DETACH) || chdir("/")) fail("detach Android root");
    if (notification >= 0 && notification != 3 && dup3(notification, 3, O_CLOEXEC) < 0)
        fail("retain shared memory channel");
    if (syscall(SYS_close_range, notification >= 0 ? 4U : 3U, ~0U, 0)) fail("close host descriptors");

    drop_privileges(uid);
    if (notification >= 0) {
        if (shm_intercept(3)) fail("install shared memory transport");
        close(3);
    }
    sigset_t signals;
    sigemptyset(&signals);
    if (sigprocmask(SIG_SETMASK, &signals, NULL)) fail("restore signals");
    clearenv();
    setenv("PATH", "/usr/local/bin:/usr/bin:/bin", 1);
    setenv("HOME", "/root", 1);
    setenv("TERM", "dumb", 1);
    setenv("LANG", "C.UTF-8", 1);
    setenv("container", "workspace-chroot", 1);
    fputs("WORKSPACE_READY chroot\n", stderr);
    execv(options->command[0], options->command);
    fail("execute guest command");
}

static bool write_control(int group, const char *name, const char *value)
{
    int fd = openat(group, name, O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    size_t length = strlen(value);
    bool ok = write(fd, value, length) == (ssize_t)length;
    close(fd);
    return ok;
}

static int supervise(int container, const struct options *options)
{
    sigset_t signals;
    sigemptyset(&signals);
    sigaddset(&signals, SIGTERM);
    sigaddset(&signals, SIGINT);
    sigaddset(&signals, SIGHUP);
    if (sigprocmask(SIG_BLOCK, &signals, NULL)) fail("block supervisor signals");
    int signaled = signalfd(-1, &signals, SFD_CLOEXEC);
    if (signaled < 0) fail("supervisor signal fd");

    int groups = open("/sys/fs/cgroup", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (groups < 0) fail("session cgroup");
    char name[48];
    snprintf(name, sizeof(name), "workspace.%d", getpid());
    if (mkdirat(groups, name, 0700)) fail("create session cgroup");
    int group = directory_at(groups, name);
    int gate[2] = {-1, -1}, relay[2] = {-1, -1};
    pid_t child = -1;
    int status = 1 << 8;
    if (faccessat(group, "cgroup.kill", W_OK, 0) || pipe2(gate, O_CLOEXEC) ||
        (options->desktop_path && socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, relay))) {
        perror("prepare session cgroup");
        goto done;
    }
    child = fork();
    if (child == 0) {
        close(gate[1]);
        if (relay[0] >= 0) close(relay[0]);
        launch_guest(container, options, gate[0], relay[1]);
    }
    close(gate[0]);
    gate[0] = -1;
    if (relay[1] >= 0) close(relay[1]);
    relay[1] = -1;
    if (child >= 0) {
        char pid[24];
        snprintf(pid, sizeof(pid), "%d", child);
        int exited = (int)syscall(SYS_pidfd_open, child, 0);
        if (exited >= 0 && write_control(group, "cgroup.procs", pid) &&
            write(gate[1], "1", 1) == 1) {
            close(gate[1]);
            gate[1] = -1;
            struct pollfd waiters[] = {{exited, POLLIN, 0}, {signaled, POLLIN, 0}, {STDIN_FILENO, 0, 0},
                {relay[0], POLLIN, 0}, {-1, POLLIN, 0}};
            char endpoint[208];
            if (options->desktop_path) snprintf(endpoint, sizeof(endpoint), "%s/shm", options->desktop_path);
            for (;;) {
                if (poll(waiters, 5, -1) < 0) {
                    if (errno == EINTR) continue;
                    break;
                }
                if (waiters[0].revents || waiters[1].revents || waiters[2].revents) break;
                if (waiters[3].revents) {
                    if (waiters[3].revents & POLLIN) waiters[4].fd = shm_receive(relay[0]);
                    close(relay[0]);
                    relay[0] = waiters[3].fd = -1;
                    if (waiters[4].fd < 0) break;
                }
                if (waiters[4].revents & POLLIN) (void)shm_handle(waiters[4].fd, endpoint, options->uid);
                if (waiters[4].revents & (POLLHUP | POLLERR | POLLNVAL)) break;
            }
            if (waiters[4].fd >= 0) close(waiters[4].fd);
        }
        if (exited >= 0) close(exited);
        write_control(group, "cgroup.kill", "1");
        kill(child, SIGKILL);
        while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
    }
done:
    for (size_t i = 0; i < 2; ++i) {
        if (gate[i] >= 0) close(gate[i]);
        if (relay[i] >= 0) close(relay[i]);
    }
    close(group);
    unlinkat(groups, name, AT_REMOVEDIR);
    close(groups);
    close(signaled);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

int main(int argc, char **argv)
{
    require(argc >= 5 && geteuid() == 0, "Use superuser to launch an isolated workspace");
    const char *package = argv[1];
    require(!strcmp(package, "local.fedorawayland.test.workspace") ||
            !strcmp(package, "local.fedorawayland.test"), "Unexpected application package");
    const char *id = argv[2];
    size_t len = strlen(id);
    require(len > 0 && len <= 48 &&
            strspn(id, "abcdefghijklmnopqrstuvwxyz0123456789-") == len, "Invalid workspace ID");
    char *end;
    long uid = strtol(argv[3], &end, 10);
    require(!*end && uid >= 10000 && uid <= 99999, "Invalid session credentials");
    int first = 4;
    char desktop[192];
    struct options options = {.uid = (uid_t)uid};
    if (!strncmp(argv[first], "--desktop=", 10)) {
        const char *leaf = argv[first++] + 10;
        require(!strncmp(leaf, "ww-", 3) && strlen(leaf) > 3 && strlen(leaf) <= 32 &&
            strspn(leaf + 3, "0123456789") == strlen(leaf + 3), "Invalid desktop runtime ID");
        snprintf(desktop, sizeof(desktop), "/data/data/%s/cache/%s", package, leaf);
        options.desktop_path = desktop;
        if (first < argc && !strcmp(argv[first], "--mali")) {
            options.mali = true;
            ++first;
        }
        if (options.mali && first < argc && !strcmp(argv[first], "--dma-heap")) {
            options.dma_heap = true;
            ++first;
        }
    }
    require(first < argc && argv[first][0] == '/', "Missing guest command");
    options.command = argv + first;
    int apps = open("/data/data", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (apps < 0) fail("open Android application data");
    int app = directory_at(apps, package);
    struct stat st;
    if (fstat(app, &st)) fail("stat app data");
    require(st.st_uid == (uid_t)uid, "APP UID does not own its storage");
    int files = directory_at(app, "files");
    int distros = directory_at(files, "distros");
    int distro = directory_at(distros, id);
    close(distros);
    close(files);
    close(app);
    close(apps);
    char path[160];
    snprintf(path, sizeof(path), "/data/data/%s/files/distros/%s/rootfs", package, id);
    options.rootfs = path;
    return supervise(distro, &options);
}
