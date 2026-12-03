// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <android/hardware_buffer.h>
#include <android/native_window.h>
#include <android/surface_control.h>
#include <wayland-server.h>
#include "wayland_viewport.h"
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>
#include <utility>

enum class AhbPresentation { Rejected, Direct, VulkanCopy };

class WaylandLayer {
public:
    ~WaylandLayer();
    void set(ANativeWindow* target, int w, int h, bool resize);
    ASurfaceControl* control = nullptr;
    uint64_t revision = 0, lastPosted = 0;
    int width = 0, height = 0;
    bool opaque = true;
    BufferCrop lastCrop{};
private:
    ANativeWindow* window = nullptr;
};

class WaylandAhb {
public:
    WaylandAhb(wl_display* display, ANativeWindow* window, int width, int height, int image_limit, bool acquire, uid_t guest);
    ~WaylandAhb();
    bool start(const std::string& path, bool vulkan, bool implicit_linear);
    void setTarget(ANativeWindow* window, int width, int height, bool resize);
    AhbPresentation present(wl_resource* buffer, int64_t timeline, const BufferCrop& crop,
                            const std::shared_ptr<WaylandLayer>& layer, int edgeWindow);
    std::function<void(int, uint32_t)> onEdgeColor;
    static std::pair<int, int> bufferSize(wl_resource* buffer);
    void retire();

private:
    struct Impl;
    std::unique_ptr<Impl> impl;
};
