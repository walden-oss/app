package com.w57736e.walden.runtime

import com.w57736e.walden.model.ProbePreset
import com.w57736e.walden.preset.GuestAction

internal object DesktopCompatibility {
    fun environment(action: GuestAction?, probe: ProbePreset?, refreshHz: Int, accelerated: Boolean): List<String> {
        val program = action?.command?.argv?.firstOrNull() ?: probe?.program
        val compositor = action?.command?.environment?.get("XDG_CURRENT_DESKTOP")
        return if (compositor == "niri" || program?.substringAfterLast('/') == "niri") buildList {
            if (probe != null) add("XDG_CURRENT_DESKTOP=niri")
            add("NIRI_WINIT_REFRESH_MILLIHZ=${refreshHz * 1000}")
            if (accelerated) {
                add("NIRI_WINIT_BUFFER_AGE=1")
                add("NIRI_WINIT_EARLY_FRAME_CALLBACKS=1")
            }
        } else emptyList()
    }
}
