// SPDX-License-Identifier: GPL-2.0-or-later
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/fuse.h>
#include <linux/openat2.h>
#include <limits.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>
#include "proc_view.h"

enum {
    ROOT = FUSE_ROOT_ID, SELF, THREAD_SELF, MOUNTS,
    PROCESS, TASKS, THREAD, FDS, EXE, CWD, PROCESS_ROOT, MAPS,
    GLOBAL_FILE = 32, PROCESS_FILE = 64, FD_LINK = 1024,
};
static const char *const global_files[] = {
    "cpuinfo", "meminfo", "stat", "loadavg", "uptime", "version", "filesystems", "vmstat", "swaps",
};
static const char *const process_files[] = {
    "stat", "status", "statm", "cmdline", "comm", "limits", "io",
    "schedstat", "wchan", "mounts", "mountinfo", "mountstats",
};
#define COUNT(list) (sizeof(list) / sizeof((list)[0]))

struct view {
    int proc, group, root;
    const char *cgroup, *rootfs;
};

bool mount_proc_view(int fuse, const char *target)
{
    char options[128];
    snprintf(options, sizeof(options), "fd=%d,rootmode=40000,user_id=0,group_id=0,allow_other,default_permissions", fuse);
    return mount("workspace-proc", target, "fuse.workspace-proc", MS_RDONLY | MS_NOSUID | MS_NODEV | MS_NOEXEC, options) == 0;
}

static size_t read_file(int fd, char *text, size_t size)
{
    size_t count = 0;
    while (count < size) {
        ssize_t amount = read(fd, text + count, size - count);
        if (amount < 0 && errno == EINTR) continue;
        if (amount < 1) break;
        count += (size_t)amount;
    }
    return count;
}

static int number(const char *name, bool zero)
{
    if (!*name || (*name == '0' && name[1]) || strspn(name, "0123456789") != strlen(name)) return -1;
    long id = strtol(name, NULL, 10);
    return id >= (zero ? 0 : 1) && id < INT_MAX - FD_LINK ? (int)id : -1;
}

static int open_task(const struct view *view, unsigned int pid)
{
    if (!pid) return -1;
    char leaf[16];
    snprintf(leaf, sizeof(leaf), "%u", pid);
    int dir = openat(view->proc, leaf, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (dir < 0) return -1;
    int file = openat(dir, "cgroup", O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    char data[512];
    size_t count = file < 0 ? 0 : read_file(file, data, sizeof(data) - 1);
    if (file >= 0) close(file);
    data[count] = '\0';
    char *line, *rest = data;
    while ((line = strsep(&rest, "\n")) != NULL) {
        if (!strncmp(line, "0::/", 4) && !strcmp(line + 4, view->cgroup)) return dir;
    }
    close(dir);
    return -1;
}

static unsigned int task_group(int task)
{
    char status[4096];
    int file = openat(task, "status", O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (file < 0) return 0;
    size_t count = read_file(file, status, sizeof(status) - 1);
    close(file);
    status[count] = '\0';
    const char *line = strstr(status, "\nTgid:");
    return line ? (unsigned int)strtoul(line + 6, NULL, 10) : 0;
}

static uint64_t node(unsigned int pid, unsigned int kind)
{
    return ((uint64_t)pid << 32) | kind;
}

static mode_t kind_mode(unsigned int kind)
{
    switch (kind) {
    case ROOT: case PROCESS: case TASKS: case THREAD: case FDS: return S_IFDIR | 0555;
    case MAPS: return S_IFREG | 0400;
    case SELF: case THREAD_SELF: case MOUNTS: case EXE: case CWD: case PROCESS_ROOT: return S_IFLNK | 0777;
    default:
        if (kind >= FD_LINK) return S_IFLNK | 0777;
        if ((kind >= GLOBAL_FILE && kind < GLOBAL_FILE + COUNT(global_files)) ||
            (kind >= PROCESS_FILE && kind < PROCESS_FILE + COUNT(process_files))) return S_IFREG | 0444;
        return 0;
    }
}

static bool entry_attr(const struct view *view, uint64_t ino, struct fuse_attr *attr)
{
    mode_t mode = kind_mode((unsigned int)ino);
    if (!mode) return false;
    unsigned int pid = ino >> 32;
    memset(attr, 0, sizeof(*attr));
    if (pid) {
        int task = open_task(view, pid);
        if (task < 0) return false;
        struct stat st;
        int result = fstat(task, &st);
        close(task);
        if (result) return false;
        attr->uid = st.st_uid;
        attr->gid = st.st_gid;
    }
    attr->ino = ino;
    attr->mode = mode;
    attr->nlink = S_ISDIR(mode) ? 2 : 1;
    attr->blksize = 4096;
    return true;
}

static uint64_t lookup(uint64_t parent, const char *name, int task)
{
    unsigned int pid = parent >> 32;
    switch ((unsigned int)parent) {
    case ROOT:
        if (!strcmp(name, "self")) return SELF;
        if (!strcmp(name, "thread-self")) return THREAD_SELF;
        if (!strcmp(name, "mounts")) return MOUNTS;
        for (size_t i = 0; i < COUNT(global_files); ++i)
            if (!strcmp(name, global_files[i])) return GLOBAL_FILE + i;
        if (number(name, false) > 0) return node(number(name, false), PROCESS);
        break;
    case PROCESS: case THREAD:
        if (!strcmp(name, "fd")) return node(pid, FDS);
        if (!strcmp(name, "exe")) return node(pid, EXE);
        if (!strcmp(name, "cwd")) return node(pid, CWD);
        if (!strcmp(name, "root")) return node(pid, PROCESS_ROOT);
        if (!strcmp(name, "maps")) return node(pid, MAPS);
        if ((unsigned int)parent == PROCESS && !strcmp(name, "task")) return node(pid, TASKS);
        for (size_t i = 0; i < COUNT(process_files); ++i)
            if (!strcmp(name, process_files[i])) return node(pid, PROCESS_FILE + i);
        break;
    case TASKS: case FDS: {
        const bool threads = (unsigned int)parent == TASKS;
        const int id = number(name, !threads);
        if (id < 0 || task < 0) break;
        int dir = openat(task, threads ? "task" : "fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
        struct stat st;
        bool found = dir >= 0 && fstatat(dir, name, &st, AT_SYMLINK_NOFOLLOW) == 0;
        if (dir >= 0) close(dir);
        if (found) return threads ? node(id, THREAD) : node(pid, FD_LINK + id);
        break;
    }
    }
    return 0;
}

struct directory {
    char *out;
    size_t length, capacity;
    uint64_t offset, index;
};

static bool add(struct directory *dir, const char *name, uint64_t ino)
{
    ++dir->index;
    if (dir->index <= dir->offset) return true;
    size_t length = strlen(name);
    size_t bytes = FUSE_DIRENT_ALIGN(FUSE_NAME_OFFSET + length);
    if (bytes > dir->capacity - dir->length) return false;
    struct fuse_dirent *entry = (void *)(dir->out + dir->length);
    memset(entry, 0, bytes);
    entry->ino = ino;
    entry->off = dir->index;
    entry->namelen = length;
    entry->type = kind_mode((unsigned int)ino) >> 12;
    memcpy(entry->name, name, length);
    dir->length += bytes;
    return true;
}

static void listing(const struct view *view, uint64_t ino, int task, struct directory *dir)
{
    const unsigned int kind = ino, pid = ino >> 32;
    uint64_t parent = kind == TASKS || kind == FDS ? node(pid, PROCESS) : ROOT;
    if (!add(dir, ".", ino) || !add(dir, "..", parent)) return;
    if (kind == ROOT) {
        if (!add(dir, "self", SELF) || !add(dir, "thread-self", THREAD_SELF) || !add(dir, "mounts", MOUNTS)) return;
        for (size_t i = 0; i < COUNT(global_files); ++i)
            if (!add(dir, global_files[i], GLOBAL_FILE + i)) return;
        int file = openat(view->group, "cgroup.procs", O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
        if (file < 0) return;
        FILE *processes = fdopen(file, "r");
        if (!processes) { close(file); return; }
        char line[32];
        while (fgets(line, sizeof(line), processes)) {
            line[strcspn(line, "\n")] = '\0';
            int id = number(line, false);
            if (id > 0 && !add(dir, line, node(id, PROCESS))) break;
        }
        fclose(processes);
    } else if (kind == PROCESS || kind == THREAD) {
        if (!add(dir, "fd", node(pid, FDS)) || !add(dir, "exe", node(pid, EXE)) ||
            !add(dir, "cwd", node(pid, CWD)) || !add(dir, "root", node(pid, PROCESS_ROOT)) ||
            !add(dir, "maps", node(pid, MAPS)) ||
            (kind == PROCESS && !add(dir, "task", node(pid, TASKS)))) return;
        for (size_t i = 0; i < COUNT(process_files); ++i)
            if (!add(dir, process_files[i], node(pid, PROCESS_FILE + i))) return;
    } else if (kind == TASKS || kind == FDS) {
        const bool threads = kind == TASKS;
        int fd = openat(task, threads ? "task" : "fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
        if (fd < 0) return;
        DIR *entries = fdopendir(fd);
        if (!entries) { close(fd); return; }
        struct dirent *entry;
        while ((entry = readdir(entries))) {
            int id = number(entry->d_name, !threads);
            if (id >= 0 && !add(dir, entry->d_name, threads ? node(id, THREAD) : node(pid, FD_LINK + id))) break;
        }
        closedir(entries);
    }
}

static bool guest_link(int root, const char *path, int task, const char *leaf)
{
    // Never resolve a request back through the proc mount served by this thread.
    if (root < 0 || !strcmp(path, "/proc") || !strncmp(path, "/proc/", sizeof("/proc/") - 1)) return false;
    const struct open_how how = {.flags = O_PATH | O_CLOEXEC, .resolve = RESOLVE_IN_ROOT | RESOLVE_NO_SYMLINKS};
    int file = syscall(SYS_openat2, root, path, &how, sizeof(how));
    if (file < 0) return false;
    struct stat guest, target;
    bool same = !fstat(file, &guest) && !fstatat(task, leaf, &target, 0) &&
        guest.st_dev == target.st_dev && guest.st_ino == target.st_ino;
    close(file);
    return same;
}

static ssize_t link_target(const struct view *view, unsigned int kind, unsigned int caller, int task, char *out)
{
    if (kind == MOUNTS) { memcpy(out, "self/mounts", 11); return 11; }
    if (kind == PROCESS_ROOT) { *out = '/'; return 1; }
    if (kind == SELF || kind == THREAD_SELF) {
        int requestor = open_task(view, caller);
        if (requestor < 0) return -1;
        unsigned int group = task_group(requestor);
        close(requestor);
        if (!group) return -1;
        if (kind == SELF) return snprintf(out, PATH_MAX, "%u", group);
        return snprintf(out, PATH_MAX, "%u/task/%u", group, caller);
    }
    char descriptor[32];
    const char *leaf = kind == EXE ? "exe" : "cwd";
    if (kind >= FD_LINK) {
        snprintf(descriptor, sizeof(descriptor), "fd/%u", kind - FD_LINK);
        leaf = descriptor;
    }
    if (kind != EXE && kind != CWD && kind < FD_LINK) return -1;
    ssize_t count = readlinkat(task, leaf, out, PATH_MAX - 1);
    if (count <= 0) return -1;
    out[count] = '\0';
    if (out[0] != '/') return kind >= FD_LINK ? count : -1;
    size_t base = strlen(view->rootfs);
    if ((size_t)count == base && !memcmp(out, view->rootfs, base)) { *out = '/'; return 1; }
    if ((size_t)count <= base || memcmp(out, view->rootfs, base) || out[base] != '/') {
        // Anonymous file descriptions do not point to a file beneath the guest root.
        if (kind >= FD_LINK && (size_t)count >= 7 && !memcmp(out, "/memfd:", 7)) return count;
        if (kind >= FD_LINK && (size_t)count >= 5 && !memcmp(out, "/dev/", 5)) return count;
        if (kind >= FD_LINK && (size_t)count >= 6 && !memcmp(out, "/proc/", 6)) return count;
        // Files reached through the private mount namespace may already have guest paths.
        if ((size_t)count >= 5 && !memcmp(out, "/tmp/", 5)) return count;
        return guest_link(view->root, out, task, leaf) ? count : -1;
    }
    count -= (ssize_t)base;
    memmove(out, out + base, count);
    return count;
}

static int reply(int fuse, uint64_t unique, int error, const void *payload, size_t length)
{
    struct fuse_out_header out = { .len = sizeof(out) + length, .error = -error, .unique = unique };
    struct iovec data[2] = {{&out, sizeof(out)}, {(void *)payload, length}};
    ssize_t sent;
    do { sent = writev(fuse, data, length ? 2 : 1); } while (sent < 0 && errno == EINTR);
    return sent < 0 ? -errno : 0;
}

// Each privileged launcher serves exactly one container. These handles hold
// sanitized maps snapshots until the last guest reference closes the file.
enum { MAP_LIMIT = 2 * 1024 * 1024 };
static struct maps_snapshot {
    uint64_t inode;
    char *data;
    size_t length;
} map_files[12];

static int maps_slot(uint64_t handle, uint64_t inode)
{
    if (!handle || handle > COUNT(map_files)) return -1;
    const size_t slot = handle - 1;
    return map_files[slot].data && map_files[slot].inode == inode ? (int)slot : -1;
}

static const char *mapped_path(const char *line)
{
    // The pathname follows address, permissions, offset, device, and inode.
    for (unsigned int field = 0; field < 5 && *line; ++field) {
        line += strcspn(line, " \t\n");
        line += strspn(line, " \t");
    }
    return *line == '/' ? line : NULL;
}

static bool android_mapping(const char *path)
{
    static const char *const roots[] = {
        "/data/", "/system/", "/apex/", "/vendor/", "/product/", "/odm/", "/storage/", "/metadata/",
    };
    for (size_t i = 0; i < COUNT(roots); ++i)
        if (!strncmp(path, roots[i], strlen(roots[i]))) return true;
    return false;
}

static int open_maps(const struct view *view, const struct fuse_in_header *in, int task, uint64_t *handle)
{
    int caller = open_task(view, in->pid);
    struct stat requestor, target;
    unsigned int group = caller < 0 ? 0 : task_group(caller);
    bool own = group && task >= 0 && group == task_group(task) &&
        !fstat(caller, &requestor) && !fstat(task, &target) &&
        requestor.st_uid == in->uid && target.st_uid == in->uid;
    if (caller >= 0) close(caller);
    if (!own) return EACCES;
    size_t slot = 0;
    while (slot < COUNT(map_files) && map_files[slot].data) ++slot;
    if (slot == COUNT(map_files)) return EMFILE;
    int source = openat(task, "maps", O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (source < 0) return errno;
    FILE *file = fdopen(source, "r");
    if (!file) {
        int error = errno;
        close(source);
        return error;
    }
    char *line = NULL, *snapshot = NULL;
    size_t capacity = 0, length = 0;
    const size_t base = strlen(view->rootfs);
    FILE *output = open_memstream(&snapshot, &length);
    int error = 0;
    size_t total = 0;
    ssize_t count;
    if (!output) error = errno;
    while (!error && (count = getline(&line, &capacity, file)) >= 0) {
        const char *path = mapped_path(line);
        const char *visible = path;
        if (path) {
            if (!strncmp(path, view->rootfs, base) && path[base] == '/') visible = path + base;
            else if (android_mapping(path)) visible = "[anon:workspace-mapping]\n";
        }
        size_t prefix = path ? (size_t)(path - line) : (size_t)count;
        size_t suffix = visible ? strlen(visible) : 0;
        if (prefix + suffix > MAP_LIMIT - total) { error = EFBIG; break; }
        if (fwrite(line, 1, prefix, output) != prefix ||
            (suffix && fwrite(visible, 1, suffix, output) != suffix)) { error = EIO; break; }
        total += prefix + suffix;
    }
    if (ferror(file)) error = EIO;
    if (output && fclose(output)) error = EIO;
    fclose(file);
    free(line);
    if (error || !length) {
        free(snapshot);
        return error ? error : EIO;
    }
    map_files[slot] = (struct maps_snapshot){in->nodeid, snapshot, length};
    *handle = slot + 1;
    return 0;
}

static void close_maps(uint64_t handle, uint64_t inode)
{
    int slot = maps_slot(handle, inode);
    if (slot < 0) return;
    free(map_files[slot].data);
    map_files[slot] = (struct maps_snapshot){0};
}

void serve_proc_view(int fuse, int proc, int group, const char *cgroup, const char *rootfs, int root)
{
    // The kernel constructs the request headers. Resolve every node against the session cgroup.
    union { struct fuse_in_header header; char bytes[8192]; } request;
    ssize_t count = read(fuse, request.bytes, sizeof(request.bytes));
    if (count < (ssize_t)sizeof(request.header)) return;
    const struct fuse_in_header *in = &request.header;
    const char *body = request.bytes + sizeof(*in);
    const size_t length = count - sizeof(*in);
    const struct view view = {.proc = proc, .group = group, .root = root, .cgroup = cgroup, .rootfs = rootfs};
    if (in->opcode == FUSE_FORGET || in->opcode == FUSE_BATCH_FORGET) return;
    if (in->opcode == FUSE_INIT && length >= 8) {
        const struct fuse_init_in *init = (const void *)body;
        struct fuse_init_out out = {.major = 7, .minor = init->minor < 31 ? init->minor : 31,
            .max_write = 4096, .max_background = 16, .congestion_threshold = 12, .time_gran = 1};
        reply(fuse, in->unique, init->major < 7 || init->minor < 23 ? EPROTO : 0, &out, sizeof(out));
        return;
    }
    const unsigned int kind = in->nodeid;
    const unsigned int pid = in->nodeid >> 32;
    int task = pid ? open_task(&view, pid) : -1;
    int error = pid && task < 0 && in->opcode != FUSE_RELEASE ? ENOENT : 0;
    const void *data = NULL;
    size_t size = 0;
    union {
        struct fuse_entry_out entry;
        struct fuse_attr_out attr;
        struct fuse_open_out open;
        struct fuse_statfs_out statfs;
        char text[65536];
    } out;
    memset(&out, 0, sizeof(out.entry));
    if (!error) switch (in->opcode) {
    case FUSE_LOOKUP:
        if (strnlen(body, length) == length) { error = EINVAL; break; }
        out.entry.nodeid = lookup(in->nodeid, body, task);
        if (!out.entry.nodeid || !entry_attr(&view, out.entry.nodeid, &out.entry.attr)) { error = ENOENT; break; }
        data = &out.entry; size = sizeof(out.entry);
        break;
    case FUSE_GETATTR:
        if (!entry_attr(&view, in->nodeid, &out.attr.attr)) { error = ENOENT; break; }
        data = &out.attr; size = sizeof(out.attr);
        break;
    case FUSE_OPENDIR: case FUSE_OPEN:
        if (in->opcode == FUSE_OPEN) {
            out.open.open_flags = FOPEN_DIRECT_IO;
            if (kind == MAPS) {
                uint64_t handle = 0;
                error = open_maps(&view, in, task, &handle);
                if (error) break;
                out.open.fh = handle;
            }
        }
        data = &out.open; size = sizeof(out.open);
        break;
    case FUSE_READ: case FUSE_READDIR: {
        if (length < sizeof(struct fuse_read_in)) { error = EINVAL; break; }
        const struct fuse_read_in *read = (const void *)body;
        size_t limit = read->size < sizeof(out.text) ? read->size : sizeof(out.text);
        if (in->opcode == FUSE_READDIR) {
            struct directory dir = {out.text, 0, limit, read->offset, 0};
            listing(&view, in->nodeid, task, &dir);
            size = dir.length;
        } else if (kind == MAPS) {
            int slot = maps_slot(read->fh, in->nodeid);
            if (slot < 0) { error = EBADF; break; }
            const struct maps_snapshot *snapshot = &map_files[slot];
            if (read->offset < snapshot->length) {
                size = snapshot->length - read->offset;
                if (size > limit) size = limit;
                memcpy(out.text, snapshot->data + read->offset, size);
            }
        } else {
            const char *name = NULL;
            int parent = proc;
            if (kind >= GLOBAL_FILE && kind < GLOBAL_FILE + COUNT(global_files)) name = global_files[kind - GLOBAL_FILE];
            if (kind >= PROCESS_FILE && kind < PROCESS_FILE + COUNT(process_files)) {
                name = process_files[kind - PROCESS_FILE];
                parent = task;
            }
            int file = name ? openat(parent, name, O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW) : -1;
            if (file < 0) { error = name ? errno : EINVAL; break; }
            if (read->offset < 1024 * 1024 && (!read->offset || lseek(file, read->offset, SEEK_SET) >= 0))
                size = read_file(file, out.text, limit);
            close(file);
        }
        data = out.text;
        break;
    }
    case FUSE_READLINK: {
        ssize_t link = link_target(&view, kind, in->pid, task, out.text);
        if (link < 0) { error = ENOENT; break; }
        data = out.text; size = link;
        break;
    }
    case FUSE_STATFS:
        memset(&out.statfs, 0, sizeof(out.statfs));
        out.statfs.st.bsize = 4096;
        out.statfs.st.frsize = 4096;
        out.statfs.st.namelen = NAME_MAX;
        data = &out.statfs; size = sizeof(out.statfs);
        break;
    case FUSE_RELEASE: {
        if (kind == MAPS && length >= sizeof(struct fuse_release_in))
            close_maps(((const struct fuse_release_in *)body)->fh, in->nodeid);
        break;
    }
    case FUSE_RELEASEDIR: case FUSE_FLUSH: case FUSE_ACCESS: break;
    case FUSE_DESTROY: return;
    default: error = ENOSYS;
    }
    if (task >= 0) close(task);
    if (reply(fuse, in->unique, error, data, error ? 0 : size) < 0 && kind == MAPS &&
        in->opcode == FUSE_OPEN && !error)
        close_maps(out.open.fh, in->nodeid);
}
