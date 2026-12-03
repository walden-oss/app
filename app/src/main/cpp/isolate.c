// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/random.h>
#include <sys/signalfd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>
#include "isolate_internal.h"
#include "shm_bridge.h"
#include "proc_view.h"

void fail(const char *what)
{
    perror(what);
    exit(EXIT_FAILURE);
}

void require(bool ok, const char *message)
{
    if (ok) return;
    fputs(message, stderr);
    fputc('\n', stderr);
    exit(EXIT_FAILURE);
}

int directory_at(int parent, const char *leaf)
{
    int result = openat(parent, leaf, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (result < 0) fail(leaf);
    return result;
}

void fd_path(int fd, char (*buffer)[48])
{
    snprintf(*buffer, sizeof(*buffer), "/proc/self/fd/%d", fd);
}

static void launch_guest(int container, const struct options *options, int gate, int notification,
    int proc_device, int proc_ready)
{
    uid_t uid = options->uid;
    const char *path = options->rootfs;
    char go;
    if (read(gate, &go, 1) != 1) _exit(EXIT_FAILURE);
    close(gate);
    if (unshare(CLONE_NEWNS | CLONE_NEWUTS) ||
        mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL)) fail("private mount namespace");

    int source = options->external ? open_external_root(path) : open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    struct stat st;
    if (source < 0 || fstat(source, &st)) fail("stat rootfs");
    if (!options->external) {
        int original = directory_at(container, "rootfs");
        struct stat check;
        if (fstat(original, &check)) fail("check managed rootfs");
        close(original);
        require(st.st_ino == check.st_ino && st.st_dev == check.st_dev, "Managed rootfs changed during launch");
    }
    require(st.st_uid == (options->external ? 0 : options->app_uid), "Unexpected rootfs owner");
    char source_path[48];
    fd_path(source, &source_path);
    if (mount(source_path, source_path, NULL, MS_BIND, NULL)) fail("bind rootfs");

    // Reopen from the new mount namespace. The validation descriptors refer to
    // the namespace that existed before unshare().
    int root = options->external ? open_external_root(path) : open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (root < 0) fail("open mounted rootfs");
    struct stat bound;
    if (fstat(root, &bound)) fail("stat bound rootfs");
    require(st.st_ino == bound.st_ino && st.st_dev == bound.st_dev && bound.st_uid == st.st_uid,
            "Rootfs changed during launch");
    close(source);
    char mounted[48];
    fd_path(root, &mounted);
    unsigned long root_flags = MS_BIND | MS_REMOUNT | MS_NODEV | MS_NOSUID;
    if (options->probe) root_flags |= MS_RDONLY;
    if (mount(NULL, mounted, NULL, root_flags, NULL)) fail("restrict rootfs");
    if (fchdir(root)) fail("enter mounted rootfs");
    build_device_directory(root, options->mali, options->kgsl, options->dma_heap, options->uncached_dma_heap);
    build_sys_view(root);
    tmp_mount(root, "tmp", MS_NOSUID | MS_NODEV, "mode=1777,size=256m");
    if (options->system_path || options->desktop_path)
        tmp_mount(root, "run", MS_NOSUID | MS_NODEV | MS_NOEXEC, "mode=755,size=16m");
    mount_guest_compatibility(root);
    if (options->system_path) mount_system_bus(root, options);
    if (options->desktop_path) desktop_mount(root, options);
    if (options->driver_path)
        mount_session_directory(root, options->driver_path, "workspace-driver", options->app_uid, true);
    if (options->driver_package)
        mount_session_directory(root, options->driver_package, "workspace-driver-payload", options->app_uid, true);
    if (options->devices) {
        char devices[224];
        snprintf(devices, sizeof(devices), "%s/workspace-host", options->desktop_path);
        mount_session_directory(root, devices, "workspace-host", options->app_uid, false);
    }
    bool scoped_proc = false;
    if (proc_device >= 0) {
        int target = directory_at(root, "proc");
        char to[48];
        fd_path(target, &to);
        scoped_proc = mount_proc_view(proc_device, to);
        close(target);
    }
    if (proc_device >= 0) close(proc_device);
    if (!scoped_proc) {
        fputs("\036WALDEN:CHROOT_PROC_FALLBACK\037", stderr);
        expose_system_metadata(root);
    }
    if (syscall(SYS_pivot_root, ".", ".") ||
        umount2(".", MNT_DETACH) || chdir("/")) fail("detach Android root");
    if (scoped_proc && write(proc_ready, "1", 1) != 1) fail("activate session proc view");
    if (proc_ready >= 0) close(proc_ready);
    if (notification >= 0 && notification != 3 && dup3(notification, 3, O_CLOEXEC) < 0)
        fail("retain shared memory channel");
    if (syscall(SYS_close_range, notification >= 0 ? 4U : 3U, ~0U, 0)) fail("close host descriptors");

    drop_privileges(uid, options->gid, options->admin);
    if (options->admin) confine_admin();
    if (chdir(options->home)) {
        if (options->external && !options->admin) fail("enter guest home");
        if (chdir("/")) fail("select guest working directory");
    }
    if (notification >= 0) {
        if (shm_intercept(3)) fail("install shared memory transport");
        close(3);
    }
    sigset_t signals;
    sigemptyset(&signals);
    if (sigprocmask(SIG_SETMASK, &signals, NULL)) fail("restore signals");
    clearenv();
    setenv("PATH", "/usr/local/bin:/usr/bin:/bin:/usr/local/sbin:/usr/sbin:/sbin", 1);
    setenv("HOME", options->home, 1);
    if (options->guest_user) {
        setenv("USER", options->guest_user, 1);
        setenv("LOGNAME", options->guest_user, 1);
    }
    const char *shell = access(options->shell, X_OK) == 0 ? options->shell : "/bin/sh";
    setenv("SHELL", shell, 1);
    setenv("TERM", "xterm-256color", 1);
    setenv("LANG", "C.UTF-8", 1);
    setenv("container", "workspace-chroot", 1);
    setenv("LD_PRELOAD", "/tmp/libwalden_guest_exe.so", 1);
    fputs("\036WALDEN:CHROOT_READY\037", stderr);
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
    for (;;) {
        unsigned int nonce;
        if (getrandom(&nonce, sizeof(nonce), 0) != sizeof(nonce)) fail("session cgroup identity");
        snprintf(name, sizeof(name), "workspace.%d.%08x", getpid(), nonce);
        if (mkdirat(groups, name, 0700) == 0) break;
        if (errno != EEXIST) fail("create session cgroup");
    }
    int group = directory_at(groups, name);
    int gate[2] = {-1, -1}, relay[2] = {-1, -1};
    int proc_gate[2] = {-1, -1};
    int proc_device = open("/dev/fuse", O_RDWR | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    int host_proc = -1, guest_root = -1;
    pid_t child = -1;
    int status = 1 << 8;
    if (proc_device >= 0) {
        host_proc = open("/proc", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
        if (host_proc < 0 || pipe2(proc_gate, O_CLOEXEC)) {
            close(proc_device);
            proc_device = -1;
        }
    }
    if (faccessat(group, "cgroup.kill", W_OK, 0) || pipe2(gate, O_CLOEXEC) ||
        (options->desktop_path && socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, relay))) {
        perror("prepare session cgroup");
        goto done;
    }
    child = fork();
    if (child == 0) {
        close(gate[1]);
        if (relay[0] >= 0) close(relay[0]);
        if (host_proc >= 0) close(host_proc);
        if (proc_gate[0] >= 0) close(proc_gate[0]);
        launch_guest(container, options, gate[0], relay[1], proc_device, proc_gate[1]);
    }
    close(gate[0]);
    gate[0] = -1;
    if (relay[1] >= 0) close(relay[1]);
    relay[1] = -1;
    if (proc_gate[1] >= 0) close(proc_gate[1]);
    proc_gate[1] = -1;
    if (child >= 0) {
        char pid[24];
        snprintf(pid, sizeof(pid), "%d", child);
        int exited = (int)syscall(SYS_pidfd_open, child, 0);
        if (exited >= 0 && write_control(group, "cgroup.procs", pid) &&
            write(gate[1], "1", 1) == 1) {
            close(gate[1]);
            gate[1] = -1;
            struct pollfd waiters[] = {{exited, POLLIN, 0}, {signaled, POLLIN, 0},
                {options->input_pipe ? -1 : STDIN_FILENO, 0, 0},
                {relay[0], POLLIN, 0}, {-1, POLLIN, 0}, {proc_gate[0], POLLIN, 0}, {-1, POLLIN, 0}};
            char endpoint[208];
            if (options->desktop_path) snprintf(endpoint, sizeof(endpoint), "%s/shm", options->desktop_path);
            for (;;) {
                if (poll(waiters, sizeof(waiters) / sizeof(waiters[0]), -1) < 0) {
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
                if (waiters[4].revents & POLLIN) (void)shm_handle(waiters[4].fd, endpoint, options->app_uid, options->uid);
                if (waiters[4].revents & (POLLHUP | POLLERR | POLLNVAL)) break;
                if (waiters[5].revents) {
                    char ready;
                    if (read(waiters[5].fd, &ready, 1) == 1) {
                        char root_path[sizeof(name)];
                        snprintf(root_path, sizeof(root_path), "%d/root", child);
                        guest_root = openat(host_proc, root_path, O_PATH | O_DIRECTORY | O_CLOEXEC);
                        waiters[6].fd = proc_device;
                    }
                    close(waiters[5].fd);
                    proc_gate[0] = waiters[5].fd = -1;
                }
                if (waiters[6].revents & POLLIN)
                    serve_proc_view(proc_device, host_proc, group, name, options->rootfs, guest_root);
                if (waiters[6].revents & (POLLHUP | POLLERR | POLLNVAL)) waiters[6].fd = -1;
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
        if (proc_gate[i] >= 0) close(proc_gate[i]);
    }
    if (proc_device >= 0) close(proc_device);
    if (host_proc >= 0) close(host_proc);
    if (guest_root >= 0) close(guest_root);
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
    require(!strcmp(package, WORKSPACE_PACKAGE_ID), "Unexpected application package");
    const char *id = argv[2];
    const bool removal = argc == 5 && !strcmp(argv[4], "--erase-managed-rootfs");
    const char *logical_id = removal && !strncmp(id, ".removed-", 9) ? id + 9 : id;
    size_t len = strlen(logical_id);
    require(len > 0 && len <= 48 &&
            strspn(logical_id, "abcdefghijklmnopqrstuvwxyz0123456789-") == len, "Invalid workspace ID");
    char *end;
    long uid = strtol(argv[3], &end, 10);
    require(!*end && uid >= 10000 && uid <= 99999, "Invalid session credentials");
    int first = 4;
    char desktop[192], driver[224], driver_package[224], system[192];
    struct options options = {.uid = (uid_t)uid, .gid = (gid_t)uid, .app_uid = (uid_t)uid,
        .home = "/root", .shell = "/bin/sh"};
    bool inspect = false;
    if (first < argc && !strcmp(argv[first], "--inspect")) {
        ++first;
        inspect = true;
    }
    if (first + 2 < argc && !strcmp(argv[first], "--rootfs")) {
        options.external = true;
        options.rootfs = argv[first + 1];
        options.guest_user = argv[first + 2];
        first += 3;
    } else if (first + 1 < argc && !strcmp(argv[first], "--user")) {
        const char *name = argv[first + 1];
        size_t length = strlen(name);
        require(length > 0 && length <= 32 && strcmp(name, "root") &&
                strspn(name, "abcdefghijklmnopqrstuvwxyz0123456789_-") == length,
                "Invalid managed account name");
        options.guest_user = name;
        first += 2;
    }
    if (first < argc && !strcmp(argv[first], "--probe")) {
        options.probe = true;
        ++first;
    }
    if (first < argc && !strncmp(argv[first], "--desktop=", 10)) {
        const char *leaf = argv[first++] + 10;
        require(!strncmp(leaf, "ww-", 3) && strlen(leaf) > 3 && strlen(leaf) <= 32 &&
            strspn(leaf + 3, "0123456789") == strlen(leaf + 3), "Invalid desktop runtime ID");
        snprintf(desktop, sizeof(desktop), "/data/data/%s/cache/%s", package, leaf);
        options.desktop_path = desktop;
        if (first < argc && !strcmp(argv[first], "--ahb")) {
            options.ahb = true;
            ++first;
        }
        if (first < argc && !strcmp(argv[first], "--mali")) {
            options.mali = true;
            ++first;
        }
        if (first < argc && !strcmp(argv[first], "--dma-heap")) {
            options.dma_heap = DMA_HEAP_REQUIRED;
            ++first;
        }
        if (first < argc && !strcmp(argv[first], "--kgsl")) {
            options.kgsl = true;
            ++first;
        }
        if (first < argc && !strcmp(argv[first], "--host-bridge")) {
            options.devices = true;
            ++first;
        }
        if (first < argc && !strcmp(argv[first], "--session-driver")) {
            ++first;
            int length = snprintf(driver, sizeof(driver), "%s/workspace-driver", desktop);
            require(length > 0 && (size_t)length < sizeof(driver), "Invalid session driver directory");
            options.driver_path = driver;
            if (first < argc && !strncmp(argv[first], "--driver-package=", 17)) {
                const char *digest = argv[first++] + 17;
                require(strlen(digest) == 64 && strspn(digest, "0123456789abcdef") == 64, "Invalid Mesa package ID");
                snprintf(driver_package, sizeof(driver_package), "/data/data/%s/files/mesa/%s", package, digest);
                options.driver_package = driver_package;
            }
        } else if (first < argc && !strncmp(argv[first], "--driver=", 9)) {
            const char *digest = argv[first++] + 9;
            require(strlen(digest) == 64 && strspn(digest, "0123456789abcdef") == 64, "Invalid Mesa package ID");
            snprintf(driver, sizeof(driver), "/data/data/%s/files/mesa/%s", package, digest);
            options.driver_path = driver;
        }
    }
    if (first < argc && !strcmp(argv[first], "--dma-heap")) {
        options.dma_heap = DMA_HEAP_REQUIRED;
        ++first;
    } else if (first < argc && !strcmp(argv[first], "--dma-heap-auto")) {
        options.dma_heap = DMA_HEAP_AUTO;
        ++first;
    }
    if (options.dma_heap != DMA_HEAP_OFF && first < argc && !strcmp(argv[first], "--dma-heap-uncached")) {
        options.uncached_dma_heap = true;
        ++first;
    }
    if (first < argc && !strncmp(argv[first], "--system-state=", 15)) {
        const char *leaf = argv[first++] + 15;
        require(!strncmp(leaf, "ws-system-", 10) && strlen(leaf) > 10 && strlen(leaf) <= 40 &&
            strspn(leaf + 10, "0123456789") == strlen(leaf + 10), "Invalid system state session ID");
        snprintf(system, sizeof(system), "/data/data/%s/cache/%s", package, leaf);
        options.system_path = system;
    }
    int apps = open("/data/data", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (apps < 0) fail("open Android application data");
    int app = directory_at(apps, package);
    struct stat st;
    if (fstat(app, &st)) fail("stat app data");
    require(st.st_uid == (uid_t)uid, "APP UID does not own its storage");
    if (removal) {
        int files = directory_at(app, "files");
        int distros = directory_at(files, "distros");
        int distro = directory_at(distros, id);
        int root = directory_at(distro, "rootfs");
        struct stat directory, tree;
        if (fstat(distro, &directory) || fstat(root, &tree)) fail("stat managed rootfs");
        require(directory.st_uid == (uid_t)uid && (tree.st_uid == (uid_t)uid || tree.st_uid == 0),
                "Retired rootfs must belong to the application");
        close(root);
        erase_managed_tree(distro, "rootfs", directory.st_dev);
        return 0;
    }
    if (options.external) {
        int root = open_external_root(options.rootfs);
        read_identity(root, &options);
        if (first + 1 == argc && !strcmp(argv[first], "--catalog")) {
            close(app);
            close(apps);
            drop_privileges(options.uid, options.gid, false);
            return catalog_files(root);
        }
        if (inspect) {
            printf("WORKSPACE_ROOTFS\t%u\t%u\t%s\n", options.uid, options.gid, options.home);
            print_os_release(root);
            close(root);
            return 0;
        }
        close(root);
    }
    if (first < argc && !strcmp(argv[first], "--admin")) {
        require(!options.probe && !options.desktop_path && !options.system_path,
                "Administrator access is limited to the maintenance shell");
        options.admin = true;
        options.uid = 0;
        options.gid = 0;
        options.guest_user = "root";
        strcpy(options.home, "/root");
        strcpy(options.shell, "/bin/sh");
        ++first;
    }
    if (first < argc && !strcmp(argv[first], "--input-pipe")) {
        require(options.admin && !options.external, "Piped provisioning requires a managed rootfs");
        options.input_pipe = true;
        ++first;
    }
    require(!inspect && first < argc && argv[first][0] == '/', "Missing guest command");
    options.command = argv + first;
    if (options.external) {
        close(app);
        close(apps);
        return supervise(-1, &options);
    }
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
    if (options.guest_user && !options.admin) {
        int root = directory_at(distro, "rootfs");
        read_identity(root, &options);
        close(root);
    }
    const int result = supervise(distro, &options);
    if (options.admin) {
        int root = directory_at(distro, "rootfs");
        struct stat status;
        if (fstat(root, &status)) fail("stat managed rootfs owner");
        if (status.st_uid == 0 && fchown(root, (uid_t)uid, (gid_t)uid))
            fail("restore managed rootfs owner");
        close(root);
    }
    close(distro);
    return result;
}
