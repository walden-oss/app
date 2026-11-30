// SPDX-License-Identifier: GPL-2.0-or-later
#include "renderers.h"
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>
#include <cerrno>
#include <cstring>
#include <map>
#include <memory>
#include <vector>

namespace {
class VulkanWriter final : public BufferWriter {
    struct Image {
        VkImage image = VK_NULL_HANDLE;
        VkDeviceMemory memory = VK_NULL_HANDLE;
        VkCommandBuffer commands = VK_NULL_HANDLE;
        VkFence flight = VK_NULL_HANDLE;
        VkSemaphore completion = VK_NULL_HANDLE;
        bool produced = false;
    };
    VkInstance instance = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    VkCommandPool pool = VK_NULL_HANDLE;
    uint32_t family = 0;
    bool ready = false;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID properties = nullptr;
    PFN_vkGetSemaphoreFdKHR export_fd = nullptr;
    std::map<AHardwareBuffer*, Image> imported;

    bool connect() {
        VkApplicationInfo app{};
        app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
        app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo description{};
        description.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
        description.pApplicationInfo = &app;
        if (vkCreateInstance(&description, nullptr, &instance) != VK_SUCCESS) return false;
        uint32_t count = 0;
        if (vkEnumeratePhysicalDevices(instance, &count, nullptr) != VK_SUCCESS || !count) return false;
        std::vector<VkPhysicalDevice> adapters(count);
        if (vkEnumeratePhysicalDevices(instance, &count, adapters.data()) != VK_SUCCESS) return false;
        for (auto adapter : adapters) {
            uint32_t count = 0;
            if (vkEnumerateDeviceExtensionProperties(adapter, nullptr, &count, nullptr) != VK_SUCCESS) continue;
            std::vector<VkExtensionProperties> extensions(count);
            if (vkEnumerateDeviceExtensionProperties(adapter, nullptr, &count, extensions.data()) != VK_SUCCESS) continue;
            const auto has = [&](const char* name) {
                for (const auto& extension : extensions) if (strcmp(extension.extensionName, name) == 0) return true;
                return false;
            };
            const char* required[] = {VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
                VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME, VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME};
            if (!has(required[0]) || !has(required[1])) continue;
            uint32_t queues = 0;
            vkGetPhysicalDeviceQueueFamilyProperties(adapter, &queues, nullptr);
            std::vector<VkQueueFamilyProperties> families(queues);
            vkGetPhysicalDeviceQueueFamilyProperties(adapter, &queues, families.data());
            uint32_t i = 0;
            while (i < queues && !(families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ++i;
            if (i == queues) continue;
            const float priority = 1.f;
            VkDeviceQueueCreateInfo request{};
            request.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
            request.queueFamilyIndex = i;
            request.queueCount = 1;
            request.pQueuePriorities = &priority;
            VkDeviceCreateInfo create{};
            create.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
            create.queueCreateInfoCount = 1;
            create.pQueueCreateInfos = &request;
            create.enabledExtensionCount = has(required[2]) ? 3 : 2;
            create.ppEnabledExtensionNames = required;
            if (vkCreateDevice(adapter, &create, nullptr, &device) != VK_SUCCESS) continue;
            family = i;
            vkGetDeviceQueue(device, family, 0, &queue);
            properties = reinterpret_cast<PFN_vkGetAndroidHardwareBufferPropertiesANDROID>(
                vkGetDeviceProcAddr(device, "vkGetAndroidHardwareBufferPropertiesANDROID"));
            VkPhysicalDeviceExternalSemaphoreInfo request_sync{};
            request_sync.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO;
            request_sync.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
            VkExternalSemaphoreProperties sync{};
            sync.sType = VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES;
            vkGetPhysicalDeviceExternalSemaphoreProperties(adapter, &request_sync, &sync);
            if (has(required[2]) && (sync.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT))
                export_fd = reinterpret_cast<PFN_vkGetSemaphoreFdKHR>(vkGetDeviceProcAddr(device, "vkGetSemaphoreFdKHR"));
            VkCommandPoolCreateInfo commands{};
            commands.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
            commands.queueFamilyIndex = family;
            commands.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
            return properties && vkCreateCommandPool(device, &commands, nullptr, &pool) == VK_SUCCESS;
        }
        return false;
    }

    bool import(AHardwareBuffer* buffer, Image& result) {
        VkAndroidHardwareBufferFormatPropertiesANDROID format{};
        format.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID;
        VkAndroidHardwareBufferPropertiesANDROID info{};
        info.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID;
        info.pNext = &format;
        if (properties(device, buffer, &info) != VK_SUCCESS || !info.memoryTypeBits ||
            format.format != VK_FORMAT_R8G8B8A8_UNORM) return false;
        AHardwareBuffer_Desc desc{};
        AHardwareBuffer_describe(buffer, &desc);
        VkExternalMemoryImageCreateInfo external{};
        external.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO;
        external.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
        VkImageCreateInfo spec{};
        spec.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
        spec.pNext = &external;
        spec.imageType = VK_IMAGE_TYPE_2D;
        spec.format = format.format;
        spec.extent = {desc.width, desc.height, 1};
        spec.mipLevels = spec.arrayLayers = 1;
        spec.samples = VK_SAMPLE_COUNT_1_BIT;
        spec.tiling = VK_IMAGE_TILING_OPTIMAL;
        spec.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        spec.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        spec.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        if (vkCreateImage(device, &spec, nullptr, &result.image) != VK_SUCCESS) return false;
        VkImportAndroidHardwareBufferInfoANDROID native{};
        native.sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID;
        native.buffer = buffer;
        VkMemoryDedicatedAllocateInfo dedicated{};
        dedicated.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO;
        dedicated.pNext = &native;
        dedicated.image = result.image;
        VkMemoryAllocateInfo alloc{};
        alloc.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        alloc.pNext = &dedicated;
        alloc.allocationSize = info.allocationSize;
        alloc.memoryTypeIndex = __builtin_ctz(info.memoryTypeBits);
        if (vkAllocateMemory(device, &alloc, nullptr, &result.memory) != VK_SUCCESS ||
            vkBindImageMemory(device, result.image, result.memory, 0) != VK_SUCCESS) return false;
        VkCommandBufferAllocateInfo command{};
        command.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
        command.commandPool = pool;
        command.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        command.commandBufferCount = 1;
        if (vkAllocateCommandBuffers(device, &command, &result.commands) != VK_SUCCESS) return false;
        VkFenceCreateInfo fence{};
        fence.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
        fence.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        return vkCreateFence(device, &fence, nullptr, &result.flight) == VK_SUCCESS;
    }

public:
    VulkanWriter() { ready = connect(); }
    ~VulkanWriter() override {
        if (device) {
            vkDeviceWaitIdle(device);
            if (pool) vkDestroyCommandPool(device, pool, nullptr);
            for (const auto& entry : imported) {
                const auto& slot = entry.second;
                if (slot.completion) vkDestroySemaphore(device, slot.completion, nullptr);
                if (slot.flight) vkDestroyFence(device, slot.flight, nullptr);
                if (slot.image) vkDestroyImage(device, slot.image, nullptr);
                if (slot.memory) vkFreeMemory(device, slot.memory, nullptr);
            }
            vkDestroyDevice(device, nullptr);
        }
        if (instance) vkDestroyInstance(instance, nullptr);
    }

    uint64_t usage() const override {
        return AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE;
    }

    bool fill(AHardwareBuffer* buffer, int index, bool async, int& fence_fd) override {
        if (!ready) return false;
        auto [row, created] = imported.try_emplace(buffer);
        auto& current = row->second;
        if ((created && !import(buffer, current)) || !current.flight ||
            vkWaitForFences(device, 1, &current.flight, true, 500000000) != VK_SUCCESS) return false;
        VkCommandBufferBeginInfo begin{};
        begin.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        if (vkBeginCommandBuffer(current.commands, &begin) != VK_SUCCESS) return false;
        VkImageMemoryBarrier barrier{};
        barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.oldLayout = current.produced ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcQueueFamilyIndex = current.produced ? VK_QUEUE_FAMILY_FOREIGN_EXT : VK_QUEUE_FAMILY_IGNORED;
        barrier.dstQueueFamilyIndex = current.produced ? family : VK_QUEUE_FAMILY_IGNORED;
        barrier.image = current.image;
        barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vkCmdPipelineBarrier(current.commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &barrier);
        uint32_t rgb = probe_colors[(index / 30) % std::size(probe_colors)];
        const VkClearColorValue color = {{float(rgb & 255) / 255.f, float((rgb >> 8) & 255) / 255.f,
            float((rgb >> 16) & 255) / 255.f, 1.f}};
        vkCmdClearColorImage(current.commands, current.image, barrier.newLayout, &color, 1, &barrier.subresourceRange);
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = 0;
        barrier.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
        barrier.srcQueueFamilyIndex = family;
        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
        vkCmdPipelineBarrier(current.commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
            0, 0, nullptr, 0, nullptr, 1, &barrier);
        if (vkEndCommandBuffer(current.commands) != VK_SUCCESS ||
            vkResetFences(device, 1, &current.flight) != VK_SUCCESS) return false;
        VkSubmitInfo submit{};
        submit.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        submit.commandBufferCount = 1;
        submit.pCommandBuffers = &current.commands;
        if (async && export_fd) {
            if (!current.completion) {
                VkExportSemaphoreCreateInfo exportable{};
                exportable.sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO;
                exportable.handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
                VkSemaphoreCreateInfo semaphore{};
                semaphore.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
                semaphore.pNext = &exportable;
                if (vkCreateSemaphore(device, &semaphore, nullptr, &current.completion) != VK_SUCCESS)
                    current.completion = VK_NULL_HANDLE;
            }
            if (current.completion) {
                submit.signalSemaphoreCount = 1;
                submit.pSignalSemaphores = &current.completion;
            }
        }
        fence_fd = -1;
        current.produced = vkQueueSubmit(queue, 1, &submit, current.flight) == VK_SUCCESS;
        if (!current.produced) return false;
        if (submit.signalSemaphoreCount) {
            VkSemaphoreGetFdInfoKHR data{};
            data.sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR;
            data.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
            data.semaphore = current.completion;
            if (export_fd(device, &data, &fence_fd) == VK_SUCCESS) return true;
            fence_fd = -1;
        }
        if (vkWaitForFences(device, 1, &current.flight, true, 500000000) != VK_SUCCESS) return false;
        if (submit.signalSemaphoreCount) {
            vkDestroySemaphore(device, current.completion, nullptr);
            current.completion = VK_NULL_HANDLE;
        }
        return true;
    }
};
}

std::unique_ptr<BufferWriter> vulkan_buffer_writer()
{
    return std::make_unique<VulkanWriter>();
}
