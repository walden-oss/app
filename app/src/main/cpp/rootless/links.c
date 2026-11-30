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
#include <linux/fs.h>
#include <sys/syscall.h>
#include <sys/stat.h>
#include <unistd.h>

#define LINK_DIR "/.walden-links"

static bool inside_root(const struct guest *guest, const char *path)
{
    size_t size = strlen(guest->root);
    return !strncmp(path, guest->root, size) && path[size] == '/';
}

static int join(char output[PATH_MAX], const char *first, const char *second)
{
    int size = snprintf(output, PATH_MAX, "%s%s", first, second);
    return size >= 0 && size < PATH_MAX ? 0 : -ENAMETOOLONG;
}

bool guest_link_backing(const struct guest *guest, const char *path, char resolved[PATH_MAX])
{
    if (!inside_root(guest, path)) return false;
    if (guest_portable_backing(guest, path, resolved)) return true;
    char link[sizeof(LINK_DIR) + 16];
    ssize_t size = readlink(path, link, sizeof(link) - 1);
    if (size < 0) return false;
    link[size] = 0;
    const size_t prefix = sizeof(LINK_DIR);
    if (size != (ssize_t)(prefix + 11) || strncmp(link, LINK_DIR "/", prefix) ||
        strcmp(link + prefix + 6, "/data")) return false;
    for (size_t i = prefix; i < prefix + 6; ++i)
        if (!isalnum((unsigned char)link[i])) return false;
    struct stat status;
    return join(resolved, guest->root, link) == 0 && lstat(resolved, &status) == 0 &&
        S_ISREG(status.st_mode);
}

static int metadata(const char *anchor, char output[PATH_MAX])
{
    int status = join(output, anchor, "");
    if (status < 0 || strlen(output) < 5 || strcmp(output + strlen(output) - 5, "/data")) return -EINVAL;
    memcpy(output + strlen(output) - 4, "refs", 5);
    return 0;
}

unsigned int guest_link_count(const struct guest *guest, const char *resolved)
{
    unsigned int portable = guest_portable_count(guest, resolved);
    if (portable) return portable;
    size_t prefix = strlen(guest->root);
    if (!inside_root(guest, resolved) ||
        strncmp(resolved + prefix, LINK_DIR "/", sizeof(LINK_DIR))) return 0;
    char path[PATH_MAX];
    if (metadata(resolved, path) < 0) return 0;
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return 0;
    unsigned int count = 0;
    if (read(fd, &count, sizeof(count)) != sizeof(count)) count = 0;
    close(fd);
    return count;
}

static int set_count(const char *anchor, unsigned int count)
{
    char path[PATH_MAX];
    if (metadata(anchor, path) < 0) return -EINVAL;
    int fd = open(path, O_WRONLY | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return -errno;
    ssize_t size = pwrite(fd, &count, sizeof(count), 0);
    int result = size == sizeof(count) ? 0 : -EIO;
    close(fd);
    return result;
}

static int lock_links(const struct guest *guest, char directory[PATH_MAX])
{
    if (join(directory, guest->root, LINK_DIR) < 0) return -ENAMETOOLONG;
    if (mkdir(directory, 0700) != 0 && errno != EEXIST) return -errno;
    struct stat status;
    if (lstat(directory, &status) != 0) return -errno;
    if (!S_ISDIR(status.st_mode)) return -ENOTDIR;
    char path[PATH_MAX];
    if (join(path, directory, "/.lock") < 0) return -ENAMETOOLONG;
    int fd = open(path, O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0) return -errno;
    if (flock(fd, LOCK_EX) == 0) return fd;
    int error = -errno;
    close(fd);
    return error;
}

void guest_link_removed(const struct guest *guest, const char *anchor)
{
    if (guest_portable_count(guest, anchor)) {
        guest_portable_removed(guest, anchor);
        return;
    }
    char directory[PATH_MAX];
    int lock = lock_links(guest, directory);
    if (lock < 0) return;
    unsigned int count = guest_link_count(guest, anchor);
    if (count) set_count(anchor, count - 1);
    close(lock);
}

int guest_link_temporary(const struct guest *guest, const char *source, const char *destination)
{
    size_t size = strlen(guest->proc);
    if (strncmp(source, guest->proc, size) || strncmp(source + size, "/.tmp-", 6)) return -EXDEV;
    if (!strncmp(source + size + 6, "private-", 8)) return -ENOENT;
    const char *suffix = source + size + 6;
    if (!*suffix || strspn(suffix, "0123456789") != strlen(suffix)) return -EXDEV;
    struct stat status;
    if (lstat(source, &status) < 0) return -errno;
    if (!S_ISREG(status.st_mode)) return -EPERM;
    if (syscall(SYS_renameat2, AT_FDCWD, source, AT_FDCWD, destination, RENAME_NOREPLACE) != 0)
        return -errno;
    return 0;
}

int guest_link_create(const struct guest *guest, const char *source, const char *destination)
{
    if (!inside_root(guest, source) || !inside_root(guest, destination)) return -EXDEV;
    char portable[PATH_MAX];
    if (guest_portable_backing(guest, source, portable))
        return guest_portable_create(guest, source, destination);
    char directory[PATH_MAX];
    int lock = lock_links(guest, directory);
    if (lock < 0) return lock;
    struct stat status;
    char anchor[PATH_MAX], entry[PATH_MAX];
    int result;
    if (lstat(destination, &status) == 0) result = -EEXIST;
    else if (errno != ENOENT) result = -errno;
    else if (guest_link_backing(guest, source, anchor) || guest_link_count(guest, source)) {
        if (strncmp(source + strlen(guest->root), LINK_DIR "/", sizeof(LINK_DIR)) == 0)
            strcpy(anchor, source);
        const char *target = anchor + strlen(guest->root);
        if (symlink(target, destination) != 0) result = -errno;
        else {
            unsigned int count = guest_link_count(guest, anchor);
            result = set_count(anchor, count ? count + 1 : 2);
            if (result < 0) unlink(destination);
        }
    } else if (lstat(source, &status) != 0) result = -errno;
    else if (!S_ISREG(status.st_mode)) result = -EPERM;
    else if (join(entry, directory, "/XXXXXX") < 0 ||
             strlen(entry) + sizeof("/data") > PATH_MAX) result = -ENAMETOOLONG;
    else if (!mkdtemp(entry)) result = -errno;
    else {
        join(anchor, entry, "/data");
        const char *target = anchor + strlen(guest->root);
        if (rename(source, anchor) != 0) result = -errno;
        else {
            result = set_count(anchor, 2);
            if (!result && symlink(target, source) != 0) result = -errno;
            if (!result && symlink(target, destination) != 0) {
                result = -errno;
                unlink(source);
            }
            if (result < 0 && rename(anchor, source) != 0) {
                fprintf(stderr, "Walden rootless: hardlink source preserved at %s\n", target);
                close(lock);
                return result;
            }
        }
        if (result < 0) {
            char refs[PATH_MAX];
            if (metadata(anchor, refs) == 0) unlink(refs);
            rmdir(entry);
        }
    }
    close(lock);
    return result;
}
