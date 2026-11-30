package local.workspace

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import local.workspace.ui.WorkspaceScreen

class MainActivity : ComponentActivity() {
    private lateinit var controller: WorkspaceController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = WorkspaceController(this)
        enableEdgeToEdge()
        setContent {
            val state by controller.state.collectAsState()
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive()) {
                WorkspaceScreen(state, controller)
            }
        }
    }

    override fun onDestroy() {
        controller.close()
        super.onDestroy()
    }
}
