#define _GNU_SOURCE
#include <errno.h>
#include <poll.h>
#include <pty.h>
#include <signal.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

static volatile sig_atomic_t stopped;

static void stop_signal(int signal_number)
{
    (void)signal_number;
    stopped = 1;
}

static int reap(pid_t child)
{
    int status = 1 << 8;
    const struct timespec delay = {.tv_nsec = 20000000};
    for (int attempt = 0; attempt < 35; ++attempt) {
        pid_t result = waitpid(child, &status, WNOHANG);
        if (result == child) break;
        if (result < 0 && errno != EINTR) break;
        if (attempt == 5) (void)kill(-child, SIGTERM);
        if (attempt == 25) {
            (void)kill(-child, SIGKILL);
            (void)kill(child, SIGKILL);
        }
        nanosleep(&delay, NULL);
    }
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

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

// Frames keep terminal input and resize requests ordered on the same pipe.
static int read_frame_bytes(void *buffer, size_t size)
{
    char *bytes = buffer;
    while (size) {
        ssize_t count = read(STDIN_FILENO, bytes, size);
        if (count < 0 && errno == EINTR && !stopped) continue;
        if (count <= 0) return 0;
        bytes += count;
        size -= (size_t)count;
    }
    return 1;
}

static int frame(int master)
{
    uint8_t header[5];
    if (!read_frame_bytes(header, sizeof(header))) return 0;
    if (header[0] == 1) {
        struct winsize size = {
            .ws_row = header[1] | header[2] << 8,
            .ws_col = header[3] | header[4] << 8,
        };
        return size.ws_row && size.ws_col && !ioctl(master, TIOCSWINSZ, &size);
    }
    if (header[0] != 0) return 0;
    uint32_t size = header[1] | (uint32_t)header[2] << 8 | (uint32_t)header[3] << 16 | (uint32_t)header[4] << 24;
    char bytes[8192];
    if (!size || size > sizeof(bytes) || !read_frame_bytes(bytes, size)) return 0;
    for (size_t offset = 0; offset < size;) {
        ssize_t count = write(master, bytes + offset, size - offset);
        if (count < 0 && errno == EINTR && !stopped) continue;
        if (count <= 0) return 0;
        offset += (size_t)count;
    }
    return 1;
}

int main(int argc, char **argv)
{
    int framed = argc > 1 && !strcmp(argv[1], "--framed");
    if (argc < 2 + framed) return 2;
    argv += framed;
    int master, slave;
    struct winsize size = { .ws_row = 25, .ws_col = 100 };
    if (openpty(&master, &slave, NULL, NULL, &size)) {
        perror("allocate terminal");
        return 1;
    }
    pid_t owner = getpid();
    pid_t child = fork();
    if (child < 0) return 1;
    if (!child) {
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != owner) _exit(126);
        close(master);
        if (setsid() < 0 || ioctl(slave, TIOCSCTTY, 0) < 0) _exit(126);
        for (int fd = 0; fd < 3; ++fd) {
            if (dup2(slave, fd) < 0) _exit(126);
        }
        close(slave);
        (void)syscall(SYS_close_range, 3U, ~0U, 0);
        execv(argv[1], argv + 1);
        perror(argv[1]);
        _exit(127);
    }
    close(slave);
    struct sigaction action = {.sa_handler = stop_signal};
    sigemptyset(&action.sa_mask);
    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGHUP, &action, NULL);
    sigaction(SIGINT, &action, NULL);
    signal(SIGPIPE, SIG_IGN);
    struct pollfd fds[] = {{master, POLLIN, 0}, {STDIN_FILENO, POLLIN, 0}};
    while (!stopped) {
        int ready = poll(fds, 2, -1);
        if (ready < 0 && errno == EINTR) continue;
        if (ready < 0) break;
        if (fds[0].revents & POLLIN) {
            if (transfer(master, STDOUT_FILENO) <= 0) break;
        } else if (fds[0].revents & (POLLHUP | POLLERR | POLLNVAL)) break;
        if (fds[1].revents & POLLIN) {
            if ((framed ? frame(master) : transfer(STDIN_FILENO, master)) <= 0) break;
        } else if (fds[1].revents & (POLLHUP | POLLERR | POLLNVAL)) break;
    }
    close(master);
    return reap(child);
}
