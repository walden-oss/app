// SPDX-License-Identifier: GPL-2.0-or-later
#ifndef WALDEN_ROOTLESS_GUEST_H
#define WALDEN_ROOTLESS_GUEST_H

#include "elf_abi.h"
#include <asm/ptrace.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <sys/types.h>
#include <limits.h>

#define MAX_MOUNTS 64

struct mount_entry {
    char guest[PATH_MAX];
    char host[PATH_MAX];
};

struct socket_alias;
struct ipc_object;
struct ipc_wait;
struct guest_segment;
struct guest_attachment;

struct guest {
    char root[PATH_MAX];
    char loader[PATH_MAX];
    char proc[PATH_MAX];
    char device_view[PATH_MAX];
    char temporary[PATH_MAX];
    struct mount_entry mounts[MAX_MOUNTS];
    size_t mounts_count;
    int next_segment, next_ipc;
    unsigned long next_temporary, next_socket_alias;
    struct socket_alias *socket_aliases;
    struct ipc_object *ipc;
    size_t shm_bytes;
    struct guest_segment *segments;
    struct guest_attachment *attachments;
    uid_t host_uid, uid;
    gid_t host_gid, gid;
};

struct task {
    pid_t pid;
    pid_t group;
    uid_t uid, euid, suid, fsuid;
    gid_t gid, egid, sgid, fsgid;
    gid_t *groups;
    size_t group_count;
    bool announced, initial_stop;
    long call;
    bool emulated, ipc_blocked;
    struct ipc_wait *ipc_wait;
    unsigned int rewritten;
    unsigned int shm_stage, socket_length;
    struct guest_attachment *shm_pending;
    int shm_flags, shm_fd;
    long shm_result;
    long result;
    unsigned long args[6];
    uintptr_t auxv[WALDEN_AUXV_WORDS];
    size_t auxv_size;
    char executable[PATH_MAX];
    char pending_exe[PATH_MAX];
    char replaced_link[PATH_MAX];
    struct task *next;
};

struct trace_call {
    struct guest *guest;
    struct task *task;
    uintptr_t arguments[6];
    uintptr_t stack, scratch;
    long nr, result, repeat;
    unsigned int changed;
};

extern struct task *tasks;
struct task *find_task(pid_t pid);
pid_t thread_group(pid_t pid);
int guest_mount(struct guest *guest, const char *target, const char *source);
int guest_path(const struct guest *guest, const struct task *task, int fd, const char *path,
    bool follow, char virtual_path[PATH_MAX], char host_path[PATH_MAX]);
int guest_socket_name(struct guest *guest, const char *host, char *output, size_t capacity);
void guest_socket_done(struct guest *guest);
int guest_reverse(const struct guest *guest, const struct task *task, const char *host,
    char result[PATH_MAX]);
int guest_proc_begin(struct guest *guest);
void guest_proc_remove(const struct guest *guest, pid_t pid);
int guest_proc_path(const struct guest *guest, const struct task *task, const char *path, char host[PATH_MAX]);
int guest_proc_link(const struct guest *guest, const struct task *task, const char *path, char value[PATH_MAX]);
void guest_proc_finish(const struct guest *guest);
ssize_t trace_read(pid_t pid, uintptr_t address, void *data, size_t length);
ssize_t trace_write(pid_t pid, uintptr_t address, const void *data, size_t length);
int trace_string(pid_t pid, uintptr_t address, char result[PATH_MAX]);
uintptr_t trace_push(struct trace_call *call, const void *data, size_t length);
void trace_arg(struct trace_call *call, unsigned int index, uintptr_t value);
void trace_answer(struct trace_call *call, long result);
int guest_exec(struct trace_call *call, int directory, uintptr_t path, uintptr_t argv, uintptr_t env, int flags);
bool guest_link_backing(const struct guest *guest, const char *path, char resolved[PATH_MAX]);
unsigned int guest_link_count(const struct guest *guest, const char *resolved);
bool guest_portable_backing(const struct guest *guest, const char *path, char resolved[PATH_MAX]);
unsigned int guest_portable_count(const struct guest *guest, const char *path);
int guest_archive_links(const char *root);
int guest_portable_create(const struct guest *guest, const char *source, const char *destination);
void guest_portable_removed(const struct guest *guest, const char *path);
void guest_link_removed(const struct guest *guest, const char *anchor);
int guest_link_temporary(const struct guest *guest, const char *source, const char *destination);
int guest_link_create(const struct guest *guest, const char *source, const char *destination);
void guest_queue_enter(struct trace_call *call);
bool guest_queue_result(struct guest *guest, struct task *task, long *result);
bool guest_queue_timeout(const struct task *task);
void guest_queue_interrupt(struct task *task);
void guest_queue_release(struct guest *guest, struct task *task);
void guest_queue_report(const struct guest *guest, FILE *output, bool message);
void guest_queue_finish(struct guest *guest);
int guest_interrupt(struct task *task);
void guest_shm_enter(struct trace_call *call);
void guest_shm_exit(struct trace_call *call);
void guest_shm_fork(struct guest *guest, pid_t parent, pid_t child);
void guest_shm_release(struct guest *guest, struct task *task, bool process);
void guest_shm_report(const struct guest *guest, FILE *output);
void guest_shm_finish(struct guest *guest);
void guest_syscall_enter(struct trace_call *call);
void guest_syscall_exit(struct trace_call *call);

#endif
