// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_session.h"
#include "text-input-v3-server.h"
#include <android/native_window_jni.h>
#include <android/log.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <cstring>

namespace walden::wayland {
namespace {
enum GraphicsOption { AndroidTimeline = 1, FastShm = 2, VulkanDmaBufOutput = 4, ImplicitLinearDmaBuf = 8 };
}

void Host::commit(Surface& surface) {
    if ((surface.toplevel || surface.popup) && !surface.configure) configure(surface);
    wl_list_insert_list(surface.active_callbacks.prev, &surface.pending_callbacks);
    wl_list_init(&surface.pending_callbacks);
    surface.inputRegion = surface.pendingInput;
    const bool viewChanged = surface.pendingView != surface.currentView;
    if (surface.attached) {
        auto* resource = surface.pending.resource;
        auto* shm = resource ? wl_shm_buffer_get(resource) : nullptr;
        const auto size = shm ? std::pair{wl_shm_buffer_get_width(shm), wl_shm_buffer_get_height(shm)} :
            resource ? WaylandAhb::bufferSize(resource) : std::pair{0, 0};
        surface.bufferWidth = size.first;
        surface.bufferHeight = size.second;
    }
    if ((surface.attached || viewChanged) && surface.bufferWidth > 0 && surface.bufferHeight > 0) {
        if (!surface.resolve_view(surface.bufferWidth, surface.bufferHeight)) return;
        if (surface.subsurface && window_changed) {
            create_window(surface);
            auto& w = *surface.window;
            if (surface.contentWidth != w.width || surface.contentHeight != w.height) {
                w.width = surface.contentWidth;
                w.height = surface.contentHeight;
                if (w.published) publish_window(surface);
            }
        }
    }
    if (viewChanged) surface.pendingDamage.full = true;
    surface.currentView = surface.pendingView;
    if (surface.currentView == ViewportState{})
        surface.pendingDamage.merge(surface.pendingSurfaceDamage);
    else if (surface.pendingSurfaceDamage.bounds.right > surface.pendingSurfaceDamage.bounds.left) surface.pendingDamage.full = true;
    if (surface.attached && surface.pendingDamage.bounds.right <= surface.pendingDamage.bounds.left)
        surface.pendingDamage.full = true;
    surface.readyDamage.merge(surface.pendingDamage);
    surface.pendingDamage = {};
    surface.pendingSurfaceDamage = {};
    if (surface.attached) {
        surface.attached = false;
        if (surface.ready.resource) {
            if (stats_seconds > 0) ++interval_skipped;
            if (telemetry) telemetry->supersede();
            surface.ready.release();
        }
        if (window_changed && (surface.toplevel || surface.popup || surface.subsurface)) {
            if (surface.pending.resource && (surface.acknowledged || surface.subsurface)) {
                create_window(surface);
                auto& win = *surface.window;
                if (!win.published) publish_window(surface);
                surface.ready.set(surface.pending.resource);
            } else if (!surface.pending.resource) {
                remove_window(surface);
                surface.acknowledged = false;
                surface.configure = 0;
                surface.outstanding_configures.clear();
            } else surface.pending.release();
        } else if (surface.pending.resource && surface.toplevel && surface.acknowledged) {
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
    if (surface.window) {
        if (surface.window->visible) schedule();
    } else if (shown == &surface) schedule();
    else finish_callbacks(surface.active_callbacks, true);
}

void Host::frame(int64_t timeline) {
    frame_scheduled = false;
    if (request_vsync) ++frame_sequence;
    if (window_changed) {
        for (auto [id, surface] : windows) {
            auto& output = surface->window->target;
            if (surface->window->visible && output.window) render(*surface, output, timeline);
        }
    } else if (shown) render(*shown, target, timeline);
    if (submitted && first_frame) {
        callback_env->CallVoidMethod(callback_view, first_frame);
        first_frame = nullptr;
    }
    const auto now = Clock::now();
    next_frame = std::max(next_frame + frame_interval, now);
    wl_display_flush_clients(display);
}

void Host::render(Surface& surface, WaylandShmOutput& output, int64_t timeline) {
    if (auto* resource = surface.ready.resource) {
        const bool measure = stats_seconds > 0 || telemetry;
        const auto started = measure ? Clock::now() : Clock::time_point{};
        const auto previous_submissions = submitted;
        bool hardware_buffer = false;
        const bool firstWindowFrame = window_presented && surface.toplevel && !surface.window->presented;
        uint32_t edgeColor = 0;
        if (auto* buffer = wl_shm_buffer_get(resource)) {
            if (output.present(buffer, surface.readyDamage, surface.crop, firstWindowFrame ? &edgeColor : nullptr) || headless) {
                ++submitted;
                if (stats_seconds > 0) ++interval_shm;
            }
            surface.ready.release();
        } else {
            output.invalidate();
            const auto result = ahb ? ahb->present(resource, timeline, surface.crop, surface.window ? surface.window->layer : nullptr,
                firstWindowFrame ? surface.window->id : 0) : AhbPresentation::Rejected;
            if (result != AhbPresentation::Rejected) {
                ++submitted;
                if (stats_seconds > 0) {
                    if (result == AhbPresentation::VulkanCopy) ++interval_dmabuf;
                    else ++interval_ahb;
                }
                hardware_buffer = true;
                surface.ready.set(nullptr);
            } else surface.ready.release();
        }
        if (submitted != previous_submissions && firstWindowFrame) {
            surface.window->presented = true;
            callback_env->CallVoidMethod(callback_view, window_presented, surface.window->id, static_cast<jint>(edgeColor));
        }
        surface.readyDamage = {};
        if (measure) {
            const auto finished = Clock::now();
            const auto cost = std::chrono::duration<double, std::milli>(finished - started).count();
            if (stats_seconds > 0) interval_milliseconds += cost;
            if (telemetry && submitted != previous_submissions) telemetry->record(finished, hardware_buffer, cost);
        }
    }
    finish_callbacks(surface.active_callbacks, true);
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
        if (shown) shown->ready.release();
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
    return registerProtocols(*this);
}

std::mutex active_mutex;
std::vector<Host*> hosts;

Host* owner(JNIEnv* env, jobject self) {
    for (auto* host : hosts) if (env->IsSameObject(self, host->callback_view)) return host;
    return nullptr;
}
}

using namespace walden::wayland;

extern "C" JNIEXPORT jstring JNICALL
Java_com_w57736e_walden_display_DesktopSurface_run(JNIEnv* env, jobject self, jobject surface, jstring socket_path,
    jstring ahb_path, jint width, jint height, jint view_width, jint view_height, jint hz, jint cap, jint buffers,
    jboolean acquire, jboolean fullscreen,
    jstring keymap, jint stats_seconds, jint guest_uid, jint graphics_options, jboolean windowed, jint output_scale)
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
    host.scale_percent = std::clamp<int>(output_scale, 50, 400);
    host.target.fitBuffer = host.scale_percent != 100;
    host.cursor_x = host.logical(width) / 2.0;
    host.cursor_y = host.logical(height) / 2.0;
    host.headless = !surface && !windowed;
    host.target.vectorized = graphics_options & FastShm;
    host.target_width = view_width;
    host.target_height = view_height;
    host.target.set(window, width, height, hz);
    if (!host.start(listener) || (windowed && (!registerDataDevice(host) || !registerDecorations(host))))
        return env->NewStringUTF("Wayland 监听初始化失败");
    std::string memory_socket(address.sun_path);
    memory_socket = memory_socket.substr(0, memory_socket.find_last_of('/') + 1) + "shm";
    host.memory = std::make_unique<WaylandMemory>(host.display);
    if (!host.memory->start(memory_socket)) return env->NewStringUTF("无法启动共享内存分配通道");
    const char* pool_path = env->GetStringUTFChars(ahb_path, nullptr);
    if (!pool_path) return nullptr;
    std::string pool_socket = pool_path;
    env->ReleaseStringUTFChars(ahb_path, pool_path);
    if (!pool_socket.empty() || ((surface || windowed) && (graphics_options & VulkanDmaBufOutput))) {
        host.ahb = std::make_unique<WaylandAhb>(host.display, window.get(), view_width, view_height,
            buffers, acquire, guest_uid);
        if (windowed) host.ahb->onEdgeColor = [&host](int id, uint32_t color) {
            if (host.window_presented && host.windows.contains(id))
                host.callback_env->CallVoidMethod(host.callback_view, host.window_presented, id, static_cast<jint>(color));
        };
        if (!host.ahb->start(pool_socket, graphics_options & VulkanDmaBufOutput, graphics_options & ImplicitLinearDmaBuf)) {
            if (!pool_socket.empty()) return env->NewStringUTF("无法启动 AHardwareBuffer 会话");
            host.ahb.reset();
            __android_log_print(ANDROID_LOG_WARN, "WorkspaceWayland", "Using SHM because the DMA-BUF presenter is unavailable");
        }
    }
    {
        std::lock_guard lock(active_mutex);
        host.callback_view = env->NewGlobalRef(self);
        if (!host.callback_view) return nullptr;
        hosts.push_back(&host);
    }
    auto ready = env->GetMethodID(env->GetObjectClass(self), "ready", "()V");
    if (ready) {
        host.first_frame = env->GetMethodID(env->GetObjectClass(self), "firstFrame", "()V");
        if (!host.first_frame && env->ExceptionCheck()) env->ExceptionClear();
        if (surface) host.frame_stats = env->GetMethodID(env->GetObjectClass(self), "frameStats", "(FFIIIFII)V");
        if (!host.frame_stats && env->ExceptionCheck()) env->ExceptionClear();
        if ((surface || windowed) && (graphics_options & AndroidTimeline)) {
            host.request_vsync = env->GetMethodID(env->GetObjectClass(self), "requestVsync", "(J)V");
            if (!host.request_vsync && env->ExceptionCheck()) env->ExceptionClear();
        }
        host.callback_env = env;
        if (windowed) {
            auto type = env->GetObjectClass(self);
            host.window_changed = env->GetMethodID(type, "windowChanged", "(IIIIIIZ[B[B)V");
            host.focused_editor = env->GetMethodID(type, "focusedEditor", "(I)V");
            host.window_presented = env->GetMethodID(type, "windowPresented", "(II)V");
        }
    }
    if (ready) env->CallVoidMethod(self, ready);
    if (!env->ExceptionCheck()) wl_display_run(host.display);
    {
        std::lock_guard lock(active_mutex);
        std::erase(hosts, &host);
        std::lock_guard queue(host.mutex);
        for (auto& event : host.events) if (event.detached) event.detached->set_value();
        host.window_changed = nullptr;
        host.focused_editor = nullptr;
        env->DeleteGlobalRef(host.callback_view);
        host.callback_view = nullptr;
    }
    return env->NewStringUTF(("Wayland 已关闭，" + std::to_string(host.submitted) + " 个已提交帧").c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_display_DesktopSurface_vsync(JNIEnv* env, jobject self, jlong sequence, jlong frame_time,
    jlong vsync_id, jlong deadline) {
    std::lock_guard lock(active_mutex);
    if (auto* active = owner(env, self)) {
        Input tick{Input::Vsync, 0, 0, 0, 0};
        tick.sequence = sequence;
        tick.frame_time = frame_time;
        tick.vsync_id = vsync_id;
        tick.deadline = deadline;
        active->enqueue(std::move(tick));
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_display_DesktopSurface_collectFrameStats(JNIEnv* env, jobject self,
    jboolean enabled, jboolean track_low) {
    std::lock_guard lock(active_mutex);
    if (auto* active = owner(env, self))
        active->enqueue({Input::Telemetry, enabled ? 1 : 0, track_low ? 1 : 0, 0, 0});
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_display_DesktopSurface_updateOutput(JNIEnv* env, jobject self, jobject surface,
    jint width, jint height, jint view_width, jint view_height, jint id)
{
    std::future<void> cleared;
    {
        std::lock_guard lock(active_mutex);
        auto* active = owner(env, self);
        if (!active) return;
        auto* source = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
        if (surface && !source) return;
        auto window = source ? std::shared_ptr<ANativeWindow>(source, ANativeWindow_release) : nullptr;
        auto detached = surface ? nullptr : std::make_shared<std::promise<void>>();
        if (detached) cleared = detached->get_future();
        Input output{Input::Output, width, height, static_cast<double>(view_width),
            static_cast<double>(view_height), {}, std::move(window), std::move(detached)};
        output.window_id = id;
        active->enqueue(std::move(output));
    }
    // SurfaceHolder requires the render thread to stop using the old Surface before returning.
    if (cleared.valid()) cleared.wait();
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_display_DesktopSurface_event(JNIEnv* env, jobject self, jint type, jint action, jint code,
    jdouble x, jdouble y, jint id)
{
    std::lock_guard lock(active_mutex);
    if (auto* active = owner(env, self); active && ((type >= Input::Stop && type <= Input::AxisStop) ||
        (type >= Input::Focus && type <= Input::Visibility))) {
        Input event{static_cast<Input::Type>(type), action, code, x, y};
        event.window_id = id;
        active->enqueue(std::move(event));
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_w57736e_walden_display_DesktopSurface_editText(JNIEnv* env, jobject self, jbyteArray utf8, jboolean preedit, jint id) {
    std::lock_guard lock(active_mutex);
    auto* active = owner(env, self);
    if (!active || !active->accepts_text) return JNI_FALSE;
    const auto length = env->GetArrayLength(utf8);
    if (length > 16384) return JNI_FALSE;
    std::string text(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(utf8, 0, length, reinterpret_cast<jbyte*>(text.data()));
    if (text.find('\0') != std::string::npos) return JNI_FALSE;
    const auto send = [&](std::string part) {
        Input event{Input::Text, preedit ? 1 : 0, 0, 0, 0, std::move(part)};
        event.window_id = id;
        active->enqueue(std::move(event));
    };
    while (text.size() > Input::max_text_bytes) {
        auto end = Input::max_text_bytes;
        while (end && (static_cast<unsigned char>(text[end]) & 0xc0) == 0x80) --end;
        if (!end) return JNI_FALSE;
        send(text.substr(0, end));
        if (preedit) return JNI_TRUE;
        text.erase(0, end);
    }
    send(std::move(text));
    return JNI_TRUE;
}
