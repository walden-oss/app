// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once
#include <android/rect.h>
#include <wayland-util.h>

struct BufferCrop {
    ARect rect{};
    int transform = 0;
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
