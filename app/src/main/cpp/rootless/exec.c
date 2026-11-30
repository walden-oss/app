// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "guest.h"
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

static int program_interpreter(const char *file, char interpreter[PATH_MAX], char option[PATH_MAX])
{
    int fd = open(file, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -errno;
    char line[256];
    int status = -ENOEXEC;
    ssize_t size = pread(fd, line, sizeof(line) - 1, 0);
    if (size < 2) goto done;
    if (line[0] == '#' && line[1] == '!') {
        line[size] = 0;
        char *newline = strchr(line, '\n');
        if (newline) *newline = 0;
        char *name = line + 2 + strspn(line + 2, " \t");
        char *end = name + strcspn(name, " \t");
        if (*end) {
            *end++ = 0;
            end += strspn(end, " \t");
            size_t n = strlen(end);
            while (n && (end[n - 1] == ' ' || end[n - 1] == '\t')) end[--n] = 0;
            strcpy(option, end);
        }
        if (*name != '/') goto done;
        strcpy(interpreter, name);
        status = 2;
        goto done;
    }
    Elf64_Ehdr header;
    if (pread(fd, &header, sizeof(header), 0) != sizeof(header) ||
        memcmp(header.e_ident, ELFMAG, SELFMAG) || header.e_ident[EI_CLASS] != ELFCLASS64 ||
        header.e_ident[EI_DATA] != ELFDATA2LSB || header.e_machine != EM_AARCH64 ||
        header.e_phentsize != sizeof(Elf64_Phdr) || header.e_phnum > 1024 ||
        header.e_phoff > INT64_MAX - header.e_phnum * sizeof(Elf64_Phdr)) goto done;
    status = 0;
done:
    close(fd);
    return status;
}

static uintptr_t append_text(struct trace_call *call, const char *text)
{
    return trace_push(call, text, strlen(text) + 1);
}

int guest_exec(struct trace_call *call, int directory, uintptr_t name, uintptr_t argv, uintptr_t env, int flags)
{
    char requested[PATH_MAX], target[PATH_MAX], executable[PATH_MAX];
    int status = trace_string(call->task->pid, name, requested);
    if (status < 0) return status;
    if (!*requested) {
        if (!(flags & AT_EMPTY_PATH)) return -ENOENT;
        char descriptor[64], host[PATH_MAX];
        snprintf(descriptor, sizeof(descriptor), "/proc/%d/fd/%d", call->task->pid, directory);
        ssize_t length = readlink(descriptor, host, sizeof(host) - 1);
        if (length < 0) return -errno;
        host[length] = 0;
        status = guest_reverse(call->guest, call->task, host, requested);
        if (status < 0) return status;
    }
    status = guest_path(call->guest, call->task, directory, requested, true, target, executable);
    if (status < 0) return status;
    if (access(executable, X_OK) < 0) return -errno;
    char interpreter[PATH_MAX] = "", option[PATH_MAX] = "";
    char frontend[PATH_MAX];
    int type = program_interpreter(executable, interpreter, option);
    if (type < 0) return type;
    strcpy(frontend, target);
    uintptr_t vector[4096];
    size_t argc = 0;
    if (argv) {
        while (argc + 8 < sizeof(vector) / sizeof(*vector)) {
            uintptr_t address;
            if (trace_read(call->task->pid, argv + argc * sizeof(address), &address, sizeof(address)) != sizeof(address))
                return -EFAULT;
            if (!address) break;
            vector[argc++] = address;
        }
    }
    if (argc + 8 == sizeof(vector) / sizeof(*vector)) return -E2BIG;
    uintptr_t prefix[5];
    size_t first = 2;
    if (type == 2) {
        status = guest_path(call->guest, call->task, AT_FDCWD, interpreter, true, frontend, executable);
        if (status < 0) return status;
        if (access(executable, X_OK) < 0) return -errno;
        char nested[PATH_MAX] = "", unused[PATH_MAX] = "";
        int nested_type = program_interpreter(executable, nested, unused);
        if (nested_type < 0) return nested_type;
        if (nested_type == 2) return -ELOOP;
        prefix[first++] = append_text(call, interpreter);
        if (*option) prefix[first++] = append_text(call, option);
        prefix[first++] = append_text(call, target);
        if (argc) {
            --argc;
            memmove(vector, vector + 1, argc * sizeof(*vector));
        }
    } else if (!argc) {
        prefix[first++] = append_text(call, frontend);
    }
    prefix[0] = append_text(call, "walden-elf");
    prefix[1] = append_text(call, frontend);
    for (size_t i = 0; i < first; ++i) if (!prefix[i]) return -EFAULT;
    memmove(vector + first, vector, argc * sizeof(*vector));
    memcpy(vector, prefix, first * sizeof(*vector));
    vector[first + argc] = 0;
    argv = trace_push(call, vector, (first + argc + 1) * sizeof(*vector));
    uintptr_t path = append_text(call, call->guest->loader);
    if (!argv || !path) return -EFAULT;
    call->nr = __NR_execve;
    trace_arg(call, 0, path);
    trace_arg(call, 1, argv);
    trace_arg(call, 2, env);
    strcpy(call->task->pending_exe, frontend);
    return 0;
}
