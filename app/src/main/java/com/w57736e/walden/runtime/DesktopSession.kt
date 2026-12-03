package com.w57736e.walden.runtime

import com.w57736e.walden.R
import com.w57736e.walden.tr

import android.content.Context
import android.os.Process
import com.w57736e.walden.bridge.DeviceBridge
import com.w57736e.walden.bridge.DesktopMedia
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.w57736e.walden.driver.MesaGpu
import com.w57736e.walden.driver.MesaInstall
import com.w57736e.walden.driver.VulkanLoader
import com.w57736e.walden.driver.makeDriverReadable
import com.w57736e.walden.model.DmaHeapAccess
import com.w57736e.walden.model.DisplayPath
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.ProbePreset
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.model.Settings
import com.w57736e.walden.preset.GuestAction
import java.io.File
import java.nio.file.Files
import android.system.Os
import android.system.OsConstants
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import com.w57736e.walden.model.GuestArchitecture
import org.json.JSONObject

internal class DesktopSession(context: Context, val settings: Settings, distribution: Distribution,
    private val preset: ProbePreset? = null, val driver: MesaInstall? = null, rootConfirmed: Boolean = false,
    val action: GuestAction? = null,
    foreground: () -> Boolean,
) : AutoCloseable {
    val containerId = distribution.id
    val outputScale = settings.desktop.outputScale.takeIf { it > 0 } ?: distribution.detectedScale ?: 100
    val hostScale = settings.desktop.outputScale.takeIf { it > 0 } ?: 100
    val windowScale = com.w57736e.walden.display.WindowScale(settings.desktop.renderScale, outputScale)
    val frameLogInterval = if (preset == null) 0 else settings.statisticsSeconds
    val storage: File = Files.createTempDirectory(context.cacheDir.toPath(), "ww-").toFile()
    private val requestedRuntime = distribution.runtime(settings.runtime).let {
        if (it == RuntimeMode.Auto && !rootConfirmed) RuntimeMode.PRoot else it
    }
    private val environment = action?.command?.environment.orEmpty() + settings.guestEnvironment
    private val configuredIcd = settings.panvkIcd.ifEmpty {
        environment["VK_DRIVER_FILES"].orEmpty().ifEmpty { environment["VK_ICD_FILENAMES"].orEmpty() }
    }
    private val configuredTurnip = configuredIcd.contains("freedreno", ignoreCase = true) ||
        configuredIcd.contains("turnip", ignoreCase = true)
    val useAhb = !requestedRuntime.rootless && settings.chrootDevices.gpu &&
        settings.desktopAhb && settings.display != DisplayPath.Headless &&
        (driver?.presentation?.ahb ?: (settings.panvkIcd.isNotEmpty() && !configuredTurnip))
    val socket = File(storage, if (useAhb) "piperella-wayland-0" else "wayland-0")
    val ahbSocket = if (useAhb) File(storage, "ahb") else null
    private val wantsMali = if (driver != null) driver.gpu == MesaGpu.PanVk else
        (configuredIcd.isNotEmpty() && !configuredTurnip) || preset?.mali == true
    private val wantsKgsl = if (driver != null) driver.gpu == MesaGpu.Turnip else configuredTurnip
    val gpuDevice = when {
        wantsMali -> MesaGpu.PanVk.deviceNode
        wantsKgsl -> MesaGpu.Turnip.deviceNode
        else -> null
    }
    val hardwareIcd = driver != null || configuredIcd.isNotEmpty()
    private val stageLoader = (distribution.architecture ?: GuestArchitecture.host) == GuestArchitecture.ARM64 &&
        GuestArchitecture.host == GuestArchitecture.ARM64
    val needsDriverMount get() = driver != null || hardwareIcd && stageLoader
    private val assets = context.assets
    private val useNestedDmaHeap = useAhb && wantsMali && settings.nestedDmaHeap &&
        settings.chrootDevices.dmaHeap != DmaHeapAccess.Disabled && (driver?.presentation?.nestedHeap ?: true)
    private val external = distribution.external
    val guestUid = external?.uid ?: Process.myUid()
    val keymap = context.assets.open("workspace-us.xkb").bufferedReader().use { it.readText() }
    private val mediaLock = Any()
    private var speakerOverride: Boolean? = null
    private val mediaState = MutableStateFlow(DesktopMedia(settings.devices.speaker.enabledFor(
        if (requestedRuntime == RuntimeMode.Auto) RuntimeMode.Chroot else requestedRuntime),
        settings.devices.microphone, settings.devices.camera))
    val media = mediaState.asStateFlow()
    private val liveMedia = settings.desktop.controlsEnabled && settings.display != DisplayPath.Headless
    private val deviceBridge = if (with(settings.devices) {
        liveMedia || mediaState.value.enabled || clipboard || usbAuto || usbDevice.isNotEmpty()
    }) runCatching {
        DeviceBridge(context, File(storage, "workspace-host"), settings.devices, guestUid, foreground)
    }
    else null
    val hasDevices = deviceBridge?.isSuccess == true
    val deviceFailure get() = deviceBridge?.exceptionOrNull()?.localizedMessage

    fun setSpeaker(enabled: Boolean) = synchronized(mediaLock) {
        speakerOverride = enabled
        publishMedia(mediaState.value.copy(speaker = enabled))
    }

    fun setMicrophone(enabled: Boolean) = synchronized(mediaLock) {
        publishMedia(mediaState.value.copy(microphone = enabled))
    }

    fun setCamera(enabled: Boolean) = synchronized(mediaLock) {
        publishMedia(mediaState.value.copy(camera = enabled))
    }

    private fun publishMedia(value: DesktopMedia) {
        deviceBridge?.getOrNull()?.updateMedia(value)
        mediaState.value = value
    }

    fun gpuAccessible(): Boolean = gpuDevice?.let { device ->
        runCatching { Os.close(Os.open(device, OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 0)) }.isSuccess
    } ?: true

    private fun stageDriver(mode: RuntimeMode): File? {
        if (!needsDriverMount) return null
        val direct = mode == RuntimeMode.Chroot
        val target = File(storage, if (direct) "workspace-driver" else "workspace-driver-rootless")
        val guestPayload = if (direct && driver != null) MesaInstall.guestPayload else MesaInstall.guestDirectory
        if (target.isDirectory) return target
        try {
            Files.createDirectory(target.toPath())
            Os.chmod(target.path, 493)
            driver?.let { installed ->
                val source = installed.directory.toPath()
                if (direct) {
                    makeDriverReadable(installed.directory)
                    val manifest = JSONObject(File(installed.directory, "driver.json").readText())
                    manifest.getJSONObject("ICD").put("library_path", "$guestPayload/${installed.gpu.library}")
                    File(target, "driver.json").writeText(manifest.toString())
                } else {
                    // PRoot guests can write bind mounts, so give them their own package contents.
                    Files.walk(source).use { files ->
                        files.filter { it != source }.forEach { entry ->
                            Files.copy(entry, target.toPath().resolve(source.relativize(entry)), NOFOLLOW_LINKS)
                        }
                    }
                }
            }
            if (stageLoader) for (libc in listOf("glibc", "glibc-legacy", "musl")) {
                val loader = File(target, "loader/$libc/libvulkan.so.1")
                loader.parentFile?.mkdirs()
                assets.open("guest-vulkan/$libc/libvulkan.so.1").use { input ->
                    loader.outputStream().use { input.copyTo(it) }
                }
            }
            if (driver?.let { File(it.directory, "lib/libEGL_mesa.so.0").isFile } == true) {
                File(target, "egl.json").writeText(
                    """{"file_format_version":"1.0.0","ICD":{"library_path":"$guestPayload/lib/libEGL_mesa.so.0"}}""")
            } else if (stageLoader && driver?.gpu == MesaGpu.PanVk) {
                val egl = File(target, "egl-compat/libEGL_mesa.so.0")
                egl.parentFile?.mkdir()
                assets.open("guest-egl/mesa-26.2.7-aarch64.so").use { input ->
                    egl.outputStream().use { input.copyTo(it) }
                }
                File(target, "egl-compat.json").writeText(
                    """{"file_format_version":"1.0.0","ICD":{"library_path":"${MesaInstall.guestDirectory}/egl-compat/libEGL_mesa.so.0"}}""")
            }
            makeDriverReadable(target)
            return target
        } catch (error: Exception) {
            target.deleteRecursively()
            throw IllegalStateException(tr(R.string.text_could_not_stage_the_session_driver), error)
        }
    }

    init {
        val x11 = File(storage, ".X11-unix").apply { mkdir() }
        Os.chmod(x11.path, 0x3ff)
    }

    val observeOutput get() = action?.kind == com.w57736e.walden.preset.GuestActionKind.Wayland && settings.desktop.outputScale == 0
    private val outputNamespace = File(storage, "output-namespace")

    fun guestRuntimeDirectory(): File? = when (activeRuntime) {
        null -> null
        RuntimeMode.Chroot -> outputNamespace.takeIf { it.length() in 1..12 }?.readText()?.trim()?.toIntOrNull()
            ?.takeIf { it > 0 }?.let { File("/proc/$it/root/run/user/$guestUid") }
        else -> storage
    }

    fun launchBindings(mode: RuntimeMode, softwareFallback: Boolean): DesktopBindings {
        if (observeOutput && mode == RuntimeMode.Chroot) runCatching { outputNamespace.createNewFile() }
        val hardware = !softwareFallback && (mode.rootless || settings.chrootDevices.gpu)
        return DesktopBindings(storage, useAhb && hardware, hasDevices, wantsMali && hardware, wantsKgsl && hardware,
            if (hardware) stageDriver(mode) else null, driver?.id)
    }

    @Volatile var activeRuntime: RuntimeMode? = null
        private set

    fun configureRuntime(mode: RuntimeMode): DesktopMedia = synchronized(mediaLock) {
        activeRuntime = mode
        mediaState.value.copy(speaker = speakerOverride ?: settings.devices.speaker.enabledFor(mode)).also(::publishMedia)
    }

    fun command(mode: RuntimeMode, softwareFallback: Boolean, rootlessUid: Int, media: DesktopMedia): List<String> = buildList {
        val software = softwareFallback || mode == RuntimeMode.Chroot && !settings.chrootDevices.gpu
        val runtime = "/run/user/" + if (mode == RuntimeMode.Chroot) guestUid else rootlessUid
        add("/usr/bin/env")
        if (preset != null) add("HOME=${external?.home ?: settings.guestHome}")
        add("XDG_SESSION_TYPE=wayland")
        add("QT_QPA_PLATFORM=wayland")
        val icd = driver?.let { "${MesaInstall.guestDirectory}/driver.json" } ?: configuredIcd
        addAll(DesktopCompatibility.environment(action, preset, settings.refreshHz, icd.isNotEmpty() && !software))
        if (icd.isNotEmpty() && !software) {
            add("VK_DRIVER_FILES=$icd")
            add("MESA_LOADER_DRIVER_OVERRIDE=zink")
            add("GALLIUM_DRIVER=zink")
        } else if (software || preset != null) {
            add("LIBGL_ALWAYS_SOFTWARE=1")
        }
        // Cached releases provide an ICD. EGL remains the distribution's configured vendor.
        if (settings.mesaEglVendor.isNotEmpty() && !software)
            add("__EGL_VENDOR_LIBRARY_FILENAMES=${settings.mesaEglVendor}")
        if (useAhb && !software) {
            add("PROBE_WSI_AHB=1")
            add("PIPERELLA_AHB_SOCKET=$runtime/ahb")
            add("PROBE_WSI_AHB_IMAGE=1")
            add("PROBE_WSI_AHB_IMAGES=${settings.buffers}")
            if (settings.acquireFence) add("PROBE_WSI_AHB_ASYNC=1")
            if (useNestedDmaHeap) {
                add("PROBE_WSI_AHB_NESTED=1")
                add("PROBE_WSI_NESTED_HEAP=1")
            }
        }
        if (settings.graphicsTuning.paceVulkan && settings.display != DisplayPath.Headless &&
            "MESA_VK_WSI_PRESENT_MODE" !in environment && preset == null) {
            add("MESA_VK_WSI_PRESENT_MODE=fifo")
        }
        for ((name, value) in environment) {
            val acceleration = name in accelerationVariables || name.startsWith("PROBE_WSI_")
            if ((!software && driver == null) || !acceleration) add("$name=$value")
        }
        if (driver != null && !software) add("WORKSPACE_DRIVER_TARGET=${driver.target}")
        if (driver != null && !software && driver.match.minGlibc.isNotEmpty())
            add("WORKSPACE_DRIVER_MIN_GLIBC=${driver.match.minGlibc}")
        if (hasDevices) {
            add("WORKSPACE_DEVICE_SOCKET=/tmp/workspace-host/device")
            if (settings.devices.clipboard) add("WORKSPACE_BRIDGE_OPTIONS=--clipboard")
            val mediaOptions = buildList {
                if (media.speaker || liveMedia) add("--speaker")
                if (media.microphone || liveMedia) add("--microphone")
                if (media.camera) add("--camera")
                if (liveMedia) add("--wait")
            }
            add("WORKSPACE_MEDIA_OPTIONS=${mediaOptions.joinToString(" ")}")
        }
        if (hardwareIcd && !software) addAll(listOf("/bin/sh", "-c", PREPARE_DRIVER, "walden-driver"))
        if (action != null) {
            val launch = requireNotNull(action.command)
            if (hardwareIcd && !software) add("/usr/bin/env")
            add("XDG_RUNTIME_DIR=$runtime")
            add("WAYLAND_DISPLAY=${socket.name}")
            addAll(listOf("/bin/sh", "-c", START_ACTION, "workspace-action", launch.workingDirectory,
                if (action.sessionBus) "dbus" else "", RUN_DESKTOP))
            addAll(launch.argv)
        } else {
            checkNotNull(preset)
            if (hardwareIcd && !software) add("/usr/bin/env")
            addAll(preset.environment().filterNot {
                software && it.substringBefore('=') in accelerationVariables
            })
            // Keep the Android connection and the runtime dir anchored to this session.
            add("XDG_RUNTIME_DIR=$runtime")
            add("WAYLAND_DISPLAY=${socket.name}")
            if (preset.dbus) addAll(listOf("/usr/bin/dbus-run-session", "--"))
            if (hasDevices) addAll(listOf("/bin/sh", "-c", RUN_DESKTOP, "walden-devices"))
            require(preset.program.startsWith('/') && !preset.program.any(Char::isISOControl)) { tr(R.string.text_guest_programs_must_use_absolute_paths) }
            add(preset.program)
            if (preset.niriConfig.isNotEmpty()) addAll(listOf("--config", preset.niriConfig))
            addAll(preset.args)
        }
    }

    override fun close() {
        deviceBridge?.getOrNull()?.close()
        // The directory may hold guest-generated symlinks. Walk it without following them.
        Files.walk(storage.toPath()).use { entries ->
            entries.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }

    private companion object {
        val PREPARE_DRIVER = """
            driver="${MesaInstall.guestDirectory}"
            payload="${MesaInstall.guestPayload}"
            [ -d "${'$'}payload" ] || payload="${'$'}driver"
            if [ -n "${'$'}WORKSPACE_DRIVER_TARGET" ] && [ ! -r "${'$'}driver/driver.json" ]; then
                echo 'Walden: the session Vulkan ICD manifest is not readable' >&2
                exit 1
            fi
            libc="${'$'}(getconf GNU_LIBC_VERSION 2>/dev/null)"
            version="${'$'}{libc##* }"
            if [ -z "${'$'}version" ] && [ -e /lib/ld-linux-aarch64.so.1 ]; then
                version="${'$'}(/lib/ld-linux-aarch64.so.1 --version 2>/dev/null | head -n 1)"
                version="${'$'}{version##* }"
            fi
            kernel_libc=glibc
            if [ -z "${'$'}version" ] && [ -e /lib/ld-musl-aarch64.so.1 ]; then kernel_libc=musl; fi

            version_at_least() {
                major="${'$'}{version%%.*}"
                minor="${'$'}{version#*.}"
                minor="${'$'}{minor%%.*}"
                case "${'$'}major:${'$'}minor" in *[!0-9:]*|:*|*:) return 1 ;; esac
                [ "${'$'}major" -gt "${'$'}1" ] || { [ "${'$'}major" -eq "${'$'}1" ] && [ "${'$'}minor" -ge "${'$'}2" ]; }
            }
            if [ "${'$'}WORKSPACE_DRIVER_TARGET" = linux_glibc ] && [ "${'$'}kernel_libc" != glibc ]; then
                echo "Walden: the selected Vulkan driver requires glibc" >&2
                exit 1
            fi
            minimum="${'$'}WORKSPACE_DRIVER_MIN_GLIBC"
            if [ -n "${'$'}minimum" ] && ! version_at_least "${'$'}{minimum%%.*}" "${'$'}{minimum#*.}"; then
                echo "Walden: the selected Vulkan driver requires glibc ${'$'}minimum or newer" >&2
                exit 1
            fi

            if [ -d "${'$'}payload/lib" ]; then
                export LD_LIBRARY_PATH="${'$'}payload/lib${'$'}{LD_LIBRARY_PATH:+:${'$'}LD_LIBRARY_PATH}"
                if [ -r "${'$'}driver/egl.json" ]; then
                    export __EGL_VENDOR_LIBRARY_FILENAMES="${'$'}driver/egl.json"
                fi
                if [ -d "${'$'}payload/lib/dri" ]; then
                    export LIBGL_DRIVERS_PATH="${'$'}payload/lib/dri"
                fi
            fi
            ${VulkanLoader.probe}
            if ! has_vulkan_loader; then
                loader="${'$'}kernel_libc"
                if [ "${'$'}loader" = glibc ] && ! version_at_least 2 38; then
                    if ! version_at_least 2 34; then
                        echo "Walden: install the guest Vulkan loader on older glibc systems" >&2
                        exit 1
                    fi
                    loader=glibc-legacy
                fi
                if [ ! -r "${'$'}driver/loader/${'$'}loader/libvulkan.so.1" ]; then
                    echo "Walden: libvulkan.so.1 is missing. Install the Vulkan loader for this Linux distribution." >&2
                    exit 1
                fi
                export LD_LIBRARY_PATH="${'$'}driver/loader/${'$'}loader${'$'}{LD_LIBRARY_PATH:+:${'$'}LD_LIBRARY_PATH}"
                if ! has_vulkan_loader; then
                    echo "Walden: the Vulkan loader could not be opened in this guest. Reinstall it with the guest package manager." >&2
                    exit 1
                fi
            fi
            # Keep Zink when EGL has a Wayland SHM surface without a DRM render node.
            egl_compat="${'$'}driver/egl-compat/libEGL_mesa.so.0"
            if [ -z "${'$'}__EGL_VENDOR_LIBRARY_FILENAMES" ] && [ -r "${'$'}egl_compat" ] &&
               /lib/ld-linux-aarch64.so.1 --list "${'$'}egl_compat" >/dev/null 2>&1; then
                if ! command -v python3 >/dev/null 2>&1 ||
                   python3 -c 'import ctypes, sys; ctypes.CDLL(sys.argv[1]).__egl_Main' "${'$'}egl_compat" >/dev/null 2>&1; then
                    export __EGL_VENDOR_LIBRARY_FILENAMES="${'$'}driver/egl-compat.json"
                    echo 'Walden: using Mesa 26.2.7 Wayland EGL compatibility for PanVK'
                fi
            fi
            exec "${'$'}@"
        """.trimIndent()

        val RUN_DESKTOP = """
            if [ -n "${'$'}WORKSPACE_MEDIA_OPTIONS" ] && command -v python3 >/dev/null; then
                export PIPEWIRE_REMOTE=workspace-pipewire
                export PULSE_RUNTIME_PATH="${'$'}XDG_RUNTIME_DIR/workspace-pulse"
                export PULSE_SERVER="unix:${'$'}PULSE_RUNTIME_PATH/native"
                python3 /tmp/workspace-host/workspace-device.py audio ${'$'}WORKSPACE_MEDIA_OPTIONS &
            fi
            if [ -n "${'$'}WORKSPACE_BRIDGE_OPTIONS" ]; then
                if command -v python3 >/dev/null; then
                    python3 /tmp/workspace-host/workspace-device.py prepare ${'$'}WORKSPACE_BRIDGE_OPTIONS &
                else
                    echo "Workspace device integration requires Python 3" >&2
                fi
            fi
            exec "${'$'}@"
        """.trimIndent()

        val START_ACTION = """
            cd "${'$'}1" || exit 1
            bus="${'$'}2"
            entry="${'$'}3"
            shift 3
            if [ "${'$'}bus" = dbus ] && command -v dbus-run-session >/dev/null; then
                exec dbus-run-session -- /bin/sh -c "${'$'}entry" workspace-desktop "${'$'}@"
            fi
            exec /bin/sh -c "${'$'}entry" workspace-desktop "${'$'}@"
        """.trimIndent()

        val accelerationVariables = setOf("VK_DRIVER_FILES", "VK_ICD_FILENAMES", "LIBGL_ALWAYS_SOFTWARE",
            "GALLIUM_DRIVER", "MESA_LOADER_DRIVER_OVERRIDE", "__EGL_VENDOR_LIBRARY_FILENAMES", "PROBE_WSI_AHB",
            "PROBE_WSI_AHB_NESTED", "PROBE_WSI_NESTED_HEAP", "PROBE_WSI_AHB_ASYNC_NESTED")
    }
}
