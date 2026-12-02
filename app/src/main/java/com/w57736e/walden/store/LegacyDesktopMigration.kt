package com.w57736e.walden.store

import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.Settings
import com.w57736e.walden.preset.GuestAction
import com.w57736e.walden.preset.GuestActionKind
import com.w57736e.walden.preset.GuestCommand
import com.w57736e.walden.preset.GuestConfiguration
import com.w57736e.walden.preset.GuestLaunch
import java.io.File

internal fun migrateLegacyDesktop(distribution: Distribution, rootfs: File, settings: Settings): GuestConfiguration {
    val program = settings.niriProgram
    val home = distribution.external?.home ?: settings.guestHome
    val config = settings.niriConfig
    if (distribution.external == null && config.isEmpty() && program == "/usr/bin/niri" &&
        !File(rootfs, program.drop(1)).isFile) return GuestConfiguration()
    val environment = mapOf("HOME" to home, "XDG_CURRENT_DESKTOP" to "niri")
    val command = if (config.isNotEmpty()) GuestCommand(listOf(program, "--config", config), environment) else {
        val kdl = buildString {
            appendLine("""output "winit" { scale 1.0; }""")
            appendLine("hotkey-overlay { skip-at-startup; }")
            if (settings.startNoctalia) appendLine(
                """spawn-at-startup "/bin/sh" "-c" "if command -v noctalia >/dev/null; then exec noctalia; elif command -v noctalia-shell >/dev/null; then exec noctalia-shell; fi" """
            )
            appendLine("binds {")
            appendLine("""    Mod+T { spawn "/bin/sh" "-c" "for app in ghostty alacritty foot; do if command -v ${'$'}app >/dev/null; then exec ${'$'}app; fi; done"; }""")
            appendLine("""    Mod+D { spawn "fuzzel"; }""")
            appendLine("    Mod+Shift+E { quit; }")
            appendLine("}")
        }
        val preferred = if (distribution.external == null) "" else "$home/.config/niri/config.kdl"
        val script = """set -e; program=${'$'}1; config=${'$'}2; if [ -z "${'$'}config" ] || [ ! -r "${'$'}config" ]; then config="${'$'}XDG_RUNTIME_DIR/niri.kdl"; printf '%s' "${'$'}3" > "${'$'}config"; fi; exec "${'$'}program" --config "${'$'}config""""
        GuestCommand(listOf("/bin/sh", "-c", script, "walden-desktop", program, preferred, kdl), environment)
    }
    val action = GuestAction("niri", "Niri", GuestActionKind.Wayland, command,
        requiredFiles = if (config.isNotEmpty()) listOf(config) else listOf(program))
    return GuestConfiguration(GuestLaunch(listOf(action), action.id))
}
