package com.w57736e.walden.preset

import com.w57736e.walden.driver.VulkanLoader

internal enum class RuntimePackages(private val ids: Set<String>, val packages: List<String>, private val install: String) {
    Fedora(setOf("fedora"), listOf("dbus-daemon", "vulkan-loader"),
        "dnf -y --setopt=install_weak_deps=false install"),
    Debian(setOf("debian", "ubuntu", "devuan"), listOf("dbus", "libvulkan1"),
        "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends"),
    Alpine(setOf("alpine"), listOf("dbus", "vulkan-loader"), "apk add --no-cache");

    fun command(): GuestCommand {
        val script = """
            ${VulkanLoader.probe}
            dbus="${'$'}1"
            loader="${'$'}2"
            set --
            if ! command -v dbus-daemon >/dev/null 2>&1 || ! command -v dbus-run-session >/dev/null 2>&1; then
                set -- "${'$'}@" "${'$'}dbus"
            fi
            if ! has_vulkan_loader; then set -- "${'$'}@" "${'$'}loader"; fi
            [ "${'$'}#" -ne 0 ] || exit 0
            $install "${'$'}@" || exit "${'$'}?"
            if ! command -v dbus-daemon >/dev/null 2>&1 || ! command -v dbus-run-session >/dev/null 2>&1; then
                echo "Walden: dbus-daemon or dbus-run-session is still unavailable" >&2
                exit 1
            fi
            if ! has_vulkan_loader; then
                echo "Walden: libvulkan.so.1 still cannot be loaded" >&2
                exit 1
            fi
        """.trimIndent()
        return GuestCommand(listOf("/bin/sh", "-c", script, "walden-runtime-packages") + packages, emptyMap(), "/")
    }

    companion object {
        fun forDistribution(id: String?) = entries.firstOrNull { id in it.ids }
    }
}
