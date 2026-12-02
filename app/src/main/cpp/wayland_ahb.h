// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <android/hardware_buffer.h>
#include <android/native_window.h>
#include <android/surface_control.h>
#include <wayland-server.h>
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

enum class AhbPresentation { Rejected, Direct, VulkanCopy };

class WaylandAhb {
public:
    WaylandAhb(wl_display* display, ANativeWindow* window, int width, int height, int image_limit, bool acquire, uid_t guest);
    ~WaylandAhb();
    bool start(const std::string& path, bool vulkan, bool implicit_linear);
    void setTarget(ANativeWindow* window, int width, int height, bool resize);
    AhbPresentation present(wl_resource* buffer, int64_t timeline);
    void retire();

private:
    struct Impl;
    std::unique_ptr<Impl> impl;
};
