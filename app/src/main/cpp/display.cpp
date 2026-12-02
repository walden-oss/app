// SPDX-License-Identifier: GPL-2.0-or-later
#include <android/hardware_buffer.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <android/data_space.h>
#include <dlfcn.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <jni.h>
#include <poll.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <memory>
#include <thread>
#include <vector>
#include "renderers.h"

namespace {
using Clock = std::chrono::steady_clock;
using Window = std::unique_ptr<ANativeWindow, decltype(&ANativeWindow_release)>;
std::atomic<jlong> epoch{0};

struct Slot {
    AHardwareBuffer* buffer = nullptr;
    std::atomic<int> release{-1};

    ~Slot() {
        if (buffer) AHardwareBuffer_release(buffer);
        if (release >= 0) close(release);
    }

    bool retired() const {
        int fd = release.load(std::memory_order_acquire);
        if (fd < 0) return fd == -1;
        pollfd wait{fd, POLLIN, 0};
        return poll(&wait, 1, 0) == 1 && (wait.revents & (POLLIN | POLLERR));
    }

    static void retired_callback(void* data, int fence) {
        std::unique_ptr<std::shared_ptr<Slot>> lease(static_cast<std::shared_ptr<Slot>*>(data));
        const int replaced = (*lease)->release.exchange(fence, std::memory_order_release);
        if (replaced >= 0) close(replaced);
    }
};

void color_rows(void* memory, int width, int height, int stride, int frame)
{
    auto* pixels = static_cast<uint32_t*>(memory);
    for (int row = 0; row < height; ++row)
        std::fill_n(pixels + size_t(row) * stride, width, probe_colors[(row * 4 / height + frame) % 4]);
}

class Software final : public Renderer {
    ANativeWindow* window;
public:
    Software(ANativeWindow* target, int width, int height) : window(target) {
        ANativeWindow_setBuffersGeometry(window, width, height, WINDOW_FORMAT_RGBA_8888);
    }
    int frame(int index) override {
        ANativeWindow_Buffer buffer{};
        if (ANativeWindow_lock(window, &buffer, nullptr)) return -1;
        color_rows(buffer.bits, buffer.width, buffer.height, buffer.stride, index);
        return ANativeWindow_unlockAndPost(window) == 0 ? 1 : -1;
    }
};

class Egl final : public Renderer {
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    bool ready = false;
    int width, height;
public:
    Egl(ANativeWindow* window, int w, int h) : width(w), height(h) {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return;
        EGLint attributes[] = {EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE};
        EGLConfig config;
        EGLint count;
        if (!eglChooseConfig(display, attributes, &config, 1, &count) || count != 1) return;
        EGLint visual;
        if (!eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_ID, &visual)) return;
        if (ANativeWindow_setBuffersGeometry(window, width, height, visual)) return;
        const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
        surface = eglCreateWindowSurface(display, config, window, nullptr);
        ready = context != EGL_NO_CONTEXT && surface != EGL_NO_SURFACE &&
            eglMakeCurrent(display, surface, surface, context);
    }
    ~Egl() override {
        if (display == EGL_NO_DISPLAY) return;
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
        eglTerminate(display);
    }
    int frame(int index) override {
        if (!ready) return -1;
        glEnable(GL_SCISSOR_TEST);
        for (int band = 0; band < 4; ++band) {
            uint32_t color = probe_colors[(band + index) % 4];
            glScissor(0, band * height / 4, width, (band + 1) * height / 4 - band * height / 4);
            glClearColor(float(color & 255) / 255.f, float((color >> 8) & 255) / 255.f,
                float((color >> 16) & 255) / 255.f, 1.f);
            glClear(GL_COLOR_BUFFER_BIT);
        }
        return eglSwapBuffers(display, surface) ? 1 : -1;
    }
};

class Direct final : public Renderer {
    using Submit = void(*)(ASurfaceTransaction*, ASurfaceControl*, AHardwareBuffer*, int, void*, void(*)(void*, int));
    Submit submit;
    ASurfaceControl* layer = nullptr;
    std::vector<std::shared_ptr<Slot>> slots;
    std::unique_ptr<BufferWriter> writer;
    int width, height, surface_width, surface_height;
    bool async;
public:
    Direct(ANativeWindow* window, int w, int h, int count, bool use_fence,
        std::unique_ptr<BufferWriter> producer = {}) :
        submit(reinterpret_cast<Submit>(dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setBufferWithRelease"))),
        writer(std::move(producer)),
        width(w), height(h), surface_width(ANativeWindow_getWidth(window)),
        surface_height(ANativeWindow_getHeight(window)), async(use_fence) {
        if (!submit) return;
        for (int i = 0; i < count; ++i) {
            auto slot = std::make_shared<Slot>();
            AHardwareBuffer_Desc desc{};
            desc.width = w;
            desc.height = h;
            desc.layers = 1;
            desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
            desc.usage = writer ? writer->usage() :
                AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
            if (AHardwareBuffer_allocate(&desc, &slot->buffer)) return;
            slots.push_back(std::move(slot));
        }
        layer = ASurfaceControl_createFromWindow(window, "Workspace AHB diagnostic");
    }
    ~Direct() override {
        if (!layer) return;
        auto* transaction = ASurfaceTransaction_create();
        ASurfaceTransaction_reparent(transaction, layer, nullptr);
        ASurfaceTransaction_apply(transaction);
        ASurfaceTransaction_delete(transaction);
        ASurfaceControl_release(layer);
    }
    int frame(int index) override {
        if (!layer) return -1;
        const auto& slot = slots[index % slots.size()];
        if (!slot->retired()) return 0;
        int fence = -1;
        if (writer) {
            if (!writer->fill(slot->buffer, index, async, fence)) return -1;
        } else {
            AHardwareBuffer_Desc desc{};
            AHardwareBuffer_describe(slot->buffer, &desc);
            void* memory;
            if (AHardwareBuffer_lock(slot->buffer, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, nullptr, &memory))
                return -1;
            color_rows(memory, width, height, desc.stride, index);
            if (AHardwareBuffer_unlock(slot->buffer, async ? &fence : nullptr)) return -1;
        }
        int release = slot->release.exchange(-2, std::memory_order_acq_rel);
        if (release >= 0) close(release);
        auto* transaction = ASurfaceTransaction_create();
        ARect source{0, 0, width, height}, destination{0, 0, surface_width, surface_height};
        ASurfaceTransaction_setGeometry(transaction, layer, source, destination, 0);
        ASurfaceTransaction_setBufferTransparency(transaction, layer, ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
        ASurfaceTransaction_setBufferDataSpace(transaction, layer, ADATASPACE_SRGB);
        ASurfaceTransaction_setVisibility(transaction, layer, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
        submit(transaction, layer, slot->buffer, fence, new std::shared_ptr<Slot>(slot), Slot::retired_callback);
        ASurfaceTransaction_apply(transaction);
        ASurfaceTransaction_delete(transaction);
        return 1;
    }
};
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_w57736e_walden_display_NativeDisplay_run(JNIEnv* env, jobject, jobject surface, jint path,
                                                jint width, jint height, jint hz, jint cap,
                                                jint count, jboolean acquire, jint seconds, jint statistics,
                                                jobject callback, jlong token)
{
    Window window(ANativeWindow_fromSurface(env, surface), ANativeWindow_release);
    if (!window) return env->NewStringUTF("Surface unavailable");
    if (width == 0) width = ANativeWindow_getWidth(window.get());
    if (height == 0) height = ANativeWindow_getHeight(window.get());
    if (width < 1 || height < 1 || width > 8192 || height > 8192) return env->NewStringUTF("Invalid extent");
    ANativeWindow_setFrameRate(window.get(), float(hz), ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
    std::unique_ptr<Renderer> renderer;
    if (path == 0) renderer = std::make_unique<Direct>(window.get(), width, height, count, acquire);
    else if (path == 1) renderer = std::make_unique<Egl>(window.get(), width, height);
    else if (path == 2) renderer = std::make_unique<Software>(window.get(), width, height);
    else if (path == 4) renderer = vulkan_renderer(window.get(), width, height, count);
    else if (path == 5) renderer = std::make_unique<Direct>(window.get(), width, height, count, acquire, vulkan_buffer_writer());
    else return env->NewStringUTF("Headless");
    renderer->actual_extent(width, height);
    auto begin = Clock::now();
    const auto step = std::chrono::nanoseconds(1000000000L / (cap > 0 ? cap : hz));
    auto sample_time = begin;
    const auto interval = std::chrono::seconds(statistics);
    int sample_frames = 0;
    jmethodID report = nullptr;
    if (statistics > 0) {
        jclass type = env->GetObjectClass(callback);
        report = env->GetMethodID(type, "onSample", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(type);
        if (env->ExceptionCheck()) return nullptr;
    }
    int submitted = 0;
    for (int frame = 0; epoch.load() == token && Clock::now() - begin < std::chrono::seconds(seconds); ++frame) {
        int result = renderer->frame(submitted);
        if (result < 0) return env->NewStringUTF("Renderer ended before its presentation target");
        submitted += result;
        if (report) {
            const auto now = Clock::now();
            if (now - sample_time >= interval) {
                const double slice = std::chrono::duration<double>(now - sample_time).count();
                const int frames = submitted - sample_frames;
                char text[96];
                snprintf(text, sizeof(text), "%d submitted in %.2f s (%.1f submissions/s)", frames, slice, frames / slice);
                jstring line = env->NewStringUTF(text);
                if (!line) return nullptr;
                env->CallVoidMethod(callback, report, line);
                env->DeleteLocalRef(line);
                if (env->ExceptionCheck()) return nullptr;
                sample_time = now;
                sample_frames = submitted;
            }
        }
        std::this_thread::sleep_until(begin + step * (frame + 1));
    }
    const double elapsed = std::chrono::duration<double>(Clock::now() - begin).count();
    char summary[160];
    snprintf(summary, sizeof(summary), "%dx%d display, %d submitted in %.2f s (%.1f submissions/s)",
        width, height, submitted, elapsed, elapsed > 0 ? submitted / elapsed : 0);
    return env->NewStringUTF(summary);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_w57736e_walden_display_NativeDisplay_begin(JNIEnv*, jobject)
{
    return ++epoch;
}

extern "C" JNIEXPORT void JNICALL
Java_com_w57736e_walden_display_NativeDisplay_stop(JNIEnv*, jobject, jlong token)
{
    epoch.compare_exchange_strong(token, token + 1);
}
