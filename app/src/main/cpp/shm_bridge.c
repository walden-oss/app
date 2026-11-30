// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include "shm_bridge.h"
#include <errno.h>
#include <fcntl.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/memfd.h>
#include <linux/magic.h>
#include <linux/seccomp.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/un.h>
#include <sys/vfs.h>
#include <unistd.h>

static int send_fd(int socket, int fd)
{
    char tag = 'F';
    struct iovec payload = {&tag, 1};
    union { struct cmsghdr alignment; char bytes[CMSG_SPACE(sizeof(int))]; } ancillary = {0};
    struct msghdr msg = {.msg_iov = &payload, .msg_iovlen = 1,
        .msg_control = ancillary.bytes, .msg_controllen = sizeof(ancillary.bytes)};
    struct cmsghdr *control = CMSG_FIRSTHDR(&msg);
    control->cmsg_level = SOL_SOCKET;
    control->cmsg_type = SCM_RIGHTS;
    control->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(control), &fd, sizeof(fd));
    return sendmsg(socket, &msg, MSG_NOSIGNAL) == 1 ? 0 : -1;
}

int shm_receive(int socket)
{
    char tag;
    struct iovec payload = {&tag, 1};
    union { struct cmsghdr alignment; char bytes[CMSG_SPACE(4 * sizeof(int))]; } ancillary = {0};
    struct msghdr msg = {.msg_iov = &payload, .msg_iovlen = 1,
        .msg_control = ancillary.bytes, .msg_controllen = sizeof(ancillary.bytes)};
    const ssize_t result = recvmsg(socket, &msg, MSG_CMSG_CLOEXEC);
    int first = -1;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); result > 0 && c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
        size_t count = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
        for (size_t i = 0; i < count; ++i) {
            int fd;
            memcpy(&fd, CMSG_DATA(c) + sizeof(int) * i, sizeof(fd));
            if (first < 0) first = fd;
            else close(fd);
        }
    }
    if (result != 1 || tag != 'F' || (msg.msg_flags & MSG_CTRUNC) || first < 0) {
        if (first >= 0) close(first);
        errno = EPROTO;
        return -1;
    }
    return first;
}

int shm_intercept(int channel)
{
    struct sock_filter code[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, arch)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 0, 2),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_memfd_create, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_USER_NOTIF)
    };
    struct sock_fprog filter = {.len = sizeof(code) / sizeof(code[0]), .filter = code};
    int listener = syscall(SYS_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_NEW_LISTENER, &filter);
    if (listener < 0) return -1;
    const int outcome = send_fd(channel, listener);
    close(listener);
    return outcome;
}

static int request_memfd(const char *path, unsigned int uid, uint32_t flags)
{
    struct sockaddr_un address = {.sun_family = AF_UNIX};
    const size_t length = strlen(path);
    if (length >= sizeof(address.sun_path)) return -1;
    memcpy(address.sun_path, path, length + 1);
    int client = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (client < 0) return -1;
    struct timeval timeout = {.tv_usec = 500000};
    int fd = -1;
    struct ucred peer;
    socklen_t size = sizeof(peer);
    if (setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0 &&
        setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) == 0 &&
        connect(client, (struct sockaddr*)&address, offsetof(struct sockaddr_un, sun_path) + length + 1) == 0 &&
        getsockopt(client, SOL_SOCKET, SO_PEERCRED, &peer, &size) == 0 && peer.uid == uid &&
        send(client, &flags, sizeof(flags), MSG_NOSIGNAL) == sizeof(flags)) fd = shm_receive(client);
    close(client);
    if (fd >= 0) {
        struct stat metadata;
        struct statfs area;
        if (fstat(fd, &metadata) || fstatfs(fd, &area) || !S_ISREG(metadata.st_mode) ||
            area.f_type != TMPFS_MAGIC || fcntl(fd, F_GET_SEALS) < 0) {
            close(fd);
            fd = -1;
        }
    }
    return fd;
}

int shm_handle(int listener, const char *path, unsigned int uid)
{
    struct seccomp_notif request = {0};
    if (ioctl(listener, SECCOMP_IOCTL_NOTIF_RECV, &request)) return -1;
    struct seccomp_notif_resp response = {.id = request.id, .error = -EINVAL};
    if (request.data.nr == SYS_memfd_create && request.data.arch == AUDIT_ARCH_AARCH64) {
        uint64_t flags = request.data.args[1];
        if (!(flags & ~(uint64_t)(MFD_CLOEXEC | MFD_ALLOW_SEALING | MFD_NOEXEC_SEAL))) {
            int buffer = request_memfd(path, uid, (uint32_t)flags);
            if (buffer >= 0) {
                struct seccomp_notif_addfd add = {.id = request.id, .flags = SECCOMP_ADDFD_FLAG_SEND,
                    .srcfd = (uint32_t)buffer, .newfd_flags = flags & MFD_CLOEXEC ? O_CLOEXEC : 0};
                int result = ioctl(listener, SECCOMP_IOCTL_NOTIF_ADDFD, &add);
                close(buffer);
                if (result >= 0 || errno == ENOENT) return 0;
                response.error = -errno;
            } else response.error = -EIO;
        } else {
            response.flags = SECCOMP_USER_NOTIF_FLAG_CONTINUE;
            response.error = 0;
        }
    }
    return ioctl(listener, SECCOMP_IOCTL_NOTIF_SEND, &response);
}
