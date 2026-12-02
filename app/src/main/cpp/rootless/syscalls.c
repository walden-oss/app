// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <asm-generic/ioctls.h>
#include <asm-generic/termbits.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/sched.h>
#include <linux/stat.h>
#include <stddef.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <unistd.h>

static uintptr_t arg(const struct trace_call *call, unsigned int index)
{
    return call->task->args[index];
}

static int resolve_arg(struct trace_call *call, int dir, unsigned int path, bool follow, char host[PATH_MAX])
{
    char input[PATH_MAX], guest[PATH_MAX];
    int status = trace_string(call->task->pid, arg(call, path), input);
    if (status < 0) return status;
    return guest_path(call->guest, call->task, dir, input, follow, guest, host);
}

static int mapped_arg(struct trace_call *call, unsigned int path, const char *host)
{
    if (!*host) return 0;
    uintptr_t address = trace_push(call, host, strlen(host) + 1);
    if (!address) return -EFAULT;
    trace_arg(call, path, address);
    return 0;
}

static int path_arg(struct trace_call *call, int dir, unsigned int path, bool follow)
{
    char host[PATH_MAX];
    int status = resolve_arg(call, dir, path, follow, host);
    return status < 0 ? status : mapped_arg(call, path, host);
}

static int anchor_arg(struct trace_call *call, int dir, unsigned int path, bool follow)
{
    char host[PATH_MAX], anchor[PATH_MAX];
    int status = resolve_arg(call, dir, path, follow, host);
    if (status < 0) return status;
    const char *target = guest_link_backing(call->guest, host, anchor) ? anchor : host;
    if (guest_link_count(call->guest, target))
        strcpy(call->task->replaced_link, target);
    return mapped_arg(call, path, target);
}

static int descriptor_path(const struct trace_call *call, int descriptor, char host[PATH_MAX])
{
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/fd/%d", call->task->pid, descriptor);
    ssize_t length = readlink(path, host, PATH_MAX - 1);
    if (length < 0) return -errno;
    host[length] = 0;
    return 0;
}

static int open_temporary(struct trace_call *call, int directory, int flags)
{
    char host[PATH_MAX];
    int status = resolve_arg(call, directory, 1, true, host);
    if (status < 0) return status;
    if (!(flags & (O_WRONLY | O_RDWR))) return -EINVAL;
    struct stat requested, scratch;
    if (stat(host, &requested) != 0) return -errno;
    if (!S_ISDIR(requested.st_mode)) return -ENOTDIR;
    if (access(host, W_OK | X_OK) != 0) return -errno;
    if (stat(call->guest->proc, &scratch) != 0) return -errno;
    if (requested.st_dev != scratch.st_dev) return mapped_arg(call, 1, host);
    int size = snprintf(host, sizeof(host), "%s/.tmp-%s%lu", call->guest->proc,
        flags & O_EXCL ? "private-" : "", ++call->guest->next_temporary);
    if (size < 0 || size >= PATH_MAX) return -ENAMETOOLONG;
    trace_arg(call, 2, (flags & ~O_TMPFILE) | O_CREAT | O_EXCL | O_NOFOLLOW);
    return mapped_arg(call, 1, host);
}

static int link_source(struct trace_call *call, char source[PATH_MAX])
{
    unsigned int flags = (unsigned int)arg(call, 4);
    int status = resolve_arg(call, (int)arg(call, 0), 1, flags & AT_SYMLINK_FOLLOW, source);
    if (status < 0) return status;
    if (!*source && flags & AT_EMPTY_PATH)
        return descriptor_path(call, (int)arg(call, 0), source);
    const char prefix[] = "/proc/thread-self/fd/";
    if ((flags & AT_SYMLINK_FOLLOW) && !strncmp(source, prefix, sizeof(prefix) - 1)) {
        const char *number = source + sizeof(prefix) - 1;
        char *end;
        long fd = strtol(number, &end, 10);
        if (end != number && !*end && fd >= 0 && fd <= INT_MAX)
            return descriptor_path(call, (int)fd, source);
    }
    return 0;
}

static int rename_link(struct trace_call *call, int from, int to)
{
    char source[PATH_MAX], target[PATH_MAX], incoming[PATH_MAX];
    int status = resolve_arg(call, from, 1, false, source);
    if (status < 0) return status;
    status = resolve_arg(call, to, 3, false, target);
    if (status < 0) return status;
    if (!(call->nr == __NR_renameat2 && arg(call, 4)) &&
        guest_link_backing(call->guest, target, call->task->replaced_link) &&
        guest_link_backing(call->guest, source, incoming) && !strcmp(call->task->replaced_link, incoming)) {
        trace_answer(call, 0);
        return 0;
    }
    status = mapped_arg(call, 1, source);
    return status < 0 ? status : mapped_arg(call, 3, target);
}

static int read_link(struct trace_call *call)
{
    char input[PATH_MAX], guest[PATH_MAX], host[PATH_MAX], target[PATH_MAX];
    int dir = (int)arg(call, 0);
    size_t capacity = (size_t)arg(call, 3);
    if (!capacity) return -EINVAL;
    int status = trace_string(call->task->pid, arg(call, 1), input);
    if (status < 0 || !*input) return status;
    status = guest_path(call->guest, call->task, dir, input, false, guest, host);
    if (status < 0) return status;
    if (guest_link_backing(call->guest, host, target)) return -EINVAL;
    status = guest_proc_link(call->guest, call->task, guest, target);
    if (status < 0) return status;
    if (!status) return path_arg(call, dir, 1, false);
    size_t size = strlen(target);
    if (size > capacity) size = capacity;
    if (trace_write(call->task->pid, arg(call, 2), target, size) != (ssize_t)size) return -EFAULT;
    trace_answer(call, (long)size);
    return 0;
}

static int socket_path(struct trace_call *call, unsigned int address, unsigned int length)
{
    struct sockaddr_un un;
    size_t size = (size_t)arg(call, length);
    if (!arg(call, address) || size < sizeof(un.sun_family)) return 0;
    if (size > sizeof(un)) size = sizeof(un);
    memset(&un, 0, sizeof(un));
    if (trace_read(call->task->pid, arg(call, address), &un, size) != (ssize_t)size) return -EFAULT;
    if (un.sun_family != AF_UNIX || !un.sun_path[0]) return 0;
    if (!memchr(un.sun_path, 0, sizeof(un.sun_path))) return -ENAMETOOLONG;
    char guest[PATH_MAX], host[PATH_MAX];
    int status = guest_path(call->guest, call->task, AT_FDCWD, un.sun_path, true, guest, host);
    if (status < 0) return status;
    status = guest_socket_name(call->guest, host, un.sun_path, sizeof(un.sun_path));
    if (status < 0) return status;
    size = offsetof(struct sockaddr_un, sun_path) + strlen(un.sun_path) + 1;
    uintptr_t mapped = trace_push(call, &un, size);
    if (!mapped) return -EFAULT;
    trace_arg(call, address, mapped);
    trace_arg(call, length, size);
    return 0;
}

static void socket_name_result(struct trace_call *call, unsigned int address, unsigned int length)
{
    pid_t pid = call->task->pid;
    uintptr_t destination = arg(call, address);
    uintptr_t length_address = arg(call, length);
    socklen_t size, requested = call->task->socket_length;
    if (!destination || !length_address || requested <= offsetof(struct sockaddr_un, sun_path) ||
        trace_read(pid, length_address, &size, sizeof(size)) != sizeof(size)) return;
    if (size > requested || size > sizeof(struct sockaddr_un) || size <= offsetof(struct sockaddr_un, sun_path))
        return;
    struct sockaddr_un name = {0};
    if (trace_read(pid, destination, &name, size) != (ssize_t)size ||
        name.sun_family != AF_UNIX || name.sun_path[0] != '/' ||
        !memchr(name.sun_path, 0, sizeof(name.sun_path))) return;
    char guest_name[PATH_MAX];
    if (guest_reverse(call->guest, call->task, name.sun_path, guest_name) < 0) return;
    size_t bytes = strlen(guest_name) + 1;
    if (bytes > sizeof(name.sun_path)) return;
    memcpy(name.sun_path, guest_name, bytes);
    size = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + bytes);
    if (trace_write(pid, destination, &name, size < requested ? size : requested) >= 0)
        trace_write(pid, length_address, &size, sizeof(size));
}

static void virtual_credentials(struct trace_call *call, uintptr_t address)
{
    struct ucred credentials;
    pid_t caller = call->task->pid;
    if (trace_read(caller, address, &credentials, sizeof(credentials)) != sizeof(credentials)) return;
    const struct task *peer = find_task(credentials.pid);
    if (!peer || !peer->announced || credentials.uid != call->guest->host_uid) return;
    credentials.uid = peer->euid;
    credentials.gid = peer->egid;
    trace_write(caller, address, &credentials, sizeof(credentials));
}

static void socket_credentials(struct trace_call *call)
{
    if ((int)arg(call, 1) != SOL_SOCKET || (int)arg(call, 2) != SO_PEERCRED) return;
    socklen_t length;
    if (trace_read(call->task->pid, arg(call, 4), &length, sizeof(length)) == sizeof(length) &&
        length >= sizeof(struct ucred))
        virtual_credentials(call, arg(call, 3));
}

static void message_credentials(struct trace_call *call)
{
    struct msghdr message;
    pid_t pid = call->task->pid;
    if (trace_read(pid, arg(call, 1), &message, sizeof(message)) != sizeof(message) ||
        !message.msg_control || message.msg_controllen > 65536) return;
    uintptr_t controls = (uintptr_t)message.msg_control;
    size_t remaining = message.msg_controllen;
    while (remaining >= sizeof(struct cmsghdr)) {
        struct cmsghdr header;
        if (trace_read(pid, controls, &header, sizeof(header)) != sizeof(header) ||
            header.cmsg_len < CMSG_LEN(0) || header.cmsg_len > remaining) break;
        if (header.cmsg_level == SOL_SOCKET && header.cmsg_type == SCM_CREDENTIALS &&
            header.cmsg_len >= CMSG_LEN(sizeof(struct ucred)))
            virtual_credentials(call, controls + CMSG_LEN(0));
        size_t space = CMSG_ALIGN(header.cmsg_len);
        if (space > remaining) break;
        controls += space;
        remaining -= space;
    }
}

static int prepare_terminal_ioctl(struct trace_call *call)
{
    unsigned long legacy;
    switch (arg(call, 1)) {
    case TCGETS2: legacy = TCGETS; break;
    case TCSETS2: legacy = TCSETS; break;
    case TCSETSW2: legacy = TCSETSW; break;
    case TCSETSF2: legacy = TCSETSF; break;
    default: return 0;
    }
    if (legacy != TCGETS) {
        struct termios2 attributes;
        if (trace_read(call->task->pid, arg(call, 2), &attributes, sizeof(attributes)) != sizeof(attributes))
            return -EFAULT;
        if ((attributes.c_cflag & CBAUD) == BOTHER || ((attributes.c_cflag >> IBSHIFT) & CBAUD) == BOTHER)
            return -EINVAL;
    }
    trace_arg(call, 1, legacy);
    return 0;
}

static unsigned int baud_rate(unsigned int selector)
{
    static const unsigned int rates[] = {0, 50, 75, 110, 134, 150, 200, 300,
        600, 1200, 1800, 2400, 4800, 9600, 19200, 38400};
    static const unsigned int extended[] = {0, 57600, 115200, 230400, 460800, 500000, 576000,
        921600, 1000000, 1152000, 1500000, 2000000, 2500000, 3000000, 3500000, 4000000};
    return selector & CBAUDEX ? extended[selector & 15] : rates[selector & 15];
}

static void finish_terminal_ioctl(struct trace_call *call)
{
    if (arg(call, 1) != TCGETS2) return;
    pid_t pid = call->task->pid;
    struct termios attributes;
    uintptr_t address = arg(call, 2);
    if (trace_read(pid, address, &attributes, sizeof(attributes)) != sizeof(attributes)) {
        trace_arg(call, 0, (uintptr_t)-EFAULT);
        return;
    }
    unsigned int input = (attributes.c_cflag >> IBSHIFT) & CBAUD;
    unsigned int output = attributes.c_cflag & CBAUD;
    speed_t speeds[2] = {baud_rate(input ? input : output), baud_rate(output)};
    if (trace_write(pid, address + offsetof(struct termios2, c_ispeed), speeds, sizeof(speeds)) != sizeof(speeds))
        trace_arg(call, 0, (uintptr_t)-EFAULT);
}

static long identity(struct trace_call *call, bool uid)
{
    struct task *task = call->task;
    unsigned int real = uid ? task->uid : task->gid;
    unsigned int effective = uid ? task->euid : task->egid;
    unsigned int saved = uid ? task->suid : task->sgid;
    unsigned int *filesystem = uid ? &task->fsuid : &task->fsgid;
    unsigned int first = (unsigned int)arg(call, 0);
    unsigned int second = (unsigned int)arg(call, 1);
    unsigned int third = (unsigned int)arg(call, 2);
    bool privileged = task->euid == 0;
    const long nr = call->nr;
    if (nr == __NR_setfsuid || nr == __NR_setfsgid) {
        // These IDs belong to the virtual guest. Android still checks files using the app's credentials.
        unsigned int previous = *filesystem;
        if (first != UINT32_MAX && (privileged || first == real || first == effective || first == saved))
            *filesystem = first;
        return previous;
    }
    if (nr == __NR_getresuid || nr == __NR_getresgid) {
        const unsigned int values[] = {real, effective, saved};
        for (size_t i = 0; i < 3; ++i)
            if (trace_write(task->pid, arg(call, (unsigned int)i), &values[i], sizeof(values[i])) != sizeof(values[i])) return -EFAULT;
        return 0;
    }
    if (nr == __NR_setuid || nr == __NR_setgid) {
        if (first == UINT32_MAX) return -EINVAL;
        if (!privileged && first != real && first != saved) return -EPERM;
        if (privileged) real = saved = first;
        effective = first;
    } else {
        if (nr == __NR_setreuid || nr == __NR_setregid) {
            if (first != UINT32_MAX && !privileged && first != real && first != effective) return -EPERM;
            if (second != UINT32_MAX && !privileged && second != real && second != effective && second != saved) return -EPERM;
            if (first != UINT32_MAX || (second != UINT32_MAX && second != real))
                saved = second == UINT32_MAX ? effective : second;
            third = UINT32_MAX;
        } else if ((first == UINT32_MAX || first == real) &&
                   (second == UINT32_MAX || (second == effective && second == *filesystem)) &&
                   (third == UINT32_MAX || third == saved)) {
            return 0;
        } else if (!privileged) {
            const unsigned int desired[] = {first, second, third};
            for (size_t i = 0; i < 3; ++i)
                if (desired[i] != UINT32_MAX && desired[i] != real && desired[i] != effective && desired[i] != saved)
                    return -EPERM;
        }
        if (first != UINT32_MAX) real = first;
        if (second != UINT32_MAX) effective = second;
        if (third != UINT32_MAX) saved = third;
    }
    *filesystem = effective;
    if (uid) {
        task->uid = real;
        task->euid = effective;
        task->suid = saved;
    } else {
        task->gid = real;
        task->egid = effective;
        task->sgid = saved;
    }
    return 0;
}

static long supplementary_groups(struct trace_call *call, int count)
{
    struct task *task = call->task;
    if (count < 0 || count > 65536) return -EINVAL;
    if (call->nr == __NR_getgroups) {
        if (!count) return (long)task->group_count;
        if ((size_t)count < task->group_count) return -EINVAL;
        size_t size = task->group_count * sizeof(*task->groups);
        if (size && trace_write(task->pid, arg(call, 1), task->groups, size) != (ssize_t)size) return -EFAULT;
        return (long)task->group_count;
    }
    if (task->euid) return -EPERM;
    size_t size = (size_t)count * sizeof(*task->groups);
    gid_t *groups = size ? malloc(size) : NULL;
    if (size && !groups) return -ENOMEM;
    if (size && trace_read(task->pid, arg(call, 1), groups, size) != (ssize_t)size) {
        free(groups);
        return -EFAULT;
    }
    for (int i = 0; i < count; ++i) {
        if (groups[i] == (gid_t)-1) {
            free(groups);
            return -EINVAL;
        }
    }
    free(task->groups);
    task->groups = groups;
    task->group_count = (size_t)count;
    return 0;
}

static bool guest_pid(pid_t pid)
{
    const struct task *target = find_task(pid);
    return target && target->announced;
}

static long signal_group(struct trace_call *call, pid_t selector, int signal)
{
    if (signal < 0 || signal >= NSIG) return -EINVAL;
    if (selector == INT_MIN) return -ESRCH;
    const pid_t group = selector ? -selector : getpgid(call->task->pid);
    if (group < 0) return -ESRCH;
    bool delivered = false;
    for (struct task *task = tasks; task; task = task->next) {
        if (!task->announced || task->pid != task->group) continue;
        if (selector == -1 && task->pid == call->task->group) continue;
        if (selector != -1 && getpgid(task->pid) != group) continue;
        delivered |= kill(task->pid, signal) == 0;
        if (signal) guest_interrupt(task);
    }
    return delivered ? 0 : -ESRCH;
}

void guest_syscall_enter(struct trace_call *call)
{
    struct task *task = call->task;
    int status = 0;
    task->replaced_link[0] = 0;
    const int d0 = (int)arg(call, 0), d2 = (int)arg(call, 2);
    switch (call->nr) {
    case __NR_execve:
        status = guest_exec(call, AT_FDCWD, arg(call, 0), arg(call, 1), arg(call, 2), 0);
        break;
    case __NR_execveat:
        status = guest_exec(call, d0, arg(call, 1), arg(call, 2), arg(call, 3), (int)arg(call, 4));
        break;
    case __NR_openat: {
        int flags = (int)arg(call, 2);
        if ((flags & O_TMPFILE) == O_TMPFILE) {
            status = open_temporary(call, d0, flags);
            break;
        }
        bool exclusive = (flags & (O_CREAT | O_EXCL)) == (O_CREAT | O_EXCL);
        status = exclusive ? path_arg(call, d0, 1, false)
            : anchor_arg(call, d0, 1, !(flags & O_NOFOLLOW));
        break;
    }
#ifdef __NR_openat2
    case __NR_openat2: {
        uint64_t flags;
        if (arg(call, 3) < sizeof(flags) ||
            trace_read(task->pid, arg(call, 2), &flags, sizeof(flags)) != sizeof(flags)) status = -EFAULT;
        else status = path_arg(call, d0, 1, !(flags & O_NOFOLLOW) && (flags & (O_CREAT | O_EXCL)) != (O_CREAT | O_EXCL));
        break;
    }
#endif
    case __NR_newfstatat:
        if (arg(call, 1) || !(arg(call, 3) & AT_EMPTY_PATH))
            status = anchor_arg(call, d0, 1, !(arg(call, 3) & AT_SYMLINK_NOFOLLOW));
        break;
    case __NR_statx:
        if (arg(call, 1) || !(arg(call, 2) & AT_EMPTY_PATH))
            status = anchor_arg(call, d0, 1, !(arg(call, 2) & AT_SYMLINK_NOFOLLOW));
        break;
    case __NR_unlinkat: {
        char host[PATH_MAX];
        status = resolve_arg(call, d0, 1, false, host);
        if (!status) {
            guest_link_backing(call->guest, host, task->replaced_link);
            status = mapped_arg(call, 1, host);
        }
        break;
    }
    case __NR_mkdirat: case __NR_mknodat:
        status = path_arg(call, d0, 1, false);
        break;
    case __NR_faccessat: case __NR_fchmodat:
        status = path_arg(call, d0, 1, true);
        break;
#ifdef __NR_faccessat2
    case __NR_faccessat2:
        status = path_arg(call, d0, 1, !(arg(call, 3) & AT_SYMLINK_NOFOLLOW));
        break;
#endif
#ifdef __NR_fchmodat2
    case __NR_fchmodat2:
        status = path_arg(call, d0, 1, !(arg(call, 3) & AT_SYMLINK_NOFOLLOW));
        break;
#endif
    case __NR_utimensat:
        if (arg(call, 1)) status = path_arg(call, d0, 1, !(arg(call, 3) & AT_SYMLINK_NOFOLLOW));
        break;
    case __NR_renameat: case __NR_renameat2:
        status = rename_link(call, d0, d2);
        break;
    case __NR_linkat:
        status = path_arg(call, d0, 1, arg(call, 4) & AT_SYMLINK_FOLLOW);
        if (!status) status = path_arg(call, d2, 3, false);
        break;
    case __NR_symlinkat:
        status = path_arg(call, (int)arg(call, 1), 2, false);
        break;
    case __NR_ioctl:
        status = prepare_terminal_ioctl(call);
        break;
    case __NR_readlinkat:
        status = read_link(call);
        break;
    case __NR_chdir: case __NR_statfs: case __NR_truncate:
    case __NR_getxattr: case __NR_listxattr: case __NR_setxattr: case __NR_removexattr:
        status = path_arg(call, AT_FDCWD, 0, true);
        break;
    case __NR_lgetxattr: case __NR_llistxattr: case __NR_lsetxattr: case __NR_lremovexattr:
        status = path_arg(call, AT_FDCWD, 0, false);
        break;
    case __NR_inotify_add_watch:
        status = path_arg(call, AT_FDCWD, 1, !(arg(call, 2) & 0x02000000u));
        break;
    case __NR_getsockname: case __NR_getpeername: case __NR_accept: case __NR_accept4:
        if (call->nr == __NR_accept) {
            call->nr = __NR_accept4;
            trace_arg(call, 3, 0);
        }
        task->socket_length = 0;
        if (arg(call, 1) && arg(call, 2))
            trace_read(task->pid, arg(call, 2), &task->socket_length, sizeof(task->socket_length));
        break;
    case __NR_bind: case __NR_connect:
        status = socket_path(call, 1, 2);
        break;
    case __NR_sendto:
        status = socket_path(call, 4, 5);
        break;
    case __NR_kill:
        if (d0 <= 0) trace_answer(call, signal_group(call, d0, (int)arg(call, 1)));
        else if (!guest_pid(d0)) trace_answer(call, -ESRCH);
        else if ((int)arg(call, 1) > 0 && (int)arg(call, 1) < NSIG) guest_interrupt(find_task(d0));
        break;
    case __NR_tkill: case __NR_rt_sigqueueinfo:
    case __NR_process_vm_readv: case __NR_process_vm_writev:
#ifdef __NR_pidfd_open
    case __NR_pidfd_open:
#endif
        if (!guest_pid(d0)) trace_answer(call, -ESRCH);
        break;
    case __NR_tgkill: case __NR_rt_tgsigqueueinfo:
        if (!guest_pid(d0) || !guest_pid((int)arg(call, 1))) trace_answer(call, -ESRCH);
        break;
    case __NR_prctl:
        if (d0 == PR_SET_NAME && arg(call, 4) == WALDEN_AUXV_TAG && !task->auxv_size) {
            size_t size = arg(call, 3);
            if (size && size <= sizeof(task->auxv) && size % (2 * sizeof(uintptr_t)) == 0 &&
                trace_read(task->pid, arg(call, 2), task->auxv, size) == (ssize_t)size)
                task->auxv_size = size;
            // These arguments belong to the loader. The kernel receives only the name.
            trace_arg(call, 2, 0);
            trace_arg(call, 3, 0);
            trace_arg(call, 4, 0);
        } else if (d0 == PR_GET_AUXV && task->auxv_size) {
            size_t n = arg(call, 2) < task->auxv_size ? arg(call, 2) : task->auxv_size;
            trace_answer(call, n && trace_write(task->pid, arg(call, 1), task->auxv, n) != (ssize_t)n
                ? -EFAULT : (long)task->auxv_size);
        }
        break;
    case __NR_getuid: trace_answer(call, task->uid); break;
    case __NR_geteuid: trace_answer(call, task->euid); break;
    case __NR_getgid: trace_answer(call, task->gid); break;
    case __NR_getegid: trace_answer(call, task->egid); break;
    case __NR_getgroups: case __NR_setgroups:
        trace_answer(call, supplementary_groups(call, d0));
        break;
    case __NR_getresuid: case __NR_setuid: case __NR_setreuid: case __NR_setresuid: case __NR_setfsuid:
        trace_answer(call, identity(call, true));
        break;
    case __NR_getresgid: case __NR_setgid: case __NR_setregid: case __NR_setresgid: case __NR_setfsgid:
        trace_answer(call, identity(call, false));
        break;
    case __NR_fchownat:
        status = path_arg(call, d0, 1, !(arg(call, 4) & AT_SYMLINK_NOFOLLOW));
        if (!status && !task->euid) {
            trace_arg(call, 2, (uintptr_t)-1);
            trace_arg(call, 3, (uintptr_t)-1);
        }
        break;
    case __NR_fchown:
        if (!task->euid) {
            trace_arg(call, 1, (uintptr_t)-1);
            trace_arg(call, 2, (uintptr_t)-1);
        }
        break;
#ifdef __NR_clone3
    case __NR_clone3:
#endif
    case __NR_set_robust_list: case __NR_get_robust_list:
        trace_answer(call, -ENOSYS);
        break;
    case __NR_msgget: case __NR_msgctl: case __NR_msgsnd: case __NR_msgrcv:
    case __NR_semget: case __NR_semctl: case __NR_semop: case __NR_semtimedop:
        guest_queue_enter(call);
        break;
    case __NR_shmget: case __NR_shmctl: case __NR_shmat: case __NR_shmdt:
        guest_shm_enter(call);
        break;
#ifdef __NR_rseq
    case __NR_rseq:
        trace_answer(call, -ENOSYS);
        break;
#endif

    case __NR_mount: case __NR_umount2: case __NR_pivot_root: case __NR_chroot:
    case __NR_setns: case __NR_unshare: case __NR_open_by_handle_at: case __NR_name_to_handle_at:
    case __NR_quotactl: case __NR_acct: case __NR_swapon: case __NR_swapoff:
    case __NR_ptrace:
#ifdef __NR_io_uring_setup
    case __NR_io_uring_setup: case __NR_io_uring_enter: case __NR_io_uring_register:
#endif
#ifdef __NR_fsopen
    case __NR_fsopen: case __NR_fsconfig: case __NR_fsmount: case __NR_fspick:
    case __NR_open_tree: case __NR_move_mount:
#endif
        trace_answer(call, -EPERM);
        break;
    default:
        break;
    }
    if (status < 0) trace_answer(call, status);
}

void guest_syscall_exit(struct trace_call *call)
{
    const long result = call->result;
    if (call->task->emulated) return;
    if (call->nr == __NR_linkat && (result == -EPERM || result == -EACCES ||
        (result == -ENOENT && (arg(call, 4) & AT_EMPTY_PATH)))) {
        char source[PATH_MAX], target[PATH_MAX];
        int status = link_source(call, source);
        if (status == 0) status = resolve_arg(call, (int)arg(call, 2), 3, false, target);
        if (status == 0) {
            status = guest_link_temporary(call->guest, source, target);
            if (status == -EXDEV) status = guest_link_create(call->guest, source, target);
        }
        trace_arg(call, 0, (uintptr_t)status);
        return;
    }
    if (result < 0) return;
    if (call->nr == __NR_getsockname || call->nr == __NR_getpeername ||
        call->nr == __NR_accept || call->nr == __NR_accept4) socket_name_result(call, 1, 2);
    if (call->nr == __NR_ioctl) finish_terminal_ioctl(call);
    if (call->nr == __NR_getsockopt) socket_credentials(call);
    else if (call->nr == __NR_recvmsg) message_credentials(call);
    if (call->task->replaced_link[0] && (call->nr == __NR_unlinkat || call->nr == __NR_renameat ||
        (call->nr == __NR_renameat2 && arg(call, 4) == 0)))
        guest_link_removed(call->guest, call->task->replaced_link);
    unsigned int links = 0;
    if (call->nr == __NR_fstat || call->nr == __NR_newfstatat || call->nr == __NR_statx) {
        links = guest_link_count(call->guest, call->task->replaced_link);
        if (call->nr == __NR_fstat || !links) {
            char fd[PATH_MAX];
            char name[PATH_MAX];
            bool descriptor = call->nr == __NR_fstat || !arg(call, 1) ||
                (trace_string(call->task->pid, arg(call, 1), name) == 0 && !name[0]);
            if (descriptor && descriptor_path(call, (int)arg(call, 0), fd) == 0)
                links = guest_link_count(call->guest, fd);
        }
    }
    if (call->nr == __NR_getcwd && result > 0 && result <= PATH_MAX) {
        char host[PATH_MAX], path[PATH_MAX];
        if (trace_read(call->task->pid, arg(call, 0), host, (size_t)result) == result && host[result - 1] == 0) {
            int status = guest_reverse(call->guest, call->task, host, path);
            if (status < 0) trace_arg(call, 0, (uintptr_t)status);
            else {
                size_t size = strlen(path) + 1;
                if (trace_write(call->task->pid, arg(call, 0), path, size) == (ssize_t)size)
                    trace_arg(call, 0, size);
            }
        }
    } else if (call->nr == __NR_fstat || call->nr == __NR_newfstatat) {
        uintptr_t out = arg(call, call->nr == __NR_fstat ? 1 : 2);
        struct stat info;
        if (trace_read(call->task->pid, out, &info, sizeof(info)) == sizeof(info)) {
            if (info.st_uid == call->guest->host_uid) info.st_uid = call->guest->uid;
            if (links) info.st_nlink = links;
            if (info.st_gid == call->guest->host_gid) info.st_gid = call->guest->gid;
            trace_write(call->task->pid, out, &info, sizeof(info));
        }
    } else if (call->nr == __NR_statx) {
        uintptr_t out = arg(call, 4);
        struct statx info;
        if (trace_read(call->task->pid, out, &info, sizeof(info)) == sizeof(info)) {
            if (info.stx_uid == call->guest->host_uid) info.stx_uid = call->guest->uid;
            if (links) info.stx_nlink = links;
            if (info.stx_gid == call->guest->host_gid) info.stx_gid = call->guest->gid;
            trace_write(call->task->pid, out, &info, sizeof(info));
        }
    }
}
