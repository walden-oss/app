// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

static const char store[] = "/.walden-l2s";
static const char link_prefix[] = "/.walden-l2s/.l2s.";

static int directory_path(const struct guest *guest, char path[PATH_MAX])
{
    int size = snprintf(path, PATH_MAX, "%s%s", guest->root, store);
    return size < 0 || size >= PATH_MAX ? -ENAMETOOLONG : 0;
}

static int split_count(const char *leaf)
{
    if (strncmp(leaf, ".l2s.", 5) || strchr(leaf, '/')) return 0;
    const char *dot = strrchr(leaf, '.');
    if (dot - leaf < 9) return 0;
    for (int i = 1; i <= 4; ++i)
        if (!isdigit((unsigned char)dot[-i])) return 0;
    size_t length = strlen(dot + 1);
    if (length < 4 || length > 9 || strspn(dot + 1, "0123456789") != length) return 0;
    return atoi(dot + 1);
}

unsigned int guest_portable_count(const struct guest *guest, const char *path)
{
    size_t root = strlen(guest->root);
    if (strncmp(path, guest->root, root) || strncmp(path + root, link_prefix, sizeof(link_prefix) - 1)) return 0;
    return (unsigned int)split_count(path + root + sizeof(store));
}

static int read_name(int fd, const char *path, char value[PATH_MAX])
{
    ssize_t size = readlinkat(fd, path, value, PATH_MAX);
    if (size < 0) return -errno;
    if (size == PATH_MAX) return -ENAMETOOLONG;
    value[size] = 0;
    return 0;
}

static int backing(int fd, const char *name, char final[PATH_MAX])
{
    int status = read_name(fd, name, final);
    if (status < 0) return status;
    size_t length = strlen(name);
    if (!split_count(final) || strncmp(name, final, length) || final[length] != '.') return -EINVAL;
    struct stat info;
    if (fstatat(fd, final, &info, AT_SYMLINK_NOFOLLOW) < 0) return -errno;
    return S_ISREG(info.st_mode) ? 0 : -EINVAL;
}

static const char *intermediate(const char *content)
{
    const char *leaf = content + sizeof(store);
    if (strncmp(content, link_prefix, sizeof(link_prefix) - 1) || !leaf[5] || strchr(leaf, '/'))
        return NULL;
    return leaf;
}

bool guest_portable_backing(const struct guest *guest, const char *path, char resolved[PATH_MAX])
{
    char name[PATH_MAX], directory[PATH_MAX], final[PATH_MAX];
    if (read_name(AT_FDCWD, path, name) < 0 || directory_path(guest, directory) < 0) return false;
    const char *leaf = intermediate(name);
    if (leaf == NULL) return false;
    int fd = open(directory, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return false;
    int result = backing(fd, leaf, final);
    close(fd);
    if (result < 0) return false;
    int size = snprintf(resolved, PATH_MAX, "%s/%s", directory, final);
    return size >= 0 && size < PATH_MAX;
}

static int update_count(int directory, const char *leaf, const char *previous, int count)
{
    char target[NAME_MAX + 1], next[NAME_MAX + 1];
    int size = snprintf(target, sizeof(target), "%s.%04d", leaf, count);
    if (size < 0 || size >= (int)sizeof(target)) return -ENAMETOOLONG;
    size = snprintf(next, sizeof(next), "%s.next", leaf);
    if (size < 0 || size >= (int)sizeof(next)) return -ENAMETOOLONG;
    if (symlinkat(target, directory, next) < 0) return -errno;
    int status = 0;
    if (renameat(directory, previous, directory, target) < 0)
        status = -errno;
    else if (renameat(directory, next, directory, leaf) < 0) {
        status = -errno;
        (void)renameat(directory, target, directory, previous);
    }
    if (status < 0) (void)unlinkat(directory, next, 0);
    return status;
}

static int create_link(int directory, const char *physical, const char *source, const char *destination)
{
    char logical[PATH_MAX], final[PATH_MAX];
    if (read_name(AT_FDCWD, source, logical) == 0) {
        const char *leaf = intermediate(logical);
        if (leaf == NULL) return -EINVAL;
        int status = backing(directory, leaf, final);
        if (status < 0) return status;
        unsigned int count = split_count(final);
        if (count >= 999999999) return -EMLINK;
        if (symlink(logical, destination) < 0) return -errno;
        status = update_count(directory, leaf, final, (int)count + 1);
        if (status < 0) (void)unlink(destination);
        return status;
    }
    struct stat info;
    if (lstat(source, &info) < 0) return -errno;
    if (!S_ISREG(info.st_mode)) return -EINVAL;
    char reserved[PATH_MAX];
    int size = snprintf(reserved, sizeof(reserved), "%s/.l2s.archiveXXXXXX0001", physical);
    if (size < 0 || size >= (int)sizeof(reserved)) return -ENAMETOOLONG;
    int token = mkstemps(reserved, 4);
    if (token < 0) return -errno;
    close(token);
    const char *leaf = strrchr(reserved, '/') + 1;
    snprintf(final, sizeof(final), "%s.0002", leaf);
    snprintf(logical, sizeof(logical), "%s/%s", store, leaf);
    int status = 0;
    if (renameat(AT_FDCWD, source, directory, final) < 0) {
        status = -errno;
        (void)unlinkat(directory, leaf, 0);
        return status;
    }
    if (unlinkat(directory, leaf, 0) < 0 || symlinkat(final, directory, leaf) < 0 ||
        symlink(logical, source) < 0) {
        status = -errno;
    } else if (symlink(logical, destination) < 0) {
        status = -errno;
        (void)unlink(source);
    }
    if (status < 0 && renameat(directory, final, AT_FDCWD, source) == 0)
        (void)unlinkat(directory, leaf, 0);
    return status;
}

int guest_portable_create(const struct guest *guest, const char *source, const char *destination)
{
    char path[PATH_MAX];
    int status = directory_path(guest, path);
    if (status < 0) return status;
    if (mkdir(path, 0700) < 0 && errno != EEXIST) return -errno;
    int dir = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (dir < 0) return -errno;
    if (flock(dir, LOCK_EX) < 0) status = -errno;
    else status = create_link(dir, path, source, destination);
    close(dir);
    return status;
}

void guest_portable_removed(const struct guest *guest, const char *path)
{
    const char *name = strrchr(path, '/');
    if (!name || !guest_portable_count(guest, path)) return;
    ++name;
    size_t length = (size_t)(strrchr(name, '.') - name);
    if (length > NAME_MAX) return;
    char leaf[NAME_MAX + 1], directory[PATH_MAX], final[PATH_MAX];
    memcpy(leaf, name, length);
    leaf[length] = 0;
    if (directory_path(guest, directory) < 0) return;
    int fd = open(directory, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return;
    if (flock(fd, LOCK_EX) == 0 && backing(fd, leaf, final) == 0) {
        int count = split_count(final);
        if (count > 1) (void)update_count(fd, leaf, final, count - 1);
    }
    close(fd);
}
