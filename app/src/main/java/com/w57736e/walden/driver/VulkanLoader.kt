package com.w57736e.walden.driver

internal object VulkanLoader {
    // Resolve this process's ABI and dependencies through the guest's linker.
    val probe = """
        has_vulkan_loader() {
            if command -v python3 >/dev/null 2>&1; then
                if python3 -c '
        import sys
        try:
            from ctypes import CDLL
        except ImportError:
            sys.exit(2)
        try:
            CDLL("libvulkan.so.1").vkGetInstanceProcAddr
        except (OSError, AttributeError):
            sys.exit(1)
        ' >/dev/null 2>&1; then
                    return 0
                else
                    code="${'$'}?"
                    [ "${'$'}code" -eq 2 ] || return 1
                fi
            fi
            if ls /lib/ld-musl-*.so.1 >/dev/null 2>&1 && command -v ldd >/dev/null 2>&1; then
                mapped="${'$'}(LD_PRELOAD=libvulkan.so.1 ldd /bin/sh 2>&1)" || return 1
            else
                mapped="${'$'}(LD_TRACE_LOADED_OBJECTS=1 LD_PRELOAD=libvulkan.so.1 /bin/sh -c ':' 2>&1)" || return 1
            fi
            case "${'$'}mapped" in *"not found"*|*"cannot be preloaded"*) return 1 ;; esac
            printf '%s\n' "${'$'}mapped" | grep -Eq 'libvulkan\.so\.1[[:space:]]*=>[[:space:]]*/'
        }
    """.trimIndent()
}
