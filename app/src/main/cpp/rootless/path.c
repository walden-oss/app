// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static bool beneath(const char *path, const char *prefix)
{
    size_t n = strlen(prefix);
    return !strncmp(path, prefix, n) && (n == 1 || !path[n] || path[n] == '/');
}

static int combine(char result[PATH_MAX], const char *base, const char *suffix)
{
    int count = snprintf(result, PATH_MAX, "%s%s", base, suffix);
    return (count < 0 || count >= PATH_MAX) ? -ENAMETOOLONG : 0;
}

int guest_mount(struct guest *guest, const char *target, const char *source)
{
    if (guest->mounts_count == MAX_MOUNTS || target[0] != '/' || target[1] == '\0' ||
        strstr(target, "//") || strstr(target, "/../") || strstr(target, "/./") ||
        target[strlen(target) - 1] == '/' || strlen(target) >= PATH_MAX || strlen(source) >= PATH_MAX)
        return -EINVAL;
    if (source[0] != '/') return -EINVAL;
    struct stat st;
    if (lstat(source, &st) < 0) return -errno;
    if (S_ISBLK(st.st_mode)) return -EPERM;
    struct mount_entry *mount = &guest->mounts[guest->mounts_count++];
    strcpy(mount->host, source);
    strcpy(mount->guest, target);
    return 0;
}

struct socket_alias {
    char real[PATH_MAX];
    char short_path[PATH_MAX];
    struct socket_alias *next;
};

int guest_socket_name(struct guest *guest, const char *host, char *output, size_t capacity)
{
    size_t length = strlen(host);
    if (length < capacity) {
        memcpy(output, host, length + 1);
        return 0;
    }
    const char *leaf = strrchr(host, '/');
    if (!leaf || !leaf[1]) return -ENAMETOOLONG;
    size_t parent_length = (size_t)(leaf - host);
    struct socket_alias *alias = guest->socket_aliases;
    for (; alias; alias = alias->next)
        if (strlen(alias->real) == parent_length && !strncmp(alias->real, host, parent_length)) break;
    if (!alias) {
        alias = calloc(1, sizeof(*alias));
        if (!alias) return -ENOMEM;
        memcpy(alias->real, host, parent_length);
        int used = snprintf(alias->short_path, sizeof(alias->short_path), "%s/.s%lx",
            guest->proc, ++guest->next_socket_alias);
        if (used < 0 || (size_t)used >= sizeof(alias->short_path) || (size_t)used + strlen(leaf) >= capacity) {
            free(alias);
            return -ENAMETOOLONG;
        }
        if (symlink(alias->real, alias->short_path) < 0) {
            int status = -errno;
            free(alias);
            return status;
        }
        alias->next = guest->socket_aliases;
        guest->socket_aliases = alias;
    }
    int used = snprintf(output, capacity, "%s%s", alias->short_path, leaf);
    return used >= 0 && (size_t)used < capacity ? 0 : -ENAMETOOLONG;
}

void guest_socket_done(struct guest *guest)
{
    while (guest->socket_aliases) {
        struct socket_alias *alias = guest->socket_aliases;
        guest->socket_aliases = alias->next;
        unlink(alias->short_path);
        free(alias);
    }
}

int guest_reverse(const struct guest *guest, const struct task *task, const char *host, char result[PATH_MAX])
{
    char physical[PATH_MAX];
    for (const struct socket_alias *alias = guest->socket_aliases; alias; alias = alias->next) {
        if (!beneath(host, alias->short_path)) continue;
        int status = combine(physical, alias->real, host + strlen(alias->short_path));
        if (status < 0) return status;
        host = physical;
        break;
    }
    (void)task;
    if (!strncmp(host, "/proc/", 6)) return combine(result, host, "");
    const struct mount_entry *best = NULL;
    for (size_t i = 0; i < guest->mounts_count; ++i) {
        const struct mount_entry *mount = &guest->mounts[i];
        if (beneath(host, mount->host) && (!best || strlen(mount->host) > strlen(best->host))) best = mount;
    }
    if (best) return combine(result, best->guest, host + strlen(best->host));
    if (guest->device_view[0] && beneath(host, guest->device_view))
        return combine(result, "/dev", host + strlen(guest->device_view));
    if (guest->proc[0] && beneath(host, guest->proc))
        return combine(result, "/proc", host + strlen(guest->proc));
    if (!beneath(host, guest->root)) return -EXDEV;
    if (!strcmp(host, guest->root)) return combine(result, "/", "");
    return combine(result, host + strlen(guest->root), "");
}

static int outward(const struct guest *guest, const struct task *task, const char *path, char host[PATH_MAX])
{
    const struct mount_entry *best = NULL;
    for (size_t i = 0; i < guest->mounts_count; ++i) {
        const struct mount_entry *mount = &guest->mounts[i];
        if (beneath(path, mount->guest) && (!best || strlen(mount->guest) >= strlen(best->guest))) best = mount;
    }
    if (best) return combine(host, best->host, path + strlen(best->guest));
    if (guest->device_view[0] && beneath(path, "/dev"))
        return combine(host, guest->device_view, path + 4);
    if (guest->proc[0] && beneath(path, "/proc")) return guest_proc_path(guest, task, path, host);
    return combine(host, guest->root, path);
}

static int starting_directory(const struct guest *guest, const struct task *task, int fd, char path[PATH_MAX])
{
    char entry[64], host[PATH_MAX];
    if (fd == AT_FDCWD) snprintf(entry, sizeof(entry), "/proc/%d/cwd", task->pid);
    else snprintf(entry, sizeof(entry), "/proc/%d/fd/%d", task->pid, fd);
    ssize_t size = readlink(entry, host, sizeof(host) - 1);
    if (size < 0) return -errno;
    host[size] = 0;
    return guest_reverse(guest, task, host, path);
}

static void pop(char *path)
{
    char *slash = strrchr(path, '/');
    if (slash == path) slash[1] = 0;
    else if (slash) *slash = 0;
}

int guest_path(const struct guest *guest, const struct task *task, int fd, const char *path,
    bool follow, char virtual_path[PATH_MAX], char host_path[PATH_MAX])
{
    if (!*path) {
        virtual_path[0] = host_path[0] = 0;
        return 0;
    }
    char remaining[PATH_MAX];
    int status = combine(remaining, path, "");
    if (status < 0) return status;
    if (*path == '/') strcpy(virtual_path, "/");
    else if ((status = starting_directory(guest, task, fd, virtual_path)) < 0) return status;

    unsigned int links = 0;
    char *cursor = remaining;
    for (;;) {
        while (*cursor == '/') ++cursor;
        if (!*cursor) break;
        const char *start = cursor;
        while (*cursor && *cursor != '/') ++cursor;
        const size_t count = (size_t)(cursor - start);
        const char *tail = cursor;
        while (*tail == '/') ++tail;
        const bool final = !*tail;
        bool next_is_here = count == 1 && *start == '.';
        bool next_is_parent = count == 2 && !memcmp(start, "..", 2);
        if (next_is_here || next_is_parent) {
            if (strcmp(virtual_path, "/")) {
                struct stat directory;
                status = outward(guest, task, virtual_path, host_path);
                if (status < 0) return status;
                if (stat(host_path, &directory) != 0) return -errno;
                if (!S_ISDIR(directory.st_mode)) return -ENOTDIR;
            }
            if (next_is_parent) pop(virtual_path);
            continue;
        }
        if (count > NAME_MAX) return -ENAMETOOLONG;
        size_t parent = strlen(virtual_path);
        size_t offset = parent == 1 ? 1 : parent + 1;
        if (offset + count >= PATH_MAX) return -ENAMETOOLONG;
        virtual_path[offset - 1] = '/';
        memcpy(virtual_path + offset, start, count);
        virtual_path[offset + count] = 0;

        status = outward(guest, task, virtual_path, host_path);
        if (status < 0) return status;
        if (final && !follow && cursor == tail) break;
        char value[PATH_MAX];
        int special = guest_proc_link(guest, task, virtual_path, value);
        if (special < 0) return special;
        if (special == 2 && final && cursor == tail) return 0;
        ssize_t size = special > 0 ? (ssize_t)strlen(value) : readlink(host_path, value, sizeof(value) - 1);
        if (size < 0) continue;
        if (++links > 40) return -ELOOP;
        value[size] = 0;
        if (final && (!strncmp(value, "/.walden-links/", sizeof("/.walden-links/") - 1) ||
                      !strncmp(value, "/.walden-l2s/", sizeof("/.walden-l2s/") - 1))) {
            char backing[PATH_MAX];
            if (guest_link_backing(guest, host_path, backing)) {
                if (cursor != tail) return -ENOTDIR;
                strcpy(host_path, backing);
                return 0;
            }
        }
        // Older app builds stored physical absolute paths for their virtual links.
        const char *old_link = strstr(value, "/rootfs/.l2s/");
        if (value[0] == '/' && old_link && old_link[13] &&
            !strchr(old_link + 13, '/')) {
            const char *relative = old_link + 7;
            char existing[PATH_MAX];
            if (combine(existing, guest->root, relative) == 0) {
                struct stat metadata;
                if (lstat(existing, &metadata) == 0 && S_ISREG(metadata.st_mode))
                    memmove(value, relative, strlen(relative) + 1);
            }
        }
        char expanded[PATH_MAX];
        status = combine(expanded, value, cursor);
        if (status < 0) return status;
        strcpy(remaining, expanded);
        cursor = remaining;
        if (*value == '/') strcpy(virtual_path, "/");
        else virtual_path[parent] = 0;
        if (!virtual_path[0]) strcpy(virtual_path, "/");
    }
    status = outward(guest, task, virtual_path, host_path);
    if (status < 0) return status;
    const size_t length = strlen(path);
    if (length && path[length - 1] == '/' && host_path[strlen(host_path) - 1] != '/') {
        const size_t n = strlen(host_path);
        if (n + 1 >= PATH_MAX) return -ENAMETOOLONG;
        host_path[n] = '/';
        host_path[n + 1] = 0;
    }
    return 0;
}
