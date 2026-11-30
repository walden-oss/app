package local.workspace

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import local.workspace.ui.WorkspaceScreen
import local.workspace.input.HardwareInputRouter
import local.workspace.input.FocusedWorkspaceKeyboard
import local.workspace.input.LocalHardwareInputRouter
import local.workspace.terminal.TerminalView
import local.workspace.ui.WorkspaceTheme
import local.workspace.ui.useDarkTheme

class MainActivity : ComponentActivity() {
    private lateinit var controller: WorkspaceController
    private val keyboard = HardwareInputRouter()
    private var foreground = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = WorkspaceController(this)
        enableEdgeToEdge()
        setContent {
            val state by controller.state.collectAsState()
            val dark = useDarkTheme(state.appearance.mode)
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            WorkspaceTheme(state.appearance, state.fonts) {
                CompositionLocalProvider(LocalHardwareInputRouter provides keyboard) {
                    WorkspaceScreen(state, controller)
                }
            }
        }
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
        controller.close()
        super.onDestroy()
    }
}
