package local.workspace.runtime

import local.workspace.R
import local.workspace.tr

import android.content.Context
import android.os.Process
import local.workspace.bridge.DeviceBridge
import local.workspace.driver.MesaGpu
import local.workspace.driver.MesaInstall
import local.workspace.model.DisplayPath
import local.workspace.model.Distribution
import local.workspace.model.ProbePreset
import local.workspace.model.RuntimeMode
import local.workspace.model.Settings
import local.workspace.preset.GuestAction
import java.io.File
import java.nio.file.Files
import android.system.Os

internal class DesktopSession(context: Context, val settings: Settings, distribution: Distribution,
    private val preset: ProbePreset? = null, val driver: MesaInstall? = null, rootConfirmed: Boolean = false,
    private val action: GuestAction? = null,
    foreground: () -> Boolean,
) : AutoCloseable {
    val storage: File = Files.createTempDirectory(context.cacheDir.toPath(), "ww-").toFile()
    private val requestedRuntime = distribution.runtime(settings.runtime).let {
        if (it == RuntimeMode.Auto && !rootConfirmed) RuntimeMode.PRoot else it
    }
    val useAhb = requestedRuntime != RuntimeMode.PRoot && driver == null && settings.panvkIcd.isNotEmpty() && settings.desktopAhb && settings.display != DisplayPath.Headless
    val socket = File(storage, if (useAhb) "piperella-wayland-0" else "wayland-0")
    val ahbSocket = if (useAhb) File(storage, "ahb") else null
    val wantsMali = if (driver != null) driver.gpu == MesaGpu.PanVk else settings.panvkIcd.isNotEmpty() || preset?.mali == true
    val wantsKgsl = driver?.gpu == MesaGpu.Turnip
    val gpuDevice = when {
        wantsKgsl -> "/dev/kgsl-3d0"
        wantsMali -> "/dev/mali0"
        else -> null
    }
    val wantsDmaHeap = useAhb && wantsMali && settings.nestedDmaHeap
    private val external = distribution.external
    val guestUid = external?.uid ?: Process.myUid()
    val keymap = context.assets.open("workspace-us.xkb").bufferedReader().use { it.readText() }
    @Volatile private var speakerEnabled = settings.devices.speaker.enabledFor(
        if (requestedRuntime == RuntimeMode.Auto) RuntimeMode.Chroot else requestedRuntime)
    private val deviceBridge = if (with(settings.devices) {
        speakerEnabled || microphone || camera || clipboard || usbAuto || usbDevice.isNotEmpty()
    }) runCatching {
        DeviceBridge(context, File(storage, "workspace-host"), settings.devices, guestUid, foreground) { speakerEnabled }
    }
    else null
    val hasDevices = deviceBridge?.isSuccess == true
    val deviceFailure get() = deviceBridge?.exceptionOrNull()?.localizedMessage

    fun stagePRootDriver(): File? = driver?.let {
        File(storage, "workspace-driver").also { target ->
            check(target.mkdir() && it.directory.copyRecursively(target, overwrite = true)) { tr(R.string.text_could_not_stage_the_session_driver) }
        }
    }

    init {
        val x11 = File(storage, ".X11-unix").apply { mkdir() }
        Os.chmod(x11.path, 0x3ff)
        if (action == null && preset == null) File(storage, "niri.kdl").writeText(buildString {
            appendLine("output \"winit\" { scale 1.0; }")
            appendLine("hotkey-overlay { skip-at-startup; }")
            if (settings.startNoctalia) appendLine(
                """spawn-at-startup "/bin/sh" "-c" "if command -v noctalia >/dev/null; then exec noctalia; elif command -v noctalia-shell >/dev/null; then exec noctalia-shell; fi""""
            )
            appendLine("binds {")
            appendLine("""    Mod+T { spawn "/bin/sh" "-c" "for app in ghostty alacritty foot; do if command -v ${'$'}app >/dev/null; then exec ${'$'}app; fi; done"; }""")
            appendLine("    Mod+D { spawn \"fuzzel\"; }")
            appendLine("    Mod+Shift+E { quit; }")
            appendLine("}")
        })
    }

    fun command(mode: RuntimeMode, softwareFallback: Boolean = false): List<String> = buildList {
        val playAudio = settings.devices.speaker.enabledFor(mode)
        speakerEnabled = playAudio
        val runtime = "/run/user/" + if (mode == RuntimeMode.Chroot) guestUid else 0
        add("/usr/bin/env")
        if (action == null) add("HOME=${external?.home ?: settings.guestHome}")
        add("XDG_SESSION_TYPE=wayland")
        if (action == null) add("XDG_CURRENT_DESKTOP=niri")
        add("QT_QPA_PLATFORM=wayland")
        val usesNiri = if (action != null) action.command.argv.first().substringAfterLast('/') == "niri"
            else preset == null || preset.program.substringAfterLast('/') == "niri"
        if (usesNiri) add("NIRI_WINIT_REFRESH_MILLIHZ=${settings.refreshHz * 1000}")
        val icd = driver?.let { "${MesaInstall.guestDirectory}/driver.json" } ?: settings.panvkIcd
        if (icd.isNotEmpty() && !softwareFallback) {
            add("VK_DRIVER_FILES=$icd")
            add("MESA_LOADER_DRIVER_OVERRIDE=zink")
            add("GALLIUM_DRIVER=zink")
            if (usesNiri) {
                add("NIRI_WINIT_BUFFER_AGE=1")
                add("NIRI_WINIT_EARLY_FRAME_CALLBACKS=1")
            }
        } else {
            add("LIBGL_ALWAYS_SOFTWARE=1")
        }
        // Cached releases provide an ICD. EGL remains the distribution's configured vendor.
        if (settings.mesaEglVendor.isNotEmpty() && !softwareFallback)
            add("__EGL_VENDOR_LIBRARY_FILENAMES=${settings.mesaEglVendor}")
        if (useAhb && !softwareFallback) {
            add("PROBE_WSI_AHB=1")
            add("PIPERELLA_AHB_SOCKET=$runtime/ahb")
            add("PROBE_WSI_AHB_IMAGE=1")
            add("PROBE_WSI_AHB_IMAGES=${settings.buffers}")
            if (settings.acquireFence) add("PROBE_WSI_AHB_ASYNC=1")
            if (wantsDmaHeap) {
                add("PROBE_WSI_AHB_NESTED=1")
                add("PROBE_WSI_NESTED_HEAP=1")
            }
        }
        for ((name, value) in action?.command?.environment.orEmpty() + settings.guestEnvironment) {
            val acceleration = name in accelerationVariables || name.startsWith("PROBE_WSI_")
            if ((!softwareFallback && driver == null) || !acceleration) add("$name=$value")
        }
        if (driver != null && !softwareFallback) add("WORKSPACE_DRIVER_TARGET=${driver.target}")
        if (hasDevices) {
            add("WORKSPACE_DEVICE_SOCKET=/tmp/workspace-host/device")
            if (settings.devices.clipboard) add("WORKSPACE_BRIDGE_OPTIONS=--clipboard")
            val mediaOptions = buildList {
                if (playAudio) add("--speaker")
                if (settings.devices.microphone) add("--microphone")
                if (settings.devices.camera) add("--camera")
            }
            add("WORKSPACE_MEDIA_OPTIONS=${mediaOptions.joinToString(" ")}")
        }
        if (action != null) {
            val launch = action.command
            add("XDG_RUNTIME_DIR=$runtime")
            add("WAYLAND_DISPLAY=${socket.name}")
            addAll(listOf("/bin/sh", "-c", START_PRESET, "workspace-preset", launch.workingDirectory,
                if (action.sessionBus) "dbus" else "", RUN_DESKTOP))
            addAll(launch.argv)
        } else if (preset == null) {
            add("XDG_RUNTIME_DIR=$runtime")
            add("WAYLAND_DISPLAY=${socket.name}")
            addAll(listOf("/bin/sh", "-c", START_NIRI, "workspace-niri", settings.niriProgram,
                settings.niriConfig, if (external != null) "reuse" else "built-in", RUN_DESKTOP))
        } else {
            addAll(preset.environment().filterNot {
                softwareFallback && it.substringBefore('=') in accelerationVariables
            })
            // Keep the Android connection and the runtime dir anchored to this session.
            add("XDG_RUNTIME_DIR=$runtime")
            add("WAYLAND_DISPLAY=${socket.name}")
            if (preset.dbus) addAll(listOf("/usr/bin/dbus-run-session", "--"))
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

        val START_PRESET = """
            cd "${'$'}1" || exit 1
            bus="${'$'}2"
            entry="${'$'}3"
            shift 3
            if [ "${'$'}bus" = dbus ] && command -v dbus-run-session >/dev/null; then
                exec dbus-run-session -- /bin/sh -c "${'$'}entry" workspace-desktop "${'$'}@"
            fi
            exec /bin/sh -c "${'$'}entry" workspace-desktop "${'$'}@"
        """.trimIndent()

        val START_NIRI = """
            if [ -n "${'$'}WORKSPACE_DRIVER_TARGET" ]; then
                if [ "${'$'}WORKSPACE_DRIVER_TARGET" = linux_glibc ]; then
                    if [ ! -e /lib/ld-linux-aarch64.so.1 ] && [ ! -e /lib64/ld-linux-aarch64.so.1 ] &&
                       [ ! -e /usr/lib/ld-linux-aarch64.so.1 ]; then
                        echo "Selected driver requires the AArch64 glibc loader" >&2
                        exit 78
                    fi
                elif ! (
                    . /etc/os-release || exit 1
                    case "${'$'}ID" in
                        alpine) minor="${'$'}{VERSION_ID#*.}"; target="alpine_${'$'}{VERSION_ID%%.*}.${'$'}{minor%%.*}" ;;
                        fedora) target="fedora_${'$'}VERSION_ID" ;;
                        arch) target=archlinux ;;
                        opensuse-tumbleweed) target=opensuse_tumbleweed ;;
                        debian) if [ -n "${'$'}VERSION_ID" ]; then target="debian_${'$'}VERSION_CODENAME"; else target=debian_testing; fi ;;
                        ubuntu|deepin) target="${'$'}{ID}_${'$'}VERSION_CODENAME" ;;
                        *) target="${'$'}ID" ;;
                    esac
                    [ "${'$'}target" = "${'$'}WORKSPACE_DRIVER_TARGET" ]
                ); then
                    echo "Driver target ${'$'}WORKSPACE_DRIVER_TARGET does not match this distribution" >&2
                    exit 78
                fi
            fi
            if [ ! -x "${'$'}1" ]; then
                echo "Niri executable is unavailable at ${'$'}1" >&2
                exit 127
            fi
            if [ -f /etc/alpine-release ] && [ ! -r /usr/lib/libwayland-server.so.0 ]; then
                echo "Install wayland-libs-server to run Niri on Alpine" >&2
                exit 78
            fi
            config=${'$'}2
            if [ -z "${'$'}config" ]; then
                if [ "${'$'}3" = reuse ] && [ -r "${'$'}HOME/.config/niri/config.kdl" ]; then
                    config="${'$'}HOME/.config/niri/config.kdl"
                else
                    config="${'$'}XDG_RUNTIME_DIR/niri.kdl"
                fi
            fi
            if command -v dbus-run-session >/dev/null; then
                exec dbus-run-session -- /bin/sh -c "${'$'}4" workspace-desktop "${'$'}1" --config "${'$'}config"
            fi
            echo "dbus-run-session is unavailable" >&2
            exec /bin/sh -c "${'$'}4" workspace-desktop "${'$'}1" --config "${'$'}config"
        """.trimIndent()

        val accelerationVariables = setOf("VK_DRIVER_FILES", "VK_ICD_FILENAMES", "LIBGL_ALWAYS_SOFTWARE",
            "GALLIUM_DRIVER", "MESA_LOADER_DRIVER_OVERRIDE", "__EGL_VENDOR_LIBRARY_FILENAMES", "PROBE_WSI_AHB",
            "PROBE_WSI_AHB_NESTED", "PROBE_WSI_NESTED_HEAP", "PROBE_WSI_AHB_ASYNC_NESTED")
    }
}
