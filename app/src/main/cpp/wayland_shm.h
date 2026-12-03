// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <android/native_window.h>
#include <memory>

struct wl_shm_buffer;

struct ShmDamage {
    ARect bounds{};
    bool full = false;

    void add(int x, int y, int width, int height);
    void merge(const ShmDamage& other);
};

class WaylandShmOutput {
public:
    std::shared_ptr<ANativeWindow> window;
    bool vectorized = false, transparent = false, fitBuffer = false;
    int targetWidth = 0, targetHeight = 0;

    void set(std::shared_ptr<ANativeWindow> source, int width, int height, int hz);
    void invalidate() { previousWidth = 0; }
    bool present(wl_shm_buffer* source, ShmDamage damage);

private:
    int previousWidth = 0;
    int previousHeight = 0;
    uint32_t previousFormat = 0;
};
