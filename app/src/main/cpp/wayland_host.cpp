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
    if (surface.toplevel && !surface.configure) configure(surface);
    wl_list_insert_list(surface.active_callbacks.prev, &surface.pending_callbacks);
    wl_list_init(&surface.pending_callbacks);
    if (surface.bufferScale == 1 && surface.bufferTransform == WL_OUTPUT_TRANSFORM_NORMAL)
        surface.pendingDamage.merge(surface.pendingSurfaceDamage);
    else surface.pendingDamage.full = true;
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
        const bool measure = stats_seconds > 0 || telemetry;
        const auto started = measure ? Clock::now() : Clock::time_point{};
        const auto previous_submissions = submitted;
        bool hardware_buffer = false;
        if (auto* buffer = wl_shm_buffer_get(resource)) {
            if (target.present(buffer, shown->readyDamage) || headless) {
                ++submitted;
                if (stats_seconds > 0) ++interval_shm;
            }
            shown->ready.release();
        } else {
            target.invalidate();
            const auto result = ahb ? ahb->present(resource, timeline) : AhbPresentation::Rejected;
            if (result != AhbPresentation::Rejected) {
                ++submitted;
                if (stats_seconds > 0) {
                    if (result == AhbPresentation::VulkanCopy) ++interval_dmabuf;
                    else ++interval_ahb;
                }
                hardware_buffer = true;
                shown->ready.set(nullptr);
            } else shown->ready.release();
        }
        shown->readyDamage = {};
        if (measure) {
            const auto finished = Clock::now();
            const auto cost = std::chrono::duration<double, std::milli>(finished - started).count();
            if (stats_seconds > 0) interval_milliseconds += cost;
            if (telemetry && submitted != previous_submissions) telemetry->record(finished, hardware_buffer, cost);
        }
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
Host* active = nullptr;
jobject active_owner = nullptr;
}

using namespace walden::wayland;

extern "C" JNIEXPORT jstring JNICALL
Java_com_w57736e_walden_display_DesktopSurface_run(JNIEnv* env, jobject self, jobject surface, jstring socket_path,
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
Java_com_w57736e_walden_display_DesktopSurface_vsync(JNIEnv* env, jobject self, jlong sequence, jlong frame_time,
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
Java_com_w57736e_walden_display_DesktopSurface_collectFrameStats(JNIEnv* env, jobject self,
    jboolean enabled, jboolean track_low) {
    std::lock_guard lock(active_mutex);
    if (active && env->IsSameObject(self, active_owner))
        active->enqueue({Input::Telemetry, enabled ? 1 : 0, track_low ? 1 : 0, 0, 0});
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_display_DesktopSurface_updateOutput(JNIEnv* env, jobject self, jobject surface,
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
Java_com_w57736e_walden_display_DesktopSurface_event(JNIEnv* env, jobject self, jint type, jint action, jint code,
    jdouble x, jdouble y)
{
    std::lock_guard lock(active_mutex);
    if (active && env->IsSameObject(self, active_owner) && type >= Input::Stop && type <= Input::AxisStop)
        active->enqueue({static_cast<Input::Type>(type), action, code, x, y});
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_w57736e_walden_display_DesktopSurface_editText(JNIEnv* env, jobject self, jbyteArray utf8, jboolean preedit) {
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
