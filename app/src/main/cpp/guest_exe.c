// SPDX-License-Identifier: GPL-2.0-or-later
// This library runs in the Linux guest. Keep its ELF dependencies independent of Bionic.
#include <errno.h>
#include <linux/auxvec.h>
#include <linux/fcntl.h>
#include <linux/limits.h>
#include <linux/magic.h>
#include <limits.h>
#include <stddef.h>
#include <stdarg.h>
#include <stdint.h>
#include <string.h>
#include <sys/statfs.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include "shm_bridge.h"

extern unsigned long getauxval(unsigned long type);
extern char *realpath(const char *path, char *resolved);
extern long syscall(long number, ...);
extern int *__errno_location(void);

static int own_executable(const char *path)
{
    static const char name[] = "/proc/self/exe";
    for (size_t i = 0; i < sizeof(name); ++i) {
        if (path[i] != name[i]) return 0;
    }
    return 1;
}

ssize_t readlinkat(int directory, const char *path, char *buffer, size_t capacity)
{
    const ssize_t count = syscall(SYS_readlinkat, directory, path, buffer, capacity);
    // Keep the real kernel result when procfs is present and for all unrelated paths.
    if (count >= 0 || *__errno_location() != ENOENT ||
        !capacity || !path || !buffer || !own_executable(path)) return count;
    const char *entry = (const char *)(uintptr_t)getauxval(AT_EXECFN);
    char executable[PATH_MAX];
    if (!entry || entry[0] != '/' || !realpath(entry, executable)) return count;
    size_t copied = 0;
    while (copied < capacity && executable[copied]) {
        buffer[copied] = executable[copied];
        ++copied;
    }
    return (ssize_t)copied;
}

ssize_t readlink(const char *path, char *buffer, size_t capacity)
{
    return readlinkat(AT_FDCWD, path, buffer, capacity);
}

extern int openat(int dir, const char *path, int flags, ...);

static int own_descriptor(const char *path)
{
    static const char proc[] = "/proc/self/fd/", dev[] = "/dev/fd/";
    if (!strncmp(path, proc, sizeof(proc) - 1)) path += sizeof(proc) - 1;
    else if (!strncmp(path, dev, sizeof(dev) - 1)) path += sizeof(dev) - 1;
    else return -1;
    if (*path < '0' || *path > '9') return -1;
    int fd = 0;
    do {
        const int digit = *path++ - '0';
        if (fd > (INT_MAX - digit) / 10) return -1;
        fd = fd * 10 + digit;
    } while (*path >= '0' && *path <= '9');
    return *path ? -1 : fd;
}

static int workspace_open(const char *path, int flags, va_list args)
{
    unsigned int mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) mode = va_arg(args, unsigned int);
    int original = openat(AT_FDCWD, path, flags, mode);
    if (original >= 0) return original;
    const int error = *__errno_location();
    if (error != ENOENT && error != EROFS) return original;
    const int fd = own_descriptor(path);
    if (fd < 0) return original;
    struct statfs fs;
    if (!(flags & ~(O_ACCMODE | O_CLOEXEC | O_CREAT | O_TRUNC | O_LARGEFILE)) &&
        !syscall(SYS_fstatfs, fd, &fs) && fs.f_type == PIPEFS_MAGIC) {
        const int status = syscall(SYS_fcntl, fd, F_GETFL, 0);
        if (status >= 0 && (status & (O_ACCMODE | O_NONBLOCK | O_APPEND | O_DIRECT)) == (flags & O_ACCMODE))
            return syscall(SYS_fcntl, fd, flags & O_CLOEXEC ? F_DUPFD_CLOEXEC : F_DUPFD, 0);
    } else if (error == ENOENT && (flags & ~O_CLOEXEC) == O_RDONLY) {
        const long reopened = syscall(SYS_openat, WORKSPACE_MEMFD_REOPEN_DIRFD, (uintptr_t)fd, flags, 0);
        if (reopened >= 0) return (int)reopened;
    }
    *__errno_location() = error;
    return original;
}

int open(const char *path, int flags, ...)
{
    va_list args;
    va_start(args, flags);
    int result = workspace_open(path, flags, args);
    va_end(args);
    return result;
}

int open64(const char *path, int flags, ...)
{
    va_list args;
    va_start(args, flags);
    int result = workspace_open(path, flags, args);
    va_end(args);
    return result;
}
