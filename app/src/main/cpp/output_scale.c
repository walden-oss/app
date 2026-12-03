// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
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

enum { DISPLAY = 1, REGISTRY = 2, FIRST_SYNC = 3, SECOND_SYNC = 4, MANAGER = 5,
       COMPOSITOR = 6, FRACTION_MANAGER = 7, SURFACE = 8, FRACTION = 9, FIRST_OUTPUT = 16, MAX_OUTPUTS = 32 };
struct output { uint32_t name, version; int width, height, logical_w, logical_h, rotation, scale; };
struct probe {
    struct output outputs[MAX_OUTPUTS];
    size_t count;
    uint32_t manager, manager_version, compositor, fraction_manager, fractional;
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
    if (p->manager && bind_global(p->fd, p->manager, "zxdg_output_manager_v1", p->manager_version, MANAGER)) return -1;
    for (size_t i = 0; i < p->count; i++) {
        const uint32_t id = FIRST_OUTPUT + (uint32_t)i * 2;
        struct output *o = &p->outputs[i];
        if (bind_global(p->fd, o->name, "wl_output", o->version, id)) return -1;
        if (p->manager && request(p->fd, MANAGER, 1, (uint32_t[]){id + 1, id}, 2)) return -1;
    }
    if (p->compositor && p->fraction_manager) {
        if (bind_global(p->fd, p->compositor, "wl_compositor", 1, COMPOSITOR) ||
            bind_global(p->fd, p->fraction_manager, "wp_fractional_scale_manager_v1", 1, FRACTION_MANAGER) ||
            request(p->fd, COMPOSITOR, 0, (uint32_t[]){SURFACE}, 1) ||
            request(p->fd, FRACTION_MANAGER, 1, (uint32_t[]){FRACTION, SURFACE}, 2)) return -1;
    }
    return request(p->fd, DISPLAY, 0, (uint32_t[]){SECOND_SYNC}, 1);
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
            if (ready) return 0; // Rediscover the set of outputs after hotplug.
            size_t n = payload[1];
            if (!n || n > (words - 3) * 4 || ((char *)(payload + 2))[n - 1]) return 1;
            const char *iface = (const char *)(payload + 2);
            uint32_t name = payload[0], version = payload[words - 1];
            if (!strcmp(iface, "wl_output")) {
                if (p->count >= MAX_OUTPUTS) return 1;
                p->outputs[p->count++] = (struct output){.name=name, .version=version > 2 ? 2 : version, .scale=1};
            } else if (!strcmp(iface, "zxdg_output_manager_v1")) {
                p->manager = name; p->manager_version = version > 2 ? 2 : version;
            } else if (!strcmp(iface, "wl_compositor")) p->compositor = name;
            else if (!strcmp(iface, "wp_fractional_scale_manager_v1")) p->fraction_manager = name;
        } else if (id == REGISTRY && op == 1) return 0;
        else if (id == FIRST_SYNC) { if (subscribe(p)) return 1; }
        else if (id == SECOND_SYNC) { ready = 1; alarm(0); }
        else if (id == FRACTION && op == 0 && words && payload[0] <= 480) p->fractional = payload[0];
        else if (id >= FIRST_OUTPUT && (id - FIRST_OUTPUT) / 2 < p->count) {
            struct output *o = &p->outputs[(id - FIRST_OUTPUT) / 2];
            if ((id & 1) && op == 1 && words == 2) { o->logical_w = payload[0]; o->logical_h = payload[1]; }
            if (!(id & 1)) {
                if (op == 0 && words >= 8) o->rotation = payload[words - 1];
                if (op == 1 && words == 4 && (payload[0] & 1)) { o->width = payload[1]; o->height = payload[2]; }
                if (op == 3 && words == 1 && payload[0] <= 4) o->scale = payload[0];
            }
        }
        if (ready && (id == SECOND_SYNC || id == FRACTION || (id >= FIRST_OUTPUT && op == 2))) {
            int value = consensus(p);
            if (value != p->last) { printf("%d\n", value); fflush(stdout); p->last = value; }
        }
    }
}

int main(int argc, char **argv) {
    if (argc != 3) return 1;
    int pin = open(argv[1], O_PATH | O_NOFOLLOW | O_CLOEXEC);
    struct stat st;
    if (pin < 0 || fstat(pin, &st) || !S_ISSOCK(st.st_mode)) return 1;
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    snprintf(addr.sun_path, sizeof(addr.sun_path), "/proc/self/fd/%d", pin);
    struct probe p = {.fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0), .last = -1};
    alarm(3);
    if (p.fd < 0 || connect(p.fd, (struct sockaddr *)&addr, sizeof(addr))) return 1;
    close(pin);
    if (!getuid()) {
        uid_t uid = (uid_t)strtoul(argv[2], NULL, 10);
        if (!uid || setgroups(0, NULL) || setgid(uid) || setuid(uid)) return 1;
    }
    return observe(&p);
}
