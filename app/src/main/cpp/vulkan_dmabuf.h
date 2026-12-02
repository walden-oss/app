// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <android/hardware_buffer.h>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <optional>

class VulkanDmaBuf {
public:
    struct Image;
    enum class CopyStatus { Pending, Ready, Failed };
    struct Frame {
        AHardwareBuffer* buffer;
        int acquire_fence;
        size_t slot;
        bool pending = false;
    };

    explicit VulkanDmaBuf(size_t buffers, bool asynchronous);
    ~VulkanDmaBuf();
    bool supports(bool rgba) const;
    std::shared_ptr<Image> import(int fd, uint32_t width, uint32_t height, uint32_t stride, bool rgba);
    std::optional<Frame> copy(const std::shared_ptr<Image>& source, int fd);
    CopyStatus copy_status(size_t slot);
    void source_complete(size_t slot);
    void release(size_t slot);

private:
    struct Impl;
    std::unique_ptr<Impl> impl;
};
