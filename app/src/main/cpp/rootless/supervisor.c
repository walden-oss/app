// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <unistd.h>

#ifndef PTRACE_GET_SYSCALL_INFO
#define PTRACE_GET_SYSCALL_INFO 0x420e
#endif
#ifndef NT_ARM_SYSTEM_CALL
#define NT_ARM_SYSTEM_CALL 0x404
#endif

struct syscall_info {
    uint8_t op, pad[3];
    uint32_t arch;
    uint64_t ip, sp;
    uint64_t payload[8];
};

struct task *tasks;
static volatile sig_atomic_t stopping;
static size_t ipc_waiters;

struct task *find_task(pid_t pid)
{
    for (struct task *task = tasks; task; task = task->next) if (task->pid == pid) return task;
    return NULL;
}

pid_t thread_group(pid_t pid)
{
    char path[64], line[128];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    FILE *file = fopen(path, "re");
    if (!file) return pid;
    pid_t group = pid;
    while (fgets(line, sizeof(line), file))
        if (sscanf(line, "Tgid: %d", &group) == 1) break;
    fclose(file);
    return group;
}

static struct task *new_task(pid_t pid)
{
    struct task *task = calloc(1, sizeof(*task));
    if (!task) return NULL;
    task->pid = pid;
    task->group = pid;
    task->call = -1;
    task->next = tasks;
    tasks = task;
    return task;
}

static void remove_task(struct guest *guest, struct task *task)
{
    struct task **node = &tasks;
    while (*node && *node != task) node = &(*node)->next;
    if (!*node) return;
    *node = task->next;
    guest_shm_release(guest, task, task->pid == task->group);
    if (task->ipc_blocked) --ipc_waiters;
    guest_queue_release(guest, task);
    guest_proc_remove(guest, task->pid);
    free(task->groups);
    free(task);
}

static ssize_t remote_transfer(pid_t pid, uintptr_t address, void *data, size_t length, bool write)
{
    size_t done = 0;
    while (done < length) {
        struct iovec local = {(char *)data + done, length - done};
        struct iovec remote = {(void *)(address + done), length - done};
        ssize_t count = write ? process_vm_writev(pid, &local, 1, &remote, 1, 0)
            : process_vm_readv(pid, &local, 1, &remote, 1, 0);
        if (count > 0) {
            done += (size_t)count;
            continue;
        }
        uintptr_t off = address + done;
        uintptr_t aligned = off & ~(sizeof(long) - 1);
        size_t skip = off - aligned;
        size_t span = sizeof(long) - skip;
        if (span > length - done) span = length - done;
        long word = 0;
        if (!write || skip || span != sizeof(word)) {
            errno = 0;
            word = ptrace(PTRACE_PEEKDATA, pid, (void *)aligned, 0);
            if (word == -1 && errno) return done ? (ssize_t)done : -1;
        }
        if (write) {
            memcpy((char *)&word + skip, (const char *)data + done, span);
            if (ptrace(PTRACE_POKEDATA, pid, (void *)aligned, (void *)word) < 0)
                return done ? (ssize_t)done : -1;
        } else memcpy((char *)data + done, (char *)&word + skip, span);
        done += span;
    }
    return (ssize_t)done;
}

ssize_t trace_read(pid_t pid, uintptr_t address, void *data, size_t length)
{
    return remote_transfer(pid, address, data, length, false);
}

ssize_t trace_write(pid_t pid, uintptr_t address, const void *data, size_t length)
{
    return remote_transfer(pid, address, (void *)data, length, true);
}

int trace_string(pid_t pid, uintptr_t address, char result[PATH_MAX])
{
    if (!address) return -EFAULT;
    size_t done = 0;
    while (done < PATH_MAX) {
        size_t amount = 128 - (address + done) % 128;
        if (amount > PATH_MAX - done) amount = PATH_MAX - done;
        ssize_t size = trace_read(pid, address + done, result + done, amount);
        if (size < 1) return -EFAULT;
        if (memchr(result + done, 0, (size_t)size)) return 0;
        done += (size_t)size;
    }
    return -ENAMETOOLONG;
}

uintptr_t trace_push(struct trace_call *call, const void *data, size_t length)
{
    size_t rounded = (length + 15) & ~(size_t)15;
    if (call->scratch < rounded || call->stack - call->scratch + rounded > 64 * 1024) return 0;
    call->scratch -= rounded;
    if (trace_write(call->task->pid, call->scratch, data, length) != (ssize_t)length) return 0;
    return call->scratch;
}

void trace_arg(struct trace_call *call, unsigned int index, uintptr_t value)
{
    call->arguments[index] = value;
    call->changed |= 1u << index;
}

void trace_answer(struct trace_call *call, long result)
{
    call->nr = __NR_getpid;
    call->task->emulated = true;
    call->task->result = result;
}

static int handle_syscall(struct guest *guest, struct task *task)
{
    struct syscall_info info;
    long size = ptrace(PTRACE_GET_SYSCALL_INFO, task->pid, (void *)sizeof(info), &info);
    if (size < 0) return -1;
    if (info.op != 1 && info.op != 2) return 0;
    if (info.op == 1 && (info.arch != 0xc00000b7)) {
        errno = ENOEXEC;
        return -1;
    }
    struct trace_call call = {.guest = guest, .task = task, .nr = task->call, .stack = info.sp, .scratch = info.sp, .repeat = -1};
    if (info.op == 1) {
        call.nr = task->call = (long)info.payload[0];
        if (task->shm_stage < 2) {
            task->emulated = false;
            for (size_t i = 0; i < 6; ++i) task->args[i] = info.payload[i + 1];
            guest_syscall_enter(&call);
            task->rewritten = call.changed;
        }
        if (call.nr != task->call) {
            int nr = (int)call.nr;
            struct iovec number = {&nr, sizeof(nr)};
            if (ptrace(PTRACE_SETREGSET, task->pid, (void *)NT_ARM_SYSTEM_CALL, &number) < 0) return -1;
        }
    } else {
        call.result = (long)info.payload[0];
        if (task->shm_stage) guest_shm_exit(&call);
        else guest_syscall_exit(&call);
        if (task->ipc_wait) {
            task->ipc_blocked = true;
            ++ipc_waiters;
            return 1;
        }
        if (task->emulated) trace_arg(&call, 0, (uintptr_t)task->result);
        if (call.repeat < 0) {
            for (size_t i = 1; i < 6; ++i)
                if (task->rewritten & (1u << i)) trace_arg(&call, i, task->args[i]);
        } else task->rewritten |= call.changed;
    }
    if (call.changed) {
        struct user_pt_regs values;
        struct iovec regs = {&values, sizeof(values)};
        if (ptrace(PTRACE_GETREGSET, task->pid, (void *)NT_PRSTATUS, &regs) < 0) return -1;
        for (size_t i = 0; i < 6; ++i)
            if (call.changed & (1u << i)) values.regs[i] = call.arguments[i];
        if (call.repeat >= 0) {
            values.pc -= 4;
            values.regs[8] = (uintptr_t)call.repeat;
        }
        if (ptrace(PTRACE_SETREGSET, task->pid, (void *)NT_PRSTATUS, &regs) < 0) return -1;
    }
    return 0;
}

static void handle_signal(int signal)
{
    (void)signal;
    stopping = 1;
}

static int resume(pid_t task, int signal)
{
    if (ptrace(PTRACE_SYSCALL, task, 0, (void *)(intptr_t)signal) < 0 && errno != ESRCH) return -1;
    return 0;
}

static int complete_ipc(struct task *task, long result)
{
    struct user_pt_regs values;
    struct iovec args = {&values, sizeof(values)};
    task->ipc_blocked = false;
    --ipc_waiters;
    if (ptrace(PTRACE_GETREGSET, task->pid, (void *)NT_PRSTATUS, &args) < 0)
        return errno == ESRCH ? 0 : -1;
    values.regs[0] = (uintptr_t)result;
    if (ptrace(PTRACE_SETREGSET, task->pid, (void *)NT_PRSTATUS, &args) < 0)
        return errno == ESRCH ? 0 : -1;
    return resume(task->pid, 0);
}

int guest_interrupt(struct task *task)
{
    if (!task || !task->ipc_blocked) return 0;
    guest_queue_interrupt(task);
    return complete_ipc(task, -EINTR);
}

static void timer_elapsed(int signal)
{
    (void)signal;
}

static int dispatch_ipc(struct guest *guest)
{
    bool timed = false, progress;
    do {
        progress = false;
        timed = false;
        for (struct task *task = ipc_waiters ? tasks : NULL; task; task = task->next) {
            if (!task->ipc_blocked) continue;
            long result;
            if (guest_queue_result(guest, task, &result)) {
                if (complete_ipc(task, result) < 0) return -1;
                progress = true;
            } else timed |= guest_queue_timeout(task);
        }
    } while (progress);
    static bool armed;
    if (!armed && !timed) return 0;
    if (timed && armed) return 0;
    const struct itimerval tick = {.it_interval = {.tv_usec = timed ? 10000 : 0},
        .it_value = {.tv_usec = timed ? 10000 : 0}};
    if (setitimer(ITIMER_REAL, &tick, NULL) < 0) return -1;
    armed = timed;
    return 0;
}

static int run_guest(struct guest *guest, const char *cwd, char *const args[])
{
    pid_t child = fork();
    if (child < 0) return -1;
    if (child == 0) {
        if (prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0) < 0 || chdir(cwd) < 0 ||
            ptrace(PTRACE_TRACEME, 0, 0, 0) < 0) _exit(126);
        raise(SIGSTOP);
        execv(args[0], args);
        fprintf(stderr, "%s: %s\n", args[0], strerror(errno));
        _exit(errno == ENOENT ? 127 : 126);
    }
    int status;
    if (waitpid(child, &status, 0) != child || !WIFSTOPPED(status)) {
        errno = ECHILD;
        return -1;
    }
    if (ptrace(PTRACE_SETOPTIONS, child, 0, (void *)(long)(PTRACE_O_TRACESYSGOOD |
        PTRACE_O_TRACEEXEC | PTRACE_O_TRACECLONE | PTRACE_O_TRACEVFORK |
        PTRACE_O_TRACEFORK | PTRACE_O_EXITKILL)) < 0) {
        kill(child, SIGKILL);
        return -1;
    }
    struct task *first = new_task(child);
    if (!first) {
        kill(child, SIGKILL);
        return -1;
    }
    first->uid = first->euid = first->suid = guest->uid;
    first->gid = first->egid = first->sgid = guest->gid;
    first->announced = true;
    if (resume(child, 0) < 0) return -1;

    int result = 125;
    struct sigaction tick = {.sa_handler = timer_elapsed};
    sigemptyset(&tick.sa_mask);
    sigaction(SIGALRM, &tick, NULL);
    while (tasks) {
        if (stopping || dispatch_ipc(guest) < 0) break;
        pid_t pid = waitpid(-1, &status, __WALL);
        if (pid < 0 && errno == EINTR) continue;
        if (pid < 0) break;
        struct task *task = find_task(pid);
        if (WIFEXITED(status) || WIFSIGNALED(status)) {
            if (pid == child) {
                result = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
                break;
            }
            if (task) remove_task(guest, task);
            continue;
        }
        if (!WIFSTOPPED(status)) continue;
        int signal = WSTOPSIG(status);
        unsigned int event = (unsigned int)status >> 16;
        if (!task) {
            task = new_task(pid);
            if (!task) break;
            task->initial_stop = true;
            continue;
        }
        if (!task->announced) {
            task->initial_stop = true;
            continue;
        }
        if (event == PTRACE_EVENT_EXEC) {
            unsigned long previous = (unsigned long)pid;
            ptrace(PTRACE_GETEVENTMSG, pid, 0, &previous);
            if ((pid_t)previous != pid) {
                struct task *worker = find_task((pid_t)previous);
                if (worker) {
                    strcpy(task->pending_exe, worker->pending_exe);
                    remove_task(guest, worker);
                }
            }
            task->auxv_size = 0;
            strcpy(task->executable, task->pending_exe);
            task->pending_exe[0] = 0;
            guest_shm_release(guest, task, true);
            task->group = pid;
            signal = 0;
        } else if (event == PTRACE_EVENT_CLONE || event == PTRACE_EVENT_FORK || event == PTRACE_EVENT_VFORK) {
            unsigned long new_pid = 0;
            if (ptrace(PTRACE_GETEVENTMSG, pid, 0, &new_pid) < 0) break;
            struct task *forked = find_task((pid_t)new_pid);
            if (!forked) forked = new_task((pid_t)new_pid);
            if (!forked) break;
            forked->group = thread_group(forked->pid);
            if (forked->group == forked->pid) guest_shm_fork(guest, task->group, forked->group);
            forked->uid = task->uid;
            forked->euid = task->euid;
            forked->suid = task->suid;
            forked->gid = task->gid;
            forked->egid = task->egid;
            forked->sgid = task->sgid;
            if (task->group_count) {
                size_t length = task->group_count * sizeof(*forked->groups);
                forked->groups = malloc(length);
                if (!forked->groups) break;
                memcpy(forked->groups, task->groups, length);
                forked->group_count = task->group_count;
            }
            strcpy(forked->executable, task->executable);
            forked->auxv_size = task->auxv_size;
            memcpy(forked->auxv, task->auxv, task->auxv_size);
            forked->announced = true;
            if (forked->initial_stop && resume(forked->pid, 0) < 0) break;
            signal = 0;
        } else if (signal == (SIGTRAP | 0x80)) {
            int handled = handle_syscall(guest, task);
            if (handled > 0) continue;
            if (handled < 0 && errno != ESRCH) {
                perror("rootless syscall");
                break;
            }
            signal = 0;
        } else if (signal == SIGSYS) {
            siginfo_t detail;
            if (ptrace(PTRACE_GETSIGINFO, pid, 0, &detail) == 0)
                fprintf(stderr, "rootless: Android rejected system call %d\n", detail.si_syscall);
        } else if (signal == SIGSTOP) signal = 0;
        if (resume(pid, signal) < 0) break;
    }
    for (struct task *task = tasks; task; task = task->next) kill(task->pid, SIGKILL);
    status = 0;
    while (waitpid(-1, &status, __WALL) > 0) { }
    while (tasks) remove_task(guest, tasks);
    return result;
}

static int parse_id(const char *value, unsigned int *id)
{
    char *end;
    errno = 0;
    unsigned long parsed = strtoul(value, &end, 10);
    if (errno || end == value || *end || parsed >= UINT32_MAX) return -1;
    *id = (unsigned int)parsed;
    return 0;
}

static int archive_links(struct guest *guest, const char *root)
{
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

int main(int argc, char **argv)
{
    static struct guest guest;
    const char *cwd = "/";
    guest.host_uid = getuid();
    guest.host_gid = getgid();
    if (guest.host_uid == 0 || geteuid() != guest.host_uid) return 125;
    if (argc == 3 && !strcmp(argv[1], "--archive-links")) return archive_links(&guest, argv[2]);
    int i = 1;
    for (; i < argc; ++i) {
        const char *flag = argv[i];
        if (!strcmp(flag, "--")) break;
        if (i + 1 >= argc) return 125;
        if (!strcmp(flag, "--root")) {
            if (!realpath(argv[++i], guest.root) || !strcmp(guest.root, "/")) return 125;
        } else if (!strcmp(flag, "--loader")) {
            if (!realpath(argv[++i], guest.loader) || access(guest.loader, X_OK) != 0) return 125;
        } else if (!strcmp(flag, "--temp")) {
            if (!realpath(argv[++i], guest.temporary)) return 125;
        } else if (!strcmp(flag, "--cwd")) cwd = argv[++i];
        else if (!strcmp(flag, "--uid")) {
            if (parse_id(argv[++i], &guest.uid)) return 125;
        } else if (!strcmp(flag, "--gid")) {
            if (parse_id(argv[++i], &guest.gid)) return 125;
        } else if (!strcmp(flag, "--mount")) {
            const char *target = argv[++i];
            if (i + 1 >= argc) return 125;
            int status = guest_mount(&guest, target, argv[++i]);
            if (status < 0) {
                fprintf(stderr, "rootless mount %s: %s\n", target, strerror(-status));
                return 125;
            }
        } else return 125;
    }
    if (!guest.root[0] || !guest.temporary[0] || !guest.loader[0] || i + 1 >= argc || *cwd != '/') return 125;
    char working[PATH_MAX], virtual_path[PATH_MAX];
    struct task identity = {.pid = getpid(), .group = getpid()};
    int setup = guest_proc_begin(&guest);
    if (setup < 0 || guest_path(&guest, &identity, AT_FDCWD, cwd, true, virtual_path, working) < 0) {
        guest_proc_finish(&guest);
        return 125;
    }
    struct sigaction stop = {.sa_handler = handle_signal};
    sigemptyset(&stop.sa_mask);
    sigaction(SIGTERM, &stop, NULL);
    sigaction(SIGHUP, &stop, NULL);
    sigaction(SIGINT, &stop, NULL);
    int result = run_guest(&guest, working, &argv[i + 1]);
    if (result < 0) perror("rootless launch");
    guest_shm_finish(&guest);
    guest_queue_finish(&guest);
    guest_socket_done(&guest);
    guest_proc_finish(&guest);
    return result < 0 ? 125 : result;
}
