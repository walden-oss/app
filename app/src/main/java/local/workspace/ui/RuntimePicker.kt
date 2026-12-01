package local.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.model.RuntimeMode
import local.workspace.tr

internal fun RuntimeMode.detail() = tr(when (this) {
    RuntimeMode.Auto -> R.string.text_starts_with_chroot_and_falls_back_to_proot
    RuntimeMode.Chroot -> R.string.text_starts_an_isolated_mount_namespace_with_authorized_root
    RuntimeMode.PRoot -> R.string.text_runs_with_the_android_app_s_credentials
    RuntimeMode.Experimental -> R.string.workspace_runtime_experimental_description
})

@Composable
internal fun RuntimePicker(selected: RuntimeMode, label: String = tr(R.string.text_container_runtime), choose: (RuntimeMode) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CatalogSelect(label, selected, RuntimeMode.entries, { it.label }, choose)
        RuntimeDescription(selected)
    }
}

@Composable
internal fun RuntimeDescription(mode: RuntimeMode) {
    if (mode != RuntimeMode.Experimental)
        Text(mode.detail(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
