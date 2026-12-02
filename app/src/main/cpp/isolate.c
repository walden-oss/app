// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <linux/audit.h>
#include <linux/capability.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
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
#include <sys/vfs.h>
#include <sys/wait.h>
#include <unistd.h>
#include "shm_bridge.h"
#include "proc_view.h"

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

static void mount_guest_pty(int device)
{
    if (mkdirat(device, "pts", 0755)) fail("create guest PTY directory");
    int target = directory_at(device, "pts");
    char to[48];
    fd_path(target, &to);
    if (mount("devpts", to, "devpts", MS_NOSUID | MS_NOEXEC,
            "newinstance,ptmxmode=0666,mode=0600")) fail("mount private devpts");
    close(target);
    if (symlinkat("pts/ptmx", device, "ptmx")) fail("create guest PTY multiplexer");
}

enum dma_heap_access { DMA_HEAP_OFF, DMA_HEAP_AUTO, DMA_HEAP_REQUIRED };

static void bind_dma_heaps(int host_dev, int device, enum dma_heap_access access, bool uncached)
{
    int source = openat(host_dev, "dma_heap", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    struct stat st;
    if (access == DMA_HEAP_AUTO &&
        (source < 0 || fstatat(source, "system", &st, AT_SYMLINK_NOFOLLOW))) {
        if (errno != ENOENT) fail("check /dev/dma_heap/system");
        if (uncached) fail("/dev/dma_heap/system is required by the uncached heap setting");
        if (source >= 0) close(source);
        fputs("Walden: /dev/dma_heap/system is unavailable; skipping automatic DMA heap\n", stderr);
        return;
    }
    if (source < 0) fail("open /dev/dma_heap");
    if (mkdirat(device, "dma_heap", 0755)) fail("create DMA heap directory");
    int target = directory_at(device, "dma_heap");
    bind_character(source, target, "system");
    if (uncached) bind_character(source, target, "system-uncached");
    close(target);
    close(source);
}

static void build_device_directory(int root, bool mali, bool kgsl, enum dma_heap_access dma_heap, bool uncached)
{
    tmp_mount(root, "dev", MS_NOSUID | MS_NOEXEC, "mode=0755,size=1m");
    int device = directory_at(root, "dev");
    struct statfs fs;
    if (fstatfs(device, &fs)) fail("check device mount");
    require(fs.f_type == 0x01021994, "Device targets must be on the private tmpfs");
    mount_guest_pty(device);
    if (symlinkat("/proc/self/fd", device, "fd") ||
        symlinkat("/proc/self/fd/0", device, "stdin") ||
        symlinkat("/proc/self/fd/1", device, "stdout") ||
        symlinkat("/proc/self/fd/2", device, "stderr"))
        fail("create guest descriptor links");
    if (mkdirat(device, "shm", 01777)) fail("create guest shared memory directory");
    tmp_mount(device, "shm", MS_NOSUID | MS_NODEV | MS_NOEXEC, "mode=1777,size=256m");
    static const char *const names[] = {"null", "zero", "full", "random", "urandom", "tty"};
    int host_dev = open("/dev", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (host_dev < 0) fail("open host device directory");
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); ++i)
        bind_character(host_dev, device, names[i]);
    if (mali) bind_character(host_dev, device, "mali0");
    if (kgsl) bind_character(host_dev, device, "kgsl-3d0");
    if (dma_heap != DMA_HEAP_OFF) bind_dma_heaps(host_dev, device, dma_heap, uncached);
    close(host_dev);
    close(device);
}

static void drop_privileges(uid_t uid, gid_t gid, bool admin)
{
    const gid_t inet = 3003;
    const unsigned int package_caps = (1U << CAP_CHOWN) | (1U << CAP_DAC_OVERRIDE) |
        (1U << CAP_FOWNER) | (1U << CAP_FSETID) | (1U << CAP_SETUID) | (1U << CAP_SETGID);
    const unsigned int kept = admin ? package_caps : 0;
    if (setgroups(1, &inet)) fail("set Android network group");
    for (int cap = 0; ; ++cap) {
        int value = prctl(PR_CAPBSET_READ, cap, 0, 0, 0);
        if (value < 0 && errno == EINVAL) break;
        if (value < 0 || (value && !(cap < 32 && (kept & (1U << cap))) &&
            prctl(PR_CAPBSET_DROP, cap, 0, 0, 0))) fail("drop capability");
    }
    struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
    struct __user_cap_data_struct permitted[2] = {{kept, kept, 0}, {0}};
    if (setresgid(gid, gid, gid) || setresuid(uid, uid, uid) ||
        syscall(SYS_capset, &header, permitted) ||
        prctl(PR_CAP_AMBIENT, PR_CAP_AMBIENT_CLEAR_ALL, 0, 0, 0) ||
        prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) fail("seal session credentials");
}

static void confine_admin(void)
{
    // Landlock ABI 6 scopes abstract Unix sockets and signals to this session.
    const struct { uint64_t filesystem, network, scoped; } rules = {0, 0, 3};
    int ruleset = syscall(SYS_landlock_create_ruleset, &rules, sizeof(rules), 0);
    if (ruleset < 0 || syscall(SYS_landlock_restrict_self, ruleset, 0) || close(ruleset))
        fail("isolate administrator IPC with Landlock");

#define DENY(name) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_##name, 0, 1), \
                   BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM)
    const struct sock_filter instructions[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, arch)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_KILL_PROCESS),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        DENY(mount), DENY(umount2), DENY(pivot_root), DENY(chroot), DENY(setns), DENY(unshare),
        DENY(open_tree), DENY(move_mount), DENY(fsopen), DENY(fsconfig), DENY(fsmount),
        DENY(fspick), DENY(mount_setattr), DENY(mknodat),
        DENY(open_by_handle_at), DENY(name_to_handle_at), DENY(ptrace),
        DENY(process_vm_readv), DENY(process_vm_writev), DENY(pidfd_getfd), DENY(pidfd_open),
        DENY(bpf), DENY(perf_event_open), DENY(io_uring_setup), DENY(kexec_load), DENY(kexec_file_load),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_clone3, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | ENOSYS),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_clone, 0, 3),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, args[0])),
        BPF_JUMP(BPF_JMP | BPF_JSET | BPF_K, CLONE_NEWUSER | CLONE_NEWNS | CLONE_NEWNET |
            CLONE_NEWPID | CLONE_NEWIPC | CLONE_NEWUTS | CLONE_NEWCGROUP, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
#undef DENY
    const struct sock_fprog program = {
        .len = sizeof(instructions) / sizeof(instructions[0]),
        .filter = (struct sock_filter *)instructions,
    };
    if (syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, 0, &program)) fail("restrict administrator syscalls");
}

struct options {
    bool probe;
    const char *rootfs;
    const char *desktop_path;
    const char *driver_path;
    const char *driver_package;
    const char *system_path;
    const char *guest_user;
    char home[PATH_MAX];
    char shell[PATH_MAX];
    uid_t app_uid, uid;
    gid_t gid;
    bool external;
    bool mali;
    bool kgsl;
    enum dma_heap_access dma_heap;
    bool uncached_dma_heap;
    bool ahb;
    bool devices;
    bool admin;
    bool input_pipe;
    char **command;
};

static int open_external_root(const char *path)
{
    static const char prefix[] = "/data/local/";
    require(!strncmp(path, prefix, sizeof(prefix) - 1) && strlen(path) < PATH_MAX,
            "Existing rootfs must be within /data/local");
    int current = open("/data/local", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (current < 0) fail("open Android data directory");
    struct stat base, entry;
    if (fstat(current, &base)) fail("stat Android data directory");
    char *parts = strdup(path + sizeof(prefix) - 1);
    if (!parts) fail("copy rootfs path");
    char *remaining = parts;
    char *part;
    while ((part = strsep(&remaining, "/"))) {
        require(*part && strcmp(part, ".") && strcmp(part, ".."), "Invalid rootfs path component");
        int next = directory_at(current, part);
        close(current);
        current = next;
        if (fstat(current, &entry)) fail("stat rootfs directory");
        require(entry.st_dev == base.st_dev, "Rootfs path crosses an Android filesystem");
    }
    free(parts);
    if (fstat(current, &entry)) fail("stat existing rootfs");
    require(entry.st_uid == 0 && !(entry.st_mode & 0022),
            "Existing rootfs must have a root-owned top-level directory");
    return current;
}

static unsigned long guest_id(const char *field, uid_t app_uid)
{
    char *end;
    unsigned long value = strtoul(field, &end, 10);
    require(end != field && !*end && (value == app_uid || (value >= 5000 && value <= 5999)),
            "External guest UID and GID must use the application UID or Android OEM guest IDs 5000–5999");
    return value;
}

static void read_identity(int root, struct options *options)
{
    int etc = directory_at(root, "etc");
    int fd = openat(etc, "passwd", O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    close(etc);
    struct stat st;
    if (fd < 0 || fstat(fd, &st)) fail("read guest passwd");
    require(S_ISREG(st.st_mode) && st.st_size <= 65536, "Invalid guest passwd");
    FILE *table = fdopen(fd, "r");
    if (!table) fail("open guest passwd");
    char *line = NULL;
    size_t capacity = 0;
    bool found = false;
    while (getline(&line, &capacity, table) >= 0) {
        char *cursor = line;
        char *name = strsep(&cursor, ":");
        if (!name || strcmp(name, options->guest_user)) continue;
        (void)strsep(&cursor, ":");
        char *uid = strsep(&cursor, ":");
        char *gid = strsep(&cursor, ":");
        (void)strsep(&cursor, ":");
        char *home = strsep(&cursor, ":");
        require(uid && gid && home && home[0] == '/' && strlen(home) < sizeof(options->home) &&
                !strpbrk(home, "\t\r\n"), "Invalid guest account entry");
        if (!options->external) {
            char application_uid[24];
            snprintf(application_uid, sizeof(application_uid), "%u", options->app_uid);
            require(!strcmp(uid, application_uid) && !strcmp(gid, application_uid),
                    "Managed chroot accounts must use the Walden application UID and GID");
        }
        options->uid = (uid_t)guest_id(uid, options->app_uid);
        options->gid = (gid_t)guest_id(gid, options->app_uid);
        strcpy(options->home, home);
        if (cursor) {
            cursor[strcspn(cursor, "\r\n")] = '\0';
            if (cursor[0] == '/' && strlen(cursor) < sizeof(options->shell) && !strchr(cursor, ':'))
                strcpy(options->shell, cursor);
        }
        found = true;
        break;
    }
    free(line);
    fclose(table);
    require(found, "Guest user was not found in /etc/passwd");
}

static void print_os_release(int root)
{
    int etc = openat(root, "etc", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    int fd = etc >= 0 ? openat(etc, "os-release", O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK) : -1;
    if (etc >= 0) close(etc);
    if (fd < 0) {
        int usr = openat(root, "usr", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
        int lib = usr >= 0 ? openat(usr, "lib", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW) : -1;
        if (lib >= 0) fd = openat(lib, "os-release", O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (lib >= 0) close(lib);
        if (usr >= 0) close(usr);
    }
    if (fd < 0) return;
    struct stat metadata;
    unsigned char data[8192];
    ssize_t size = fstat(fd, &metadata) == 0 && S_ISREG(metadata.st_mode) ? read(fd, data, sizeof(data)) : -1;
    close(fd);
    if (size <= 0 || size == (ssize_t)sizeof(data)) return;
    fputs("WORKSPACE_OS_RELEASE\t", stdout);
    for (ssize_t i = 0; i < size; ++i) printf("%02x", (unsigned int)data[i]);
    fputc('\n', stdout);
}

enum bind_source { read_only_file, executable_file, unix_socket };

static void bind_file(int source_dir, int target_dir, const char *name, uid_t owner, enum bind_source type)
{
    int source = openat(source_dir, name, O_PATH | O_NOFOLLOW | O_CLOEXEC);
    struct stat st;
    if (source < 0 || fstat(source, &st)) fail(name);
    require(st.st_uid == owner && (type == unix_socket ? S_ISSOCK(st.st_mode) : S_ISREG(st.st_mode)),
            "Unexpected bind mount source");
    int target = openat(target_dir, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (target < 0) fail(name);
    char from[48], to[48];
    fd_path(source, &from);
    fd_path(target, &to);
    if (mount(from, to, NULL, MS_BIND, NULL)) fail(name);
    close(target);
    if (type != unix_socket) {
        target = openat(target_dir, name, O_PATH | O_NOFOLLOW | O_CLOEXEC);
        if (target < 0) fail(name);
        fd_path(target, &to);
        unsigned long flags = MS_BIND | MS_REMOUNT | MS_RDONLY | MS_NODEV | MS_NOSUID;
        if (type == read_only_file) flags |= MS_NOEXEC;
        if (mount(NULL, to, NULL, flags, NULL))
            fail("restrict guest bind mount");
        close(target);
    }
    close(source);
}

static void expose_system_metadata(int root)
{
    tmp_mount(root, "proc", MS_NOSUID | MS_NODEV | MS_NOEXEC, "mode=0555,size=64k");
    int source = open("/proc", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (source < 0) fail("open proc metadata");
    int target = directory_at(root, "proc");
    static const char *const files[] = {"cpuinfo", "meminfo", "stat", "loadavg", "uptime"};
    for (size_t index = 0; index < sizeof(files) / sizeof(files[0]); ++index)
        bind_file(source, target, files[index], 0, read_only_file);
    close(target);
    close(source);
}

static void build_sys_view(int root)
{
    struct stat st;
    if (fstatat(root, "sys", &st, AT_SYMLINK_NOFOLLOW) || !S_ISDIR(st.st_mode)) return;
    tmp_mount(root, "sys", MS_NOSUID | MS_NODEV | MS_NOEXEC, "mode=0555,size=64k");
    int sys = directory_at(root, "sys");
    if (mkdirat(sys, "dev", 0555) || mkdirat(sys, "class", 0555) ||
        mkdirat(sys, "dev/block", 0555) || mkdirat(sys, "class/block", 0555))
        fail("create guest sysfs view");
    char to[48];
    fd_path(sys, &to);
    if (mount(NULL, to, NULL, MS_REMOUNT | MS_RDONLY | MS_NOSUID | MS_NODEV | MS_NOEXEC, NULL))
        fail("seal guest sysfs view");
    close(sys);
}

static void mount_session_directory(int root, const char *path, const char *leaf, uid_t owner, bool executable)
{
    int source = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    struct stat metadata;
    if (source < 0 || fstat(source, &metadata)) fail(leaf);
    require(metadata.st_uid == owner && !(metadata.st_mode & 0022), "Unexpected session directory owner");
    int tmp = directory_at(root, "tmp");
    if (mkdirat(tmp, leaf, 0755)) fail(leaf);
    int target = directory_at(tmp, leaf);
    char from[48], to[48];
    fd_path(source, &from);
    fd_path(target, &to);
    if (mount(from, to, NULL, MS_BIND, NULL)) fail(leaf);
    close(target);
    target = directory_at(tmp, leaf);
    fd_path(target, &to);
    unsigned long flags = MS_BIND | MS_REMOUNT | MS_RDONLY | MS_NOSUID | MS_NODEV;
    if (!executable) flags |= MS_NOEXEC;
    if (mount(NULL, to, NULL, flags, NULL)) fail(leaf);
    close(target);
    close(tmp);
    close(source);
}

static void mount_system_bus(int root, const struct options *options)
{
    mount_session_directory(root, options->system_path, "workspace-system", options->app_uid, false);
    int run = directory_at(root, "run");
    if (mkdirat(run, "dbus", 0700)) fail("create system bus runtime");
    int bus = directory_at(run, "dbus");
    if (fchown(bus, options->uid, options->gid)) fail("set system bus runtime owner");
    close(bus);
    close(run);
}

static void mount_guest_compatibility(int root)
{
    char binary[PATH_MAX];
    ssize_t size = readlink("/proc/self/exe", binary, sizeof(binary) - 1);
    if (size <= 0 || size >= (ssize_t)sizeof(binary) - 1) fail("resolve launcher directory");
    binary[size] = '\0';
    char *leaf = strrchr(binary, '/');
    require(leaf != NULL, "Missing launcher directory");
    *leaf = '\0';
    int source = open(binary, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (source < 0) fail("open launcher directory");
    int target = directory_at(root, "tmp");
    struct stat installed;
    if (fstat(source, &installed)) fail("check launcher directory");
    require((installed.st_uid == 0 || installed.st_uid == 1000) && !(installed.st_mode & 0022),
            "Launcher directory must be Android-managed");
    bind_file(source, target, "libwalden_guest_exe.so", installed.st_uid, executable_file);
    close(target);
    close(source);
}

static void desktop_mount(int root, const struct options *options)
{
    int source = open(options->desktop_path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    struct stat st;
    if (source < 0 || fstat(source, &st)) fail("open desktop runtime");
    require(st.st_uid == options->app_uid && (st.st_mode & 077) == 0, "Desktop runtime must be private to the application");
    int tmp = directory_at(root, "tmp");
    if (mkdirat(tmp, ".X11-unix", 01777)) fail("create X11 socket directory");
    int x11 = directory_at(tmp, ".X11-unix");
    if (fchmod(x11, 01777)) fail("set X11 socket directory mode");
    close(x11);
    close(tmp);
    int run = directory_at(root, "run");
    if (mkdirat(run, "user", 0755)) fail("create user runtime directory");
    int users = directory_at(run, "user");
    close(run);
    char uid[24];
    snprintf(uid, sizeof(uid), "%u", options->uid);
    if (mkdirat(users, uid, 0700)) fail("create desktop runtime");
    int runtime = directory_at(users, uid);
    close(users);
    bind_file(source, runtime, options->ahb ? "piperella-wayland-0" : "wayland-0", options->app_uid, unix_socket);
    if (options->ahb) bind_file(source, runtime, "ahb", options->app_uid, unix_socket);
    if (fchown(runtime, options->uid, options->gid)) fail("set guest runtime owner");
    close(runtime);
    close(source);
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
        if (scoped_proc && write(proc_ready, "1", 1) != 1) fail("activate session proc view");
    }
    if (proc_ready >= 0) close(proc_ready);
    if (proc_device >= 0) close(proc_device);
    if (!scoped_proc) {
        fputs("\036WALDEN:CHROOT_PROC_FALLBACK\037", stderr);
        expose_system_metadata(root);
    }
    if (syscall(SYS_pivot_root, ".", ".") ||
        umount2(".", MNT_DETACH) || chdir("/")) fail("detach Android root");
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
    int host_proc = -1;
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
                    if (read(waiters[5].fd, &ready, 1) == 1) waiters[6].fd = proc_device;
                    close(waiters[5].fd);
                    proc_gate[0] = waiters[5].fd = -1;
                }
                if (waiters[6].revents & POLLIN)
                    serve_proc_view(proc_device, host_proc, group, name, options->rootfs);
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
    close(group);
    unlinkat(groups, name, AT_REMOVEDIR);
    close(groups);
    close(signaled);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

/* Remove only the managed rootfs tree. Never follow links or enter other filesystems. */
static void erase_managed_tree(int parent, const char *name, dev_t filesystem)
{
    int directory = directory_at(parent, name);
    struct stat status;
    if (fstat(directory, &status)) fail("stat retired directory");
    require(status.st_dev == filesystem, "Retired directory crossed a filesystem");
    DIR *entries = fdopendir(directory);
    if (!entries) fail("read retired directory");
    for (;;) {
        errno = 0;
        struct dirent *entry = readdir(entries);
        if (!entry) {
            if (errno) fail("list retired directory");
            break;
        }
        if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, "..")) continue;
        if (fstatat(directory, entry->d_name, &status, AT_SYMLINK_NOFOLLOW)) {
            if (errno == ENOENT) continue;
            fail("stat retired entry");
        }
        if (S_ISDIR(status.st_mode)) erase_managed_tree(directory, entry->d_name, filesystem);
        else if (unlinkat(directory, entry->d_name, 0) && errno != ENOENT) fail("unlink retired file");
    }
    if (closedir(entries)) fail("close retired directory");
    if (unlinkat(parent, name, AT_REMOVEDIR) && errno != ENOENT) fail("unlink retired directory");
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
