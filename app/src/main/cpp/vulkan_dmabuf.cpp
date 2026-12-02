// SPDX-License-Identifier: GPL-2.0-or-later
#include "vulkan_dmabuf.h"
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>
#include <linux/dma-buf.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <algorithm>
#include <cstring>
#include <vector>

namespace {
constexpr auto dma_buf = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT;
constexpr auto sync_file = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
constexpr auto rgba8 = VK_FORMAT_R8G8B8A8_UNORM;
constexpr auto bgra8 = VK_FORMAT_B8G8R8A8_UNORM;
constexpr VkImageSubresourceRange color{VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

template <typename T> T info(VkStructureType type) {
    T value{};
    value.sType = type;
    return value;
}

struct Fd {
    int value;
    ~Fd() { if (value >= 0) close(value); }
};

struct Device {
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    VkDevice logical = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    VkCommandPool commands = VK_NULL_HANDLE;
    uint32_t family = 0;
    PFN_vkGetMemoryFdPropertiesKHR fd_properties = nullptr;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID ahb_properties = nullptr;
    PFN_vkImportSemaphoreFdKHR import_fence = nullptr;
    PFN_vkGetSemaphoreFdKHR export_fence = nullptr;
    bool sync_exportable = false;

    ~Device() {
        if (logical) {
            if (commands) vkDestroyCommandPool(logical, commands, nullptr);
            vkDestroyDevice(logical, nullptr);
        }
        if (instance) vkDestroyInstance(instance, nullptr);
    }

    bool setup() {
        auto application = info<VkApplicationInfo>(VK_STRUCTURE_TYPE_APPLICATION_INFO);
        application.apiVersion = VK_API_VERSION_1_2;
        auto create = info<VkInstanceCreateInfo>(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO);
        create.pApplicationInfo = &application;
        if (vkCreateInstance(&create, nullptr, &instance) != VK_SUCCESS) return false;
        uint32_t count = 0;
        if (vkEnumeratePhysicalDevices(instance, &count, nullptr) != VK_SUCCESS || !count) return false;
        std::vector<VkPhysicalDevice> devices(count);
        if (vkEnumeratePhysicalDevices(instance, &count, devices.data()) != VK_SUCCESS) return false;
        const char* required[] = { VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME,
            VK_EXT_EXTERNAL_MEMORY_DMA_BUF_EXTENSION_NAME, VK_EXT_IMAGE_DRM_FORMAT_MODIFIER_EXTENSION_NAME,
            VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
            VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME, VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME };
        for (auto candidate : devices) {
            uint32_t size = 0;
            if (vkEnumerateDeviceExtensionProperties(candidate, nullptr, &size, nullptr) != VK_SUCCESS) continue;
            std::vector<VkExtensionProperties> available(size);
            if (vkEnumerateDeviceExtensionProperties(candidate, nullptr, &size, available.data()) != VK_SUCCESS) continue;
            if (!std::all_of(std::begin(required), std::end(required), [&](const char* name) {
                return std::any_of(available.begin(), available.end(), [&](const auto& ext) {
                    return std::strcmp(ext.extensionName, name) == 0;
                });
            })) continue;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &size, nullptr);
            std::vector<VkQueueFamilyProperties> families(size);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &size, families.data());
            const auto graphics = std::find_if(families.begin(), families.end(), [](const auto& entry) {
                return entry.queueFlags & VK_QUEUE_GRAPHICS_BIT;
            });
            if (graphics == families.end()) continue;
            auto sync = info<VkPhysicalDeviceExternalSemaphoreInfo>(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO);
            sync.handleType = sync_file;
            auto features = info<VkExternalSemaphoreProperties>(VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES);
            vkGetPhysicalDeviceExternalSemaphoreProperties(candidate, &sync, &features);
            if (!(features.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_IMPORTABLE_BIT)) continue;
            family = static_cast<uint32_t>(graphics - families.begin());
            const float priority = 1.f;
            auto queue_info = info<VkDeviceQueueCreateInfo>(VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO);
            queue_info.queueFamilyIndex = family;
            queue_info.queueCount = 1;
            queue_info.pQueuePriorities = &priority;
            auto device_info = info<VkDeviceCreateInfo>(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO);
            device_info.queueCreateInfoCount = 1;
            device_info.pQueueCreateInfos = &queue_info;
            device_info.enabledExtensionCount = std::size(required);
            device_info.ppEnabledExtensionNames = required;
            if (vkCreateDevice(candidate, &device_info, nullptr, &logical) != VK_SUCCESS) continue;
            physical = candidate;
            vkGetDeviceQueue(logical, family, 0, &queue);
            fd_properties = reinterpret_cast<PFN_vkGetMemoryFdPropertiesKHR>(
                vkGetDeviceProcAddr(logical, "vkGetMemoryFdPropertiesKHR"));
            ahb_properties = reinterpret_cast<PFN_vkGetAndroidHardwareBufferPropertiesANDROID>(
                vkGetDeviceProcAddr(logical, "vkGetAndroidHardwareBufferPropertiesANDROID"));
            import_fence = reinterpret_cast<PFN_vkImportSemaphoreFdKHR>(
                vkGetDeviceProcAddr(logical, "vkImportSemaphoreFdKHR"));
            export_fence = reinterpret_cast<PFN_vkGetSemaphoreFdKHR>(
                vkGetDeviceProcAddr(logical, "vkGetSemaphoreFdKHR"));
            sync_exportable = export_fence &&
                (features.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT);
            auto pool = info<VkCommandPoolCreateInfo>(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO);
            pool.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
            pool.queueFamilyIndex = family;
            return fd_properties && ahb_properties && import_fence &&
                vkCreateCommandPool(logical, &pool, nullptr, &commands) == VK_SUCCESS;
        }
        return false;
    }

    bool supports(VkFormat format) const {
        auto modifiers = info<VkDrmFormatModifierPropertiesListEXT>(VK_STRUCTURE_TYPE_DRM_FORMAT_MODIFIER_PROPERTIES_LIST_EXT);
        auto properties = info<VkFormatProperties2>(VK_STRUCTURE_TYPE_FORMAT_PROPERTIES_2);
        properties.pNext = &modifiers;
        vkGetPhysicalDeviceFormatProperties2(physical, format, &properties);
        std::vector<VkDrmFormatModifierPropertiesEXT> entries(modifiers.drmFormatModifierCount);
        modifiers.pDrmFormatModifierProperties = entries.data();
        vkGetPhysicalDeviceFormatProperties2(physical, format, &properties);
        if (!std::any_of(entries.begin(), entries.end(), [&](const auto& entry) {
            return entry.drmFormatModifier == 0 && entry.drmFormatModifierPlaneCount == 1 &&
                (entry.drmFormatModifierTilingFeatures &
                    (format == rgba8 ? VK_FORMAT_FEATURE_TRANSFER_SRC_BIT : VK_FORMAT_FEATURE_BLIT_SRC_BIT));
        })) return false;
        VkFormatProperties output{};
        vkGetPhysicalDeviceFormatProperties(physical, rgba8, &output);
        if (format != rgba8 && !(output.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT)) return false;
        auto linear = info<VkPhysicalDeviceImageDrmFormatModifierInfoEXT>(
            VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_DRM_FORMAT_MODIFIER_INFO_EXT);
        auto external = info<VkPhysicalDeviceExternalImageFormatInfo>(
            VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO);
        external.handleType = dma_buf;
        external.pNext = &linear;
        auto request = info<VkPhysicalDeviceImageFormatInfo2>(VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2);
        request.pNext = &external;
        request.format = format;
        request.type = VK_IMAGE_TYPE_2D;
        request.tiling = VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT;
        request.usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        auto sharing = info<VkExternalImageFormatProperties>(VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES);
        auto result = info<VkImageFormatProperties2>(VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2);
        result.pNext = &sharing;
        return vkGetPhysicalDeviceImageFormatProperties2(physical, &request, &result) == VK_SUCCESS &&
            (sharing.externalMemoryProperties.externalMemoryFeatures & VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT);
    }
};

int export_read_fence(int fd) {
    dma_buf_export_sync_file fence{DMA_BUF_SYNC_READ, -1};
    return ioctl(fd, DMA_BUF_IOCTL_EXPORT_SYNC_FILE, &fence) == 0 ? fence.fd : -1;
}
}

struct VulkanDmaBuf::Image {
    std::shared_ptr<Device> owner;
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkFormat format;
    VkExtent3D extent;
    explicit Image(std::shared_ptr<Device> device, VkFormat type, VkExtent3D size)
        : owner(std::move(device)), format(type), extent(size) {}
    ~Image() {
        if (image) vkDestroyImage(owner->logical, image, nullptr);
        if (memory) vkFreeMemory(owner->logical, memory, nullptr);
    }

    bool create(VkImageTiling tiling, VkImageUsageFlags usage,
        VkExternalMemoryHandleTypeFlagBits handle, const void* layout = nullptr) {
        auto external = info<VkExternalMemoryImageCreateInfo>(VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO);
        external.handleTypes = handle;
        external.pNext = layout;
        auto spec = info<VkImageCreateInfo>(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO);
        spec.pNext = &external;
        spec.imageType = VK_IMAGE_TYPE_2D;
        spec.format = format;
        spec.extent = extent;
        spec.mipLevels = spec.arrayLayers = 1;
        spec.samples = VK_SAMPLE_COUNT_1_BIT;
        spec.tiling = tiling;
        spec.usage = usage;
        return vkCreateImage(owner->logical, &spec, nullptr, &image) == VK_SUCCESS;
    }

    bool allocate(VkDeviceSize bytes, uint32_t types, const void* import, Fd* fd = nullptr) {
        if (!types) return false;
        auto dedicated = info<VkMemoryDedicatedAllocateInfo>(VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO);
        dedicated.image = image;
        dedicated.pNext = import;
        auto request = info<VkMemoryAllocateInfo>(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO);
        request.pNext = &dedicated;
        request.allocationSize = bytes;
        request.memoryTypeIndex = static_cast<uint32_t>(__builtin_ctz(types));
        if (vkAllocateMemory(owner->logical, &request, nullptr, &memory) != VK_SUCCESS) return false;
        if (fd) fd->value = -1;  // Vulkan now owns the imported descriptor.
        return vkBindImageMemory(owner->logical, image, memory, 0) == VK_SUCCESS;
    }

    VkImageMemoryBarrier transfer(bool acquire, bool output, bool initial = false) const {
        auto barrier = info<VkImageMemoryBarrier>(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER);
        const auto layout = output ? VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        const auto access = output ? VK_ACCESS_TRANSFER_WRITE_BIT : VK_ACCESS_TRANSFER_READ_BIT;
        barrier.oldLayout = acquire ? (initial ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_GENERAL) : layout;
        barrier.newLayout = acquire ? layout : VK_IMAGE_LAYOUT_GENERAL;
        barrier.srcAccessMask = acquire ? 0 : access;
        barrier.dstAccessMask = acquire ? access : 0;
        barrier.srcQueueFamilyIndex = acquire ? VK_QUEUE_FAMILY_FOREIGN_EXT : owner->family;
        barrier.dstQueueFamilyIndex = acquire ? owner->family : VK_QUEUE_FAMILY_FOREIGN_EXT;
        if (initial) barrier.srcQueueFamilyIndex = barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.image = image;
        barrier.subresourceRange = color;
        return barrier;
    }
};

struct VulkanDmaBuf::Impl {
    struct Slot {
        std::unique_ptr<Image> image;
        std::shared_ptr<Image> source;
        AHardwareBuffer* buffer = nullptr;
        VkCommandBuffer command = VK_NULL_HANDLE;
        VkSemaphore acquire = VK_NULL_HANDLE;
        VkSemaphore completion = VK_NULL_HANDLE;
        VkFence flight = VK_NULL_HANDLE;
        bool leased = false, produced = false, pending = false;
        explicit Slot(const std::shared_ptr<Device>& device, VkExtent3D size)
            : image(std::make_unique<Image>(device, rgba8, size)) {}

        ~Slot() {
            const auto& device = image->owner;
            if (command) vkFreeCommandBuffers(device->logical, device->commands, 1, &command);
            if (acquire) vkDestroySemaphore(device->logical, acquire, nullptr);
            if (completion) vkDestroySemaphore(device->logical, completion, nullptr);
            if (flight) vkDestroyFence(device->logical, flight, nullptr);
            image.reset();
            if (buffer) AHardwareBuffer_release(buffer);
        }

        bool setup(bool asynchronous) {
            const auto& device = image->owner;
            AHardwareBuffer_Desc description{};
            description.width = image->extent.width;
            description.height = image->extent.height;
            description.layers = 1;
            description.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
            description.usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
            if (AHardwareBuffer_allocate(&description, &buffer)) return false;
            auto format = info<VkAndroidHardwareBufferFormatPropertiesANDROID>(
                VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID);
            auto properties = info<VkAndroidHardwareBufferPropertiesANDROID>(
                VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID);
            properties.pNext = &format;
            if (device->ahb_properties(device->logical, buffer, &properties) != VK_SUCCESS || format.format != rgba8)
                return false;
            if (!image->create(VK_IMAGE_TILING_OPTIMAL, VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
                VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID)) return false;
            auto import = info<VkImportAndroidHardwareBufferInfoANDROID>(
                VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID);
            import.buffer = buffer;
            if (!image->allocate(properties.allocationSize, properties.memoryTypeBits, &import)) return false;
            auto commands = info<VkCommandBufferAllocateInfo>(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO);
            commands.commandPool = device->commands;
            commands.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
            commands.commandBufferCount = 1;
            auto semaphore = info<VkSemaphoreCreateInfo>(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            auto fence = info<VkFenceCreateInfo>(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            if (vkAllocateCommandBuffers(device->logical, &commands, &command) != VK_SUCCESS ||
                vkCreateSemaphore(device->logical, &semaphore, nullptr, &acquire) != VK_SUCCESS ||
                vkCreateFence(device->logical, &fence, nullptr, &flight) != VK_SUCCESS) return false;
            if (asynchronous) {
                auto exportable = info<VkExportSemaphoreCreateInfo>(VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO);
                exportable.handleTypes = sync_file;
                semaphore.pNext = &exportable;
                if (vkCreateSemaphore(device->logical, &semaphore, nullptr, &completion) != VK_SUCCESS) return false;
            }
            return true;
        }
    };

    std::shared_ptr<Device> device = std::make_shared<Device>();
    std::vector<std::unique_ptr<Slot>> slots;
    std::vector<std::weak_ptr<Image>> inputs;
    size_t limit;
    bool asynchronous;
    bool rgba = false, bgra = false;
    VkExtent3D output_size{};

    Impl(size_t buffers, bool async) : limit(std::clamp(buffers, size_t(2), size_t(8))), asynchronous(async) {
        if (!device->setup()) return;
        asynchronous &= device->sync_exportable;
        rgba = device->supports(rgba8);
        bgra = device->supports(bgra8);
    }

    ~Impl() { if (device->logical && !slots.empty()) vkDeviceWaitIdle(device->logical); }

    static bool same_size(VkExtent3D a, VkExtent3D b) {
        return a.width == b.width && a.height == b.height;
    }

    bool in_flight(const Slot& slot) const {
        return slot.pending && vkGetFenceStatus(device->logical, slot.flight) != VK_SUCCESS;
    }

    size_t find_slot(VkExtent3D size) {
        size_t reusable = slots.size();
        size_t matching = slots.size();
        const bool changed = !same_size(output_size, size);
        output_size = size;
        for (size_t i = 0; i < slots.size(); ++i) {
            auto& slot = slots[i];
            if (slot && (slot->leased || in_flight(*slot))) continue;
            if (slot && same_size(slot->image->extent, size)) {
                if (!changed) return i;
                matching = i;
            } else {
                slot.reset();
                reusable = i;
            }
        }
        if (matching < slots.size()) return matching;
        if (reusable == slots.size() && slots.size() >= limit) return limit;
        auto slot = std::make_unique<Slot>(device, size);
        if (!slot->setup(asynchronous)) return limit;
        if (reusable == slots.size()) slots.push_back(std::move(slot));
        else slots[reusable] = std::move(slot);
        return reusable;
    }

};

VulkanDmaBuf::VulkanDmaBuf(size_t buffers, bool asynchronous)
    : impl(std::make_unique<Impl>(buffers, asynchronous)) {}
VulkanDmaBuf::~VulkanDmaBuf() = default;
bool VulkanDmaBuf::supports(bool rgba) const { return rgba ? impl->rgba : impl->bgra; }

std::shared_ptr<VulkanDmaBuf::Image> VulkanDmaBuf::import(
    int fd, uint32_t width, uint32_t height, uint32_t stride, bool rgba) {
    if (!supports(rgba) || !width || !height || width > 8192 || height > 8192 ||
        stride < width * 4 || stride % 4) return {};
    std::erase_if(impl->inputs, [](const auto& image) { return image.expired(); });
    if (impl->inputs.size() >= 48) return {};
    struct stat stat{};
    if (fstat(fd, &stat) || stat.st_size < 0 ||
        static_cast<uint64_t>(stride) * height > static_cast<uint64_t>(stat.st_size)) return {};
    Fd identity{export_read_fence(fd)};
    if (identity.value < 0) return {};
    auto& device = impl->device;
    auto result = std::make_shared<Image>(device, rgba ? rgba8 : bgra8, VkExtent3D{width, height, 1});
    VkSubresourceLayout plane{};
    plane.rowPitch = stride;
    auto layout = info<VkImageDrmFormatModifierExplicitCreateInfoEXT>(
        VK_STRUCTURE_TYPE_IMAGE_DRM_FORMAT_MODIFIER_EXPLICIT_CREATE_INFO_EXT);
    layout.drmFormatModifierPlaneCount = 1;
    layout.pPlaneLayouts = &plane;
    if (!result->create(VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT, VK_IMAGE_USAGE_TRANSFER_SRC_BIT, dma_buf, &layout))
        return {};
    VkMemoryRequirements requirements{};
    vkGetImageMemoryRequirements(device->logical, result->image, &requirements);
    if (requirements.size > static_cast<uint64_t>(stat.st_size)) return {};
    auto memory = info<VkMemoryFdPropertiesKHR>(VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR);
    if (device->fd_properties(device->logical, dma_buf, fd, &memory) != VK_SUCCESS) return {};
    Fd descriptor{fcntl(fd, F_DUPFD_CLOEXEC, 0)};
    if (descriptor.value < 0) return {};
    auto import = info<VkImportMemoryFdInfoKHR>(VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR);
    import.handleType = dma_buf;
    import.fd = descriptor.value;
    if (!result->allocate(static_cast<VkDeviceSize>(stat.st_size),
        requirements.memoryTypeBits & memory.memoryTypeBits, &import, &descriptor)) return {};
    impl->inputs.emplace_back(result);
    return result;
}

std::optional<VulkanDmaBuf::Frame> VulkanDmaBuf::copy(const std::shared_ptr<Image>& source, int fd) {
    auto& device = *impl->device;
    Fd acquire{export_read_fence(fd)};
    if (acquire.value < 0) return {};
    size_t index = impl->find_slot(source->extent);
    if (index >= impl->slots.size()) return {};
    auto& slot = *impl->slots[index];
    slot.pending = false;
    slot.source.reset();
    if (vkResetCommandBuffer(slot.command, 0) != VK_SUCCESS) return {};
    auto begin = info<VkCommandBufferBeginInfo>(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
    begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vkBeginCommandBuffer(slot.command, &begin) != VK_SUCCESS) return {};
    VkImageMemoryBarrier acquire_images[] = {source->transfer(true, false), slot.image->transfer(true, true, !slot.produced)};
    vkCmdPipelineBarrier(slot.command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
        0, 0, nullptr, 0, nullptr, std::size(acquire_images), acquire_images);
    const VkImageSubresourceLayers layers{VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    if (source->format == rgba8) {
        const VkImageCopy region{layers, {}, layers, {}, source->extent};
        vkCmdCopyImage(slot.command, source->image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            slot.image->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    } else {
        const VkOffset3D end{static_cast<int>(source->extent.width), static_cast<int>(source->extent.height), 1};
        const VkImageBlit region{layers, {{}, end}, layers, {{}, end}};
        vkCmdBlitImage(slot.command, source->image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            slot.image->image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, VK_FILTER_NEAREST);
    }
    VkImageMemoryBarrier release_images[] = {source->transfer(false, false), slot.image->transfer(false, true)};
    vkCmdPipelineBarrier(slot.command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
        0, 0, nullptr, 0, nullptr, std::size(release_images), release_images);
    if (vkEndCommandBuffer(slot.command) != VK_SUCCESS || vkResetFences(device.logical, 1, &slot.flight) != VK_SUCCESS)
        return {};
    auto imported = info<VkImportSemaphoreFdInfoKHR>(VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_FD_INFO_KHR);
    imported.semaphore = slot.acquire;
    imported.flags = VK_SEMAPHORE_IMPORT_TEMPORARY_BIT;
    imported.handleType = sync_file;
    imported.fd = acquire.value;
    if (device.import_fence(device.logical, &imported) != VK_SUCCESS) return {};
    acquire.value = -1;
    const VkPipelineStageFlags stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
    auto submit = info<VkSubmitInfo>(VK_STRUCTURE_TYPE_SUBMIT_INFO);
    submit.waitSemaphoreCount = 1;
    submit.pWaitSemaphores = &slot.acquire;
    submit.pWaitDstStageMask = &stage;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &slot.command;
    if (slot.completion) {
        submit.signalSemaphoreCount = 1;
        submit.pSignalSemaphores = &slot.completion;
    }
    if (vkQueueSubmit(device.queue, 1, &submit, slot.flight) != VK_SUCCESS) return {};
    slot.pending = slot.produced = true;
    slot.source = source;
    int fence = -1;
    if (slot.completion) {
        auto request = info<VkSemaphoreGetFdInfoKHR>(VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR);
        request.semaphore = slot.completion;
        request.handleType = sync_file;
        if (device.export_fence(device.logical, &request, &fence) == VK_SUCCESS) {
            slot.leased = true;
            return Frame{slot.buffer, fence, index};
        }
    }
    slot.leased = true;
    return Frame{slot.buffer, -1, index, true};
}

VulkanDmaBuf::CopyStatus VulkanDmaBuf::copy_status(size_t index) {
    auto& slot = *impl->slots[index];
    auto& device = *impl->device;
    const auto status = vkGetFenceStatus(device.logical, slot.flight);
    if (status == VK_NOT_READY) return CopyStatus::Pending;
    slot.pending = false;
    if (slot.completion) {
        vkDestroySemaphore(device.logical, slot.completion, nullptr);
        slot.completion = VK_NULL_HANDLE;
    }
    return status == VK_SUCCESS ? CopyStatus::Ready : CopyStatus::Failed;
}

void VulkanDmaBuf::source_complete(size_t index) {
    impl->slots[index]->source.reset();
}

void VulkanDmaBuf::release(size_t index) {
    auto& slot = impl->slots[index];
    slot->leased = false;
    if (impl->in_flight(*slot)) return;
    slot->source.reset();
    if (!Impl::same_size(slot->image->extent, impl->output_size)) slot.reset();
}
