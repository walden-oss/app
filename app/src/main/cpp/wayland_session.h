// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <jni.h>
#include <sys/eventfd.h>
#include <unistd.h>
#include <wayland-server.h>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <deque>
#include <future>
#include <memory>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <utility>
#include <vector>
#include "frame_telemetry.h"
#include "wayland_ahb.h"
#include "wayland_memory.h"
#include "wayland_shm.h"

namespace walden::wayland {
using Clock = std::chrono::steady_clock;
inline uint32_t timestamp(Clock::time_point now = Clock::now()) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(now.time_since_epoch()).count();
}

struct Input {
    static constexpr size_t max_text_bytes = 4000;
    enum Type { Stop, Key, Pointer, Button, Touch, Axis, Cancel, AxisStop, Text, Output, Telemetry, Vsync, Focus, Close, Visibility } type;
    int action;
    int code;
    double x;
    double y;
    std::string text{};
    std::shared_ptr<ANativeWindow> window{};
    std::shared_ptr<std::promise<void>> detached{};
    int64_t sequence = 0, frame_time = 0, vsync_id = 0, deadline = 0;
    int window_id = 0;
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

struct Window {
    int id, x = 0, y = 0, width = 0, height = 0;
    int geometry_x = 0, geometry_y = 0;
    bool published = false, visible = true, presented = false;
    std::string title, app_id;
    WaylandShmOutput target;
    std::shared_ptr<WaylandLayer> layer;
    explicit Window(int handle) : id(handle) {}
};

struct RegionRect {
    int x, y, width, height;
    bool add;
    bool contains(double px, double py) const { return px >= x && py >= y && px - x < width && py - y < height; }
};
using InputRegion = std::vector<RegionRect>;

struct Surface {
    Host* host;
    wl_resource* resource;
    wl_resource* shell = nullptr;
    wl_resource* toplevel = nullptr;
    wl_resource* decoration = nullptr;
    wl_resource* subsurface = nullptr;
    wl_resource* popup = nullptr;
    std::unique_ptr<Window> window;
    BufferRef parent;
    BufferRef pending, ready;
    std::shared_ptr<const InputRegion> pendingInput, inputRegion;
    bool accepts(double x, double y) const {
        if (!inputRegion) return true;
        for (auto i = inputRegion->rbegin(); i != inputRegion->rend(); ++i)
            if (i->contains(x, y)) return i->add;
        return false;
    }
    bool attached = false;
    wl_resource *viewport = nullptr, *fraction = nullptr;
    ViewportState pendingView{}, currentView{};
    BufferCrop crop{};
    int bufferWidth = 0, bufferHeight = 0, contentWidth = 0, contentHeight = 0;
    bool resolve_view(int width, int height);
    ShmDamage pendingDamage, pendingSurfaceDamage, readyDamage;
    uint32_t configure = 0;
    std::deque<uint32_t> outstanding_configures;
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
    WaylandShmOutput target;
    int width, height;
    int scale_percent = 100;
    int logical(int pixels) const { return std::max(1, (pixels * 100 + scale_percent / 2) / scale_percent); }
    int target_width = 0, target_height = 0;
    bool headless = false;
    const int hz;
    const bool fullscreen;
    const std::string keymap;
    const int signal = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    wl_event_source* input_source = nullptr;
    wl_event_source* frame_source = nullptr;
    wl_event_source* text_timer = nullptr;
    wl_event_source* stats_source = nullptr;
    wl_event_source* telemetry_source = nullptr;
    std::mutex mutex;
    std::deque<Input> events, pending_edits;
    bool waiting_for_editor = false;
    std::vector<SeatDevice*> seats;
    std::vector<wl_resource*> outputs;
    std::vector<TextInput*> editors;
    std::vector<wl_resource*> data_devices;
    wl_resource* selection = nullptr;
    std::atomic_bool accepts_text = false;
    Surface* shown = nullptr;
    std::map<int, Surface*> windows;
    int next_window = 0;
    int pointer_source = 0, pointer_target = 0;
    jmethodID window_changed = nullptr, focused_editor = nullptr, window_presented = nullptr;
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
        if (text_timer) wl_event_source_remove(text_timer);
        if (stats_source) wl_event_source_remove(stats_source);
        if (telemetry_source) wl_event_source_remove(telemetry_source);
        if (display) wl_display_destroy(display);
        if (signal >= 0) close(signal);
    }

    bool start(int listener);
    void configure(Surface& surface);
    void focus(Surface* surface);
    void offer_selection(wl_resource* device);
    void create_window(Surface& surface);
    void publish_window(Surface& surface);
    void remove_window(Surface& surface);
    void window_output(Surface& surface, Input& output);
    void render(Surface& surface, WaylandShmOutput& output, int64_t timeline);
    void commit(Surface& surface);
    void forget(Surface& surface);
    void frame(int64_t timeline = 0);
    void stats();
    void set_telemetry(bool enabled, bool track_low);
    void publish_telemetry();
    void input(Input input);
    void resume_edits();
    void change_output(Input& output);
    void send_mode(wl_resource* resource);
    void enqueue(Input input) {
        std::lock_guard lock(mutex);
        const bool notify = events.empty();
        if (!notify && input.type == Input::Pointer && events.back().type == Input::Pointer &&
            input.window_id == events.back().window_id)
            events.back() = std::move(input);
        else events.push_back(std::move(input));
        if (notify) {
            uint64_t one = 1;
            while (write(signal, &one, sizeof(one)) < 0 && errno == EINTR) {}
        }
    }
    void drain() {
        std::deque<Input> batch;
        {
            std::lock_guard lock(mutex);
            uint64_t notify;
            while (read(signal, &notify, sizeof(notify)) < 0 && errno == EINTR) {}
            batch.swap(events);
        }
        for (auto& event : batch) input(std::move(event));
    }
    bool owns(wl_resource* r) const {
        return shown && wl_resource_get_client(shown->resource) == wl_resource_get_client(r);
    }
    void enter(SeatDevice& device);
    void refresh_text() {
        const bool enabled = std::any_of(editors.begin(), editors.end(), [this](const TextInput* editor) {
            return editor->enabled && owns(editor->resource);
        });
        if (accepts_text.exchange(enabled) != enabled && focused_editor)
            callback_env->CallVoidMethod(callback_view, focused_editor, enabled && shown && shown->window ? shown->window->id : 0);
    }
    void modifiers(wl_resource* resource, uint32_t serial);
    uint32_t serial() { return wl_display_next_serial(display); }
    void create_device(wl_client* client, wl_resource* seat, uint32_t id,
        const wl_interface& interface, const void* methods, Input::Type kind);
    void schedule() {
        if (frame_scheduled) return;
        if (request_vsync && (target.window || window_changed)) {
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

Surface* surface_of(wl_resource* resource);
void bind_shell(wl_client* client, void* data, uint32_t version, uint32_t id);
bool registerProtocols(Host& host);
bool registerDataDevice(Host& host);
bool registerDecorations(Host& host);
bool registerViewports(Host& host);
void finish_callbacks(wl_list& callbacks, bool send);
}
