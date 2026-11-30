// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <android/hardware_buffer.h>
#include <android/native_window.h>
#include <android/surface_control.h>
#include <wayland-server.h>
#include <atomic>
#include <memory>
#include <string>
#include <vector>

class WaylandAhb {
public:
    WaylandAhb(wl_display* display, ANativeWindow* window, int width, int height, int image_limit, bool acquire, uid_t guest);
    ~WaylandAhb();
    bool start(const std::string& path);
    void setTarget(ANativeWindow* window, int width, int height, bool resize);
    bool present(wl_resource* buffer);
    void retire();

private:
    struct Impl;
    std::unique_ptr<Impl> impl;
};
