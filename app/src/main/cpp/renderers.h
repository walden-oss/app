#pragma once

#include <android/native_window.h>
#include <cstdint>
#include <memory>

class Renderer {
public:
    virtual ~Renderer() = default;
    virtual int frame(int index) = 0;
    virtual void actual_extent(int&, int&) const {}
};

inline constexpr uint32_t probe_colors[] = {0xffc66b46, 0xff7db887, 0xffe0be7d, 0xff8962bd};
std::unique_ptr<Renderer> vulkan_renderer(ANativeWindow* window, int width, int height, int images);
