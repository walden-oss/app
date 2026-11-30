// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <errno.h>
#include <fcntl.h>
#include <linux/shm.h>
#include <stdlib.h>
#include <stdio.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <time.h>
#include <unistd.h>

#define SESSION_SHM_LIMIT (256u * 1024u * 1024u)

struct guest_segment {
    int id;
    bool removed;
    uint32_t references;
    char path[PATH_MAX];
    struct shmid64_ds info;
    struct guest_segment *next;
};

struct guest_attachment {
    pid_t pid;
    uintptr_t address;
    struct guest_segment *segment;
    struct guest_attachment *next;
};

static void discard(struct guest *guest, struct guest_segment *segment)
{
    struct guest_segment **next = &guest->segments;
    while (*next && *next != segment) next = &(*next)->next;
    if (!*next) return;
    *next = segment->next;
    guest->shm_bytes -= segment->info.shm_segsz;
    unlink(segment->path);
    free(segment);
}

static void collect(struct guest *guest, struct guest_segment *segment)
{
    if (segment->removed && !segment->references) discard(guest, segment);
}

static bool administrator(const struct task *task, const struct guest_segment *segment)
{
    return !task->euid || task->euid == segment->info.shm_perm.uid || task->euid == segment->info.shm_perm.cuid;
}

static bool permitted(const struct task *task, const struct guest_segment *segment, unsigned int access)
{
    if (!task->euid) return true;
    const struct ipc64_perm *owner = &segment->info.shm_perm;
    if (administrator(task, segment)) return ((owner->mode >> 6) & access) == access;
    bool group = task->egid == owner->gid || task->egid == owner->cgid;
    for (size_t i = 0; !group && i < task->group_count; ++i)
        group = task->groups[i] == owner->gid || task->groups[i] == owner->cgid;
    return ((owner->mode >> (group ? 3 : 0)) & access) == access;
}

static struct guest_segment *segment_id(struct guest *guest, int id)
{
    for (struct guest_segment *segment = guest->segments; segment; segment = segment->next)
        if (segment->id == id) return segment;
    return NULL;
}

static long segment_get(struct trace_call *call)
{
    struct guest *guest = call->guest;
    const struct task *task = call->task;
    int key = (int)task->args[0];
    size_t length = task->args[1];
    unsigned int flags = (unsigned int)task->args[2];
    if (key != IPC_PRIVATE) {
        for (struct guest_segment *entry = guest->segments; entry; entry = entry->next) {
            if (entry->removed || entry->info.shm_perm.key != key) continue;
            if ((flags & (IPC_CREAT | IPC_EXCL)) == (IPC_CREAT | IPC_EXCL)) return -EEXIST;
            if (length > entry->info.shm_segsz) return -EINVAL;
            if (!permitted(task, entry, ((flags >> 6) | (flags >> 3) | flags) & 7u)) return -EACCES;
            return entry->id;
        }
        if (!(flags & IPC_CREAT)) return -ENOENT;
    }
    if (!length || length > SESSION_SHM_LIMIT) return -EINVAL;
    if (length > SESSION_SHM_LIMIT - guest->shm_bytes || guest->next_segment == INT_MAX) return -ENOSPC;
    unsigned int count = 0;
    for (struct guest_segment *entry = guest->segments; entry; entry = entry->next) ++count;
    if (count >= 4096) return -ENOSPC;
    struct guest_segment *segment = calloc(1, sizeof(*segment));
    if (!segment) return -ENOMEM;
    int id = ++guest->next_segment;
    int size = snprintf(segment->path, sizeof(segment->path), "%s/.ipc-%d", guest->proc, id);
    long result = -ENAMETOOLONG;
    if (size >= 0 && (size_t)size < sizeof(segment->path)) {
        int fd = open(segment->path, O_CREAT | O_EXCL | O_RDWR | O_CLOEXEC | O_NOFOLLOW, 0600);
        result = fd < 0 ? -errno : 0;
        if (fd >= 0) {
            if (ftruncate(fd, (off_t)length) < 0) {
                result = -errno;
                unlink(segment->path);
            }
            close(fd);
        }
    }
    if (result < 0) {
        free(segment);
        return result;
    }
    segment->id = id;
    segment->info.shm_segsz = length;
    segment->info.shm_cpid = task->group;
    segment->info.shm_ctime = time(NULL);
    segment->info.shm_perm.key = key;
    segment->info.shm_perm.uid = segment->info.shm_perm.cuid = task->euid;
    segment->info.shm_perm.gid = segment->info.shm_perm.cgid = task->egid;
    segment->info.shm_perm.mode = flags & 0777;
    segment->next = guest->segments;
    guest->segments = segment;
    guest->shm_bytes += length;
    return id;
}

static long segment_control(struct trace_call *call, struct guest_segment *segment)
{
    const struct task *task = call->task;
    const int command = (int)task->args[1] & ~IPC_64;
    if (command == IPC_INFO || command == SHM_INFO) {
        unsigned int count = 0;
        int highest = 0;
        for (struct guest_segment *entry = call->guest->segments; entry; entry = entry->next) {
            ++count;
            if (entry->id - 1 > highest) highest = entry->id - 1;
        }
        unsigned long page = (unsigned long)sysconf(_SC_PAGESIZE);
        struct shminfo64 limits = {.shmmax = SESSION_SHM_LIMIT, .shmmin = 1,
            .shmmni = 4096, .shmseg = 4096, .shmall = SESSION_SHM_LIMIT / page};
        struct shm_info info = {.used_ids = (int)count, .shm_tot = (call->guest->shm_bytes + page - 1) / page};
        const void *data = command == IPC_INFO ? (const void *)&limits : (const void *)&info;
        size_t length = command == IPC_INFO ? sizeof(limits) : sizeof(info);
        if (trace_write(task->pid, task->args[2], data, length) != (ssize_t)length) return -EFAULT;
        return highest;
    }
    const bool by_slot = command == SHM_STAT || command == SHM_STAT_ANY;
    if (by_slot) {
        int slot = (int)task->args[0];
        if (slot < 0 || slot == INT_MAX) return -EINVAL;
        segment = segment_id(call->guest, slot + 1);
    }
    if (!segment) return -EINVAL;
    switch (command) {
    case IPC_STAT: case SHM_STAT: case SHM_STAT_ANY:
        if (command != SHM_STAT_ANY && !permitted(task, segment, 4)) return -EACCES;
        if (trace_write(task->pid, task->args[2], &segment->info, sizeof(segment->info)) != sizeof(segment->info))
            return -EFAULT;
        return by_slot ? segment->id : 0;
    case IPC_SET: {
        if (!administrator(task, segment)) return -EPERM;
        struct shmid64_ds changed;
        if (trace_read(task->pid, task->args[2], &changed, sizeof(changed)) != sizeof(changed))
            return -EFAULT;
        segment->info.shm_perm.uid = changed.shm_perm.uid;
        segment->info.shm_perm.gid = changed.shm_perm.gid;
        segment->info.shm_perm.mode = (segment->info.shm_perm.mode & ~0777u) | (changed.shm_perm.mode & 0777u);
        segment->info.shm_ctime = time(NULL);
        return 0;
    }
    case IPC_RMID:
        if (!administrator(task, segment)) return -EPERM;
        segment->removed = true;
        segment->info.shm_perm.key = IPC_PRIVATE;
        segment->info.shm_perm.mode |= 01000;
        collect(call->guest, segment);
        return 0;
    default:
        return -EINVAL;
    }
}

static void unattach(struct guest *guest, struct guest_attachment *attachment)
{
    struct guest_attachment **next = &guest->attachments;
    while (*next && *next != attachment) next = &(*next)->next;
    if (!*next) return;
    *next = attachment->next;
    struct guest_segment *segment = attachment->segment;
    --segment->references;
    --segment->info.shm_nattch;
    segment->info.shm_lpid = attachment->pid;
    segment->info.shm_dtime = time(NULL);
    free(attachment);
    collect(guest, segment);
}

static int attach(struct trace_call *call, struct guest_segment *segment)
{
    if (!segment) return -EINVAL;
    struct task *task = call->task;
    const unsigned int flags = (unsigned int)task->args[2];
    if (flags & ~(SHM_RDONLY | SHM_RND | SHM_REMAP)) return -EINVAL;
    if (!permitted(task, segment, flags & SHM_RDONLY ? 4 : 6)) return -EACCES;
    size_t page = (size_t)sysconf(_SC_PAGESIZE);
    if ((task->args[1] % page) && !(flags & SHM_RND)) return -EINVAL;
    if (!(task->args[1] & ~(page - 1)) && flags & SHM_REMAP) return -EINVAL;

    struct guest_attachment *memory = calloc(1, sizeof(*memory));
    if (!memory) return -ENOMEM;
    uintptr_t path = trace_push(call, segment->path, __builtin_strlen(segment->path) + 1);
    if (!path) {
        free(memory);
        return -EFAULT;
    }
    memory->segment = segment;
    memory->pid = task->group;
    ++segment->references;
    task->shm_pending = memory;
    task->shm_flags = (int)flags;
    task->shm_stage = 1;
    call->nr = __NR_openat;
    trace_arg(call, 0, (uintptr_t)AT_FDCWD);
    trace_arg(call, 1, path);
    trace_arg(call, 2, (flags & SHM_RDONLY ? O_RDONLY : O_RDWR) | O_CLOEXEC | O_NOFOLLOW);
    trace_arg(call, 3, 0);
    return 0;
}

static int detach(struct trace_call *call)
{
    struct task *task = call->task;
    for (struct guest_attachment *entry = call->guest->attachments; entry; entry = entry->next) {
        if (entry->pid != task->group || entry->address != task->args[0]) continue;
        // Hold the object rather than the list node across the syscall.
        task->shm_stage = 4;
        call->nr = __NR_munmap;
        trace_arg(call, 1, entry->segment->info.shm_segsz);
        return 0;
    }
    return -EINVAL;
}

void guest_shm_enter(struct trace_call *call)
{
    struct guest_segment *segment = NULL;
    if (call->nr == __NR_shmat || call->nr == __NR_shmctl)
        segment = segment_id(call->guest, (int)call->task->args[0]);
    long result;
    if (call->nr == __NR_shmget) result = segment_get(call);
    else if (call->nr == __NR_shmctl) result = segment_control(call, segment);
    else if (call->nr == __NR_shmat) result = attach(call, segment);
    else result = detach(call);
    if (!call->task->shm_stage) trace_answer(call, result);
}

static void free_pending(struct guest *guest, struct task *task)
{
    struct guest_attachment *entry = task->shm_pending;
    if (!entry) return;
    struct guest_segment *segment = entry->segment;
    --segment->references;
    free(entry);
    task->shm_pending = NULL;
    collect(guest, segment);
}

void guest_shm_exit(struct trace_call *call)
{
    struct task *task = call->task;
    const long status = call->result;
    if (task->shm_stage == 1 && status >= 0) {
        size_t page = (size_t)sysconf(_SC_PAGESIZE);
        uintptr_t address = task->args[1] & ~(page - 1);
        task->shm_stage = 2;
        task->shm_fd = (int)status;
        call->repeat = __NR_mmap;
        trace_arg(call, 0, address);
        trace_arg(call, 1, task->shm_pending->segment->info.shm_segsz);
        trace_arg(call, 2, PROT_READ | (task->shm_flags & SHM_RDONLY ? 0 : PROT_WRITE));
        trace_arg(call, 3, MAP_SHARED | (address ? (task->shm_flags & SHM_REMAP ? MAP_FIXED : MAP_FIXED_NOREPLACE) : 0));
        trace_arg(call, 4, (uintptr_t)status);
        trace_arg(call, 5, 0);
        return;
    }
    if (task->shm_stage == 2) {
        task->shm_stage = 3;
        task->shm_result = status;
        call->repeat = __NR_close;
        trace_arg(call, 0, (uintptr_t)task->shm_fd);
        return;
    }
    if (task->shm_stage == 3) {
        if (task->shm_result >= 0) {
            struct guest_attachment *memory = task->shm_pending;
            memory->address = (uintptr_t)task->shm_result;
            memory->next = call->guest->attachments;
            call->guest->attachments = memory;
            ++memory->segment->info.shm_nattch;
            memory->segment->info.shm_atime = time(NULL);
            memory->segment->info.shm_lpid = task->group;
            task->shm_pending = NULL;
        }
        trace_arg(call, 0, (uintptr_t)task->shm_result);
    } else if (task->shm_stage == 4 && status == 0) {
        for (struct guest_attachment *entry = call->guest->attachments; entry; entry = entry->next) {
            if (entry->pid == task->group && entry->address == task->args[0]) {
                unattach(call->guest, entry);
                break;
            }
        }
    }
    free_pending(call->guest, task);
    task->shm_stage = 0;
}

void guest_shm_fork(struct guest *guest, pid_t parent, pid_t child)
{
    struct guest_attachment *entry = guest->attachments;
    for (; entry; entry = entry->next) {
        if (entry->pid != parent) continue;
        struct guest_attachment *copy = malloc(sizeof(*copy));
        if (!copy) continue;
        *copy = *entry;
        copy->pid = child;
        copy->next = guest->attachments;
        guest->attachments = copy;
        ++entry->segment->references;
        ++entry->segment->info.shm_nattch;
    }
}

void guest_shm_release(struct guest *guest, struct task *task, bool process)
{
    free_pending(guest, task);
    if (!process) return;
    for (struct guest_attachment *entry = guest->attachments, *next; entry; entry = next) {
        next = entry->next;
        if (entry->pid == task->group) unattach(guest, entry);
    }
}

void guest_shm_report(const struct guest *guest, FILE *output)
{
    fputs("key shmid perms size cpid lpid nattch uid gid cuid cgid atime dtime ctime rss swap\n", output);
    for (const struct guest_segment *segment = guest->segments; segment; segment = segment->next) {
        const struct shmid64_ds *info = &segment->info;
        const struct ipc64_perm *perm = &info->shm_perm;
        fprintf(output, "%d %d %o %llu %d %d %llu %u %u %u %u %lld %lld %lld 0 0\n",
            perm->key, segment->id, perm->mode, (unsigned long long)info->shm_segsz,
            info->shm_cpid, info->shm_lpid, (unsigned long long)info->shm_nattch,
            perm->uid, perm->gid, perm->cuid, perm->cgid,
            (long long)info->shm_atime, (long long)info->shm_dtime, (long long)info->shm_ctime);
    }
}

void guest_shm_finish(struct guest *guest)
{
    while (guest->attachments) unattach(guest, guest->attachments);
    while (guest->segments) discard(guest, guest->segments);
}
