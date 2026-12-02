// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "isolate_internal.h"
#include <errno.h>
#include <grp.h>
#include <linux/audit.h>
#include <linux/capability.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <sched.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>

void drop_privileges(uid_t uid, gid_t gid, bool admin)
{
    const gid_t inet = 3003;
    const unsigned int package_caps = (1U << CAP_CHOWN) | (1U << CAP_DAC_OVERRIDE) |
        (1U << CAP_FOWNER) | (1U << CAP_FSETID) | (1U << CAP_SETUID) | (1U << CAP_SETGID);
    const unsigned int kept = admin ? package_caps : 0;
    if (setgroups(1, &inet)) fail("set Android network group");
    for (int cap = 0; ; ++cap) {
        int value = prctl(PR_CAPBSET_READ, cap, 0, 0, 0);
        if (value < 0 && errno == EINVAL) break;
        if (value < 0 || (value && !(cap < 32 && (kept & (1U << cap))) &&
            prctl(PR_CAPBSET_DROP, cap, 0, 0, 0))) fail("drop capability");
    }
    struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
    struct __user_cap_data_struct permitted[2] = {{kept, kept, 0}, {0}};
    if (setresgid(gid, gid, gid) || setresuid(uid, uid, uid) ||
        syscall(SYS_capset, &header, permitted) ||
        prctl(PR_CAP_AMBIENT, PR_CAP_AMBIENT_CLEAR_ALL, 0, 0, 0) ||
        prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) fail("seal session credentials");
}

void confine_admin(void)
{
    // Landlock ABI 6 scopes abstract Unix sockets and signals to this session.
    const struct { uint64_t filesystem, network, scoped; } rules = {0, 0, 3};
    int ruleset = syscall(SYS_landlock_create_ruleset, &rules, sizeof(rules), 0);
    if (ruleset < 0 || syscall(SYS_landlock_restrict_self, ruleset, 0) || close(ruleset))
        fail("isolate administrator IPC with Landlock");

#define DENY(name) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_##name, 0, 1), \
                   BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM)
    const struct sock_filter instructions[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, arch)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_KILL_PROCESS),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        DENY(mount), DENY(umount2), DENY(pivot_root), DENY(chroot), DENY(setns), DENY(unshare),
        DENY(open_tree), DENY(move_mount), DENY(fsopen), DENY(fsconfig), DENY(fsmount),
        DENY(fspick), DENY(mount_setattr), DENY(mknodat),
        DENY(open_by_handle_at), DENY(name_to_handle_at), DENY(ptrace),
        DENY(process_vm_readv), DENY(process_vm_writev), DENY(pidfd_getfd), DENY(pidfd_open),
        DENY(bpf), DENY(perf_event_open), DENY(io_uring_setup), DENY(kexec_load), DENY(kexec_file_load),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_clone3, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | ENOSYS),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_clone, 0, 3),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, args[0])),
        BPF_JUMP(BPF_JMP | BPF_JSET | BPF_K, CLONE_NEWUSER | CLONE_NEWNS | CLONE_NEWNET |
            CLONE_NEWPID | CLONE_NEWIPC | CLONE_NEWUTS | CLONE_NEWCGROUP, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
#undef DENY
    const struct sock_fprog program = {
        .len = sizeof(instructions) / sizeof(instructions[0]),
        .filter = (struct sock_filter *)instructions,
    };
    if (syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, 0, &program)) fail("restrict administrator syscalls");
}
