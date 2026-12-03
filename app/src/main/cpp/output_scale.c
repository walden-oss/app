// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <dirent.h>
#include <limits.h>
#include <poll.h>
#include <sys/inotify.h>
#include <grp.h>
#include <math.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

enum { DISPLAY = 1, REGISTRY = 2, FIRST_SYNC = 3, MAX_OUTPUTS = 32 };
struct output { uint32_t name, version, id, logical_id; int width, height, logical_w, logical_h, rotation, scale; };
struct probe {
    struct output outputs[MAX_OUTPUTS];
    size_t count;
    uint32_t manager, manager_version, compositor, fraction_manager, fractional;
    uint32_t sync_id, fraction_id;
    int fd, last;
};

static int transfer(int fd, void *buffer, size_t length, int writing) {
    char *p = buffer;
    while (length) {
        ssize_t n = writing ? write(fd, p, length) : read(fd, p, length);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        p += n;
        length -= n;
    }
    return 0;
}

static int request(int fd, uint32_t target, uint16_t op, const uint32_t *args, size_t words) {
    uint32_t msg[32] = {target, ((uint32_t)(words + 2) * 4 << 16) | op};
    if (words > 30) return -1;
    memcpy(msg + 2, args, words * 4);
    return transfer(fd, msg, (words + 2) * 4, 1);
}

static int bind_global(int fd, uint32_t name, const char *interface, uint32_t version, uint32_t id) {
    size_t n = strlen(interface) + 1, padded = (n + 3) / 4;
    uint32_t args[24] = {name, (uint32_t)n};
    if (padded > 20) return -1;
    memcpy(args + 2, interface, n);
    args[2 + padded] = version;
    args[3 + padded] = id;
    return request(fd, REGISTRY, 0, args, padded + 4);
}

static int subscribe(struct probe *p) {
    uint32_t next = FIRST_SYNC + 1, manager = 0;
    if (p->manager) {
        manager = next++;
        if (bind_global(p->fd, p->manager, "zxdg_output_manager_v1", p->manager_version, manager)) return -1;
    }
    for (size_t i = 0; i < p->count; i++) {
        struct output *o = &p->outputs[i];
        o->id = next++;
        if (bind_global(p->fd, o->name, "wl_output", o->version, o->id)) return -1;
        if (manager) {
            o->logical_id = next++;
            if (request(p->fd, manager, 1, (uint32_t[]){o->logical_id, o->id}, 2)) return -1;
        }
    }
    if (p->compositor && p->fraction_manager) {
        uint32_t compositor = next++, fractions = next++, surface = next++;
        p->fraction_id = next++;
        if (bind_global(p->fd, p->compositor, "wl_compositor", 1, compositor) ||
            bind_global(p->fd, p->fraction_manager, "wp_fractional_scale_manager_v1", 1, fractions) ||
            request(p->fd, compositor, 0, &surface, 1) ||
            request(p->fd, fractions, 1, (uint32_t[]){p->fraction_id, surface}, 2)) return -1;
    }
    p->sync_id = next++;
    return request(p->fd, DISPLAY, 0, &p->sync_id, 1);
}

static int consensus(const struct probe *p) {
    int result = 0;
    for (size_t i = 0; i < p->count; i++) {
        const struct output *o = &p->outputs[i];
        if (o->width <= 0 || o->height <= 0) continue;
        int scale = o->scale * 100;
        if (o->logical_w > 0 && o->logical_h > 0) {
            double w = (o->rotation & 1) ? o->height : o->width;
            double h = (o->rotation & 1) ? o->width : o->height;
            double ratio = (w + h) / ((double)o->logical_w + o->logical_h);
            if (fabs(w - ratio * o->logical_w) > 2 || fabs(h - ratio * o->logical_h) > 2) return 0;
            scale = (int)lround(ratio * 100);
        } else if (p->count == 1 && p->fractional > 0) scale = (p->fractional * 100 + 60) / 120;
        if (scale < 50 || scale > 400 || (result && result != scale)) return 0;
        result = scale;
    }
    return result;
}

static int observe(struct probe *p) {
    if (request(p->fd, DISPLAY, 1, (uint32_t[]){REGISTRY}, 1) ||
        request(p->fd, DISPLAY, 0, (uint32_t[]){FIRST_SYNC}, 1)) return 1;
    uint32_t payload[16384];
    int ready = 0;
    for (;;) {
        uint32_t header[2];
        if (transfer(p->fd, header, sizeof(header), 0)) return !ready;
        size_t length = header[1] >> 16;
        if (length < 8 || length % 4 || transfer(p->fd, payload, length - 8, 0)) return 1;
        uint32_t id = header[0], op = header[1] & 0xffff;
        size_t words = length / 4 - 2;
        if (id == DISPLAY && op == 0) return 1;
        if (id == REGISTRY && op == 0 && words >= 4) {
            size_t n = payload[1];
            if (!n || n > (words - 3) * 4 || ((char *)(payload + 2))[n - 1]) return 1;
            const char *iface = (const char *)(payload + 2);
            uint32_t name = payload[0], version = payload[words - 1];
            if (!strcmp(iface, "wl_output")) {
                if (ready || p->count >= MAX_OUTPUTS) return 1;
                p->outputs[p->count++] = (struct output){.name=name, .version=version > 2 ? 2 : version, .scale=1};
            } else if (!strcmp(iface, "zxdg_output_manager_v1")) {
                p->manager = name; p->manager_version = version > 2 ? 2 : version;
            } else if (!strcmp(iface, "wl_compositor")) p->compositor = name;
            else if (!strcmp(iface, "wp_fractional_scale_manager_v1")) p->fraction_manager = name;
        } else if (id == REGISTRY && op == 1 && words == 1) {
            for (size_t i = 0; i < p->count; i++) if (p->outputs[i].name == payload[0]) return 1;
        }
        else if (id == FIRST_SYNC) { if (subscribe(p)) return 1; }
        else if (id == p->sync_id) { ready = 1; alarm(0); }
        else if (id == p->fraction_id && op == 0 && words && payload[0] <= 480) p->fractional = payload[0];
        else for (size_t i = 0; i < p->count; i++) {
            struct output *o = &p->outputs[i];
            if (id == o->logical_id && op == 1 && words == 2) { o->logical_w = payload[0]; o->logical_h = payload[1]; }
            if (id == o->id) {
                if (op == 0 && words >= 8) o->rotation = payload[words - 1];
                if (op == 1 && words == 4 && (payload[0] & 1)) { o->width = payload[1]; o->height = payload[2]; }
                if (op == 3 && words == 1 && payload[0] <= 4) o->scale = payload[0];
            }
        }
        if (ready && (id == p->sync_id || id == p->fraction_id || op == 2)) {
            int value = consensus(p);
            if (value != p->last) { printf("%d\n", value); fflush(stdout); p->last = value; }
        }
    }
}

static int nested_socket(DIR *dir, const char *host, int named) {
    rewinddir(dir);
    struct dirent *entry;
    int found = -1;
    while ((entry = readdir(dir))) {
        const char *name = entry->d_name;
        if (!strcmp(name, host)) continue;
        if (named && strncmp(name, "wayland-", 8)) continue;
        if (!named) {
            char lock[NAME_MAX + 1];
            struct stat meta;
            if (snprintf(lock, sizeof(lock), "%s.lock", name) >= (int)sizeof(lock) ||
                fstatat(dirfd(dir), lock, &meta, AT_SYMLINK_NOFOLLOW) || !S_ISREG(meta.st_mode)) continue;
        }
        struct stat st;
        int pin = openat(dirfd(dir), name, O_PATH | O_CLOEXEC | O_NOFOLLOW);
        if (pin < 0) continue;
        if (!fstat(pin, &st) && S_ISSOCK(st.st_mode)) {
            if (found >= 0) { close(pin); close(found); return -2; }
            found = pin;
        } else close(pin);
    }
    return found;
}

int main(int argc, char **argv) {
    // The host listener must be the same inode inside the session's private mount namespace.
    if (argc != 5 || strchr(argv[2], '/')) return 1;
    int dir = open(argv[1], O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    int host = open(argv[4], O_PATH | O_NOFOLLOW | O_CLOEXEC);
    struct stat outside, inside;
    if (dir < 0 || host < 0 || fstat(host, &outside) || !S_ISSOCK(outside.st_mode) ||
        fstatat(dir, argv[2], &inside, AT_SYMLINK_NOFOLLOW) ||
        inside.st_dev != outside.st_dev || inside.st_ino != outside.st_ino) return 1;
    close(host);
    DIR *runtime = fdopendir(dir);
    if (!runtime) return 1;
    int watcher = inotify_init1(IN_CLOEXEC | IN_NONBLOCK);
    char fdpath[48];
    snprintf(fdpath, sizeof(fdpath), "/proc/self/fd/%d", dir);
    if (watcher < 0 || inotify_add_watch(watcher, fdpath, IN_CREATE | IN_MOVED_TO | IN_DELETE | IN_DELETE_SELF) < 0) return 1;
    alarm(30);
    int pin;
    for (;;) {
        pin = nested_socket(runtime, argv[2], 1);
        if (pin == -1) pin = nested_socket(runtime, argv[2], 0);
        if (pin >= 0) break;
        struct pollfd pending = {.fd = watcher, .events = POLLIN};
        if (poll(&pending, 1, -1) < 0 && errno != EINTR) return 1;
        char events[4096];
        while (read(watcher, events, sizeof(events)) > 0) {}
    }
    close(watcher);
    closedir(runtime);
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    snprintf(addr.sun_path, sizeof(addr.sun_path), "/proc/self/fd/%d", pin);
    struct probe p = {.fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0), .last = -1};
    alarm(3);
    if (p.fd < 0 || connect(p.fd, (struct sockaddr *)&addr, sizeof(addr))) return 1;
    close(pin);
    if (!getuid()) {
        uid_t uid = (uid_t)strtoul(argv[3], NULL, 10);
        if (!uid || setgroups(0, NULL) || setgid(uid) || setuid(uid)) return 1;
    }
    return observe(&p);
}
