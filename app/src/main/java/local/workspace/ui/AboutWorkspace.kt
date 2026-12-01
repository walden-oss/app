package local.workspace.ui

import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import local.workspace.R
import local.workspace.appearance.AppearanceHttp
import local.workspace.tr
import java.io.IOException

private const val repository = "https://github.com/walden-oss/app"
private const val maintainer = "1shin-7"
private const val avatarUrl = "https://avatars.githubusercontent.com/u/49867372?s=160"

private data class AboutLink(val title: Int, val icon: ImageVector, val url: String, val subtitle: String? = null)

private val links = listOf(
    AboutLink(R.string.about_repository, Icons.AutoMirrored.Filled.List, repository, repository.removePrefix("https://")),
    AboutLink(R.string.about_releases, Icons.Default.Refresh, "$repository/releases"),
    AboutLink(R.string.about_issues, Icons.Default.Warning, "$repository/issues"),
    AboutLink(R.string.about_license, Icons.Default.Info, "$repository/blob/main/LICENSE", "GPL-2.0-or-later"),
    AboutLink(R.string.about_credits, Icons.Default.Star, "$repository#credits"),
)

@Composable
internal fun AboutWorkspace(message: (String) -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val info = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    }
    val open: (String) -> Unit = { url ->
        try {
            uriHandler.openUri(url)
        } catch (_: IllegalArgumentException) {
            message(tr(R.string.about_open_failed))
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Row(
                Modifier.padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Image(painterResource(R.drawable.workspace_mark), null, Modifier.size(68.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr(R.string.workspace_app_name), style = MaterialTheme.typography.headlineLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                            Text(tr(R.string.about_version, info.versionName.orEmpty()), Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelLarge)
                        }
                        Text(tr(R.string.about_build, info.longVersionCode), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 640.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                    MaintainerCard(Modifier.weight(1f)) { open("https://github.com/$maintainer") }
                    ProjectLinks(Modifier.weight(1.4f), open)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    MaintainerCard(Modifier.fillMaxWidth()) { open("https://github.com/$maintainer") }
                    ProjectLinks(Modifier.fillMaxWidth(), open)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaintainerCard(modifier: Modifier, onClick: () -> Unit) {
    val avatar by produceState<ImageBitmap?>(null) {
        value = runInterruptible(Dispatchers.IO) {
            val limit = 256 * 1024
            try {
                AppearanceHttp.read(avatarUrl) { input ->
                    val bytes = input.readNBytes(limit + 1)
                    if (bytes.size > limit) null
                    else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IllegalStateException) {
                null
            }
        }
    }
    val theme = MaterialTheme.colorScheme
    ListItem(
        onClick = onClick,
        modifier = modifier,
        shapes = ListItemDefaults.shapes(shape = MaterialTheme.shapes.extraLarge),
        supportingContent = { Text(tr(R.string.about_maintainer)) },
        leadingContent = {
            val portrait = avatar
            val shape = RoundedCornerShape(18.dp)
            if (portrait != null) {
                Image(portrait, null, Modifier.size(56.dp).clip(shape), contentScale = ContentScale.Crop)
            } else {
                Surface(Modifier.size(56.dp), shape, color = theme.surfaceContainerHigh) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Person, null) }
                }
            }
        },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(
            containerColor = theme.secondaryContainer,
            contentColor = theme.onSecondaryContainer,
            supportingContentColor = theme.onSecondaryContainer,
            trailingContentColor = theme.onSecondaryContainer,
        ),
    ) { Text(maintainer) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectLinks(modifier: Modifier, open: (String) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        links.forEachIndexed { index, link ->
            SegmentedListItem(
                onClick = { open(link.url) },
                modifier = Modifier.fillMaxWidth(),
                shapes = ListItemDefaults.segmentedShapes(index, links.size),
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                supportingContent = link.subtitle?.let { subtitle -> { Text(subtitle) } },
                leadingContent = { Icon(link.icon, null) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
            ) { Text(tr(link.title)) }
        }
    }
}
