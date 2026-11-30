// SPDX-License-Identifier: GPL-2.0-or-later
// This library runs in the Linux guest. Keep its ELF dependencies independent of Bionic.
#include <errno.h>
#include <linux/auxvec.h>
#include <linux/fcntl.h>
#include <linux/limits.h>
#include <stddef.h>
#include <stdarg.h>
#include <stdint.h>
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

// The scoped proc view renders fd targets as ordinary links. Ask the existing
// desktop memory supervisor to re-open a shared memfd with read-only access.
extern int openat(int dir, const char *path, int flags, ...);

static int workspace_open(const char *path, int flags, va_list args)
{
    unsigned int mode = 0;
    if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) mode = va_arg(args, unsigned int);
    int original = openat(AT_FDCWD, path, flags, mode);
    if (original >= 0 || *__errno_location() != ENOENT || (flags & ~O_CLOEXEC) != O_RDONLY) return original;
    static const char prefix[] = "/proc/self/fd/";
    for (size_t i = 0; i < sizeof(prefix) - 1; ++i)
        if (path[i] != prefix[i]) return original;
    const char *number = path + sizeof(prefix) - 1;
    if (*number < '0' || *number > '9') return original;
    unsigned int fd = 0;
    do {
        if (fd > (2147483647U - (unsigned int)(*number - '0')) / 10) return original;
        fd = 10 * fd + (unsigned int)(*number++ - '0');
    } while (*number >= '0' && *number <= '9');
    if (*number) return original;
    const long reopened = syscall(SYS_openat, WORKSPACE_MEMFD_REOPEN_DIRFD, (uintptr_t)fd, flags, 0);
    if (reopened >= 0) return (int)reopened;
    *__errno_location() = ENOENT;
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
