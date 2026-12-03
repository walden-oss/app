// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "isolate_internal.h"
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/vfs.h>
#include <unistd.h>

void tmp_mount(int root, const char *name, unsigned long flags, const char *options)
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

void build_device_directory(int root, bool mali, bool kgsl, enum dma_heap_access dma_heap, bool uncached)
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

void expose_system_metadata(int root)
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

void build_sys_view(int root)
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

void mount_session_directory(int root, const char *path, const char *leaf, uid_t owner, bool executable)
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

void mount_system_bus(int root, const struct options *options)
{
    mount_session_directory(root, options->system_path, "workspace-system", options->app_uid, false);
    int run = directory_at(root, "run");
    if (mkdirat(run, "dbus", 0700)) fail("create system bus runtime");
    int bus = directory_at(run, "dbus");
    if (fchown(bus, options->uid, options->gid)) fail("set system bus runtime owner");
    close(bus);
    close(run);
}

void mount_guest_compatibility(int root)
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

void desktop_mount(int root, const struct options *options)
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
    int marker = openat(source, "output-namespace", O_WRONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (marker >= 0) {
        struct stat file;
        if (!fstat(marker, &file) && S_ISREG(file.st_mode) && file.st_uid == options->app_uid && file.st_nlink == 1)
            (void)dprintf(marker, "%d\n", getpid());
        close(marker);
    }
    close(runtime);
    close(source);
}
