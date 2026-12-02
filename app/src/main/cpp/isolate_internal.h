// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <limits.h>
#include <stdbool.h>
#include <sys/types.h>

enum dma_heap_access { DMA_HEAP_OFF, DMA_HEAP_AUTO, DMA_HEAP_REQUIRED };

struct options {
    bool probe;
    const char *rootfs;
    const char *desktop_path;
    const char *driver_path;
    const char *driver_package;
    const char *system_path;
    const char *guest_user;
    char home[PATH_MAX];
    char shell[PATH_MAX];
    uid_t app_uid, uid;
    gid_t gid;
    bool external;
    bool mali;
    bool kgsl;
    enum dma_heap_access dma_heap;
    bool uncached_dma_heap;
    bool ahb;
    bool devices;
    bool admin;
    bool input_pipe;
    char **command;
};

void fail(const char *what) __attribute__((noreturn));
void require(bool ok, const char *message);
int directory_at(int parent, const char *leaf);
void fd_path(int fd, char (*buffer)[48]);

void tmp_mount(int root, const char *name, unsigned long flags, const char *options);
void build_device_directory(int root, bool mali, bool kgsl, enum dma_heap_access dma_heap, bool uncached);
void expose_system_metadata(int root);
void build_sys_view(int root);
void mount_session_directory(int root, const char *path, const char *leaf, uid_t owner, bool executable);
void mount_system_bus(int root, const struct options *options);
void mount_guest_compatibility(int root);
void desktop_mount(int root, const struct options *options);

void drop_privileges(uid_t uid, gid_t gid, bool admin);
void confine_admin(void);

int catalog_files(int root);
int open_external_root(const char *path);
void read_identity(int root, struct options *options);
void print_os_release(int root);
void erase_managed_tree(int parent, const char *name, dev_t filesystem);
