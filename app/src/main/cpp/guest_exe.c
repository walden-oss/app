// SPDX-License-Identifier: GPL-2.0-or-later
// This library runs in the Linux guest. Keep its ELF dependencies independent of Bionic.
#include <errno.h>
#include <linux/auxvec.h>
#include <linux/fcntl.h>
#include <linux/limits.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/syscall.h>
#include <sys/types.h>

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
