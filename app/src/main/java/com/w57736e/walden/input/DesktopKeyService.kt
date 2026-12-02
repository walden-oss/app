package com.w57736e.walden.input

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class DesktopKeyService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onKeyEvent(event: KeyEvent): Boolean = FocusedWorkspaceKeyboard.dispatch(event)
}

internal object FocusedWorkspaceKeyboard {
    private var router: HardwareInputRouter? = null

    fun focus(owner: HardwareInputRouter, active: Boolean) {
        if (active) router = owner else if (router === owner) router = null
    }

    fun dispatch(event: KeyEvent) = router?.dispatch(event, fromAccessibility = true) ?: false
}
