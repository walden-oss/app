// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_ahb.h"
#include "linux-dmabuf-server.h"
#include "vulkan_dmabuf.h"
#include <android/log.h>
#include <android/data_space.h>
#include <dlfcn.h>
#include <linux/dma-buf.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>
#include <poll.h>
#include <sys/eventfd.h>
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstring>
#include <system_error>
#include <thread>

namespace {
constexpr uint32_t argb = 0x34325241, xrgb = 0x34325258, abgr = 0x34324241, xbgr = 0x34324258;
constexpr uint64_t implicit_modifier = 0x00ffffffffffffffULL;
struct NativeAllocation {
    int version, descriptors, integers;
    int data[0];
};
struct Key {
    uint64_t device;
    uint64_t inode;
    bool operator==(const Key&) const = default;
};

Key key_for(int fd) {
    struct stat result{};
    if (fstat(fd, &result)) return {};
    return {result.st_dev, result.st_ino};
}
void destroy(wl_client*, wl_resource* resource) { wl_resource_destroy(resource); }

struct Allocation {
    AHardwareBuffer* buffer = nullptr;
    AHardwareBuffer_Desc geometry{};
    Key key{};
    ~Allocation() { if (buffer) AHardwareBuffer_release(buffer); }
};
struct GuestBuffer {
    std::shared_ptr<Allocation> allocation;
    std::shared_ptr<VulkanDmaBuf::Image> imported;
    uint32_t width, height;
    int fd;
    ~GuestBuffer() { close(fd); }
};
struct BufferFields {
    int fd = -1;
    uint32_t offset = 0, stride = 0;
    uint64_t modifier = 0;
    bool used = false;
    ~BufferFields() { if (fd >= 0) close(fd); }
};
struct ReleaseSignal {
    int fd = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    ~ReleaseSignal() { if (fd >= 0) close(fd); }
    void wake() const {
        const uint64_t one = 1;
        if (fd >= 0) (void)write(fd, &one, sizeof(one));
    }
};
struct EdgeRead : std::enable_shared_from_this<EdgeRead> {
    std::shared_ptr<Allocation> source;
    std::shared_ptr<ReleaseSignal> signal;
    ARect pixel;
    int window, fence;
    wl_event_source* watch = nullptr;
    uint32_t color = 0;
    std::atomic<bool> done{false};

    EdgeRead(std::shared_ptr<Allocation> buffer, std::shared_ptr<ReleaseSignal> notify, ARect area, int id, int fd)
        : source(std::move(buffer)), signal(std::move(notify)), pixel(area), window(id), fence(fd) {}
    ~EdgeRead() {
        if (watch) wl_event_source_remove(watch);
        if (fence >= 0) close(fence);
    }

    void finish() {
        done.store(true, std::memory_order_release);
        signal->wake();
    }
    void read() {
        void* memory = nullptr;
        if (!AHardwareBuffer_lock(source->buffer, AHARDWAREBUFFER_USAGE_CPU_READ_RARELY, -1, &pixel, &memory)) {
            const size_t offset = static_cast<size_t>(pixel.top) * source->geometry.stride + pixel.left;
            const auto* rgba = static_cast<const uint8_t*>(memory) + offset * sizeof(uint32_t);
            const bool rgb = source->geometry.format == AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
            color = 0xff000000u | uint32_t(rgba[rgb ? 0 : 2]) << 16 | uint32_t(rgba[1]) << 8 | rgba[rgb ? 2 : 0];
            AHardwareBuffer_unlock(source->buffer, nullptr);
        }
        finish();
    }
    static int signaled(int, uint32_t events, void* data) {
        auto& sample = *static_cast<EdgeRead*>(data);
        wl_event_source_remove(sample.watch);
        sample.watch = nullptr;
        close(sample.fence);
        sample.fence = -1;
        if (events & WL_EVENT_READABLE) {
            try {
                std::thread([job = sample.shared_from_this()] { job->read(); }).detach();
                return 0;
            } catch (const std::system_error&) {}
        }
        sample.finish();
        return 0;
    }
};
struct Release {
    std::shared_ptr<ReleaseSignal> signal;
    std::atomic<int> fence{-2};
    ~Release() { if (fence >= 0) close(fence); }
    static void ready(void* context, int fd) {
        std::unique_ptr<std::shared_ptr<Release>> handle(static_cast<std::shared_ptr<Release>*>(context));
        (*handle)->fence.store(fd, std::memory_order_release);
        (*handle)->signal->wake();
    }
    bool done() const {
        int fd = fence.load(std::memory_order_acquire);
        if (fd < 0) return fd == -1;
        pollfd test{fd, POLLIN, 0};
        return poll(&test, 1, 0) == 1 && (test.revents & (POLLIN | POLLERR | POLLHUP));
    }
};
struct Commit {
    wl_listener listener{};
    wl_resource* resource;
    wl_event_source* wait_source = nullptr;
    std::optional<size_t> vulkan_slot{};
    VulkanDmaBuf* vulkan = nullptr;
    int copy_fence = -1;
    wl_event_source* copy_source = nullptr;
    std::shared_ptr<Release> released = std::make_shared<Release>();
    std::shared_ptr<EdgeRead> edge;
    Commit(wl_resource* source, const std::shared_ptr<ReleaseSignal>& signal) : resource(source) {
        released->signal = signal;
        listener.notify = [](wl_listener* l, void*) {
            auto* self = reinterpret_cast<Commit*>(l);
            wl_list_remove(&self->listener.link);
            self->resource = nullptr;
        };
        wl_resource_add_destroy_listener(source, &listener);
    }
    ~Commit() {
        if (copy_source) wl_event_source_remove(copy_source);
        if (copy_fence >= 0) close(copy_fence);
        if (wait_source) wl_event_source_remove(wait_source);
        if (resource) wl_list_remove(&listener.link);
    }

    void release_buffer() {
        if (!resource) return;
        auto* client = wl_resource_get_client(resource);
        wl_buffer_send_release(resource);
        wl_list_remove(&listener.link);
        resource = nullptr;
        wl_client_flush(client);
    }

    void copy_complete() {
        vulkan->source_complete(*vulkan_slot);
        release_buffer();
        if (copy_source) {
            wl_event_source_remove(copy_source);
            copy_source = nullptr;
        }
        if (copy_fence >= 0) {
            close(copy_fence);
            copy_fence = -1;
        }
    }

    void watch_copy(wl_event_loop* loop, int fence) {
        if (fence < 0) {
            copy_complete();
            return;
        }
        copy_fence = fcntl(fence, F_DUPFD_CLOEXEC, 0);
        if (copy_fence < 0) return; // Retire with the output release if duplicating the fence fails.
        copy_source = wl_event_loop_add_fd(loop, copy_fence, WL_EVENT_READABLE, [](int, uint32_t, void* data) {
            static_cast<Commit*>(data)->copy_complete();
            return 0;
        }, this);
    }
};
const struct wl_buffer_interface buffer_methods = {destroy};

class Connection {
public:
    wl_event_source* source = nullptr;
    int fd;
    std::array<uint32_t, 3> request{};
    size_t received = 0;
    explicit Connection(int socket) : fd(socket) {}
    ~Connection() {
        if (source) wl_event_source_remove(source);
        close(fd);
    }
};
}

WaylandLayer::~WaylandLayer() { set(nullptr, 0, 0, false); }

void WaylandLayer::set(ANativeWindow* target, int w, int h, bool resize) {
    if (target == window && width == w && height == h && !resize) return;
    ++revision;
    width = w;
    height = h;
    if (control) {
        auto* change = ASurfaceTransaction_create();
        ASurfaceTransaction_reparent(change, control, nullptr);
        ASurfaceTransaction_apply(change);
        ASurfaceTransaction_delete(change);
        ASurfaceControl_release(control);
    }
    window = target;
    lastCrop = {};
    control = target ? ASurfaceControl_createFromWindow(target, "Workspace Wayland AHB") : nullptr;
}

struct WaylandAhb::Impl {
    using Inspect = const NativeAllocation*(*)(const AHardwareBuffer*);
    using Submit = void(*)(ASurfaceTransaction*, ASurfaceControl*, AHardwareBuffer*, int, void*, void(*)(void*, int));
    Inspect inspect = reinterpret_cast<Inspect>(dlsym(RTLD_DEFAULT, "AHardwareBuffer_getNativeHandle"));
    Submit submit = reinterpret_cast<Submit>(dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setBufferWithRelease"));
    wl_display* display;
    wl_event_loop* loop;
    std::shared_ptr<WaylandLayer> target = std::make_shared<WaylandLayer>();
    wl_global* protocol = nullptr;
    wl_global* fence_protocol = nullptr;
    std::unique_ptr<VulkanDmaBuf> vulkan;
    bool accept_implicit_linear = false;
    bool broker = false;
    int swapchain_buffers;
    wl_event_source* socket_source = nullptr;
    wl_event_source* release_timer = nullptr;
    wl_event_source* release_events = nullptr;
    std::shared_ptr<ReleaseSignal> released = std::make_shared<ReleaseSignal>();
    int server = -1, limit;
    bool export_fence;
    uid_t guest;
    std::vector<std::unique_ptr<Connection>> connections;
    std::vector<std::shared_ptr<Allocation>> pool;
    std::vector<std::unique_ptr<Commit>> queued;
    struct DeferredCopy {
        std::unique_ptr<Commit> commit;
        AHardwareBuffer* buffer;
        BufferCrop crop;
        std::weak_ptr<WaylandLayer> target;
        uint64_t targetRevision, sequence;
    };
    std::vector<DeferredCopy> deferred;
    uint64_t nextSequence = 0;

    struct Parameters : BufferFields { Impl* self; explicit Parameters(Impl* parent) : self(parent) {} };

    Impl(wl_display* owner, ANativeWindow* window, int w, int h, int count, bool acquire, uid_t guest_uid) :
        display(owner), loop(wl_display_get_event_loop(owner)), swapchain_buffers(count),
        limit(std::clamp(count * 4, 8, 32)), export_fence(acquire), guest(guest_uid) {
        target->set(window, w, h, false);
    }

    ~Impl() {
        if (fence_protocol) wl_global_destroy(fence_protocol);
        if (protocol) wl_global_destroy(protocol);
        if (release_timer) wl_event_source_remove(release_timer);
        if (release_events) wl_event_source_remove(release_events);
        if (socket_source) wl_event_source_remove(socket_source);
        if (server >= 0) close(server);

    }

    void post(WaylandLayer& target, std::unique_ptr<Commit> commit, AHardwareBuffer* buffer, int fence,
              const BufferCrop& crop, int64_t timeline, uint64_t sequence) {
        auto* change = ASurfaceTransaction_create();
        auto* layer = target.control;
        if (target.lastCrop != crop) {
            const ARect destination{0, 0, target.width, target.height};
            ASurfaceTransaction_setGeometry(change, layer, crop.rect, destination, crop.transform);
            ASurfaceTransaction_setBufferDataSpace(change, layer, ADATASPACE_SRGB);
            ASurfaceTransaction_setBufferTransparency(change, layer, target.opaque ?
                ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE : ASURFACE_TRANSACTION_TRANSPARENCY_TRANSLUCENT);
            ASurfaceTransaction_setVisibility(change, layer, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
            target.lastCrop = crop;
        }
        if (timeline) ASurfaceTransaction_setFrameTimeline(change, timeline);
        submit(change, layer, buffer, fence,
            new std::shared_ptr<Release>(commit->released), Release::ready);
        ASurfaceTransaction_apply(change);
        ASurfaceTransaction_delete(change);
        queued.push_back(std::move(commit));
        if (!release_events) wl_event_source_timer_update(release_timer, 2);
        target.lastPosted = sequence;
    }

    void post_completed_copies() {
        for (auto& copy : deferred) {
            const size_t slot = *copy.commit->vulkan_slot;
            const auto status = vulkan->copy_status(slot);
            if (status == VulkanDmaBuf::CopyStatus::Pending) continue;
            copy.commit->copy_complete();
            auto dest = copy.target.lock();
            if (status == VulkanDmaBuf::CopyStatus::Ready && dest && dest->control &&
                copy.targetRevision == dest->revision && copy.sequence > dest->lastPosted) {
                post(*dest, std::move(copy.commit), copy.buffer, -1, copy.crop, 0, copy.sequence);
            } else {
                vulkan->release(slot);
                copy.commit.reset();
            }
        }
        std::erase_if(deferred, [](const auto& copy) { return !copy.commit; });
    }

    static int read_fence(int fd) {
        dma_buf_export_sync_file fence{DMA_BUF_SYNC_READ, -1};
        return ioctl(fd, DMA_BUF_IOCTL_EXPORT_SYNC_FILE, &fence) == 0 ? fence.fd : -1;
    }

    std::shared_ptr<Allocation> allocate(uint32_t w, uint32_t h, uint32_t format) {
        if (w < 1 || h < 1 || w > 8192 || h > 8192 || (format != 1 && format != 5) ||
            pool.size() >= static_cast<size_t>(limit)) return {};
        auto result = std::make_shared<Allocation>();
        AHardwareBuffer_Desc mask{};
        mask.width = w;
        mask.height = h;
        mask.layers = 1;
        mask.format = format;
        mask.usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
            AHARDWAREBUFFER_USAGE_CPU_READ_RARELY;
        if (AHardwareBuffer_allocate(&mask, &result->buffer)) return {};
        const auto* handle = inspect(result->buffer);
        if (!handle || handle->descriptors < 1 || handle->descriptors > 16) return {};
        result->key = key_for(handle->data[0]);
        if (!result->key.inode) return {};
        AHardwareBuffer_describe(result->buffer, &result->geometry);
        return result;
    }

    void reply(Connection& socket) {
        const auto [w, h, format] = socket.request;
        auto result = allocate(w, h, format);
        if (!result) return;
        const auto* handle = inspect(result->buffer);
        uint32_t header[13] = {0x47423031, w, h, result->geometry.stride, format, 1};
        header[10] = handle->descriptors;
        iovec payload{header, sizeof(header)};
        alignas(cmsghdr) char descriptors[CMSG_SPACE(sizeof(int) * 16)]{};
        msghdr message{};
        message.msg_iov = &payload;
        message.msg_iovlen = 1;
        const size_t fd_length = static_cast<size_t>(handle->descriptors) * sizeof(int);
        message.msg_control = descriptors;
        message.msg_controllen = CMSG_SPACE(fd_length);
        auto* entry = CMSG_FIRSTHDR(&message);
        entry->cmsg_level = SOL_SOCKET;
        entry->cmsg_type = SCM_RIGHTS;
        entry->cmsg_len = CMSG_LEN(fd_length);
        memcpy(CMSG_DATA(entry), handle->data, fd_length);
        if (sendmsg(socket.fd, &message, MSG_NOSIGNAL) == sizeof(header))
            pool.push_back(std::move(result));
    }

    void accept() {
        int fd = accept4(server, nullptr, nullptr, SOCK_NONBLOCK | SOCK_CLOEXEC);
        if (fd < 0) return;
        ucred credentials{};
        socklen_t len = sizeof(credentials);
        if (connections.size() >= 16 || getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &credentials, &len) ||
            (credentials.uid != getuid() && credentials.uid != guest)) {
            close(fd);
            return;
        }
        auto socket = std::make_unique<Connection>(fd);
        socket->source = wl_event_loop_add_fd(loop, fd, WL_EVENT_READABLE, [](int fd, uint32_t mask, void* ptr) {
            auto* self = static_cast<Impl*>(ptr);
            auto it = std::find_if(self->connections.begin(), self->connections.end(),
                [fd](const auto& candidate) { return candidate->fd == fd; });
            if (it == self->connections.end()) return 0;
            auto& c = **it;
            size_t need = sizeof(c.request) - c.received;
            ssize_t read = recv(fd, reinterpret_cast<char*>(c.request.data()) + c.received, need, 0);
            if (read > 0) {
                c.received += read;
                if (c.received == sizeof(c.request)) self->reply(c);
                else if (!(mask & WL_EVENT_HANGUP)) return 0;
            } else if (read < 0 && (errno == EAGAIN || errno == EINTR) && !(mask & WL_EVENT_HANGUP)) return 0;
            self->connections.erase(it);
            return 0;
        }, this);
        if (socket->source) connections.push_back(std::move(socket));
    }

    static wl_resource* import(wl_client* client, wl_resource* parameters, uint32_t id,
        int w, int h, uint32_t format, uint32_t flags) {
        auto* params = static_cast<Parameters*>(wl_resource_get_user_data(parameters));
        if (params->used) {
            wl_resource_post_error(parameters, ZWP_LINUX_BUFFER_PARAMS_V1_ERROR_ALREADY_USED, "Parameters already used");
            return nullptr;
        }
        params->used = true;
        if (params->fd < 0 || params->offset || flags || w <= 0 || h <= 0 ||
            (params->modifier != implicit_modifier && params->modifier != 0)) return nullptr;
        const bool rgba = format == abgr || format == xbgr;
        if (!rgba && format != argb && format != xrgb) return nullptr;
        const auto key = key_for(params->fd);
        auto& pool = params->self->pool;
        auto candidate = std::find_if(pool.begin(), pool.end(), [&](const auto& element) {
            return element->key == key;
        });
        std::shared_ptr<Allocation> allocation;
        std::shared_ptr<VulkanDmaBuf::Image> imported;
        if (candidate != pool.end()) {
            allocation = *candidate;
            const auto& desc = allocation->geometry;
            if (static_cast<uint32_t>(w) != desc.width || static_cast<uint32_t>(h) != desc.height ||
                params->stride != desc.stride * 4 || (desc.format == 1) != rgba) return nullptr;
        } else if (params->self->vulkan && (params->modifier == 0 || params->self->accept_implicit_linear)) {
            imported = params->self->vulkan->import(params->fd, w, h, params->stride, rgba);
        }
        if (!allocation && !imported) return nullptr;
        auto* r = wl_resource_create(client, &wl_buffer_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return nullptr; }
        wl_resource_set_implementation(r, &buffer_methods,
            new GuestBuffer{std::move(allocation), std::move(imported), static_cast<uint32_t>(w),
                static_cast<uint32_t>(h), params->fd},
            [](wl_resource* resource) { delete static_cast<GuestBuffer*>(wl_resource_get_user_data(resource)); });
        if (candidate != pool.end()) pool.erase(candidate);
        params->fd = -1;
        return r;
    }

    bool protocol_start() {
        static const struct zwp_linux_buffer_params_v1_interface param_methods = {
            destroy,
            [](wl_client*, wl_resource* r, int32_t fd, uint32_t index, uint32_t offset, uint32_t stride,
                uint32_t high, uint32_t low) {
                auto* params = static_cast<Parameters*>(wl_resource_get_user_data(r));
                if (index != 0 || params->fd >= 0 || params->used) { close(fd); return; }
                params->fd = fd;
                params->offset = offset;
                params->stride = stride;
                params->modifier = (static_cast<uint64_t>(high) << 32) | low;
            },
            [](wl_client* c, wl_resource* r, int w, int h, uint32_t format, uint32_t flags) {
                if (auto* buffer = import(c, r, 0, w, h, format, flags)) zwp_linux_buffer_params_v1_send_created(r, buffer);
                else zwp_linux_buffer_params_v1_send_failed(r);
            },
            [](wl_client* c, wl_resource* r, uint32_t id, int w, int h, uint32_t format, uint32_t flags) {
                if (!import(c, r, id, w, h, format, flags))
                    wl_resource_post_error(r, ZWP_LINUX_BUFFER_PARAMS_V1_ERROR_INVALID_WL_BUFFER, "Unsupported DMA-BUF format, layout or import");
            }
        };
        static const struct zwp_linux_dmabuf_v1_interface methods = {
            destroy,
            [](wl_client* client, wl_resource* parent, uint32_t id) {
                auto* r = wl_resource_create(client, &zwp_linux_buffer_params_v1_interface, wl_resource_get_version(parent), id);
                if (!r) { wl_client_post_no_memory(client); return; }
                auto* self = static_cast<Impl*>(wl_resource_get_user_data(parent));
                wl_resource_set_implementation(r, &param_methods, new Parameters(self),
                    [](wl_resource* resource) { delete static_cast<Parameters*>(wl_resource_get_user_data(resource)); });
            }, nullptr, nullptr
        };
        protocol = wl_global_create(display, &zwp_linux_dmabuf_v1_interface, 3, this,
            [](wl_client* client, void* data, uint32_t version, uint32_t id) {
                auto* r = wl_resource_create(client, &zwp_linux_dmabuf_v1_interface, version, id);
                if (!r) { wl_client_post_no_memory(client); return; }
                wl_resource_set_implementation(r, &methods, data, nullptr);
                auto& self = *static_cast<Impl*>(data);
                for (uint32_t format : {argb, xrgb, abgr, xbgr}) {
                    const bool linear = self.vulkan && self.vulkan->supports(format == abgr || format == xbgr);
                    if (version >= 3) {
                        if (linear) zwp_linux_dmabuf_v1_send_modifier(r, format, 0, 0);
                        if (self.broker || (linear && self.accept_implicit_linear))
                            zwp_linux_dmabuf_v1_send_modifier(r, format, implicit_modifier >> 32,
                                static_cast<uint32_t>(implicit_modifier));
                    } else if (linear || self.broker) zwp_linux_dmabuf_v1_send_format(r, format);
                }
            });
        if (protocol && broker && export_fence) {
            // The existing Mesa ICD discovers this marker by its wire name.
            static const wl_interface sync_marker{"piperella_dmabuf_acquire_v1", 1, 0, nullptr, 0, nullptr};
            auto sample = allocate(16, 16, 1);
            int test = sample ? read_fence(inspect(sample->buffer)->data[0]) : -1;
            if (test >= 0) {
                close(test);
                fence_protocol = wl_global_create(display, &sync_marker, 1, this,
                    [](wl_client* client, void*, uint32_t version, uint32_t id) {
                        auto* r = wl_resource_create(client, &sync_marker, version, id);
                        if (!r) wl_client_post_no_memory(client);
                    });
            }
        }
        return protocol != nullptr;
    }
};

WaylandAhb::WaylandAhb(wl_display* display, ANativeWindow* window, int width, int height, int image_limit, bool acquire, uid_t guest)
    : impl(std::make_unique<Impl>(display, window, width, height, image_limit, acquire, guest)) {}
WaylandAhb::~WaylandAhb() = default;

void WaylandAhb::setTarget(ANativeWindow* window, int width, int height, bool resize) {
    // Release the last presented buffer before the guest recreates its swapchain.
    impl->target->set(window, width, height, resize);
}

bool WaylandAhb::start(const std::string& path, bool vulkan, bool implicit_linear) {
    auto& self = *impl;
    if (!self.inspect || !self.submit) return false;
    if (vulkan) {
        auto bridge = std::make_unique<VulkanDmaBuf>(self.swapchain_buffers, self.export_fence);
        if (bridge->supports(true) || bridge->supports(false)) {
            self.vulkan = std::move(bridge);
            self.accept_implicit_linear = implicit_linear;
            __android_log_print(ANDROID_LOG_INFO, "WorkspaceWayland", "Vulkan DMA-BUF import enabled");
        } else {
            __android_log_print(ANDROID_LOG_WARN, "WorkspaceWayland", "Vulkan DMA-BUF import is unavailable");
        }
    }
    if (!path.empty()) {
        sockaddr_un address{};
        if (path.size() >= sizeof(address.sun_path)) return false;
        address.sun_family = AF_UNIX;
        memcpy(address.sun_path, path.c_str(), path.size() + 1);
        self.server = socket(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
        if (self.server < 0 || bind(self.server, reinterpret_cast<sockaddr*>(&address),
            offsetof(sockaddr_un, sun_path) + path.size() + 1) || chmod(path.c_str(), 0666) || listen(self.server, 16))
            return false;
        self.socket_source = wl_event_loop_add_fd(self.loop, self.server, WL_EVENT_READABLE, [](int, uint32_t, void* data) {
            static_cast<Impl*>(data)->accept(); return 0;
        }, &self);
        if (!self.socket_source) return false;
        self.broker = true;
    }
    if (!self.broker && !self.vulkan) return false;
    self.release_timer = wl_event_loop_add_timer(self.loop, [](void* data) {
        static_cast<WaylandAhb*>(data)->retire(); return 0;
    }, this);
    if (self.released->fd >= 0) {
        self.release_events = wl_event_loop_add_fd(self.loop, self.released->fd, WL_EVENT_READABLE,
            [](int fd, uint32_t, void* data) {
                uint64_t count;
                (void)read(fd, &count, sizeof(count));
                static_cast<WaylandAhb*>(data)->retire();
                return 0;
            }, this);
    }
    return self.release_timer && self.protocol_start();
}

std::pair<int, int> WaylandAhb::bufferSize(wl_resource* resource) {
    if (!wl_resource_instance_of(resource, &wl_buffer_interface, &buffer_methods)) return {};
    const auto* buffer = static_cast<GuestBuffer*>(wl_resource_get_user_data(resource));
    return {buffer->width, buffer->height};
}

AhbPresentation WaylandAhb::present(wl_resource* resource, int64_t timeline, const BufferCrop& crop,
                                    const std::shared_ptr<WaylandLayer>& layer, int edgeWindow) {
    auto& self = *impl;
    const auto& dest = layer ? layer : self.target;
    if (!dest->control || !wl_resource_instance_of(resource, &wl_buffer_interface, &buffer_methods))
        return AhbPresentation::Rejected;
    auto* guest = static_cast<GuestBuffer*>(wl_resource_get_user_data(resource));
    auto commit = std::make_unique<Commit>(resource, self.released);
    AHardwareBuffer* buffer;
    int fence = -1;
    auto result = AhbPresentation::Direct;
    if (guest->allocation) {
        buffer = guest->allocation->buffer;
        if (self.fence_protocol) {
            fence = Impl::read_fence(guest->fd);
            if (fence < 0) return AhbPresentation::Rejected;
        }
        if (edgeWindow && (guest->allocation->geometry.usage & AHARDWAREBUFFER_USAGE_CPU_READ_MASK)) {
            const int ready = fence >= 0 ? fcntl(fence, F_DUPFD_CLOEXEC, 0) : Impl::read_fence(guest->fd);
            if (ready >= 0) {
                auto edge = std::make_shared<EdgeRead>(guest->allocation, self.released, crop.topEdgePixel(), edgeWindow, ready);
                edge->watch = wl_event_loop_add_fd(self.loop, ready, WL_EVENT_READABLE, EdgeRead::signaled, edge.get());
                if (edge->watch) commit->edge = std::move(edge);
            }
        }
    } else {
        auto frame = self.vulkan->copy(guest->imported, guest->fd);
        if (!frame) return AhbPresentation::Rejected;
        buffer = frame->buffer;
        fence = frame->acquire_fence;
        commit->vulkan_slot = frame->slot;
        commit->vulkan = self.vulkan.get();
        if (frame->pending) {
            self.deferred.push_back({std::move(commit), buffer, crop,
                dest, dest->revision, ++self.nextSequence});
            wl_event_source_timer_update(self.release_timer, 2);
            return AhbPresentation::VulkanCopy;
        }
        commit->watch_copy(self.loop, fence);
        result = AhbPresentation::VulkanCopy;
    }
    self.post(*dest, std::move(commit), buffer, fence, crop, timeline, ++self.nextSequence);
    return result;
}

void WaylandAhb::retire() {
    auto& self = *impl;
    self.post_completed_copies();
    bool retry = !self.release_events;
    std::erase_if(self.queued, [&](const auto& commit) {
        if (commit->edge && commit->edge->done.load(std::memory_order_acquire)) {
            if (onEdgeColor && commit->edge->color) onEdgeColor(commit->edge->window, commit->edge->color);
            commit->edge.reset();
        }
        if (!commit->released->done()) {
            int fd = commit->released->fence.load(std::memory_order_acquire);
            if (self.release_events && fd >= 0 && !commit->wait_source) {
                commit->wait_source = wl_event_loop_add_fd(self.loop, fd, WL_EVENT_READABLE,
                    [](int, uint32_t, void* data) {
                        static_cast<WaylandAhb*>(data)->retire();
                        return 0;
                    }, this);
                retry |= !commit->wait_source;
            }
            return false;
        }
        if (commit->edge && commit->edge->watch) commit->edge.reset();
        if (commit->edge) {
            if (commit->wait_source) {
                wl_event_source_remove(commit->wait_source);
                commit->wait_source = nullptr;
            }
            return false;
        }
        if (commit->vulkan_slot) self.vulkan->release(*commit->vulkan_slot);
        commit->release_buffer();
        return true;
    });
    if (!self.deferred.empty() || (retry && !self.queued.empty())) wl_event_source_timer_update(self.release_timer, 2);
}
