package com.w57736e.walden

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.w57736e.walden.ui.WorkspaceScreen
import com.w57736e.walden.input.HardwareInputRouter
import com.w57736e.walden.input.FocusedWorkspaceKeyboard
import com.w57736e.walden.input.LocalHardwareInputRouter
import com.w57736e.walden.terminal.TerminalView
import com.w57736e.walden.ui.WorkspaceTheme

class MainActivity : ComponentActivity() {
    private lateinit var controller: WorkspaceController
    private val keyboard = HardwareInputRouter()
    private var foreground = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = (application as WorkspaceApplication).workspace
        enableEdgeToEdge()
        setContent {
            val state by controller.state.collectAsState()
            WorkspaceTheme(state.appearance, state.fonts) {
                CompositionLocalProvider(LocalHardwareInputRouter provides keyboard) {
                    WorkspaceScreen(state, controller)
                }
            }
        }
        controller.appUpdates.checkAtLaunch()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        keyboard.dispatch(event) ||
            ((currentFocus as? TerminalView)?.dispatchTerminalKey(event) == true) ||
            super.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN)
            (currentFocus as? TerminalView)?.clearWhenOutside(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) keyboard.clearPressed()
        if (::controller.isInitialized) controller.mediaForeground = hasFocus && foreground
        FocusedWorkspaceKeyboard.focus(keyboard, hasFocus && foreground)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        controller.mediaForeground = hasWindowFocus()
        FocusedWorkspaceKeyboard.focus(keyboard, hasWindowFocus())
    }

    override fun onPause() {
        foreground = false
        controller.mediaForeground = false
        FocusedWorkspaceKeyboard.focus(keyboard, false)
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) controller.stop()
        super.onDestroy()
    }
}
