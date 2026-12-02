// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <asm/unistd.h>
#include <errno.h>
#include <linux/fcntl.h>
#include <linux/msg.h>
#include <linux/sem.h>
#include <linux/shm.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/socket.h>
#include <sys/un.h>
static long call(long nr, long a, long b, long c, long d, long e) {
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b, x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d, x4 __asm__("x4") = e;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4) : "memory");
    return x0;
}
static void end(int status) {
    call(__NR_exit_group, status, 0, 0, 0, 0);
    __builtin_unreachable();
}
static void check_filesystem_credentials(void) {
    const long uid = call(__NR_geteuid, 0, 0, 0, 0, 0);
    const long gid = call(__NR_getegid, 0, 0, 0, 0, 0);
    if (call(__NR_setfsuid, -1, 0, 0, 0, 0) != uid ||
        call(__NR_setfsgid, -1, 0, 0, 0, 0) != gid)
        end(31);
    if (uid == 0) {
        if (call(__NR_setfsuid, 1001, 0, 0, 0, 0) != uid ||
            call(__NR_setfsgid, 1002, 0, 0, 0, 0) != gid)
            end(32);
        if (call(__NR_setresuid, -1, -1, -1, 0, 0) || call(__NR_setresgid, -1, -1, -1, 0, 0))
            end(34);
        long child = call(__NR_clone, 17, 0, 0, 0, 0);
        if (child == 0) {
            bool inherited = call(__NR_setfsuid, -1, 0, 0, 0, 0) == 1001 &&
                call(__NR_setfsgid, -1, 0, 0, 0, 0) == 1002;
            end(inherited ? 0 : 1);
        }
        int status;
        if (child < 0 || call(__NR_wait4, child, (long)&status, 0, 0, 0) != child || status)
            end(33);
        if (call(__NR_setresuid, -1, uid, -1, 0, 0) || call(__NR_setresgid, -1, gid, -1, 0, 0))
            end(34);
    } else {
        if (call(__NR_setfsuid, uid + 1, 0, 0, 0, 0) != uid ||
            call(__NR_setfsgid, gid + 1, 0, 0, 0, 0) != gid)
            end(35);
    }
    if (call(__NR_setfsuid, -1, 0, 0, 0, 0) != uid ||
        call(__NR_setfsgid, -1, 0, 0, 0, 0) != gid)
        end(36);
    const char output[] = "Filesystem UID/GID OK\n";
    call(__NR_write, 1, (long)output, sizeof(output) - 1, 0, 0);
}

static void check_shm(void) {
    long id = call(__NR_shmget, 111, 4096, IPC_CREAT | IPC_EXCL | 0600, 0, 0);
    if (id < 0)
        end(2);
    long a = call(__NR_shmat, id, 0, 0, 0, 0);
    if (a < 0)
        end(3);
    long b = call(__NR_shmat, id, 0, SHM_RDONLY, 0, 0);
    if (b < 0 || b == a)
        end(4);
    *(volatile int *)a = 9;
    if (*(volatile int *)b != 9)
        end(5);
    struct shmid64_ds info;
    if (call(__NR_shmctl, id, IPC_STAT, (long)&info, 0, 0) != 0 || info.shm_nattch != 2)
        end(6);
    long child = call(__NR_clone, 17, 0, 0, 0, 0);
    if (child == 0) {
        *(volatile int *)a = 17;
        end(0);
    }
    if (child < 0)
        end(7);
    int stat;
    if (call(__NR_wait4, child, (long)&stat, 0, 0, 0) < 0 || stat || *(volatile int *)b != 17)
        end(8);
    if (call(__NR_shmctl, id, IPC_RMID, 0, 0, 0) != 0 || *(volatile int *)b != 17)
        end(9);
    if (call(__NR_shmdt, a, 0, 0, 0, 0) != 0 || call(__NR_shmdt, b, 0, 0, 0, 0) != 0)
        end(10);
    if (call(__NR_shmctl, id, IPC_STAT, (long)&info, 0, 0) != -22)
        end(11);
    call(__NR_write, 1, (long)"SysV SHM OK\n", 12, 0, 0);
}

struct message {
    long type;
    char data[4];
};
static long send_fixture(long queue, long type, char value) {
    struct message p = {type, {value, 0, 0, 0}};
    return call(__NR_msgsnd, queue, (long)&p, 4, 0, 0);
}
static void check_queues(void) {
    long queue = call(__NR_msgget, 42, IPC_CREAT | IPC_EXCL | 0600, 0, 0, 0);
    long sem = call(__NR_semget, 42, 2, IPC_CREAT | IPC_EXCL | 0600, 0, 0);
    if (queue < 0 || sem < 0)
        end(2);
    struct message p;
    if (call(__NR_msgrcv, queue, (long)&p, 4, 0, IPC_NOWAIT) != -42)
        end(3);
    long child = call(__NR_clone, 17, 0, 0, 0, 0);
    if (child == 0) {
        if (call(__NR_msgrcv, queue, (long)&p, 4, 9, 0) != 4 || p.type != 9 || p.data[0] != 'a')
            end(4);
        struct sembuf give = {0, 1, 0};
        if (call(__NR_semop, sem, (long)&give, 1, 0, 0))
            end(5);
        if (send_fixture(queue, 10, 'b'))
            end(6);
        end(0);
    }
    if (child < 0 || send_fixture(queue, 9, 'a'))
        end(7);
    struct sembuf take = {0, -1, 0};
    if (call(__NR_semop, sem, (long)&take, 1, 0, 0))
        end(8);
    int status;
    if (call(__NR_wait4, child, (long)&status, 0, 0, 0) < 0 || status)
        end(12);
    long timeout[2] = {0, 12000000};
    if (call(__NR_semtimedop, sem, (long)&take, 1, (long)timeout, 0) != -11)
        end(9);
    if (call(__NR_msgrcv, queue, (long)&p, 4, 10, 0) != 4 || p.data[0] != 'b')
        end(10);
    if (call(__NR_semctl, sem, 0, GETVAL, 0, 0))
        end(11);
    if (call(__NR_semctl, sem, 0, IPC_RMID, 0, 0) || call(__NR_msgctl, queue, IPC_RMID, 0, 0, 0))
        end(13);
    call(__NR_write, 1, (long)"SysV sem+msg OK\n", 16, 0, 0);
}

static void check_tmpfile(void) {
    const char *target = "/tmp/published-file";
    call(__NR_unlinkat, AT_FDCWD, (long)target, 0, 0, 0);
    long f = call(__NR_openat, AT_FDCWD, (long)"/tmp", O_TMPFILE | O_RDWR, 0600, 0);
    if (f < 0 || call(__NR_write, f, (long)"o", 1, 0, 0) != 1)
        end(2);
    if (call(__NR_linkat, f, (long)"", AT_FDCWD, (long)target, AT_EMPTY_PATH) != 0)
        end(3);
    if (call(__NR_write, f, (long)"k", 1, 0, 0) != 1)
        end(4);
    long g = call(__NR_openat, AT_FDCWD, (long)target, O_RDONLY, 0, 0);
    char buffer[2];
    if (g < 0 || call(__NR_read, g, (long)buffer, 2, 0, 0) != 2 || buffer[0] != 'o' || buffer[1] != 'k')
        end(5);
    call(__NR_unlinkat, AT_FDCWD, (long)target, 0, 0, 0);
    call(__NR_write, 1, (long)"O_TMPFILE OK\n", 13, 0, 0);
}

static void check_socket(void) {
    const char path[] = "/tmp/walden-fhs-socket-01234567";
    struct sockaddr_un name;
    name.sun_family = AF_UNIX;
    for (size_t i = 0; i < sizeof(path); ++i)
        name.sun_path[i] = path[i];
    unsigned int length = (unsigned int)(offsetof(struct sockaddr_un, sun_path) + sizeof(path));
    call(__NR_unlinkat, AT_FDCWD, (long)path, 0, 0, 0);
    long server = call(__NR_socket, AF_UNIX, SOCK_STREAM, 0, 0, 0);
    if (server < 0 || call(__NR_bind, server, (long)&name, length, 0, 0))
        end(21);
    struct sockaddr_un address;
    unsigned int size = sizeof(address);
    if (call(__NR_getsockname, server, (long)&address, (long)&size, 0, 0) || size != length)
        end(22);
    for (size_t i = 0; i < sizeof(path); ++i)
        if (address.sun_path[i] != path[i])
            end(23);
    if (call(__NR_listen, server, 1, 0, 0, 0))
        end(24);
    long client = call(__NR_socket, AF_UNIX, SOCK_STREAM, 0, 0, 0);
    if (client < 0 || call(__NR_connect, client, (long)&name, length, 0, 0))
        end(25);
    long connection = call(__NR_accept, server, 0, 0, 0, 0);
    struct ucred peer;
    size = sizeof(peer);
    if (connection < 0 ||
        call(__NR_getsockopt, connection, SOL_SOCKET, SO_PEERCRED, (long)&peer, (long)&size) ||
        peer.uid != (unsigned int)call(__NR_geteuid, 0, 0, 0, 0, 0))
        end(26);
    call(__NR_close, connection, 0, 0, 0, 0);
    call(__NR_close, client, 0, 0, 0, 0);
    call(__NR_close, server, 0, 0, 0, 0);
    call(__NR_unlinkat, AT_FDCWD, (long)path, 0, 0, 0);
    call(__NR_write, 1, (long)"AF_UNIX OK\n", 11, 0, 0);
}

void _start(void) {
    check_filesystem_credentials();
    check_shm();
    check_queues();
    check_tmpfile();
    check_socket();
    end(0);
}
