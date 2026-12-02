// SPDX-License-Identifier: GPL-2.0-or-later
#define VK_USE_PLATFORM_ANDROID_KHR
#include "renderers.h"
#include <jni.h>
#include <vulkan/vulkan.h>
#include <algorithm>
#include <array>
#include <vector>

namespace {
struct SwapImage {
    VkImage image = VK_NULL_HANDLE;
    VkSemaphore rendered = VK_NULL_HANDLE;
};

class VulkanRenderer final : public Renderer {
    VkInstance instance = VK_NULL_HANDLE;
    VkSurfaceKHR surface = VK_NULL_HANDLE;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    uint32_t queue_family = 0;
    VkSwapchainKHR swapchain = VK_NULL_HANDLE;
    VkCommandPool pool = VK_NULL_HANDLE;
    VkCommandBuffer commands = VK_NULL_HANDLE;
    VkSemaphore acquired = VK_NULL_HANDLE;
    VkFence flight = VK_NULL_HANDLE;
    VkExtent2D extent{};
    std::vector<SwapImage> images;
    bool live = false;

    bool create_instance(ANativeWindow* window) {
        const char* extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
        VkInstanceCreateInfo create{};
        create.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
        create.enabledExtensionCount = std::size(extensions);
        create.ppEnabledExtensionNames = extensions;
        if (vkCreateInstance(&create, nullptr, &instance) != VK_SUCCESS) return false;
        VkAndroidSurfaceCreateInfoKHR target{};
        target.sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR;
        target.window = window;
        return vkCreateAndroidSurfaceKHR(instance, &target, nullptr, &surface) == VK_SUCCESS;
    }

    bool create_device() {
        uint32_t count = 0;
        if (vkEnumeratePhysicalDevices(instance, &count, nullptr) != VK_SUCCESS) return false;
        std::vector<VkPhysicalDevice> devices(count);
        if (vkEnumeratePhysicalDevices(instance, &count, devices.data()) != VK_SUCCESS) return false;
        for (auto candidate : devices) {
            uint32_t queues = 0;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &queues, nullptr);
            std::vector<VkQueueFamilyProperties> families(queues);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &queues, families.data());
            for (uint32_t i = 0; i < queues; ++i) {
                VkBool32 present = false;
                if (!(families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) ||
                    vkGetPhysicalDeviceSurfaceSupportKHR(candidate, i, surface, &present) != VK_SUCCESS ||
                    !present) continue;
                const float priority = 1.f;
                const char* extension = VK_KHR_SWAPCHAIN_EXTENSION_NAME;
                VkDeviceQueueCreateInfo request{};
                request.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
                request.queueFamilyIndex = i;
                request.queueCount = 1;
                request.pQueuePriorities = &priority;
                VkDeviceCreateInfo create{};
                create.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
                create.queueCreateInfoCount = 1;
                create.pQueueCreateInfos = &request;
                create.enabledExtensionCount = 1;
                create.ppEnabledExtensionNames = &extension;
                if (vkCreateDevice(candidate, &create, nullptr, &device) != VK_SUCCESS) continue;
                physical = candidate;
                queue_family = i;
                vkGetDeviceQueue(device, i, 0, &queue);
                return true;
            }
        }
        return false;
    }

    bool create_swapchain(uint32_t width, uint32_t height, uint32_t requested_images) {
        VkSurfaceCapabilitiesKHR capabilities{};
        if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, surface, &capabilities) != VK_SUCCESS ||
            !(capabilities.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT)) return false;
        extent = capabilities.currentExtent;
        if (extent.width == UINT32_MAX) {
            extent.width = std::clamp(width, capabilities.minImageExtent.width, capabilities.maxImageExtent.width);
            extent.height = std::clamp(height, capabilities.minImageExtent.height, capabilities.maxImageExtent.height);
        }
        uint32_t count = 0;
        if (vkGetPhysicalDeviceSurfaceFormatsKHR(physical, surface, &count, nullptr) != VK_SUCCESS || count == 0)
            return false;
        std::vector<VkSurfaceFormatKHR> formats(count);
        if (vkGetPhysicalDeviceSurfaceFormatsKHR(physical, surface, &count, formats.data()) != VK_SUCCESS) return false;
        auto format = formats.front();
        for (const auto& candidate : formats) {
            if (candidate.format == VK_FORMAT_R8G8B8A8_UNORM &&
                candidate.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                format = candidate;
                break;
            }
        }
        if (format.format == VK_FORMAT_UNDEFINED) format.format = VK_FORMAT_R8G8B8A8_UNORM;
        uint32_t limit = capabilities.maxImageCount ? capabilities.maxImageCount : UINT32_MAX;
        VkSwapchainCreateInfoKHR create{};
        create.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR;
        create.surface = surface;
        create.minImageCount = std::clamp(requested_images, capabilities.minImageCount, limit);
        create.imageFormat = format.format;
        create.imageColorSpace = format.colorSpace;
        create.imageExtent = extent;
        create.imageArrayLayers = 1;
        create.imageUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        create.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
        create.preTransform = capabilities.currentTransform;
        create.compositeAlpha = static_cast<VkCompositeAlphaFlagBitsKHR>(
            capabilities.supportedCompositeAlpha & (~capabilities.supportedCompositeAlpha + 1u));
        create.presentMode = VK_PRESENT_MODE_FIFO_KHR;
        create.clipped = VK_TRUE;
        if (vkCreateSwapchainKHR(device, &create, nullptr, &swapchain) != VK_SUCCESS) return false;
        if (vkGetSwapchainImagesKHR(device, swapchain, &count, nullptr) != VK_SUCCESS) return false;
        std::vector<VkImage> buffers(count);
        if (vkGetSwapchainImagesKHR(device, swapchain, &count, buffers.data()) != VK_SUCCESS) return false;
        VkSemaphoreCreateInfo semaphore{};
        semaphore.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
        images.resize(count);
        for (uint32_t i = 0; i < count; ++i) {
            images[i].image = buffers[i];
            if (vkCreateSemaphore(device, &semaphore, nullptr, &images[i].rendered) != VK_SUCCESS) return false;
        }
        return vkCreateSemaphore(device, &semaphore, nullptr, &acquired) == VK_SUCCESS;
    }

    bool setup_commands() {
        VkCommandPoolCreateInfo create{};
        create.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
        create.queueFamilyIndex = queue_family;
        create.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        if (vkCreateCommandPool(device, &create, nullptr, &pool) != VK_SUCCESS) return false;
        VkCommandBufferAllocateInfo allocate{};
        allocate.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
        allocate.commandPool = pool;
        allocate.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        allocate.commandBufferCount = 1;
        if (vkAllocateCommandBuffers(device, &allocate, &commands) != VK_SUCCESS) return false;
        VkFenceCreateInfo fence{};
        fence.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
        fence.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        return vkCreateFence(device, &fence, nullptr, &flight) == VK_SUCCESS;
    }

public:
    VulkanRenderer(ANativeWindow* window, int width, int height, int count) {
        live = create_instance(window) && create_device() && create_swapchain(width, height, count) && setup_commands();
    }

    ~VulkanRenderer() override {
        if (device) {
            vkDeviceWaitIdle(device);
            if (flight) vkDestroyFence(device, flight, nullptr);
            if (pool) vkDestroyCommandPool(device, pool, nullptr);
            if (acquired) vkDestroySemaphore(device, acquired, nullptr);
            for (const auto& slot : images)
                if (slot.rendered) vkDestroySemaphore(device, slot.rendered, nullptr);
            if (swapchain) vkDestroySwapchainKHR(device, swapchain, nullptr);
            vkDestroyDevice(device, nullptr);
        }
        if (surface) vkDestroySurfaceKHR(instance, surface, nullptr);
        if (instance) vkDestroyInstance(instance, nullptr);
    }

    void actual_extent(int& width, int& height) const override {
        if (live) { width = extent.width; height = extent.height; }
    }

    int frame(int index) override {
        if (!live || vkWaitForFences(device, 1, &flight, VK_TRUE, 500000000) != VK_SUCCESS) return -1;
        uint32_t id;
        auto acquired_result = vkAcquireNextImageKHR(device, swapchain, 100000000, acquired, VK_NULL_HANDLE, &id);
        if (acquired_result == VK_TIMEOUT || acquired_result == VK_NOT_READY) return 0;
        if (acquired_result != VK_SUCCESS && acquired_result != VK_SUBOPTIMAL_KHR) return -1;
        auto& slot = images[id];
        VkCommandBufferBeginInfo begin{};
        begin.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        if (vkBeginCommandBuffer(commands, &begin) != VK_SUCCESS) return -1;
        VkImageMemoryBarrier barrier{};
        barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.image = slot.image;
        barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &barrier);
        uint32_t rgb = probe_colors[(index / 30) % std::size(probe_colors)];
        const VkClearColorValue color = {{float(rgb & 255) / 255.f, float((rgb >> 8) & 255) / 255.f,
            float((rgb >> 16) & 255) / 255.f, 1.f}};
        vkCmdClearColorImage(commands, slot.image, barrier.newLayout, &color, 1, &barrier.subresourceRange);
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = 0;
        barrier.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
            0, 0, nullptr, 0, nullptr, 1, &barrier);
        if (vkEndCommandBuffer(commands) != VK_SUCCESS || vkResetFences(device, 1, &flight) != VK_SUCCESS) return -1;
        const VkPipelineStageFlags stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
        VkSubmitInfo submit{};
        submit.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
        submit.waitSemaphoreCount = 1;
        submit.pWaitSemaphores = &acquired;
        submit.pWaitDstStageMask = &stage;
        submit.commandBufferCount = 1;
        submit.pCommandBuffers = &commands;
        submit.signalSemaphoreCount = 1;
        submit.pSignalSemaphores = &slot.rendered;
        if (vkQueueSubmit(queue, 1, &submit, flight) != VK_SUCCESS) return -1;
        VkPresentInfoKHR present{};
        present.sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR;
        present.waitSemaphoreCount = 1;
        present.pWaitSemaphores = &slot.rendered;
        present.swapchainCount = 1;
        present.pSwapchains = &swapchain;
        present.pImageIndices = &id;
        auto result = vkQueuePresentKHR(queue, &present);
        return result == VK_SUCCESS || result == VK_SUBOPTIMAL_KHR ? 1 : -1;
    }
};
}

std::unique_ptr<Renderer> vulkan_renderer(ANativeWindow* window, int width, int height, int images)
{
    return std::make_unique<VulkanRenderer>(window, width, height, images);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_w57736e_walden_driver_DriverGpuProbe_renderer(JNIEnv* env, jobject)
{
    VkInstanceCreateInfo create{};
    create.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    VkInstance instance = VK_NULL_HANDLE;
    if (vkCreateInstance(&create, nullptr, &instance) != VK_SUCCESS) return nullptr;
    uint32_t count = 0;
    jstring result = nullptr;
    if (vkEnumeratePhysicalDevices(instance, &count, nullptr) == VK_SUCCESS && count && count <= 32) {
        std::vector<VkPhysicalDevice> devices(count);
        if (vkEnumeratePhysicalDevices(instance, &count, devices.data()) == VK_SUCCESS) {
            for (auto device : devices) {
                VkPhysicalDeviceProperties properties{};
                vkGetPhysicalDeviceProperties(device, &properties);
                if (properties.vendorID == 0x13b5 || properties.vendorID == 0x5143 || !result)
                    result = env->NewStringUTF(properties.deviceName);
                if (properties.vendorID == 0x13b5 || properties.vendorID == 0x5143) break;
            }
        }
    }
    vkDestroyInstance(instance, nullptr);
    return result;
}
