// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define CATALOG_LIMIT (512 * 1024)

// Resolve absolute guest symlinks from the held root, including after a package upgrade.
static int guest_open(int root, const char *path, int flags)
{
    char pending[PATH_MAX], target[PATH_MAX];
    int dirs[128], depth = 0, links = 0, result = -1;
    if (*path != '/' || strlen(path) >= sizeof(pending)) return -1;
    strcpy(pending, path);
    dirs[0] = root;
    char *next = pending;
    while (1) {
        while (*next == '/') ++next;
        if (!*next) { result = dup(dirs[depth]); break; }
        char *part = next;
        next = strchr(part, '/');
        if (next) *next++ = 0;
        else next = part + strlen(part);
        if (!strcmp(part, ".")) continue;
        if (!strcmp(part, "..")) { if (depth) close(dirs[depth--]); continue; }
        int fd = openat(dirs[depth], part, O_CLOEXEC | O_NOFOLLOW |
            (*next ? O_RDONLY | O_DIRECTORY : flags));
        if (fd >= 0) {
            if (!*next) { result = fd; break; }
            if (depth == 127) { close(fd); break; }
            dirs[++depth] = fd;
            continue;
        }
        if (++links > 40) break;
        ssize_t len = readlinkat(dirs[depth], part, target, sizeof(target));
        if (len <= 0 || (size_t)len + strlen(next) + 2 > sizeof(target)) break;
        if (target[0] == '/') while (depth) close(dirs[depth--]);
        target[len++] = '/';
        strcpy(target + len, next);
        strcpy(pending, target);
        next = pending;
    }
    while (depth) close(dirs[depth--]);
    return result;
}

static int listing(int fd, char *data)
{
    DIR *dir = fdopendir(fd);
    if (!dir) { close(fd); return -1; }
    int size = 0;
    struct dirent *entry;
    while ((entry = readdir(dir))) {
        const char *name = entry->d_name;
        if (!strcmp(name, ".") || !strcmp(name, "..") || strpbrk(name, "\r\n\t")) continue;
        int len = (int)strlen(name);
        if (size + len + 2 > CATALOG_LIMIT) break;
        memcpy(data + size, name, len);
        size += len;
        if (entry->d_type == DT_DIR) data[size++] = '/';
        data[size++] = 0;
    }
    closedir(dir);
    return size;
}

int catalog_files(int root)
{
    char request[PATH_MAX + 3];
    char *data = malloc(CATALOG_LIMIT);
    if (!data) return 1;
    while (fgets(request, sizeof(request), stdin)) {
        char *end = strchr(request, '\n');
        if (!end || request[1] != '/') break;
        *end = 0;
        char op = request[0];
        int flags = op == 'D' ? O_RDONLY | O_DIRECTORY : O_RDONLY | O_NONBLOCK;
        int fd = guest_open(root, request + 1, flags);
        int size = -1;
        if (fd >= 0 && op == 'D') size = listing(fd, data);
        else if (fd >= 0) {
            struct stat st;
            if (!fstat(fd, &st) && S_ISREG(st.st_mode)) {
                if (op == 'X' && (st.st_mode & 0111)) size = 0;
                if (op == 'F' && st.st_size >= 0 && st.st_size <= CATALOG_LIMIT) {
                    size = 0;
                    while (size < st.st_size) {
                        ssize_t n = read(fd, data + size, st.st_size - size);
                        if (n < 0 && errno == EINTR) continue;
                        if (n <= 0) { size = -1; break; }
                        size += n;
                    }
                }
            }
            close(fd);
        }
        uint32_t length = htonl((uint32_t)size);
        if (fwrite(&length, sizeof(length), 1, stdout) != 1 ||
            (size > 0 && fwrite(data, 1, size, stdout) != (size_t)size) || fflush(stdout)) break;
    }
    free(data);
    close(root);
    return 0;
}

#ifdef WALDEN_CATALOG_STANDALONE
int main(int argc, char **argv)
{
    int root = argc == 2 ? open(argv[1], O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC) : -1;
    return root < 0 ? 1 : catalog_files(root);
}
#endif
