// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <fcntl.h>
#include <limits.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

static const char guest_store[] = "/.walden-l2s/";

static const char *store(void)
{
    const char *path = getenv("PROOT_L2S_DIR");
    if (path == NULL) return NULL;
    size_t length = strlen(path);
    size_t tail = sizeof(guest_store) - 2;
    return length > tail && memcmp(path + length - tail, guest_store, tail) == 0 ? path : NULL;
}

static bool entry(const char *value, size_t length)
{
    return length > 5 && !memcmp(value, ".l2s.", 5) && memchr(value, '/', length) == NULL;
}

static bool store_descriptor(const char *directory, int fd)
{
    struct stat pinned, expected;
    return fd >= 0 && fstat(fd, &pinned) == 0 && lstat(directory, &expected) == 0 &&
           S_ISDIR(expected.st_mode) && pinned.st_dev == expected.st_dev && pinned.st_ino == expected.st_ino;
}

int symlinkat(const char *target, int fd, const char *path)
{
    const char *directory = store();
    if (directory == NULL) return (int)syscall(SYS_symlinkat, target, fd, path);
    size_t length = strlen(directory);
    if (strncmp(target, directory, length) != 0 || target[length] != '/' ||
        !entry(target + length + 1, strlen(target + length + 1)))
        return (int)syscall(SYS_symlinkat, target, fd, path);
    const char *leaf = target + length + 1;
    if (store_descriptor(directory, fd))
        return (int)syscall(SYS_symlinkat, leaf, fd, path);
    char guest[PATH_MAX];
    size_t leaf_length = strlen(leaf) + 1;
    if (sizeof(guest_store) - 1 + leaf_length > sizeof(guest))
        return (int)syscall(SYS_symlinkat, target, fd, path);
    memcpy(guest, guest_store, sizeof(guest_store) - 1);
    memcpy(guest + sizeof(guest_store) - 1, leaf, leaf_length);
    return (int)syscall(SYS_symlinkat, guest, fd, path);
}

int symlink(const char *target, const char *path)
{
    return symlinkat(target, AT_FDCWD, path);
}

ssize_t readlinkat(int fd, const char *path, char *value, size_t capacity)
{
    ssize_t length = syscall(SYS_readlinkat, fd, path, value, capacity);
    if (length <= 0 || (size_t)length >= capacity) return length;
    const char *directory = store();
    if (directory == NULL) return length;
    size_t prefix = sizeof(guest_store) - 1;
    size_t offset;
    if ((size_t)length > prefix && !memcmp(value, guest_store, prefix))
        offset = prefix;
    else if (entry(value, (size_t)length) && store_descriptor(directory, fd))
        offset = 0;
    else return length;
    size_t leaf_length = (size_t)length - offset;
    if (!entry(value + offset, leaf_length)) return length;
    size_t directory_length = strlen(directory);
    if (directory_length + 1 + leaf_length > capacity) return length;
    memmove(value + directory_length + 1, value + offset, leaf_length);
    memcpy(value, directory, directory_length);
    value[directory_length] = '/';
    return (ssize_t)(directory_length + 1 + leaf_length);
}

ssize_t readlink(const char *path, char *value, size_t capacity)
{
    return readlinkat(AT_FDCWD, path, value, capacity);
}
