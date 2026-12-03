// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <android/rect.h>
#include <android/native_window.h>
#include <wayland-util.h>

struct BufferCrop {
    ARect rect{};
    int transform = 0;
    ARect topEdgePixel() const {
        const bool rotated = transform & ANATIVEWINDOW_TRANSFORM_ROTATE_90;
        const int width = rect.right - rect.left, height = rect.bottom - rect.top;
        int x = rotated ? 0 : width / 2, y = rotated ? height / 2 : 0;
        x = rect.left + ((transform & ANATIVEWINDOW_TRANSFORM_MIRROR_HORIZONTAL) ? width - 1 - x : x);
        y = rect.top + ((transform & ANATIVEWINDOW_TRANSFORM_MIRROR_VERTICAL) ? height - 1 - y : y);
        return {x, y, x + 1, y + 1};
    }
    bool operator==(const BufferCrop& other) const {
        return transform == other.transform && rect.left == other.rect.left && rect.top == other.rect.top &&
            rect.right == other.rect.right && rect.bottom == other.rect.bottom;
    }
};

struct ViewportState {
    wl_fixed_t x = 0, y = 0, width = -256, height = -256;
    int dstWidth = -1, dstHeight = -1, scale = 1, transform = 0;
    bool operator==(const ViewportState&) const = default;
};
