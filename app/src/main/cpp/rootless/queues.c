// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <errno.h>
#include <linux/msg.h>
#include <linux/sem.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <time.h>

#define IPC_OBJECTS 128
#define SEM_VALUES 256
#define QUEUE_CAPACITY (256U * 1024U)

struct ipc_object {
    int id, type;
    union {
        struct msqid64_ds msg;
        struct semid64_ds sem;
    } info;
    unsigned short values[SEM_VALUES];
    pid_t last[SEM_VALUES];
    struct ipc_message *messages;
    struct ipc_undo *undo;
    struct ipc_object *next;
};

struct ipc_message {
    struct ipc_message *next;
    size_t size;
    long type;
    char data[];
};

struct ipc_undo {
    struct ipc_undo *next;
    pid_t process;
    int values[SEM_VALUES];
};

struct ipc_wait {
    long operation;
    int id, flags, waiting_on;
    bool waiting_zero;
    size_t size;
    uintptr_t response;
    long message_type;
    int64_t deadline;
    struct ipc_message *message;
    struct sembuf operations[];
};

static struct ipc64_perm *permissions(struct ipc_object *object)
{
    return object->type == __NR_msgget ? &object->info.msg.msg_perm : &object->info.sem.sem_perm;
}

static bool owner(const struct task *task, struct ipc_object *object)
{
    struct ipc64_perm *perm = permissions(object);
    return !task->euid || task->euid == perm->uid || task->euid == perm->cuid;
}

static bool allowed(const struct task *task, struct ipc_object *object, unsigned int mode)
{
    if (!task->euid) return true;
    struct ipc64_perm *perm = permissions(object);
    if (task->euid == perm->uid || task->euid == perm->cuid) return ((perm->mode >> 6) & mode) == mode;
    bool group = task->egid == perm->gid || task->egid == perm->cgid;
    for (size_t i = 0; !group && i < task->group_count; ++i)
        group = task->groups[i] == perm->gid || task->groups[i] == perm->cgid;
    return ((perm->mode >> (group ? 3 : 0)) & mode) == mode;
}

static struct ipc_object *by_id(struct guest *guest, int type, int id)
{
    for (struct ipc_object *object = guest->ipc; object; object = object->next)
        if (object->type == type && object->id == id) return object;
    return NULL;
}

static void remove_object(struct guest *guest, struct ipc_object *object)
{
    struct ipc_object **entry = &guest->ipc;
    while (*entry && *entry != object) entry = &(*entry)->next;
    if (!*entry) return;
    *entry = object->next;
    while (object->messages) {
        struct ipc_message *first = object->messages;
        object->messages = first->next;
        free(first);
    }
    while (object->undo) {
        struct ipc_undo *undo = object->undo;
        object->undo = undo->next;
        free(undo);
    }
    free(object);
}

static long get_object(struct trace_call *call)
{
    const struct task *task = call->task;
    const int key = (int)task->args[0];
    const bool message = call->nr == __NR_msgget;
    const size_t count = message ? 0 : task->args[1];
    const unsigned int flags = (unsigned int)task->args[message ? 1 : 2];
    unsigned int objects = 0;
    for (struct ipc_object *object = call->guest->ipc; object; object = object->next) {
        ++objects;
        struct ipc64_perm *perm = permissions(object);
        if (key == IPC_PRIVATE || object->type != call->nr || perm->key != key) continue;
        if ((flags & (IPC_CREAT | IPC_EXCL)) == (IPC_CREAT | IPC_EXCL)) return -EEXIST;
        if (count && count > object->info.sem.sem_nsems) return -EINVAL;
        if (!allowed(task, object, ((flags >> 6) | (flags >> 3) | flags) & 7)) return -EACCES;
        return object->id;
    }
    if (key != IPC_PRIVATE && !(flags & IPC_CREAT)) return -ENOENT;
    if (!message && (!count || count > SEM_VALUES)) return -EINVAL;
    if (objects >= IPC_OBJECTS || call->guest->next_ipc == INT_MAX) return -ENOSPC;
    struct ipc_object *object = calloc(1, sizeof(*object));
    if (!object) return -ENOMEM;
    object->id = ++call->guest->next_ipc;
    object->type = (int)call->nr;
    struct ipc64_perm *perm = permissions(object);
    perm->key = key;
    perm->uid = perm->cuid = task->euid;
    perm->gid = perm->cgid = task->egid;
    perm->mode = flags & 0777;
    if (message) {
        object->info.msg.msg_qbytes = MSGMNB;
        object->info.msg.msg_ctime = time(NULL);
    } else {
        object->info.sem.sem_nsems = count;
        object->info.sem.sem_ctime = time(NULL);
    }
    object->next = call->guest->ipc;
    call->guest->ipc = object;
    return object->id;
}

static long copy_out(const struct task *task, uintptr_t address, const void *data, size_t length)
{
    return trace_write(task->pid, address, data, length) == (ssize_t)length ? 0 : -EFAULT;
}

static void clear_adjustments(struct ipc_object *object, int index)
{
    for (struct ipc_undo *undo = object->undo; undo; undo = undo->next) {
        if (index < 0) memset(undo->values, 0, sizeof(undo->values));
        else undo->values[index] = 0;
    }
}

static long control(struct trace_call *call)
{
    const struct task *task = call->task;
    bool message = call->nr == __NR_msgctl;
    int operation = (int)task->args[message ? 1 : 2] & ~IPC_64;
    uintptr_t value = task->args[message ? 2 : 3];
    int object_type = message ? __NR_msgget : __NR_semget;
    if (operation == IPC_INFO || operation == (message ? MSG_INFO : SEM_INFO)) {
        int highest = 0, objects = 0, elements = 0;
        for (struct ipc_object *object = call->guest->ipc; object; object = object->next) {
            if (object->type != object_type) continue;
            if (object->id - 1 > highest) highest = object->id - 1;
            ++objects;
            elements += message ? (int)object->info.msg.msg_qnum : (int)object->info.sem.sem_nsems;
        }
        long status;
        if (message) {
            struct msginfo info = {.msgpool = operation == IPC_INFO ? QUEUE_CAPACITY / 1024 : objects,
                .msgmap = operation == IPC_INFO ? MSGMAP : elements, .msgmax = MSGMAX, .msgmnb = MSGMNB,
                .msgmni = IPC_OBJECTS, .msgssz = MSGSSZ, .msgtql = MSGTQL, .msgseg = MSGSEG};
            status = copy_out(task, value, &info, sizeof(info));
        } else {
            struct seminfo info = {.semmap = IPC_OBJECTS * SEM_VALUES, .semmni = IPC_OBJECTS,
                .semmns = IPC_OBJECTS * SEM_VALUES, .semmnu = IPC_OBJECTS * SEM_VALUES, .semmsl = SEM_VALUES,
                .semopm = SEMOPM, .semume = SEMUME, .semusz = operation == IPC_INFO ? SEMUSZ : objects,
                .semvmx = SEMVMX, .semaem = operation == IPC_INFO ? SEMAEM : elements};
            status = copy_out(task, value, &info, sizeof(info));
        }
        return status < 0 ? status : highest;
    }
    const bool any = operation == (message ? MSG_STAT_ANY : SEM_STAT_ANY);
    const bool by_slot = any || operation == (message ? MSG_STAT : SEM_STAT);
    int id = (int)task->args[0];
    if (by_slot && (id < 0 || id == INT_MAX)) return -EINVAL;
    struct ipc_object *object = by_id(call->guest, object_type, id + by_slot);
    if (!object) return -EINVAL;
    struct ipc64_perm *perm = permissions(object);
    if (operation == IPC_RMID) {
        if (!owner(task, object)) return -EPERM;
        remove_object(call->guest, object);
        return 0;
    }
    size_t info_size = message ? sizeof(object->info.msg) : sizeof(object->info.sem);
    if (operation == IPC_STAT || by_slot) {
        if (!any && !allowed(task, object, 4)) return -EACCES;
        long status = copy_out(task, value, &object->info, info_size);
        return status < 0 || !by_slot ? status : object->id;
    }
    if (operation == IPC_SET) {
        if (!owner(task, object)) return -EPERM;
        union {
            struct msqid64_ds msg;
            struct semid64_ds sem;
        } updated;
        if (trace_read(task->pid, value, &updated, info_size) != (ssize_t)info_size) return -EFAULT;
        if (message && updated.msg.msg_qbytes > (task->euid ? MSGMNB : QUEUE_CAPACITY)) return -EPERM;
        const struct ipc64_perm *new_perm = message ? &updated.msg.msg_perm : &updated.sem.sem_perm;
        perm->uid = new_perm->uid;
        perm->gid = new_perm->gid;
        perm->mode = new_perm->mode & 0777;
        if (message) {
            object->info.msg.msg_qbytes = updated.msg.msg_qbytes;
            object->info.msg.msg_ctime = time(NULL);
        } else object->info.sem.sem_ctime = time(NULL);
        return 0;
    }
    if (message) return -EINVAL;
    size_t count = object->info.sem.sem_nsems;
    if (operation == GETALL || operation == SETALL) {
        size_t length = count * sizeof(*object->values);
        if (!allowed(task, object, operation == GETALL ? 4 : 2)) return -EACCES;
        if (operation == GETALL) return copy_out(task, value, object->values, length);
        unsigned short incoming[SEM_VALUES];
        if (trace_read(task->pid, value, incoming, length) != (ssize_t)length) return -EFAULT;
        for (size_t i = 0; i < count; ++i) if (incoming[i] > SEMVMX) return -ERANGE;
        memcpy(object->values, incoming, length);
        for (size_t i = 0; i < count; ++i) object->last[i] = task->group;
        clear_adjustments(object, -1);
        object->info.sem.sem_ctime = time(NULL);
        return 0;
    }
    unsigned int index = (unsigned int)task->args[1];
    if (index >= count) return -EINVAL;
    if (!allowed(task, object, operation == SETVAL ? 2 : 4)) return -EACCES;
    switch (operation) {
    case SETVAL:
        if ((unsigned int)value > SEMVMX) return -ERANGE;
        object->values[index] = (unsigned short)value;
        object->last[index] = task->group;
        clear_adjustments(object, (int)index);
        object->info.sem.sem_ctime = time(NULL);
        return 0;
    case GETVAL:
        return object->values[index];
    case GETPID:
        return object->last[index];
    case GETNCNT: case GETZCNT: {
        long count_waiting = 0;
        for (struct task *other = tasks; other; other = other->next) {
            const struct ipc_wait *wait = other->ipc_wait;
            if (wait && (wait->operation == __NR_semop || wait->operation == __NR_semtimedop) &&
                wait->id == object->id && wait->waiting_on == (int)index &&
                wait->waiting_zero == (operation == GETZCNT)) ++count_waiting;
        }
        return count_waiting;
    }
    default:
        return -EINVAL;
    }
}

static long sem_operations(struct ipc_object *object, const struct task *task, struct ipc_wait *wait,
    bool *block)
{
    unsigned short values[SEM_VALUES];
    size_t length = object->info.sem.sem_nsems * sizeof(*values);
    memcpy(values, object->values, length);
    int changes[SEM_VALUES] = {0};
    bool adjust = false;
    for (size_t i = 0; i < wait->size; ++i) {
        const struct sembuf *op = &wait->operations[i];
        if (op->sem_num >= object->info.sem.sem_nsems) return -EFBIG;
        if (!allowed(task, object, op->sem_op ? 2 : 4)) return -EACCES;
        int result = values[op->sem_num] + op->sem_op;
        if (result < 0 || (!op->sem_op && result)) {
            *block = !(op->sem_flg & IPC_NOWAIT);
            wait->waiting_on = op->sem_num;
            wait->waiting_zero = op->sem_op == 0;
            return -EAGAIN;
        }
        if (result > SEMVMX) return -ERANGE;
        values[op->sem_num] = (unsigned short)result;
        if (op->sem_flg & SEM_UNDO) {
            changes[op->sem_num] -= op->sem_op;
            adjust = true;
        }
    }
    if (adjust) {
        struct ipc_undo *undo = object->undo;
        while (undo && undo->process != task->group) undo = undo->next;
        for (size_t i = 0; i < object->info.sem.sem_nsems; ++i) {
            int value = (undo ? undo->values[i] : 0) + changes[i];
            if (value < -SEMAEM - 1 || value > SEMAEM) return -ERANGE;
        }
        if (!undo) {
            undo = calloc(1, sizeof(*undo));
            if (!undo) return -ENOMEM;
            undo->process = task->group;
            undo->next = object->undo;
            object->undo = undo;
        }
        for (size_t i = 0; i < object->info.sem.sem_nsems; ++i) undo->values[i] += changes[i];
    }
    memcpy(object->values, values, length);
    for (size_t i = 0; i < wait->size; ++i) object->last[wait->operations[i].sem_num] = task->group;
    object->info.sem.sem_otime = time(NULL);
    return 0;
}

static long send_message(struct ipc_object *object, const struct task *task, struct ipc_wait *wait, bool *block)
{
    if (!allowed(task, object, 2)) return -EACCES;
    struct msqid64_ds *info = &object->info.msg;
    if (info->msg_cbytes + wait->size > info->msg_qbytes || info->msg_qnum + 1 > info->msg_qbytes) {
        *block = !(wait->flags & IPC_NOWAIT);
        return -EAGAIN;
    }
    struct ipc_message **position = &object->messages;
    while (*position) position = &(*position)->next;
    *position = wait->message;
    wait->message = NULL;
    ++info->msg_qnum;
    info->msg_cbytes += wait->size;
    info->msg_lspid = task->group;
    info->msg_stime = time(NULL);
    return 0;
}

static long receive_message(struct ipc_object *object, const struct task *task, struct ipc_wait *wait, bool *block)
{
    if (!allowed(task, object, 4)) return -EACCES;
    struct ipc_message **selected = NULL;
    unsigned long limit = 0UL - (unsigned long)wait->message_type;
    for (struct ipc_message **at = &object->messages; *at; at = &(*at)->next) {
        long type = (*at)->type;
        if (wait->message_type >= 0) {
            if (!wait->message_type || ((type == wait->message_type) != !!(wait->flags & MSG_EXCEPT))) {
                selected = at;
                break;
            }
        } else if ((unsigned long)type <= limit && (!selected || type < (*selected)->type)) selected = at;
    }
    if (!selected) {
        *block = !(wait->flags & IPC_NOWAIT);
        return -ENOMSG;
    }
    struct ipc_message *message = *selected;
    if (message->size > wait->size && !(wait->flags & MSG_NOERROR)) return -E2BIG;
    size_t length = message->size < wait->size ? message->size : wait->size;
    if (copy_out(task, wait->response, &message->type, sizeof(message->type)) < 0 ||
        copy_out(task, wait->response + sizeof(message->type), message->data, length) < 0) return -EFAULT;
    struct msqid64_ds *info = &object->info.msg;
    *selected = message->next;
    --info->msg_qnum;
    info->msg_cbytes -= message->size;
    info->msg_lrpid = task->group;
    info->msg_rtime = time(NULL);
    free(message);
    return (long)length;
}

static int64_t monotonic_nanos(void)
{
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (int64_t)now.tv_sec * 1000000000 + now.tv_nsec;
}

static long perform(struct guest *guest, struct task *task, struct ipc_wait *wait, bool *block, bool resumed)
{
    bool message = wait->operation == __NR_msgsnd || wait->operation == __NR_msgrcv;
    struct ipc_object *object = by_id(guest, message ? __NR_msgget : __NR_semget, wait->id);
    if (!object) return resumed ? -EIDRM : -EINVAL;
    if (resumed && wait->deadline && monotonic_nanos() >= wait->deadline) return -EAGAIN;
    if (wait->operation == __NR_msgsnd) return send_message(object, task, wait, block);
    if (wait->operation == __NR_msgrcv) return receive_message(object, task, wait, block);
    return sem_operations(object, task, wait, block);
}

static void free_wait(struct ipc_wait *wait)
{
    if (!wait) return;
    free(wait->message);
    free(wait);
}

static long operation(struct trace_call *call)
{
    struct task *task = call->task;
    bool sending = call->nr == __NR_msgsnd;
    bool semaphore = call->nr == __NR_semop || call->nr == __NR_semtimedop;
    size_t size = task->args[2];
    if (semaphore && (!size || size > SEMOPM)) return size ? -E2BIG : -EINVAL;
    if (sending && size > MSGMAX) return -EINVAL;
    size_t bytes = semaphore ? sizeof(struct sembuf) * size : 0;
    struct ipc_wait *wait = calloc(1, sizeof(*wait) + bytes);
    if (!wait) return -ENOMEM;
    wait->id = (int)task->args[0];
    wait->size = size;
    wait->operation = call->nr;
    wait->flags = semaphore ? 0 : (int)task->args[sending ? 3 : 4];
    wait->response = task->args[1];
    wait->message_type = (long)task->args[3];
    long result = 0;
    if (semaphore) {
        if (trace_read(task->pid, task->args[1], wait->operations, bytes) != (ssize_t)bytes)
            result = -EFAULT;
        if (!result && call->nr == __NR_semtimedop && task->args[3]) {
            struct timespec timeout;
            if (trace_read(task->pid, task->args[3], &timeout, sizeof(timeout)) != sizeof(timeout)) result = -EFAULT;
            else if (timeout.tv_sec < 0 || timeout.tv_nsec < 0 || timeout.tv_nsec >= 1000000000)
                result = -EINVAL;
            else {
                int64_t now = monotonic_nanos();
                wait->deadline = timeout.tv_sec >= (INT64_MAX - now) / 1000000000 ? INT64_MAX :
                    now + (int64_t)timeout.tv_sec * 1000000000 + timeout.tv_nsec;
            }
        }
    } else if (sending) {
        wait->message = malloc(sizeof(*wait->message) + size);
        if (!wait->message) result = -ENOMEM;
        else {
            wait->message->next = NULL;
            wait->message->size = size;
            if (trace_read(task->pid, task->args[1], &wait->message->type, sizeof(long) + size) != (ssize_t)(sizeof(long) + size))
                result = -EFAULT;
            else if (wait->message->type <= 0) result = -EINVAL;
        }
    } else if (wait->flags & MSG_COPY) result = -ENOSYS;
    bool block = false;
    if (!result) result = perform(call->guest, task, wait, &block, false);
    if (block) task->ipc_wait = wait;
    else free_wait(wait);
    return result;
}

void guest_queue_enter(struct trace_call *call)
{
    long status;
    if (call->nr == __NR_semget || call->nr == __NR_msgget) status = get_object(call);
    else if (call->nr == __NR_semctl || call->nr == __NR_msgctl) status = control(call);
    else status = operation(call);
    trace_answer(call, status);
}

bool guest_queue_result(struct guest *guest, struct task *task, long *result)
{
    if (!task->ipc_wait) return false;
    bool blocking = false;
    *result = perform(guest, task, task->ipc_wait, &blocking, true);
    if (blocking) return false;
    free_wait(task->ipc_wait);
    task->ipc_wait = NULL;
    return true;
}

bool guest_queue_timeout(const struct task *task)
{
    return task->ipc_wait && task->ipc_wait->deadline;
}

void guest_queue_interrupt(struct task *task)
{
    free_wait(task->ipc_wait);
    task->ipc_wait = NULL;
}

void guest_queue_release(struct guest *guest, struct task *task)
{
    guest_queue_interrupt(task);
    if (task->group != task->pid) return;
    for (struct ipc_object *object = guest->ipc; object; object = object->next) {
        struct ipc_undo **next = &object->undo;
        while (*next && (*next)->process != task->group) next = &(*next)->next;
        if (!*next) continue;
        struct ipc_undo *undo = *next;
        *next = undo->next;
        for (size_t i = 0; i < object->info.sem.sem_nsems; ++i) {
            if (!undo->values[i]) continue;
            int value = object->values[i] + undo->values[i];
            object->values[i] = (unsigned short)(value < 0 ? 0 : value > SEMVMX ? SEMVMX : value);
            object->last[i] = task->group;
        }
        object->info.sem.sem_otime = time(NULL);
        free(undo);
    }
}

void guest_queue_report(const struct guest *guest, FILE *output, bool message)
{
    fputs(message ? "key msqid perms cbytes qnum lspid lrpid uid gid cuid cgid stime rtime ctime\n"
        : "key semid perms nsems uid gid cuid cgid otime ctime\n", output);
    for (struct ipc_object *object = guest->ipc; object; object = object->next) {
        if ((object->type == __NR_msgget) != message) continue;
        const struct ipc64_perm *perm = permissions(object);
        fprintf(output, "%d %d %o ", perm->key, object->id, perm->mode);
        if (message) {
            const struct msqid64_ds *info = &object->info.msg;
            fprintf(output, "%llu %llu %d %d %u %u %u %u %lld %lld %lld\n",
                (unsigned long long)info->msg_cbytes, (unsigned long long)info->msg_qnum,
                info->msg_lspid, info->msg_lrpid, perm->uid, perm->gid, perm->cuid, perm->cgid,
                (long long)info->msg_stime, (long long)info->msg_rtime, (long long)info->msg_ctime);
        } else {
            const struct semid64_ds *info = &object->info.sem;
            fprintf(output, "%llu %u %u %u %u %lld %lld\n", (unsigned long long)info->sem_nsems,
                perm->uid, perm->gid, perm->cuid, perm->cgid, (long long)info->sem_otime, (long long)info->sem_ctime);
        }
    }
}

void guest_queue_finish(struct guest *guest)
{
    while (guest->ipc) remove_object(guest, guest->ipc);
}
