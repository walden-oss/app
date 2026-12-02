// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/sysinfo.h>
#include <sys/utsname.h>
#include <time.h>
#include <unistd.h>

static const char *const process_files[] = {
    "stat", "status", "statm", "comm", "cmdline", "limits", "io", "sched", "schedstat",
    "wchan", "maps", "smaps", "smaps_rollup", "auxv", "cgroup", "fdinfo"
};
static const char *const system_files[] = {
    "cpuinfo", "meminfo", "stat", "loadavg", "uptime", "version", "filesystems", "vmstat", "swaps",
    "sys/kernel/pid_max", "sys/kernel/cap_last_cap", "sys/kernel/osrelease",
    "sys/kernel/overflowuid", "sys/kernel/overflowgid",
    "sys/fs/inotify/max_user_watches", "sys/fs/inotify/max_user_instances"
};
static const char *const fallback_files[] = {
    "uptime", "loadavg", "stat", "version", "filesystems",
    "sys/kernel/osrelease", "sys/kernel/cap_last_cap", "sys/kernel/overflowuid", "sys/kernel/overflowgid",
    "sys/fs/inotify/max_user_watches", "sys/fs/inotify/max_user_instances", "sys/kernel/pid_max"
};

#define ARRAY_SIZE(a) (sizeof(a) / sizeof((a)[0]))

static bool contains(const char *name, const char *const *list, size_t count)
{
    for (size_t i = 0; i < count; ++i) if (!strcmp(name, list[i])) return true;
    return false;
}

static int private_path(const struct guest *guest, const char *leaf, char out[PATH_MAX])
{
    size_t root = strlen(guest->proc), suffix = strlen(leaf);
    if (root + suffix + 2 > PATH_MAX) return -ENAMETOOLONG;
    memcpy(out, guest->proc, root);
    if (suffix) out[root++] = '/';
    memcpy(out + root, leaf, suffix + 1);
    return 0;
}

static int number(const char **next, bool zero)
{
    const char *in = *next;
    if (*in < '0' || *in > '9') return -1;
    char *end;
    errno = 0;
    long value = strtol(in, &end, 10);
    if (errno || value < (zero ? 0 : 1) || value > INT_MAX || (*end && *end != '/') ||
        (in[0] == '0' && end - in > 1)) return -1;
    *next = end;
    return (int)value;
}

static int placeholder(const char *path);
static void remove_contents(const char *path, unsigned int level);

static void ensure_pid(const struct guest *guest, pid_t pid)
{
    char leaf[64], path[PATH_MAX];
    snprintf(leaf, sizeof(leaf), "%d", pid);
    if (private_path(guest, leaf, path) < 0 || mkdir(path, 0700) != 0) return;
    for (size_t i = 0; i < ARRAY_SIZE(process_files); ++i) {
        snprintf(leaf, sizeof(leaf), "%d/%s", pid, process_files[i]);
        if (private_path(guest, leaf, path) == 0) {
            if (!strcmp(process_files[i], "fdinfo")) mkdir(path, 0700);
            else placeholder(path);
        }
    }
    const char *const paths[] = {"exe", "cwd", "root", "fd", "task"};
    for (size_t i = 0; i < ARRAY_SIZE(paths); ++i) {
        snprintf(leaf, sizeof(leaf), "%d/%s", pid, paths[i]);
        if (private_path(guest, leaf, path) == 0) {
            if (i < 3) symlink("/", path);
            else mkdir(path, 0700);
        }
    }
}

static void announce_processes(const struct guest *guest)
{
    for (struct task *task = tasks; task; task = task->next)
        if (task->announced && task->group == task->pid) ensure_pid(guest, task->pid);
}

static int refresh_value(const char *name, const char *path)
{
    char text[512];
    struct timespec boot, wall;
    struct sysinfo info;
    struct utsname version;
    int size = 0;
    if (!strcmp(name, "uptime") || !strcmp(name, "stat")) {
        if (clock_gettime(CLOCK_BOOTTIME, &boot) != 0 || clock_gettime(CLOCK_REALTIME, &wall) != 0) return -errno;
        if (!strcmp(name, "uptime"))
            size = snprintf(text, sizeof(text), "%lld.%02ld 0.00\n", (long long)boot.tv_sec, boot.tv_nsec / 10000000);
        else size = snprintf(text, sizeof(text),
            "cpu  0 0 0 0 0 0 0 0 0 0\nbtime %lld\n", (long long)(wall.tv_sec - boot.tv_sec));
    } else if (!strcmp(name, "loadavg")) {
        if (sysinfo(&info) != 0) return -errno;
        unsigned int count = 0;
        for (struct task *task = tasks; task; task = task->next) if (task->announced && task->group == task->pid) ++count;
        size = snprintf(text, sizeof(text), "%.2f %.2f %.2f 0/%u %d\n",
            info.loads[0] / 65536.0, info.loads[1] / 65536.0, info.loads[2] / 65536.0, count,
            tasks ? tasks->pid : 0);
    } else if (!strcmp(name, "version") || !strcmp(name, "sys/kernel/osrelease")) {
        if (uname(&version) != 0) return -errno;
        if (strchr(name, '/')) size = snprintf(text, sizeof(text), "%s\n", version.release);
        else size = snprintf(text, sizeof(text), "Linux version %s %s\n", version.release, version.version);
    } else {
        const char *value = !strcmp(name, "filesystems") ? "nodev\tproc\nnodev\ttmpfs\n" :
            !strcmp(name, "sys/kernel/cap_last_cap") ? "40\n" :
            !strcmp(name, "sys/kernel/pid_max") ? "4194304\n" :
            !strcmp(name, "sys/fs/inotify/max_user_watches") ? "4096\n" :
            !strcmp(name, "sys/fs/inotify/max_user_instances") ? "128\n" : "65534\n";
        size = snprintf(text, sizeof(text), "%s", value);
    }
    if (size < 0 || (size_t)size >= sizeof(text)) return -EOVERFLOW;
    int fd = open(path, O_WRONLY | O_CREAT | O_CLOEXEC | O_NOFOLLOW | O_TRUNC, 0600);
    if (fd < 0) return -errno;
    ssize_t result = write(fd, text, (size_t)size);
    int status = result == size ? 0 : -EIO;
    close(fd);
    return status;
}

static int placeholder(const char *path)
{
    int fd = open(path, O_RDONLY | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return -errno;
    close(fd);
    return 0;
}

static int proc_entries(struct guest *guest)
{
    const char *const dirs[] = {"sys", "sys/kernel", "sys/fs", "sys/fs/inotify", ".status", "sysvipc"};
    char path[PATH_MAX];
    for (size_t i = 0; i < ARRAY_SIZE(dirs); ++i) {
        if (private_path(guest, dirs[i], path) < 0) return -ENAMETOOLONG;
        if (mkdir(path, 0700) != 0) return -errno;
    }
    for (size_t i = 0; i < ARRAY_SIZE(system_files); ++i) {
        const char *leaf = system_files[i];
        int size = snprintf(path, sizeof(path), "/proc/%s", leaf);
        if (size < 0 || size >= PATH_MAX) return -ENAMETOOLONG;
        if (access(path, R_OK) != 0 && !contains(leaf, fallback_files, ARRAY_SIZE(fallback_files))) continue;
        if (private_path(guest, leaf, path) < 0) return -ENAMETOOLONG;
        int result = placeholder(path);
        if (result < 0) return result;
    }
    const char *const ipc_files[] = {"sysvipc/msg", "sysvipc/sem", "sysvipc/shm"};
    for (size_t i = 0; i < ARRAY_SIZE(ipc_files); ++i) {
        if (private_path(guest, ipc_files[i], path) < 0) return -ENAMETOOLONG;
        int result = placeholder(path);
        if (result < 0) return result;
    }
    const char *const aliases[][2] = {{"self", "0"}, {"thread-self", "0"}};
    for (size_t i = 0; i < ARRAY_SIZE(aliases); ++i) {
        if (private_path(guest, aliases[i][0], path) < 0) return -ENAMETOOLONG;
        if (symlink(aliases[i][1], path) != 0) return -errno;
    }
    return 0;
}

static int device_entries(struct guest *guest)
{
    if (private_path(guest, ".dev", guest->device_view) < 0) return -ENAMETOOLONG;
    if (mkdir(guest->device_view, 0700) != 0) return -errno;
    char path[PATH_MAX];
    const char *const aliases[][2] = {
        {"fd", "/proc/self/fd"}, {"stdin", "/proc/self/fd/0"},
        {"stdout", "/proc/self/fd/1"}, {"stderr", "/proc/self/fd/2"}
    };
    for (size_t i = 0; i < ARRAY_SIZE(aliases); ++i) {
        int size = snprintf(path, sizeof(path), "%s/%s", guest->device_view, aliases[i][0]);
        if (size < 0 || size >= PATH_MAX) return -ENAMETOOLONG;
        if (symlink(aliases[i][1], path) != 0) return -errno;
    }
    for (size_t i = 0; i < guest->mounts_count; ++i) {
        const struct mount_entry *entry = &guest->mounts[i];
        if (strncmp(entry->guest, "/dev/", 5)) continue;
        int size = snprintf(path, sizeof(path), "%s%s", guest->device_view, entry->guest + 4);
        if (size < 0 || size >= PATH_MAX) return -ENAMETOOLONG;
        char *slash = strchr(path + strlen(guest->device_view) + 1, '/');
        while (slash) {
            *slash = 0;
            if (mkdir(path, 0700) != 0 && errno != EEXIST) return -errno;
            *slash = '/';
            slash = strchr(slash + 1, '/');
        }
        struct stat status;
        if (stat(entry->host, &status) != 0) return -errno;
        if (S_ISDIR(status.st_mode)) {
            if (mkdir(path, 0700) != 0 && errno != EEXIST) return -errno;
        } else {
            int result = placeholder(path);
            if (result < 0) return result;
        }
    }
    return 0;
}

int guest_proc_begin(struct guest *guest)
{
    int count = snprintf(guest->proc, sizeof(guest->proc), "%s/walden-proc.XXXXXX", guest->temporary);
    if (count < 0 || count >= PATH_MAX) return -ENAMETOOLONG;
    if (!mkdtemp(guest->proc)) {
        guest->proc[0] = 0;
        return -errno;
    }
    int status = proc_entries(guest);
    if (status < 0) return status;
    return device_entries(guest);
}

void guest_proc_remove(const struct guest *guest, pid_t pid)
{
    char leaf[16], path[PATH_MAX];
    snprintf(leaf, sizeof(leaf), "%d", pid);
    if (private_path(guest, leaf, path) == 0) remove_contents(path, 0);
    char cmdline[32];
    const char *const snapshots[] = {"auxv", "cmdline", "status"};
    for (size_t i = 0; i < ARRAY_SIZE(snapshots); ++i) {
        snprintf(cmdline, sizeof(cmdline), ".status/%d-%s", pid, snapshots[i]);
        if (private_path(guest, cmdline, path) == 0) unlink(path);
    }
}

static bool same_process(const struct task *caller, const struct task *target)
{
    return target && (caller->pid == target->pid || caller->group == target->group);
}

static const struct task *proc_task(const char **rest)
{
    const int pid = number(rest, false);
    struct task *process = pid < 1 ? NULL : find_task(pid);
    if (!process || !process->announced) return NULL;
    if (!strncmp(*rest, "/task/", 6)) {
        *rest += 6;
        struct task *thread = find_task(number(rest, false));
        if (!thread || !thread->announced || thread->group != process->group) return NULL;
        process = thread;
    }
    return process;
}

static int write_snapshot(const struct guest *guest, const char *leaf,
    const void *contents, size_t length, char host[PATH_MAX])
{
    int status = private_path(guest, leaf, host);
    if (status < 0) return status;
    char temporary[PATH_MAX];
    int size = snprintf(temporary, sizeof(temporary), "%s/.status/raw.XXXXXX", guest->proc);
    if (size < 0 || size >= PATH_MAX) return -ENAMETOOLONG;
    int output = mkstemp(temporary);
    if (output < 0) return -errno;
    if (write(output, contents, length) != (ssize_t)length) status = -EIO;
    if (close(output) != 0 && !status) status = -errno;
    if (!status && rename(temporary, host) != 0) status = -errno;
    if (status) unlink(temporary);
    return status;
}

static int process_status(const struct guest *guest, const struct task *task, const char *source,
    char host[PATH_MAX])
{
    FILE *raw = fopen(source, "re");
    if (!raw) return -errno;
    char *text = NULL, *line = NULL;
    size_t capacity = 0, size = 0;
    FILE *output = open_memstream(&text, &size);
    if (!output) {
        fclose(raw);
        return -ENOMEM;
    }
    while (getline(&line, &capacity, raw) >= 0) {
        if (!strncmp(line, "Uid:", 4))
            fprintf(output, "Uid:\t%u\t%u\t%u\t%u\n", task->uid, task->euid, task->suid, task->fsuid);
        else if (!strncmp(line, "Gid:", 4))
            fprintf(output, "Gid:\t%u\t%u\t%u\t%u\n", task->gid, task->egid, task->sgid, task->fsgid);
        else if (!strncmp(line, "Groups:", 7)) {
            fputs("Groups:", output);
            for (size_t i = 0; i < task->group_count; ++i) fprintf(output, " %u", task->groups[i]);
            fputc('\n', output);
        } else fputs(line, output);
    }
    free(line);
    fclose(raw);
    int status = fclose(output) == 0 ? 0 : -EIO;
    if (!status) {
        char leaf[64];
        snprintf(leaf, sizeof(leaf), ".status/%d-status", task->pid);
        status = write_snapshot(guest, leaf, text, size, host);
    }
    free(text);
    return status;
}

static int process_cmdline(const struct guest *guest, pid_t pid, const char *source, char host[PATH_MAX])
{
    char leaf[64];
    snprintf(leaf, sizeof(leaf), ".status/%d-cmdline", pid);
    int status = private_path(guest, leaf, host);
    if (status < 0) return status;
    FILE *input = fopen(source, "re");
    if (!input) return -errno;
    char *text = NULL;
    size_t capacity = 0;
    ssize_t size = getdelim(&text, &capacity, 0, input);
    if (size < 0 || strcmp(text, "walden-elf")) {
        strcpy(host, source);
        status = 0;
    } else if (getdelim(&text, &capacity, 0, input) < 0) status = -EIO;
    else {
        FILE *output = fopen(host, "we");
        if (!output) status = -errno;
        else {
            while ((size = fread(leaf, 1, sizeof(leaf), input)) > 0) {
                if (fwrite(leaf, 1, (size_t)size, output) != (size_t)size) {
                    status = -EIO;
                    break;
                }
            }
            if (ferror(input)) status = -EIO;
            if (fclose(output) != 0) status = -EIO;
        }
    }
    free(text);
    fclose(input);
    return status;
}

int guest_proc_path(const struct guest *guest, const struct task *caller, const char *path, char host[PATH_MAX])
{
    const char *leaf = path + 5;
    if (!*leaf || !strcmp(leaf, "/")) {
        announce_processes(guest);
        return private_path(guest, "", host);
    }
    ++leaf;
    if (*leaf == '.') return -ENOENT;
    if (!strcmp(leaf, "sysvipc/shm") || !strcmp(leaf, "sysvipc/msg") || !strcmp(leaf, "sysvipc/sem")) {
        char *text = NULL;
        size_t size = 0;
        FILE *output = open_memstream(&text, &size);
        if (!output) return -ENOMEM;
        if (!strcmp(leaf, "sysvipc/shm")) guest_shm_report(guest, output);
        else guest_queue_report(guest, output, !strcmp(leaf, "sysvipc/msg"));
        int status = fclose(output) == 0 ? write_snapshot(guest, leaf, text, size, host) : -EIO;
        free(text);
        return status;
    }
    if (contains(leaf, system_files, ARRAY_SIZE(system_files))) {
        if (access(path, R_OK) == 0) {
            strcpy(host, path);
            return 0;
        }
        int result = private_path(guest, leaf, host);
        if (result == 0 && contains(leaf, fallback_files, ARRAY_SIZE(fallback_files)))
            result = refresh_value(leaf, host);
        return result;
    }
    const char *suffix = leaf;
    const struct task *target = proc_task(&suffix);
    if (target) {
        if (!strcmp(suffix, "/mounts") || !strcmp(suffix, "/mountinfo")) {
            for (size_t i = 0; i < guest->mounts_count; ++i) {
                const struct mount_entry *entry = &guest->mounts[i];
                if (!strncmp(entry->guest, "/proc/", 6) && !strcmp(entry->guest + 5, suffix)) {
                    strcpy(host, entry->host);
                    return 0;
                }
            }
        } else if (!strcmp(suffix, "/cmdline")) return process_cmdline(guest, target->pid, path, host);
        else if (!strcmp(suffix, "/status")) return process_status(guest, target, path, host);
        else if (!strcmp(suffix, "/auxv") && target->auxv_size) {
            char file[64];
            snprintf(file, sizeof(file), ".status/%d-auxv", target->pid);
            return write_snapshot(guest, file, target->auxv, target->auxv_size, host);
        }
        if (!*suffix) {
            ensure_pid(guest, target->pid);
            if (strchr(leaf, '/')) {
                strcpy(host, path);
                return 0;
            }
        } else if (!strcmp(suffix, "/task") || !strcmp(suffix, "/task/") ||
                   contains(suffix + 1, process_files, ARRAY_SIZE(process_files))) {
            strcpy(host, path);
            return 0;
        } else if (same_process(caller, target) &&
                   (!strcmp(suffix, "/fd") || !strcmp(suffix, "/fd/") || !strncmp(suffix, "/fd/", 4))) {
            if (!strncmp(suffix, "/fd/", 4) && suffix[4]) {
                const char *fd = suffix + 4;
                if (number(&fd, true) < 0 || *fd) return -ENOENT;
            }
            if (target->pid == caller->pid || target->pid == caller->group)
                snprintf(host, PATH_MAX, "/proc/thread-self%s", suffix);
            else strcpy(host, path);
            return 0;
        }
    }
    return private_path(guest, leaf, host);
}

int guest_proc_link(const struct guest *guest, const struct task *caller, const char *path, char value[PATH_MAX])
{
    if (!strcmp(path, "/dev/fd")) {
        snprintf(value, PATH_MAX, "/proc/%d/fd", caller->group);
        return 1;
    }
    const char *const stdio[] = {"/dev/stdin", "/dev/stdout", "/dev/stderr"};
    for (size_t i = 0; i < ARRAY_SIZE(stdio); ++i) {
        if (!strcmp(path, stdio[i])) {
            snprintf(value, PATH_MAX, "/proc/%d/fd/%zu", caller->group, i);
            return 1;
        }
    }
    if (strncmp(path, "/proc/", 6)) return 0;
    const char *rest = path + 6;
    if (!strcmp(rest, "self")) {
        snprintf(value, PATH_MAX, "%d", caller->group);
        return 1;
    }
    if (!strcmp(rest, "thread-self")) {
        snprintf(value, PATH_MAX, "%d/task/%d", caller->group, caller->pid);
        return 1;
    }
    const struct task *target = proc_task(&rest);
    if (!target) return 0;
    if (!strcmp(rest, "/exe") && target->executable[0]) {
        strcpy(value, target->executable);
        return 1;
    }
    if (!strcmp(rest, "/root")) {
        strcpy(value, "/");
        return 1;
    }
    if ((!strcmp(rest, "/cwd")) || (same_process(caller, target) && !strncmp(rest, "/fd/", 4))) {
        const bool fd_link = rest[1] == 'f';
        if (fd_link) {
            const char *number_path = rest + 4;
            if (number(&number_path, true) < 0 || *number_path) return 0;
        }
        char target_path[64], buf[PATH_MAX];
        snprintf(target_path, sizeof(target_path), "/proc/%d%s", target->pid, rest);
        ssize_t length = readlink(target_path, buf, sizeof(buf) - 1);
        if (length < 0) return -errno;
        buf[length] = 0;
        if (buf[0] != '/') strcpy(value, buf);
        else if (guest_reverse(guest, caller, buf, value) < 0) {
            if (!strncmp(buf, "/dev/pts/", 9) || !strcmp(buf, "/dev/null") || !strncmp(buf, "/memfd:", 7))
                strcpy(value, buf);
            else return -ENOENT;
        }
        return fd_link ? 2 : 1;
    }
    return 0;
}

static void remove_directory(int parent, const char *name, unsigned int level)
{
    if (level > 5) return;
    int fd = openat(parent, name, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return;
    DIR *directory = fdopendir(fd);
    if (!directory) {
        close(fd);
        return;
    }
    struct dirent *entry;
    while ((entry = readdir(directory))) {
        if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, "..")) continue;
        struct stat status;
        if (fstatat(fd, entry->d_name, &status, AT_SYMLINK_NOFOLLOW) == 0 && S_ISDIR(status.st_mode))
            remove_directory(fd, entry->d_name, level + 1);
        else unlinkat(fd, entry->d_name, 0);
    }
    closedir(directory);
    unlinkat(parent, name, AT_REMOVEDIR);
}

static void remove_contents(const char *path, unsigned int level)
{
    remove_directory(AT_FDCWD, path, level);
}

void guest_proc_finish(const struct guest *guest)
{
    if (guest->proc[0]) remove_contents(guest->proc, 0);
}
