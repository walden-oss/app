#define _GNU_SOURCE
#include <errno.h>
#include <poll.h>
#include <pty.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static int transfer(int source, int target)
{
    char bytes[8192];
    ssize_t length;
    do { length = read(source, bytes, sizeof(bytes)); } while (length < 0 && errno == EINTR);
    if (length <= 0) return 0;
    ssize_t off = 0;
    while (off < length) {
        ssize_t used = write(target, bytes + off, (size_t)(length - off));
        if (used < 0 && errno == EINTR) continue;
        if (used <= 0) return -1;
        off += used;
    }
    return 1;
}

int main(int argc, char **argv)
{
    if (argc < 2) return 2;
    int master, slave;
    struct winsize size = { .ws_row = 25, .ws_col = 100 };
    if (openpty(&master, &slave, NULL, NULL, &size)) {
        perror("allocate terminal");
        return 1;
    }
    pid_t child = fork();
    if (child < 0) return 1;
    if (!child) {
        close(master);
        if (setsid() < 0 || ioctl(slave, TIOCSCTTY, 0) < 0) _exit(126);
        for (int fd = 0; fd < 3; ++fd) {
            if (dup2(slave, fd) < 0) _exit(126);
        }
        close(slave);
        execv(argv[1], argv + 1);
        perror(argv[1]);
        _exit(127);
    }
    close(slave);
    struct pollfd fds[] = {{master, POLLIN, 0}, {STDIN_FILENO, POLLIN, 0}};
    for (;;) {
        int ready = poll(fds, 2, -1);
        if (ready < 0 && errno == EINTR) continue;
        if (ready < 0) break;
        if (fds[0].revents & POLLIN) {
            if (transfer(master, STDOUT_FILENO) <= 0) break;
        } else if (fds[0].revents & (POLLHUP | POLLERR)) break;
        if (fds[1].revents & POLLIN) {
            if (transfer(STDIN_FILENO, master) <= 0) break;
        } else if (fds[1].revents & (POLLHUP | POLLERR)) break;
    }
    close(master);
    int status = 1 << 8;
    while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
