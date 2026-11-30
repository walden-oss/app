// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_memory.h"
#include "shm_bridge.h"
#include <linux/memfd.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <algorithm>
#include <cstring>
#include <vector>

namespace {
void supply(int peer, uint32_t flags) {
    if (flags & ~(uint32_t)(MFD_CLOEXEC | MFD_ALLOW_SEALING | MFD_NOEXEC_SEAL)) return;
    int shared = memfd_create(WORKSPACE_CLIENT_MEMFD_NAME, flags | MFD_CLOEXEC);
    if (shared < 0) return;
    char tag = 'F';
    iovec payload{&tag, sizeof(tag)};
    alignas(cmsghdr) char ancillary[CMSG_SPACE(sizeof(int))]{};
    msghdr message{};
    message.msg_iov = &payload;
    message.msg_iovlen = 1;
    message.msg_control = ancillary;
    message.msg_controllen = sizeof(ancillary);
    auto* c = CMSG_FIRSTHDR(&message);
    c->cmsg_level = SOL_SOCKET;
    c->cmsg_type = SCM_RIGHTS;
    c->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(c), &shared, sizeof(shared));
    (void)sendmsg(peer, &message, MSG_NOSIGNAL);
    close(shared);
}

struct Peer {
    int fd;
    wl_event_source* source;
    ~Peer() {
        if (source) wl_event_source_remove(source);
        close(fd);
    }
};
}

struct WaylandMemory::Server {
    wl_event_loop* loop;
    wl_event_source* source = nullptr;
    int listener = -1;
    std::vector<std::unique_ptr<Peer>> peers;
    ~Server() {
        if (source) wl_event_source_remove(source);
        if (listener >= 0) close(listener);
    }

    void accept_peer() {
        const int fd = accept4(listener, nullptr, nullptr, SOCK_CLOEXEC | SOCK_NONBLOCK);
        if (fd < 0) return;
        ucred credentials{};
        socklen_t size = sizeof(credentials);
        auto peer = std::unique_ptr<Peer>(new Peer{fd, nullptr});
        if (peers.size() >= 8 || getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &credentials, &size) ||
            credentials.uid != 0) return;
        peer->source = wl_event_loop_add_fd(loop, fd, WL_EVENT_READABLE, [](int fd, uint32_t, void* ptr) {
            auto* self = static_cast<Server*>(ptr);
            uint32_t flags;
            if (recv(fd, &flags, sizeof(flags), MSG_TRUNC) == sizeof(flags)) supply(fd, flags);
            std::erase_if(self->peers, [fd](const auto& peer) { return peer->fd == fd; });
            return 0;
        }, this);
        if (peer->source) peers.push_back(std::move(peer));
    }
};

WaylandMemory::WaylandMemory(wl_display* display) : server(std::make_unique<Server>()) {
    server->loop = wl_display_get_event_loop(display);
}

WaylandMemory::~WaylandMemory() = default;

bool WaylandMemory::start(const std::string& path) {
    sockaddr_un address{};
    if (path.size() >= sizeof(address.sun_path)) return false;
    address.sun_family = AF_UNIX;
    memcpy(address.sun_path, path.c_str(), path.size() + 1);
    server->listener = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (server->listener < 0 || bind(server->listener, reinterpret_cast<sockaddr*>(&address),
        offsetof(sockaddr_un, sun_path) + path.size() + 1) || listen(server->listener, 8)) return false;
    server->source = wl_event_loop_add_fd(server->loop, server->listener, WL_EVENT_READABLE,
        [](int, uint32_t, void* ptr) {
            static_cast<Server*>(ptr)->accept_peer();
            return 0;
        }, server.get());
    return server->source != nullptr;
}
