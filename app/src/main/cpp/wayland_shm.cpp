// SPDX-License-Identifier: GPL-2.0-or-later
#include "wayland_shm.h"
#include <wayland-server-protocol.h>
#include <algorithm>
#include <cstdint>
#include <cstring>
#include <limits>
#include <utility>
#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace {
void copy_rgbx(uint32_t* target, const uint32_t* row, int count) {
    for (int x = 0; x < count; ++x) {
        uint32_t rgb = row[x];
        target[x] = ((rgb & 0xffu) << 16) | ((rgb & 0xff0000u) >> 16) | (rgb & 0xff00u) | 0xff000000u;
    }
}

void copy_rgba(uint32_t* target, const uint32_t* row, int count) {
    for (int x = 0; x < count; ++x) {
        uint32_t pixel = row[x];
        target[x] = ((pixel & 0xffu) << 16) | ((pixel & 0xff0000u) >> 16) | (pixel & 0xff00ff00u);
    }
}

void copy_rgbx_vector(uint32_t* target, const uint32_t* row, int count) {
    int x = 0;
#if defined(__ARM_NEON)
    const auto alpha = vdupq_n_u8(255);
    for (; x + 16 <= count; x += 16) {
        auto channels = vld4q_u8(reinterpret_cast<const uint8_t*>(row + x));
        std::swap(channels.val[0], channels.val[2]);
        channels.val[3] = alpha;
        vst4q_u8(reinterpret_cast<uint8_t*>(target + x), channels);
    }
#elif defined(__SSE2__)
    const auto blue = _mm_set1_epi32(0xff);
    const auto red = _mm_set1_epi32(0xff0000);
    const auto green = _mm_set1_epi32(0xff00);
    const auto alpha = _mm_set1_epi32(static_cast<int>(0xff000000u));
    for (; x + 4 <= count; x += 4) {
        auto pixels = _mm_loadu_si128(reinterpret_cast<const __m128i*>(row + x));
        auto swapped = _mm_or_si128(_mm_slli_epi32(_mm_and_si128(pixels, blue), 16),
            _mm_srli_epi32(_mm_and_si128(pixels, red), 16));
        _mm_storeu_si128(reinterpret_cast<__m128i*>(target + x),
            _mm_or_si128(swapped, _mm_or_si128(_mm_and_si128(pixels, green), alpha)));
    }
#endif
    copy_rgbx(target + x, row + x, count - x);
}

template <auto Copy, uint32_t Clear = 0xff000000u>
void paint(const ANativeWindow_Buffer& output, const ARect& area, const uint8_t* from,
           int copied, int height, int stride) {
    for (int y = area.top; y < area.bottom; ++y) {
        auto* target = static_cast<uint32_t*>(output.bits) + static_cast<size_t>(y) * output.stride;
        auto* first = target + area.left;
        if (y < height && copied > 0) {
            const auto* row = reinterpret_cast<const uint32_t*>(from + static_cast<size_t>(stride) * y);
            Copy(first, row + area.left, copied);
            first += copied;
        }
        std::fill(first, target + area.right, Clear);
    }
}

bool empty(const ARect& rect) {
    return rect.right <= rect.left || rect.bottom <= rect.top;
}
}

void ShmDamage::add(int x, int y, int width, int height) {
    if (full || width <= 0 || height <= 0) return;
    const auto end = [](int first, int length) {
        return static_cast<int>(std::min<int64_t>(static_cast<int64_t>(first) + length, std::numeric_limits<int>::max()));
    };
    merge({{x, y, end(x, width), end(y, height)}, false});
}

void ShmDamage::merge(const ShmDamage& other) {
    full |= other.full;
    if (full || empty(other.bounds)) return;
    if (empty(bounds)) bounds = other.bounds;
    else bounds = {std::min(bounds.left, other.bounds.left), std::min(bounds.top, other.bounds.top),
        std::max(bounds.right, other.bounds.right), std::max(bounds.bottom, other.bounds.bottom)};
}

void WaylandShmOutput::set(std::shared_ptr<ANativeWindow> source, int width, int height, int hz) {
    invalidate();
    window = std::move(source);
    targetWidth = width;
    targetHeight = height;
    if (!window) return;
    ANativeWindow_setFrameRate(window.get(), static_cast<float>(hz), ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
    ANativeWindow_setBuffersGeometry(window.get(), width, height, transparent ? WINDOW_FORMAT_RGBA_8888 : WINDOW_FORMAT_RGBX_8888);
}

bool WaylandShmOutput::present(wl_shm_buffer* source, ShmDamage damage, const BufferCrop& crop, uint32_t* edgeColor) {
    if (!window) return false;
    const int width = crop.rect.right - crop.rect.left, height = crop.rect.bottom - crop.rect.top;
    if (width <= 0 || height <= 0) return false;
    const bool mapped = fitBuffer || crop.transform || crop.rect.left || crop.rect.top ||
        width != wl_shm_buffer_get_width(source) || height != wl_shm_buffer_get_height(source);
    const int stride = wl_shm_buffer_get_stride(source);
    const uint32_t format = wl_shm_buffer_get_format(source);
    if (previousCrop.transform != crop.transform || !previousWidth)
        ANativeWindow_setBuffersTransform(window.get(), crop.transform);
    if ((mapped || previousCrop != crop) && (previousWidth != width || previousHeight != height || previousCrop != crop) &&
        ANativeWindow_setBuffersGeometry(window.get(), mapped ? width : targetWidth, mapped ? height : targetHeight,
            transparent ? WINDOW_FORMAT_RGBA_8888 : WINDOW_FORMAT_RGBX_8888) != 0) return false;
    const int boundsWidth = mapped ? width : targetWidth, boundsHeight = mapped ? height : targetHeight;
    auto area = damage.bounds;
    auto offset = [](int coordinate, int origin) { return std::max(coordinate, 0) - origin; };
    area = {offset(area.left, crop.rect.left), offset(area.top, crop.rect.top),
        offset(area.right, crop.rect.left), offset(area.bottom, crop.rect.top)};
    area.left = std::clamp(area.left, 0, boundsWidth);
    area.right = std::clamp(area.right, 0, boundsWidth);
    area.top = std::clamp(area.top, 0, boundsHeight);
    area.bottom = std::clamp(area.bottom, 0, boundsHeight);
    const bool full = damage.full || empty(area) || previousWidth != width ||
        previousHeight != height || previousFormat != format || previousCrop != crop;
    ANativeWindow_Buffer output{};
    if (ANativeWindow_lock(window.get(), &output, full ? nullptr : &area)) {
        invalidate();
        return false;
    }
    if (full) area = {0, 0, output.width, output.height};
    area.left = std::clamp(area.left, 0, output.width);
    area.right = std::clamp(area.right, area.left, output.width);
    area.top = std::clamp(area.top, 0, output.height);
    area.bottom = std::clamp(area.bottom, area.top, output.height);
    const int copied = std::clamp(width, area.left, area.right) - area.left;
    wl_shm_buffer_begin_access(source);
    const auto* from = static_cast<const uint8_t*>(wl_shm_buffer_get_data(source)) +
        static_cast<size_t>(crop.rect.top) * stride + static_cast<size_t>(crop.rect.left) * 4;
    if (edgeColor) {
        const bool rotated = crop.transform & ANATIVEWINDOW_TRANSFORM_ROTATE_90;
        int x = rotated ? 0 : width / 2, y = rotated ? height / 2 : 0;
        if (crop.transform & ANATIVEWINDOW_TRANSFORM_MIRROR_HORIZONTAL) x = width - 1 - x;
        if (crop.transform & ANATIVEWINDOW_TRANSFORM_MIRROR_VERTICAL) y = height - 1 - y;
        uint32_t pixel;
        std::memcpy(&pixel, from + static_cast<size_t>(y) * stride + static_cast<size_t>(x) * sizeof(pixel), sizeof(pixel));
        if (format == WL_SHM_FORMAT_XRGB8888) pixel |= 0xff000000u;
        if ((pixel >> 24) == UINT8_MAX) *edgeColor = pixel;
    }
    if (transparent && format == WL_SHM_FORMAT_ARGB8888) paint<copy_rgba, 0>(output, area, from, copied, height, stride);
    else if (vectorized) paint<copy_rgbx_vector>(output, area, from, copied, height, stride);
    else paint<copy_rgbx>(output, area, from, copied, height, stride);
    wl_shm_buffer_end_access(source);
    if (ANativeWindow_unlockAndPost(window.get()) != 0) {
        invalidate();
        return false;
    }
    previousWidth = width;
    previousHeight = height;
    previousFormat = format;
    previousCrop = crop;
    return true;
}
