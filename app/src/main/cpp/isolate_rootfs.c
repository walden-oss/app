// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "isolate_internal.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

int open_external_root(const char *path)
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

void read_identity(int root, struct options *options)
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

void print_os_release(int root)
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

/* Remove only the managed rootfs tree. Never follow links or enter other filesystems. */
void erase_managed_tree(int parent, const char *name, dev_t filesystem)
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
