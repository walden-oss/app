// SPDX-License-Identifier: GPL-2.0-or-later
#include <asm/unistd.h>
#include <stdbool.h>
#include <stddef.h>

static long call(long index, long a, long b, long c)
{
    register long nr __asm__("x8") = index;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(nr), "r"(x1), "r"(x2) : "memory");
    return x0;
}

static bool starts_with(const char *value, const char *prefix)
{
    for (; *prefix; ++prefix, ++value)
        if (*value != *prefix) return false;
    return true;
}

__attribute__((used)) static void launch(long *stack)
{
    size_t argc = (size_t)*stack++;
    char **argv = (char **)stack;
    int status = 0;
    if (argc > 1) {
        // Java's launcher can pass Android tracing descriptors to native children.
        call(__NR_close_range, 3, ~0U, 0);
        char **env = argv + argc + 1;
        char **destination = env;
        for (char **p = env; *p; ++p) {
            if (starts_with(*p, "LD_LIBRARY_PATH=") || starts_with(*p, "LD_PRELOAD=") ||
                starts_with(*p, "PROOT_") || starts_with(*p, "WALDEN_SCOPED_PROC=")) continue;
            *destination++ = *p;
        }
        *destination = NULL;
        argv[0] = "/usr/bin/env";
        call(__NR_execve, (long)argv[0], (long)argv, (long)env);
        status = 126;
    } else {
        status = call(__NR_geteuid, 0, 0, 0) == 0 ? 0 : 1;
    }
    call(__NR_exit_group, status, 0, 0);
    __builtin_unreachable();
}

__attribute__((naked)) void _start(void)
{
    __asm__ volatile("mov x0, sp\n\tb launch");
}
