package com.w57736e.walden.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import com.w57736e.walden.R
import com.w57736e.walden.WorkspaceController
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.DmaHeapAccess
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.Settings
import com.w57736e.walden.tr

private enum class LinuxDialog { Environment, Username }

@Composable
internal fun LinuxSettings(settings: Settings, runtime: RuntimeMode, distribution: Distribution?,
                          controller: WorkspaceController, driverLabel: String?, driverAhb: Boolean,
                          driverNestedHeap: Boolean, save: (Settings) -> Unit,
                          editConfiguration: () -> Unit, openDrivers: () -> Unit) {
    var dialogue by rememberSaveable { mutableStateOf<LinuxDialog?>(null) }
    SettingsPanel(tr(R.string.text_container_runtime)) {
        if (distribution?.chrootOnly == true || distribution?.prootOnly == true) {
            Text(runtime.label, style = MaterialTheme.typography.titleMedium)
            Text(if (distribution.architecture?.emulator != null) tr(R.string.qemu_builtin_required) else runtime.detail(),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (distribution != null) {
            RuntimePicker(distribution.runtimePin, inherited = runtime, label = "",
                useGlobal = { controller.pinRuntime(distribution, null) }) { controller.pinRuntime(distribution, it) }
        } else {
            RuntimePicker(runtime, label = "") { save(settings.copy(runtime = it)) }
        }
        if (runtime == RuntimeMode.Auto || runtime == RuntimeMode.PRoot) {
            ToggleRow(tr(R.string.proot_redirect_ports), tr(R.string.proot_redirect_ports_detail),
                settings.redirectPrivilegedPorts) { save(settings.copy(redirectPrivilegedPorts = it)) }
        }
    }
    if (RuntimeMode.Chroot.available && (distribution == null || !runtime.rootless)) {
        val devices = settings.chrootDevices
        SettingsPanel(tr(R.string.chroot_device_allowlist)) {
            ToggleRow(tr(R.string.chroot_gpu_device), tr(R.string.chroot_gpu_device_detail), devices.gpu) {
                save(settings.copy(chrootDevices = devices.copy(gpu = it)))
            }
            Text(tr(R.string.chroot_dma_heap), style = MaterialTheme.typography.titleSmall)
            ChoiceGroup(DmaHeapAccess.entries, devices.dmaHeap, { save(settings.copy(chrootDevices = devices.copy(dmaHeap = it))) }) {
                Text(tr(when (it) {
                    DmaHeapAccess.Auto -> R.string.chroot_dma_heap_auto
                    DmaHeapAccess.Enabled -> R.string.chroot_dma_heap_enabled
                    DmaHeapAccess.Disabled -> R.string.text_off
                }))
            }
            Text(tr(when (devices.dmaHeap) {
                DmaHeapAccess.Auto -> R.string.chroot_dma_heap_auto_detail
                DmaHeapAccess.Enabled -> R.string.chroot_dma_heap_enabled_detail
                DmaHeapAccess.Disabled -> R.string.chroot_dma_heap_disabled_detail
            }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (devices.dmaHeap != DmaHeapAccess.Disabled) {
                ToggleRow(tr(R.string.chroot_uncached_heap), tr(R.string.chroot_uncached_heap_detail), devices.uncachedDmaHeap) {
                    save(settings.copy(chrootDevices = devices.copy(uncachedDmaHeap = it)))
                }
            }
        }
    }
    SettingsPanel(tr(R.string.guest_user_session)) {
        when {
            distribution?.external != null -> Text(distribution.external.user, style = MaterialTheme.typography.titleMedium)
            distribution?.guestUsername == "" -> Text(tr(R.string.guest_install_account_off),
                style = MaterialTheme.typography.bodyMedium)
            else -> SettingAction(tr(R.string.text_linux_username),
                settings.guestUsername.ifEmpty { distribution?.guestUsername ?: tr(R.string.guest_use_container_account) },
                onClick = { dialogue = LinuxDialog.Username })
        }
    }
    SettingsPanel(tr(R.string.linux_desktop_settings)) {
        ToggleRow(tr(R.string.desktop_show_launch_log), "", settings.desktop.showLaunchLog) {
            save(settings.copy(desktop = settings.desktop.copy(showLaunchLog = it)))
        }
        if (distribution != null) SettingAction(tr(R.string.container_config_title),
            tr(R.string.container_config_summary), onClick = editConfiguration)
        DesktopEnvironmentRow(settings) { dialogue = LinuxDialog.Environment }
    }
    SettingsPanel(tr(R.string.text_graphics_driver)) {
        SettingAction(tr(R.string.text_mesa_driver_file), driverLabel
            ?: settings.panvkIcd.ifEmpty { tr(R.string.text_existing_guest_driver) }, onClick = openDrivers)
        val ahbAvailable = !runtime.rootless && driverAhb && settings.display != DisplayPath.Headless
        if (ahbAvailable) ToggleRow(tr(R.string.text_direct_ahb_output), tr(R.string.text_enable_for_compatible_panvk_wsi_swapchains), settings.desktopAhb) {
            save(settings.copy(desktopAhb = it))
        }
        ToggleRow(tr(R.string.text_asynchronous_acquire_fences), tr(R.string.text_submit_frames_asynchronously_when_supported_by_the_driver), settings.acquireFence) {
            save(settings.copy(acquireFence = it))
        }
        if (ahbAvailable && settings.desktopAhb && driverNestedHeap && settings.chrootDevices.gpu &&
            settings.chrootDevices.dmaHeap != DmaHeapAccess.Disabled) ToggleRow(tr(R.string.text_nested_dma_heap), tr(R.string.text_allow_the_nested_compositor_to_use_the_specified_allocator), settings.nestedDmaHeap) {
            save(settings.copy(nestedDmaHeap = it))
        }
    }
    if (settings.display != DisplayPath.Headless) {
        val tuning = settings.graphicsTuning
        SettingsPanel(tr(R.string.graphics_tuning)) {
            ToggleRow(tr(R.string.graphics_dmabuf), tr(R.string.graphics_dmabuf_detail), tuning.vulkanDmaBuf) {
                save(settings.copy(graphicsTuning = tuning.copy(vulkanDmaBuf = it)))
            }
            ExpandableSettings(tuning.vulkanDmaBuf) {
                ToggleRow(tr(R.string.graphics_implicit_linear), tr(R.string.graphics_implicit_linear_detail),
                    tuning.implicitLinearDmaBuf) {
                    save(settings.copy(graphicsTuning = tuning.copy(implicitLinearDmaBuf = it)))
                }
            }
            ToggleRow(tr(R.string.graphics_frame_timeline), tr(R.string.graphics_frame_timeline_detail), tuning.frameTimeline) {
                save(settings.copy(graphicsTuning = tuning.copy(frameTimeline = it)))
            }
            ToggleRow(tr(R.string.graphics_pace_vulkan), tr(R.string.graphics_pace_vulkan_detail), tuning.paceVulkan) {
                save(settings.copy(graphicsTuning = tuning.copy(paceVulkan = it)))
            }
            ToggleRow(tr(R.string.graphics_faster_shm), tr(R.string.graphics_faster_shm_detail), tuning.fasterShm) {
                save(settings.copy(graphicsTuning = tuning.copy(fasterShm = it)))
            }
        }
    }
    when (dialogue) {
        LinuxDialog.Username -> GuestUsernameDialog(settings.guestUsername, close = { dialogue = null }) { name ->
            save(settings.copy(guestUsername = name))
        }
        LinuxDialog.Environment -> EditDialog(tr(R.string.desktop_environment_overrides), listOf(EditField(tr(R.string.text_environment_variables),
            settings.guestEnvironment.entries.joinToString("\n") { "${it.key}=${it.value}" },
            tr(R.string.text_one_name_value_per_line), multiline = true)), { dialogue = null }) { (text) ->
            val variables = text.lineSequence().filter(String::isNotBlank).associate { line ->
                val sides = line.split('=', limit = 2)
                require(sides.size == 2) { tr(R.string.text_each_line_must_contain_a_variable_name_and_an_equals_sign) }
                sides[0].trim() to sides[1]
            }
            settings.copy(guestEnvironment = variables).validate().also(save)
        }
        null -> Unit
    }
}

@Composable
private fun DesktopEnvironmentRow(settings: Settings, onClick: () -> Unit) {
    SettingAction(tr(R.string.desktop_environment_overrides), tr(R.string.text_1_custom_variables, settings.guestEnvironment.size),
        onClick = onClick)
}
