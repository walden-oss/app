// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <errno.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int guest_archive_links(const char *root)
{
    static struct guest state;
    struct guest *guest = &state;
    if (!realpath(root, guest->root) || !strcmp(guest->root, "/")) return 125;
    char physical[2][PATH_MAX], *line = NULL;
    size_t capacity = 0, position = 0;
    int status = 0;
    ssize_t size;
    while ((size = getdelim(&line, &capacity, 0, stdin)) > 0) {
        if (size >= PATH_MAX || line[size - 1] || !*line || *line == '/' ||
            strstr(line, "//") || strstr(line, "/../") || !strncmp(line, "../", 3) ||
            !strcmp(line, "..") || (size > 3 && !strcmp(line + size - 4, "/.."))) {
            status = -EINVAL;
            break;
        }
        int length = snprintf(physical[position], PATH_MAX, "%s/%s", guest->root, line);
        if (length < 0 || length >= PATH_MAX) {
            status = -ENAMETOOLONG;
            break;
        }
        if (!position) {
            position = 1;
            continue;
        }
        char backing[PATH_MAX];
        if (guest_portable_backing(guest, physical[0], backing))
            status = guest_portable_create(guest, physical[0], physical[1]);
        else if (link(physical[0], physical[1]) < 0) {
            if (errno == EPERM || errno == EACCES)
                status = guest_portable_create(guest, physical[0], physical[1]);
            else status = -errno;
        }
        if (status < 0) break;
        position = 0;
    }
    if (!status && (ferror(stdin) || position)) status = -EIO;
    if (status < 0) fprintf(stderr, "Walden archive link %s: %s\n", line ? line : "", strerror(-status));
    free(line);
    return status < 0 ? 125 : 0;
}

#ifdef WALDEN_ARCHIVE_LINKS_STANDALONE
int main(int argc, char **argv)
{
    if (argc != 2 || getuid() == 0 || geteuid() != getuid()) return 125;
    return guest_archive_links(argv[1]);
}
#endif
