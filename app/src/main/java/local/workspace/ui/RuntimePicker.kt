package local.workspace.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import local.workspace.R
import local.workspace.model.RuntimeMode
import local.workspace.tr

internal fun RuntimeMode.detail() = tr(when (this) {
    RuntimeMode.Auto -> if (RuntimeMode.Chroot.available) R.string.text_starts_with_chroot_and_falls_back_to_proot
        else R.string.text_runs_with_the_android_app_s_credentials
    RuntimeMode.Chroot -> R.string.text_starts_an_isolated_mount_namespace_with_authorized_root
    RuntimeMode.PRoot -> R.string.text_runs_with_the_android_app_s_credentials
    RuntimeMode.Experimental -> R.string.workspace_runtime_experimental_description
})

@Composable
internal fun RuntimePicker(
    selected: RuntimeMode?,
    label: String = tr(R.string.text_container_runtime),
    inherited: RuntimeMode = RuntimeMode.Auto,
    useGlobal: (() -> Unit)? = null,
    choose: (RuntimeMode) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= (410 * LocalDensity.current.fontScale).dp
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (options in RuntimeMode.entries.filter(RuntimeMode::available).chunked(if (wide) 4 else 2)) {
                    ChoiceGroup(options, selected, choose) { mode -> Text(mode.label) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text((selected ?: inherited).detail(), Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (useGlobal != null) {
                if (selected == null) Text(tr(R.string.runtime_follows_global), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                else TextButton(onClick = useGlobal) { Text(tr(R.string.runtime_inherit)) }
            }
        }
    }
}
