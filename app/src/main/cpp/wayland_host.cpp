// SPDX-License-Identifier: GPL-2.0-or-later
#include <android/native_window_jni.h>
#include <android/log.h>
#include <jni.h>
#include <wayland-server.h>
#include "xdg-shell-server.h"
#include "text-input-v3-server.h"
#include "wayland_ahb.h"
#include "wayland_memory.h"
#include "frame_telemetry.h"
#include <sys/eventfd.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <array>
#include <chrono>
#include <cstring>
#include <deque>
#include <future>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <vector>
#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace {
using Clock = std::chrono::steady_clock;
enum GraphicsOption { AndroidTimeline = 1, FastShm = 2, VulkanDmaBufOutput = 4, ImplicitLinearDmaBuf = 8 };
void destroy(wl_client*, wl_resource* resource) { wl_resource_destroy(resource); }
void no_request(wl_client*, wl_resource*) {}
void no_region(wl_client*, wl_resource*, int32_t, int32_t, int32_t, int32_t) {}
void no_string(wl_client*, wl_resource*, const char*) {}
void no_size(wl_client*, wl_resource*, int32_t, int32_t) {}
void no_surface(wl_client*, wl_resource*, wl_resource*) {}
void no_serial(wl_client*, wl_resource*, uint32_t) {}

uint32_t timestamp(Clock::time_point now = Clock::now()) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(now.time_since_epoch()).count();
}

struct Input {
    enum Type { Stop, Key, Pointer, Button, Touch, Axis, Cancel, AxisStop, Text, Output, Telemetry, Vsync } type;
    int action;
    int code;
    double x;
    double y;
    std::string text{};
    std::shared_ptr<ANativeWindow> window{};
    std::shared_ptr<std::promise<void>> detached{};
    int64_t sequence = 0, frame_time = 0, vsync_id = 0, deadline = 0;
};

void copy_rgbx(uint32_t* target, const uint32_t* row, int count) {
    for (int x = 0; x < count; ++x) {
        uint32_t rgb = row[x];
        target[x] = ((rgb & 0xffu) << 16) | ((rgb & 0xff0000u) >> 16) | (rgb & 0xff00u) | 0xff000000u;
    }
}

void copy_rgbx_vector(uint32_t* target, const uint32_t* row, int count) {
    int x = 0;
#if defined(__ARM_NEON)
    const auto alpha = vdupq_n_u8(255);
    for (; x + 16 <= count; x += 16) {
        auto channels = vld4q_u8(reinterpret_cast<const uint8_t*>(row + x));
        std::swap(channels.val[0], channels.val[2]);
        channels.val[3] = alpha;
        vst4q_u8(reinterpret_cast<uint8_t*>(target + x), channels);
    }
#elif defined(__SSE2__)
    const auto blue = _mm_set1_epi32(0xff);
    const auto red = _mm_set1_epi32(0xff0000);
    const auto green = _mm_set1_epi32(0xff00);
    const auto alpha = _mm_set1_epi32(static_cast<int>(0xff000000u));
    for (; x + 4 <= count; x += 4) {
        auto pixels = _mm_loadu_si128(reinterpret_cast<const __m128i*>(row + x));
        auto swapped = _mm_or_si128(_mm_slli_epi32(_mm_and_si128(pixels, blue), 16),
            _mm_srli_epi32(_mm_and_si128(pixels, red), 16));
        _mm_storeu_si128(reinterpret_cast<__m128i*>(target + x),
            _mm_or_si128(swapped, _mm_or_si128(_mm_and_si128(pixels, green), alpha)));
    }
#endif
    copy_rgbx(target + x, row + x, count - x);
}

struct WindowTarget {
    std::shared_ptr<ANativeWindow> window;
    using Copy = decltype(&copy_rgbx);
    bool vectorized = false;
    void set(std::shared_ptr<ANativeWindow> source, int width, int height, int hz) {
        window = std::move(source);
        if (window) {
            ANativeWindow_setFrameRate(window.get(), static_cast<float>(hz), ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
            ANativeWindow_setBuffersGeometry(window.get(), width, height, WINDOW_FORMAT_RGBX_8888);
        }
    }
    bool present(wl_shm_buffer* source) {
        return vectorized ? present_with<copy_rgbx_vector>(source) : present_with<copy_rgbx>(source);
    }
private:
    template <Copy copy> bool present_with(wl_shm_buffer* source) {
        if (!window) return false;
        ANativeWindow_Buffer output{};
        if (ANativeWindow_lock(window.get(), &output, nullptr)) return false;
        const int width = wl_shm_buffer_get_width(source), height = wl_shm_buffer_get_height(source);
        const int stride = wl_shm_buffer_get_stride(source);
        wl_shm_buffer_begin_access(source);
        auto* from = static_cast<const uint8_t*>(wl_shm_buffer_get_data(source));
        for (int y = 0; y < output.height; ++y) {
            auto* target = static_cast<uint32_t*>(output.bits) + static_cast<size_t>(y) * output.stride;
            if (y >= height) {
                std::fill_n(target, output.width, 0xff000000u);
                continue;
            }
            auto* row = reinterpret_cast<const uint32_t*>(from + static_cast<size_t>(stride) * y);
            int copied = std::min(width, output.width);
            copy(target, row, copied);
            std::fill(target + copied, target + output.width, 0xff000000u);
        }
        wl_shm_buffer_end_access(source);
        return ANativeWindow_unlockAndPost(window.get()) == 0;
    }
};

class Host;
struct TextInput {
    Host* host;
    wl_resource* resource;
    uint32_t commits = 0;
    int pending = -1;
    bool enabled = false;
};
struct BufferRef {
    wl_listener watch{};
    wl_resource* resource = nullptr;
    BufferRef() {
        watch.notify = [](wl_listener* listener, void*) {
            auto* self = reinterpret_cast<BufferRef*>(listener);
            wl_list_remove(&self->watch.link);
            self->resource = nullptr;
        };
    }
    ~BufferRef() { set(nullptr); }
    void set(wl_resource* next) {
        if (resource) wl_list_remove(&watch.link);
        resource = next;
        if (resource) wl_resource_add_destroy_listener(resource, &watch);
    }
    void release() {
        if (resource) wl_buffer_send_release(resource);
        set(nullptr);
    }
};

struct Surface {
    Host* host;
    wl_resource* resource;
    wl_resource* shell = nullptr;
    wl_resource* toplevel = nullptr;
    wl_resource* subsurface = nullptr;
    BufferRef parent;
    BufferRef pending, ready;
    bool attached = false;
    uint32_t configure = 0;
    bool acknowledged = false;
    wl_list pending_callbacks{}, active_callbacks{};
    Surface(Host* owner, wl_resource* r) : host(owner), resource(r) {
        wl_list_init(&pending_callbacks);
        wl_list_init(&active_callbacks);
    }
    ~Surface();
};

struct FrameCallback {
    wl_list link{};
    wl_resource* resource;
};

struct SeatDevice {
    Host* host;
    wl_resource* resource;
    Input::Type kind;
};

class Host {
public:
    wl_display* display = wl_display_create();
    wl_event_loop* loop = display ? wl_display_get_event_loop(display) : nullptr;
    WindowTarget target;
    int width, height;
    int target_width = 0, target_height = 0;
    bool headless = false;
    const int hz;
    const bool fullscreen;
    const std::string keymap;
    const int signal = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    wl_event_source* input_source = nullptr;
    wl_event_source* frame_source = nullptr;
    wl_event_source* stats_source = nullptr;
    wl_event_source* telemetry_source = nullptr;
    std::mutex mutex;
    std::deque<Input> events;
    std::vector<SeatDevice*> seats;
    std::vector<wl_resource*> outputs;
    std::vector<TextInput*> editors;
    std::atomic_bool accepts_text = false;
    Surface* shown = nullptr;
    std::set<uint32_t> keys;
    std::set<int> touches;
    double cursor_x = 0, cursor_y = 0;
    bool caps = false, pointer_inside = false;
    bool button_down = false;
    Clock::time_point next_frame{}, next_vsync_due{};
    bool frame_scheduled = false;
    size_t submitted = 0, interval_shm = 0, interval_ahb = 0, interval_dmabuf = 0, interval_skipped = 0;
    JNIEnv* callback_env = nullptr;
    jobject callback_view = nullptr;
    jmethodID first_frame = nullptr;
    jmethodID frame_stats = nullptr;
    jmethodID request_vsync = nullptr;
    int64_t frame_sequence = 0;
    double interval_milliseconds = 0;
    Clock::time_point last_stats = Clock::now();
    const int stats_seconds;
    std::unique_ptr<FrameTelemetry> telemetry;
    std::unique_ptr<WaylandAhb> ahb;
    std::unique_ptr<WaylandMemory> memory;

    Host(int w, int h, int refresh, int cap, bool full, std::string map, int stats) :
        width(w), height(h), hz(refresh), fullscreen(full), keymap(std::move(map)),
        cursor_x(w / 2.0), cursor_y(h / 2.0), stats_seconds(stats),
        frame_interval(std::chrono::nanoseconds(1000000000LL / (cap > 0 ? cap : refresh))) {}
    ~Host() {
        if (display) wl_display_destroy_clients(display);
        ahb.reset();
        memory.reset();
        if (input_source) wl_event_source_remove(input_source);
        if (frame_source) wl_event_source_remove(frame_source);
        if (stats_source) wl_event_source_remove(stats_source);
        if (telemetry_source) wl_event_source_remove(telemetry_source);
        if (display) wl_display_destroy(display);
        if (signal >= 0) close(signal);
    }

    bool start(int listener);
    void configure(Surface& surface);
    void commit(Surface& surface);
    void forget(Surface& surface);
    void frame(int64_t timeline = 0);
    void stats();
    void set_telemetry(bool enabled, bool track_low);
    void publish_telemetry();
    void input(Input input);
    void change_output(Input& output);
    void send_mode(wl_resource* resource);
    void enqueue(Input input) {
        std::lock_guard lock(mutex);
        if (!events.empty() && input.type == Input::Pointer && events.back().type == Input::Pointer)
            events.back() = input;
        else events.push_back(input);
        uint64_t notify = 1;
        (void)write(signal, &notify, sizeof(notify));
    }
    void drain() {
        uint64_t notify;
        (void)read(signal, &notify, sizeof(notify));
        std::deque<Input> batch;
        { std::lock_guard lock(mutex); batch.swap(events); }
        for (auto& event : batch) input(std::move(event));
    }
    bool owns(wl_resource* r) const {
        return shown && wl_resource_get_client(shown->resource) == wl_resource_get_client(r);
    }
    void enter(SeatDevice& device);
    void refresh_text() {
        accepts_text = std::any_of(editors.begin(), editors.end(), [this](const TextInput* editor) {
            return editor->enabled && owns(editor->resource);
        });
    }
    void modifiers(wl_resource* resource, uint32_t serial);
    uint32_t serial() { return wl_display_next_serial(display); }
    void create_device(wl_client* client, wl_resource* seat, uint32_t id,
        const wl_interface& interface, const void* methods, Input::Type kind);
    void schedule() {
        if (frame_scheduled) return;
        if (request_vsync && target.window) {
            frame_scheduled = wl_event_source_timer_update(frame_source, 100) == 0;
            if (frame_scheduled) {
                callback_env->CallVoidMethod(callback_view, request_vsync, static_cast<jlong>(++frame_sequence));
                return;
            }
        }
        // Mailbox clients can commit faster than the timer resolution. Keep the first deadline.
        auto remaining = std::chrono::ceil<std::chrono::milliseconds>(next_frame - Clock::now()).count();
        frame_scheduled = wl_event_source_timer_update(frame_source, std::max<int64_t>(1, remaining)) == 0;
    }
private:
    std::chrono::nanoseconds frame_interval;
};

void drop_callback(wl_resource* r) {
    auto* callback = static_cast<FrameCallback*>(wl_resource_get_user_data(r));
    wl_list_remove(&callback->link);
    delete callback;
}
void finish_callbacks(wl_list& list, bool send) {
    while (!wl_list_empty(&list)) {
        FrameCallback* callback = wl_container_of(list.next, callback, link);
        if (send) wl_callback_send_done(callback->resource, timestamp());
        wl_resource_destroy(callback->resource);
    }
}
Surface::~Surface() {
    host->forget(*this);
    finish_callbacks(pending_callbacks, false);
    finish_callbacks(active_callbacks, false);
    if (shell) wl_resource_set_user_data(shell, nullptr);
    if (toplevel) wl_resource_set_user_data(toplevel, nullptr);
    if (subsurface) wl_resource_set_user_data(subsurface, nullptr);
}
Surface* surface_of(wl_resource* resource) {
    return static_cast<Surface*>(wl_resource_get_user_data(resource));
}

const struct wl_surface_interface surface_methods = {
    .destroy = destroy,
    .attach = [](wl_client*, wl_resource* r, wl_resource* buffer, int32_t, int32_t) {
        auto* surface = surface_of(r);
        surface->attached = true;
        surface->pending.set(buffer);
    },
    .damage = no_region,
    .frame = [](wl_client* client, wl_resource* r, uint32_t id) {
        auto* callback = wl_resource_create(client, &wl_callback_interface, 1, id);
        if (!callback) { wl_client_post_no_memory(client); return; }
        auto* data = new FrameCallback{{}, callback};
        wl_list_insert(surface_of(r)->pending_callbacks.prev, &data->link);
        wl_resource_set_implementation(callback, nullptr, data, drop_callback);
    },
    .set_opaque_region = no_surface,
    .set_input_region = no_surface,
    .commit = [](wl_client*, wl_resource* r) {
        auto* surface = surface_of(r);
        surface->host->commit(*surface);
    },
    .set_buffer_transform = [](wl_client*, wl_resource*, int32_t) {},
    .set_buffer_scale = [](wl_client*, wl_resource*, int32_t) {},
    .damage_buffer = no_region,
    .offset = no_size,
    .get_release = nullptr,
};

const struct wl_region_interface region_methods = {destroy, no_region, no_region};
const struct wl_compositor_interface compositor_methods = {
    [](wl_client* client, wl_resource* parent, uint32_t id) {
        auto* resource = wl_resource_create(client, &wl_surface_interface, wl_resource_get_version(parent), id);
        if (!resource) { wl_client_post_no_memory(client); return; }
        auto* host = static_cast<Host*>(wl_resource_get_user_data(parent));
        wl_resource_set_implementation(resource, &surface_methods, new Surface(host, resource),
            [](wl_resource* r) { delete surface_of(r); });
    },
    [](wl_client* client, wl_resource*, uint32_t id) {
        auto* resource = wl_resource_create(client, &wl_region_interface, 1, id);
        if (!resource) { wl_client_post_no_memory(client); return; }
        wl_resource_set_implementation(resource, &region_methods, nullptr, nullptr);
    },
    destroy
};

const struct wl_subsurface_interface subsurface_methods = {
    destroy, no_size, no_surface, no_surface, no_request, no_request
};

const struct wl_subcompositor_interface subcompositor_methods = {
    destroy,
    [](wl_client* client, wl_resource* resource, uint32_t id, wl_resource* child, wl_resource* parent) {
        auto* surface = surface_of(child);
        bool cycle = false;
        for (auto* entry = parent; entry && !cycle; entry = surface_of(entry)->parent.resource)
            cycle = entry == child;
        if (!surface || surface->shell || surface->subsurface || cycle) {
            wl_resource_post_error(resource, WL_SUBCOMPOSITOR_ERROR_BAD_SURFACE, "Invalid subsurface role");
            return;
        }
        auto* role = wl_resource_create(client, &wl_subsurface_interface, 1, id);
        if (!role) { wl_client_post_no_memory(client); return; }
        surface->parent.set(parent);
        surface->subsurface = role;
        wl_resource_set_implementation(role, &subsurface_methods, surface, [](wl_resource* r) {
            if (auto* surface = surface_of(r)) {
                surface->subsurface = nullptr;
                surface->parent.set(nullptr);
            }
        });
    }
};

void adjust_fullscreen(wl_client*, wl_resource* r, wl_resource*) {
    if (auto* surface = surface_of(r); surface && surface->configure)
        surface->host->configure(*surface);
}
void adjust_toplevel(wl_client* client, wl_resource* r) { adjust_fullscreen(client, r, nullptr); }
const struct xdg_toplevel_interface toplevel_methods = {
    destroy, no_surface, no_string, no_string,
    [](wl_client*, wl_resource*, wl_resource*, uint32_t, int32_t, int32_t) {},
    [](wl_client*, wl_resource*, wl_resource*, uint32_t) {},
    [](wl_client*, wl_resource*, wl_resource*, uint32_t, uint32_t) {},
    no_size, no_size, adjust_toplevel, adjust_toplevel, adjust_fullscreen, adjust_toplevel, no_request
};

const struct xdg_surface_interface shell_methods = {
    destroy,
    [](wl_client* client, wl_resource* parent, uint32_t id) {
        auto* surface = surface_of(parent);
        if (!surface || surface->toplevel) {
            wl_resource_post_error(parent, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, "Surface already has a role");
            return;
        }
        auto* r = wl_resource_create(client, &xdg_toplevel_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        surface->toplevel = r;
        wl_resource_set_implementation(r, &toplevel_methods, surface, [](wl_resource* resource) {
            if (auto* s = surface_of(resource)) s->toplevel = nullptr;
        });
    },
    [](wl_client*, wl_resource* parent, uint32_t, wl_resource*, wl_resource*) {
        wl_resource_post_error(parent, XDG_SURFACE_ERROR_NOT_CONSTRUCTED, "Use the guest compositor for popup windows");
    },
    no_region,
    [](wl_client*, wl_resource* r, uint32_t serial) {
        if (auto* surface = surface_of(r); surface && surface->configure == serial) surface->acknowledged = true;
    }
};

const struct xdg_wm_base_interface wm_methods = {
    destroy,
    [](wl_client*, wl_resource* r, uint32_t) { wl_resource_post_error(r, XDG_WM_BASE_ERROR_INVALID_POSITIONER, "Popups unavailable"); },
    [](wl_client* client, wl_resource* parent, uint32_t id, wl_resource* target) {
        auto* s = surface_of(target);
        if (!s || s->shell || s->subsurface) {
            wl_resource_post_error(parent, XDG_WM_BASE_ERROR_ROLE, "Surface already has a shell");
            return;
        }
        auto* r = wl_resource_create(client, &xdg_surface_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        s->shell = r;
        wl_resource_set_implementation(r, &shell_methods, s, [](wl_resource* resource) {
            if (auto* surface = surface_of(resource)) surface->shell = nullptr;
        });
    },
    no_serial
};

const struct wl_pointer_interface pointer_methods = {
    [](wl_client*, wl_resource*, uint32_t, wl_resource*, int32_t, int32_t) {}, destroy
};
const struct wl_keyboard_interface keyboard_methods = {destroy};
const struct wl_touch_interface touch_methods = {destroy};
const struct wl_output_interface output_methods = {destroy};

TextInput* editor_of(wl_resource* resource) {
    return static_cast<TextInput*>(wl_resource_get_user_data(resource));
}

const struct zwp_text_input_v3_interface text_methods = {
    destroy,
    [](wl_client*, wl_resource* r) { editor_of(r)->pending = 1; },
    [](wl_client*, wl_resource* r) { editor_of(r)->pending = 0; },
    [](wl_client*, wl_resource*, const char*, int32_t, int32_t) {},
    no_serial,
    [](wl_client*, wl_resource*, uint32_t, uint32_t) {},
    no_region,
    [](wl_client*, wl_resource* r) {
        auto* editor = editor_of(r);
        ++editor->commits;
        if (editor->pending >= 0) {
            editor->enabled = editor->pending && editor->host->owns(r);
            editor->pending = -1;
            editor->host->refresh_text();
        }
    }
};

const struct zwp_text_input_manager_v3_interface text_manager_methods = {
    destroy,
    [](wl_client* client, wl_resource* parent, uint32_t id, wl_resource*) {
        auto* host = static_cast<Host*>(wl_resource_get_user_data(parent));
        auto* r = wl_resource_create(client, &zwp_text_input_v3_interface, 1, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        auto* editor = new TextInput{host, r};
        host->editors.push_back(editor);
        wl_resource_set_implementation(r, &text_methods, editor, [](wl_resource* resource) {
            auto* editor = editor_of(resource);
            std::erase(editor->host->editors, editor);
            editor->host->refresh_text();
            delete editor;
        });
        if (host->owns(r)) zwp_text_input_v3_send_enter(r, host->shown->resource);
    }
};

const struct wl_seat_interface seat_methods = {
    [](wl_client* c, wl_resource* r, uint32_t id) {
        static_cast<Host*>(wl_resource_get_user_data(r))->create_device(c, r, id, wl_pointer_interface, &pointer_methods, Input::Pointer);
    },
    [](wl_client* c, wl_resource* r, uint32_t id) {
        static_cast<Host*>(wl_resource_get_user_data(r))->create_device(c, r, id, wl_keyboard_interface, &keyboard_methods, Input::Key);
    },
    [](wl_client* c, wl_resource* r, uint32_t id) {
        static_cast<Host*>(wl_resource_get_user_data(r))->create_device(c, r, id, wl_touch_interface, &touch_methods, Input::Touch);
    },
    destroy
};

void Host::create_device(wl_client* client, wl_resource* seat, uint32_t id,
    const wl_interface& interface, const void* methods, Input::Type kind) {
    auto* resource = wl_resource_create(client, &interface, wl_resource_get_version(seat), id);
    if (!resource) { wl_client_post_no_memory(client); return; }
    auto* device = new SeatDevice{this, resource, kind};
    seats.push_back(device);
    wl_resource_set_implementation(resource, methods, device, [](wl_resource* r) {
        auto* device = static_cast<SeatDevice*>(wl_resource_get_user_data(r));
        std::erase(device->host->seats, device);
        delete device;
    });
    if (kind == Input::Key && !keymap.empty()) {
        int fd = memfd_create("workspace-keymap", MFD_CLOEXEC);
        if (fd < 0) { wl_client_post_no_memory(client); return; }
        const size_t length = keymap.size() + 1;
        if (write(fd, keymap.c_str(), length) != static_cast<ssize_t>(length)) {
            close(fd);
            wl_client_post_no_memory(client);
            return;
        }
        wl_keyboard_send_keymap(resource, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, fd, length);
        close(fd);
        if (wl_resource_get_version(resource) >= WL_KEYBOARD_REPEAT_INFO_SINCE_VERSION)
            wl_keyboard_send_repeat_info(resource, 35, 450);
    }
    if (owns(resource)) enter(*device);
}

void Host::modifiers(wl_resource* r, uint32_t tick) {
    uint32_t mask = 0;
    if (keys.contains(42) || keys.contains(54)) mask |= 1; // Shift
    if (keys.contains(29) || keys.contains(97)) mask |= 4; // Control
    if (keys.contains(56) || keys.contains(100)) mask |= 8; // Mod1
    if (keys.contains(125) || keys.contains(126)) mask |= 64; // Mod4
    wl_keyboard_send_modifiers(r, tick, mask, 0, caps ? 2u : 0u, 0);
}

void Host::enter(SeatDevice& device) {
    auto* r = device.resource;
    if (device.kind == Input::Key) {
        wl_array pressed;
        wl_array_init(&pressed);
        for (uint32_t key : keys) if (auto* p = static_cast<uint32_t*>(wl_array_add(&pressed, sizeof(key)))) *p = key;
        wl_keyboard_send_enter(r, serial(), shown->resource, &pressed);
        wl_array_release(&pressed);
        modifiers(r, serial());
    } else if (device.kind == Input::Pointer) {
        wl_pointer_send_enter(r, serial(), shown->resource, wl_fixed_from_double(cursor_x), wl_fixed_from_double(cursor_y));
        if (wl_resource_get_version(r) >= WL_POINTER_FRAME_SINCE_VERSION) wl_pointer_send_frame(r);
        pointer_inside = true;
    }
}

void Host::forget(Surface& surface) {
    if (shown != &surface) return;
    for (auto* seat : seats) if (owns(seat->resource)) {
        if (seat->kind == Input::Pointer && pointer_inside)
            wl_pointer_send_leave(seat->resource, serial(), surface.resource);
        if (seat->kind == Input::Key) wl_keyboard_send_leave(seat->resource, serial(), surface.resource);
        if (seat->kind == Input::Touch && !touches.empty()) wl_touch_send_cancel(seat->resource);
    }
    touches.clear();
    for (auto* editor : editors) if (owns(editor->resource)) {
        zwp_text_input_v3_send_leave(editor->resource, surface.resource);
        editor->enabled = false;
        editor->pending = -1;
    }
    pointer_inside = false;
    shown = nullptr;
    refresh_text();
}

void Host::configure(Surface& surface) {
    if (!surface.toplevel || !surface.shell) return;
    uint32_t values[] = {XDG_TOPLEVEL_STATE_ACTIVATED, XDG_TOPLEVEL_STATE_FULLSCREEN};
    wl_array states{(fullscreen ? 2 : 1) * sizeof(uint32_t), sizeof(values), values};
    xdg_toplevel_send_configure(surface.toplevel, width, height, &states);
    surface.configure = serial();
    xdg_surface_send_configure(surface.shell, surface.configure);
}

void Host::commit(Surface& surface) {
    if (surface.toplevel && !surface.configure) configure(surface);
    wl_list_insert_list(surface.active_callbacks.prev, &surface.pending_callbacks);
    wl_list_init(&surface.pending_callbacks);
    if (surface.attached) {
        surface.attached = false;
        if (surface.ready.resource) {
            ++interval_skipped;
            if (telemetry) telemetry->supersede();
            surface.ready.release();
        }
        if (surface.pending.resource && surface.toplevel && surface.acknowledged) {
            if (!shown) {
                shown = &surface;
                for (auto* r : outputs) if (owns(r)) wl_surface_send_enter(surface.resource, r);
                for (auto* device : seats) if (owns(device->resource)) enter(*device);
                for (auto* editor : editors) if (owns(editor->resource))
                    zwp_text_input_v3_send_enter(editor->resource, surface.resource);
            }
            if (shown == &surface) surface.ready.set(surface.pending.resource);
            else surface.pending.release();
        } else surface.pending.release();
        surface.pending.set(nullptr);
    }
    if (shown == &surface) schedule();
    else finish_callbacks(surface.active_callbacks, true);
}

void Host::frame(int64_t timeline) {
    frame_scheduled = false;
    if (request_vsync) ++frame_sequence;
    if (!shown) return;
    if (auto* resource = shown->ready.resource) {
        auto started = Clock::now();
        auto previous_submissions = submitted;
        bool hardware_buffer = false;
        if (auto* buffer = wl_shm_buffer_get(resource)) {
            if (target.present(buffer) || headless) {
                ++submitted;
                ++interval_shm;
            }
            shown->ready.release();
        } else {
            const auto result = ahb ? ahb->present(resource, timeline) : AhbPresentation::Rejected;
            if (result != AhbPresentation::Rejected) {
                ++submitted;
                if (result == AhbPresentation::VulkanCopy) ++interval_dmabuf;
                else ++interval_ahb;
                hardware_buffer = true;
                shown->ready.set(nullptr);
            } else shown->ready.release();
        }
        const auto finished = Clock::now();
        const auto cost = std::chrono::duration<double, std::milli>(finished - started).count();
        interval_milliseconds += cost;
        if (telemetry && submitted != previous_submissions) telemetry->record(finished, hardware_buffer, cost);
    }
    if (submitted && first_frame) {
        callback_env->CallVoidMethod(callback_view, first_frame);
        first_frame = nullptr;
    }
    finish_callbacks(shown->active_callbacks, true);
    const auto now = Clock::now();
    next_frame = std::max(next_frame + frame_interval, now);
    wl_display_flush_clients(display);
}

void Host::stats() {
    const auto now = Clock::now();
    const auto seconds = std::chrono::duration<double>(now - last_stats).count();
    const auto frames = interval_shm + interval_ahb + interval_dmabuf;
    if (frames || interval_skipped) __android_log_print(ANDROID_LOG_INFO, "WorkspaceWayland",
        "%dx%d %.1f submitted/s, SHM=%zu AHB=%zu DMA-BUF=%zu superseded=%zu, %.2f ms/submit",
        width, height, frames / seconds, interval_shm, interval_ahb, interval_dmabuf, interval_skipped,
        frames ? interval_milliseconds / frames : 0);
    last_stats = now;
    interval_shm = interval_ahb = interval_dmabuf = interval_skipped = 0;
    interval_milliseconds = 0;
    wl_event_source_timer_update(stats_source, stats_seconds * 1000);
}

void Host::set_telemetry(bool enabled, bool track_low) {
    if (!frame_stats) return;
    if (enabled && !telemetry) {
        telemetry_source = wl_event_loop_add_timer(loop, [](void* data) {
            static_cast<Host*>(data)->publish_telemetry(); return 0;
        }, this);
        if (!telemetry_source) return;
        telemetry = std::make_unique<FrameTelemetry>(Clock::now());
        wl_event_source_timer_update(telemetry_source, 1000);
    } else if (!enabled && telemetry) {
        wl_event_source_remove(telemetry_source);
        telemetry_source = nullptr;
        telemetry.reset();
    }
    if (telemetry) telemetry->track_low(track_low);
}

void Host::publish_telemetry() {
    const auto sample = telemetry->sample(Clock::now());
    callback_env->CallVoidMethod(callback_view, frame_stats, sample.fps, sample.low,
        sample.shm, sample.ahb, sample.superseded, sample.submit_ms, width, height);
    wl_event_source_timer_update(telemetry_source, 1000);
}

void Host::input(Input event) {
    if (event.type == Input::Stop) { wl_display_terminate(display); return; }
    if (event.type == Input::Telemetry) { set_telemetry(event.action != 0, event.code != 0); return; }
    if (event.type == Input::Vsync) {
        if (!frame_scheduled || frame_sequence != event.sequence) return;
        wl_event_source_timer_update(frame_source, 0);
        const auto tick = Clock::time_point(std::chrono::nanoseconds(event.frame_time));
        if (next_vsync_due != Clock::time_point{} && tick + std::chrono::microseconds(300) < next_vsync_due) {
            frame_scheduled = false;
            schedule();
            return;
        }
        // Preserve the target phase when the requested cadence is fractional on this panel.
        if (next_vsync_due == Clock::time_point{} || tick - next_vsync_due >= frame_interval) next_vsync_due = tick;
        next_vsync_due += frame_interval;
        const auto deadline = Clock::time_point(std::chrono::nanoseconds(event.deadline));
        frame(Clock::now() < deadline ? event.vsync_id : 0);
        return;
    }
    if (event.type == Input::Output) {
        change_output(event);
        if (event.detached) event.detached->set_value();
        return;
    }
    if (!shown) return;
    if (event.type == Input::Text) {
        for (auto* editor : editors) if (editor->enabled && owns(editor->resource)) {
            auto* r = editor->resource;
            if (event.action == 0) {
                zwp_text_input_v3_send_preedit_string(r, nullptr, 0, 0);
                if (!event.text.empty()) zwp_text_input_v3_send_commit_string(r, event.text.c_str());
            } else {
                const int32_t cursor = event.text.size();
                zwp_text_input_v3_send_preedit_string(r, event.text.empty() ? nullptr : event.text.c_str(), cursor, cursor);
            }
            zwp_text_input_v3_send_done(r, editor->commits);
        }
        return;
    }
    uint32_t tick = serial(), when = timestamp();
    auto x = wl_fixed_from_double(event.x), y = wl_fixed_from_double(event.y);
    if (event.type == Input::Cancel) {
        auto pressed = keys;
        for (auto key : pressed) input({Input::Key, 1, static_cast<int>(key), 0, 0});
    }
    if (event.type == Input::Key) {
        if (event.action == 0) {
            if (!keys.insert(event.code).second) return;
            if (event.code == 58) caps = !caps;
        } else if (!keys.erase(event.code)) return;
    } else if (event.type == Input::Pointer) {
        cursor_x = event.x;
        cursor_y = event.y;
    } else if (event.type == Input::Button && event.code == 272) {
        button_down = event.action == 0;
    } else if (event.type == Input::Touch) {
        if (event.action == 0) touches.insert(event.code);
        else if (event.action == 1) touches.erase(event.code);
    }
    for (auto* device : seats) {
        auto* r = device->resource;
        if (!owns(r)) continue;
        if (device->kind == Input::Key && event.type == Input::Key) {
            wl_keyboard_send_key(r, tick, when, event.code,
                event.action == 0 ? WL_KEYBOARD_KEY_STATE_PRESSED : WL_KEYBOARD_KEY_STATE_RELEASED);
            modifiers(r, tick);
        }
        if (device->kind == Input::Pointer) {
            if (event.type == Input::Pointer) wl_pointer_send_motion(r, when, x, y);
            else if (event.type == Input::Button) wl_pointer_send_button(r, tick, when, event.code,
                event.action == 0 ? WL_POINTER_BUTTON_STATE_PRESSED : WL_POINTER_BUTTON_STATE_RELEASED);
            else if (event.type == Input::Axis) {
                if (wl_resource_get_version(r) >= WL_POINTER_AXIS_SOURCE_SINCE_VERSION)
                    wl_pointer_send_axis_source(r, event.code == 1 ? WL_POINTER_AXIS_SOURCE_FINGER : WL_POINTER_AXIS_SOURCE_WHEEL);
                if (event.x) wl_pointer_send_axis(r, when, WL_POINTER_AXIS_HORIZONTAL_SCROLL, x);
                if (event.y) wl_pointer_send_axis(r, when, WL_POINTER_AXIS_VERTICAL_SCROLL, y);
            } else if (event.type == Input::AxisStop) {
                if (wl_resource_get_version(r) >= WL_POINTER_AXIS_STOP_SINCE_VERSION) {
                    wl_pointer_send_axis_stop(r, when, WL_POINTER_AXIS_HORIZONTAL_SCROLL);
                    wl_pointer_send_axis_stop(r, when, WL_POINTER_AXIS_VERTICAL_SCROLL);
                }
            } else if (event.type != Input::Cancel) continue;
            if (event.type == Input::Cancel && button_down)
                wl_pointer_send_button(r, tick, when, 272, WL_POINTER_BUTTON_STATE_RELEASED);
            if (wl_resource_get_version(r) >= WL_POINTER_FRAME_SINCE_VERSION) wl_pointer_send_frame(r);
        }
        if (device->kind == Input::Touch) {
            if (event.type == Input::Cancel) wl_touch_send_cancel(r);
            else if (event.type != Input::Touch) continue;
            else if (event.action == 0) wl_touch_send_down(r, tick, when, shown->resource, event.code, x, y);
            else if (event.action == 1) wl_touch_send_up(r, tick, when, event.code);
            else wl_touch_send_motion(r, when, event.code, x, y);
            if (event.type != Input::Cancel) wl_touch_send_frame(r);
        }
    }
    if (event.type == Input::Cancel) { touches.clear(); button_down = false; }
}

void Host::send_mode(wl_resource* resource) {
    wl_output_send_mode(resource, WL_OUTPUT_MODE_CURRENT | WL_OUTPUT_MODE_PREFERRED, width, height, hz * 1000);
}

void Host::change_output(Input& output) {
    const bool attached = output.window != nullptr;
    const bool new_window = target.window.get() != output.window.get();
    const bool resize = attached && (width != output.action || height != output.code);
    const int view_width = output.x, view_height = output.y;
    if (!new_window && !resize && target_width == view_width && target_height == view_height) return;
    if (resize) {
        cursor_x = std::clamp(cursor_x * output.action / width, 0.0, output.action - 1.0);
        cursor_y = std::clamp(cursor_y * output.code / height, 0.0, output.code - 1.0);
        width = output.action;
        height = output.code;
        if (shown) {
            shown->ready.release();
            shown->acknowledged = false;
        }
        __android_log_print(ANDROID_LOG_DEBUG, "WorkspaceWayland", "Output resized to %d x %d", width, height);
    }
    target_width = view_width;
    target_height = view_height;
    if (ahb) ahb->setTarget(output.window.get(), view_width, view_height, resize);
    if (new_window || resize) target.set(std::move(output.window), width, height, hz);
    if (resize) {
        for (auto* resource : outputs) {
            send_mode(resource);
            if (wl_resource_get_version(resource) >= WL_OUTPUT_DONE_SINCE_VERSION) wl_output_send_done(resource);
        }
    }
    if (attached && shown && (new_window || resize)) configure(*shown);
}

template <typename T>
void bind(wl_client* client, void* data, uint32_t version, uint32_t id,
    const wl_interface& interface, const T& methods) {
    auto* resource = wl_resource_create(client, &interface, version, id);
    if (!resource) { wl_client_post_no_memory(client); return; }
    wl_resource_set_implementation(resource, &methods, data, nullptr);
}

bool Host::start(int listener) {
    if (!display || signal < 0 || wl_display_init_shm(display) || wl_display_add_socket_fd(display, listener)) {
        close(listener);
        return false;
    }
    input_source = wl_event_loop_add_fd(loop, signal, WL_EVENT_READABLE, [](int, uint32_t, void* data) {
        static_cast<Host*>(data)->drain(); return 0;
    }, this);
    frame_source = wl_event_loop_add_timer(loop, [](void* data) { static_cast<Host*>(data)->frame(); return 0; }, this);
    if (!input_source || !frame_source) return false;
    if (stats_seconds > 0) {
        stats_source = wl_event_loop_add_timer(loop, [](void* data) { static_cast<Host*>(data)->stats(); return 0; }, this);
        if (!stats_source) return false;
        wl_event_source_timer_update(stats_source, stats_seconds * 1000);
    }
    return wl_global_create(display, &wl_compositor_interface, 4, this, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, wl_compositor_interface, compositor_methods);
    }) && wl_global_create(display, &wl_subcompositor_interface, 1, this, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, wl_subcompositor_interface, subcompositor_methods);
    }) && wl_global_create(display, &xdg_wm_base_interface, 1, this, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, xdg_wm_base_interface, wm_methods);
    }) && wl_global_create(display, &zwp_text_input_manager_v3_interface, 1, this, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        bind(client, data, v, id, zwp_text_input_manager_v3_interface, text_manager_methods);
    }) && wl_global_create(display, &wl_seat_interface, 5, this, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        auto* r = wl_resource_create(client, &wl_seat_interface, v, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        wl_resource_set_implementation(r, &seat_methods, data, nullptr);
        wl_seat_send_capabilities(r, WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_TOUCH);
        if (v >= WL_SEAT_NAME_SINCE_VERSION) wl_seat_send_name(r, "workspace");
    }) && wl_global_create(display, &wl_output_interface, 4, this, [](wl_client* client, void* data, uint32_t v, uint32_t id) {
        auto* host = static_cast<Host*>(data);
        auto* r = wl_resource_create(client, &wl_output_interface, v, id);
        if (!r) { wl_client_post_no_memory(client); return; }
        host->outputs.push_back(r);
        wl_resource_set_implementation(r, &output_methods, host, [](wl_resource* resource) {
            auto* owner = static_cast<Host*>(wl_resource_get_user_data(resource));
            std::erase(owner->outputs, resource);
        });
        wl_output_send_geometry(r, 0, 0, 0, 0, WL_OUTPUT_SUBPIXEL_UNKNOWN, "Android", "Workspace", WL_OUTPUT_TRANSFORM_NORMAL);
        host->send_mode(r);
        if (v >= WL_OUTPUT_SCALE_SINCE_VERSION) wl_output_send_scale(r, 1);
        if (v >= WL_OUTPUT_NAME_SINCE_VERSION) {
            wl_output_send_name(r, "ANDROID-1");
            wl_output_send_description(r, "Workspace nested output");
        }
        if (v >= WL_OUTPUT_DONE_SINCE_VERSION) wl_output_send_done(r);
        if (host->owns(r)) wl_surface_send_enter(host->shown->resource, r);
    });
}

std::mutex active_mutex;
Host* active = nullptr;
jobject active_owner = nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_local_workspace_display_DesktopSurface_run(JNIEnv* env, jobject self, jobject surface, jstring socket_path,
    jstring ahb_path, jint width, jint height, jint view_width, jint view_height, jint hz, jint cap, jint buffers,
    jboolean acquire, jboolean fullscreen,
    jstring keymap, jint stats_seconds, jint guest_uid, jint graphics_options)
{
    auto* source = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    auto window = source ? std::shared_ptr<ANativeWindow>(source, ANativeWindow_release) : nullptr;
    if (surface && !window) return env->NewStringUTF("Android Surface 不可用");
    const char* map = env->GetStringUTFChars(keymap, nullptr);
    std::string text = map ? map : "";
    if (map) env->ReleaseStringUTFChars(keymap, map);
    sockaddr_un address{};
    address.sun_family = AF_UNIX;
    const char* path = env->GetStringUTFChars(socket_path, nullptr);
    if (!path) return nullptr;
    size_t length = strlen(path);
    if (length < sizeof(address.sun_path)) memcpy(address.sun_path, path, length + 1);
    env->ReleaseStringUTFChars(socket_path, path);
    if (length >= sizeof(address.sun_path)) return env->NewStringUTF("Wayland 套接字路径过长");
    int listener = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (listener < 0 || bind(listener, reinterpret_cast<sockaddr*>(&address),
        offsetof(sockaddr_un, sun_path) + length + 1) || chmod(address.sun_path, 0666) || listen(listener, 16)) {
        if (listener >= 0) close(listener);
        return env->NewStringUTF("无法创建 Wayland 套接字");
    }
    Host host(width, height, hz, cap, fullscreen, std::move(text), stats_seconds);
    host.headless = !surface;
    host.target.vectorized = graphics_options & FastShm;
    host.target_width = view_width;
    host.target_height = view_height;
    host.target.set(window, width, height, hz);
    if (!host.start(listener)) return env->NewStringUTF("Wayland 监听初始化失败");
    std::string memory_socket(address.sun_path);
    memory_socket = memory_socket.substr(0, memory_socket.find_last_of('/') + 1) + "shm";
    host.memory = std::make_unique<WaylandMemory>(host.display);
    if (!host.memory->start(memory_socket)) return env->NewStringUTF("无法启动共享内存分配通道");
    const char* pool_path = env->GetStringUTFChars(ahb_path, nullptr);
    if (!pool_path) return nullptr;
    std::string pool_socket = pool_path;
    env->ReleaseStringUTFChars(ahb_path, pool_path);
    if (!pool_socket.empty() || (surface && (graphics_options & VulkanDmaBufOutput))) {
        host.ahb = std::make_unique<WaylandAhb>(host.display, window.get(), view_width, view_height,
            buffers, acquire, guest_uid);
        if (!host.ahb->start(pool_socket, graphics_options & VulkanDmaBufOutput, graphics_options & ImplicitLinearDmaBuf)) {
            if (!pool_socket.empty()) return env->NewStringUTF("无法启动 AHardwareBuffer 会话");
            host.ahb.reset();
            __android_log_print(ANDROID_LOG_WARN, "WorkspaceWayland", "Using SHM because the DMA-BUF presenter is unavailable");
        }
    }
    {
        std::lock_guard lock(active_mutex);
        if (active) return env->NewStringUTF("已有 Wayland 会话");
        active_owner = env->NewGlobalRef(self);
        if (!active_owner) return nullptr;
        active = &host;
    }
    auto ready = env->GetMethodID(env->GetObjectClass(self), "ready", "()V");
    if (ready) {
        host.first_frame = env->GetMethodID(env->GetObjectClass(self), "firstFrame", "()V");
        if (!host.first_frame && env->ExceptionCheck()) env->ExceptionClear();
        if (surface) host.frame_stats = env->GetMethodID(env->GetObjectClass(self), "frameStats", "(FFIIIFII)V");
        if (!host.frame_stats && env->ExceptionCheck()) env->ExceptionClear();
        if (surface && (graphics_options & AndroidTimeline)) {
            host.request_vsync = env->GetMethodID(env->GetObjectClass(self), "requestVsync", "(J)V");
            if (!host.request_vsync && env->ExceptionCheck()) env->ExceptionClear();
        }
        host.callback_env = env;
        host.callback_view = self;
    }
    if (ready) env->CallVoidMethod(self, ready);
    if (!env->ExceptionCheck()) wl_display_run(host.display);
    {
        std::lock_guard lock(active_mutex);
        active = nullptr;
        env->DeleteGlobalRef(active_owner);
        active_owner = nullptr;
    }
    return env->NewStringUTF(("Wayland 已关闭，" + std::to_string(host.submitted) + " 个已提交帧").c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_display_DesktopSurface_vsync(JNIEnv* env, jobject self, jlong sequence, jlong frame_time,
    jlong vsync_id, jlong deadline) {
    std::lock_guard lock(active_mutex);
    if (active && env->IsSameObject(self, active_owner)) {
        Input tick{Input::Vsync, 0, 0, 0, 0};
        tick.sequence = sequence;
        tick.frame_time = frame_time;
        tick.vsync_id = vsync_id;
        tick.deadline = deadline;
        active->enqueue(std::move(tick));
    }
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_display_DesktopSurface_collectFrameStats(JNIEnv* env, jobject self,
    jboolean enabled, jboolean track_low) {
    std::lock_guard lock(active_mutex);
    if (active && env->IsSameObject(self, active_owner))
        active->enqueue({Input::Telemetry, enabled ? 1 : 0, track_low ? 1 : 0, 0, 0});
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_display_DesktopSurface_updateOutput(JNIEnv* env, jobject self, jobject surface,
    jint width, jint height, jint view_width, jint view_height)
{
    std::future<void> cleared;
    {
        std::lock_guard lock(active_mutex);
        if (!active || !env->IsSameObject(self, active_owner)) return;
        auto* source = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
        if (surface && !source) return;
        auto window = source ? std::shared_ptr<ANativeWindow>(source, ANativeWindow_release) : nullptr;
        auto detached = surface ? nullptr : std::make_shared<std::promise<void>>();
        if (detached) cleared = detached->get_future();
        active->enqueue({Input::Output, width, height, static_cast<double>(view_width),
            static_cast<double>(view_height), {}, std::move(window), std::move(detached)});
    }
    // SurfaceHolder requires the render thread to stop using the old Surface before returning.
    if (cleared.valid()) cleared.wait();
}

extern "C" JNIEXPORT void JNICALL
Java_local_workspace_display_DesktopSurface_event(JNIEnv* env, jobject self, jint type, jint action, jint code,
    jdouble x, jdouble y)
{
    std::lock_guard lock(active_mutex);
    if (active && env->IsSameObject(self, active_owner) && type >= Input::Stop && type <= Input::AxisStop)
        active->enqueue({static_cast<Input::Type>(type), action, code, x, y});
}

extern "C" JNIEXPORT jboolean JNICALL
Java_local_workspace_display_DesktopSurface_editText(JNIEnv* env, jobject self, jbyteArray utf8, jboolean preedit) {
    std::lock_guard lock(active_mutex);
    if (!active || !env->IsSameObject(self, active_owner) || !active->accepts_text) return JNI_FALSE;
    const auto length = env->GetArrayLength(utf8);
    if (length > 16384) return JNI_FALSE;
    std::string text(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(utf8, 0, length, reinterpret_cast<jbyte*>(text.data()));
    if (text.find('\0') != std::string::npos) return JNI_FALSE;
    active->enqueue({Input::Text, preedit ? 1 : 0, 0, 0, 0, std::move(text)});
    return JNI_TRUE;
}
