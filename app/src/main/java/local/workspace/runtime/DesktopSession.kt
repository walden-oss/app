package local.workspace.runtime

import android.content.Context
import local.workspace.model.Settings
import java.io.File
import java.nio.file.Files

internal class DesktopSession(context: Context, val settings: Settings) : AutoCloseable {
    val storage: File = Files.createTempDirectory(context.cacheDir.toPath(), "ww-").toFile()
    val useAhb = settings.panvkIcd.isNotEmpty() && settings.desktopAhb
    val socket = File(storage, if (useAhb) "piperella-wayland-0" else "wayland-0")
    val ahbSocket = if (useAhb) File(storage, "ahb") else null
    val keymap = context.assets.open("workspace-us.xkb").bufferedReader().use { it.readText() }

    init {
        if (settings.niriConfig.isEmpty()) {
            File(storage, "niri.kdl").writeText(buildString {
                appendLine("output \"winit\" { scale 1.0; }")
                if (settings.startNoctalia) appendLine("spawn-at-startup \"noctalia-shell\"")
                appendLine("binds {")
                appendLine("    Mod+T { spawn \"ghostty\"; }")
                appendLine("    Mod+D { spawn \"fuzzel\"; }")
                appendLine("    Mod+Shift+E { quit; }")
                appendLine("}")
            })
        }
    }

    fun command(): List<String> = buildList {
        add("/usr/bin/env")
        add("HOME=${settings.guestHome}")
        add("XDG_RUNTIME_DIR=/tmp")
        add("WAYLAND_DISPLAY=${socket.name}")
        add("XDG_SESSION_TYPE=wayland")
        add("XDG_CURRENT_DESKTOP=niri")
        add("QT_QPA_PLATFORM=wayland")
        add("NIRI_WINIT_REFRESH_MILLIHZ=${settings.refreshHz * 1000}")
        if (settings.panvkIcd.isNotEmpty()) {
            add("VK_DRIVER_FILES=${settings.panvkIcd}")
            add("MESA_LOADER_DRIVER_OVERRIDE=zink")
            add("GALLIUM_DRIVER=zink")
            add("NIRI_WINIT_BUFFER_AGE=1")
            add("NIRI_WINIT_EARLY_FRAME_CALLBACKS=1")
        } else {
            add("LIBGL_ALWAYS_SOFTWARE=1")
        }
        if (settings.mesaEglVendor.isNotEmpty())
            add("__EGL_VENDOR_LIBRARY_FILENAMES=${settings.mesaEglVendor}")
        if (useAhb) {
            add("PROBE_WSI_AHB=1")
            add("PIPERELLA_AHB_SOCKET=/tmp/ahb")
            add("PROBE_WSI_AHB_IMAGE=1")
            add("PROBE_WSI_AHB_IMAGES=${settings.buffers}")
            if (settings.acquireFence) add("PROBE_WSI_AHB_ASYNC=1")
        }
        addAll(listOf("/usr/bin/dbus-run-session", "--", settings.niriProgram, "--config"))
        add(settings.niriConfig.ifEmpty { "/tmp/niri.kdl" })
    }

    override fun close() {
        // The directory may hold guest-generated symlinks. Walk it without following them.
        Files.walk(storage.toPath()).use { entries ->
            entries.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
        }
    }
}
