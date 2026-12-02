package com.w57736e.walden.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import com.w57736e.walden.R
import com.w57736e.walden.appearance.AppearanceHttp
import com.w57736e.walden.tr
import org.json.JSONObject

private const val project = "walden-oss/app"
internal const val waldenRepository = "https://github.com/$project"

internal data class AppRelease(
    val version: String,
    val build: Long,
    val notes: String,
    val page: String,
    val download: String,
)

internal data class AppUpdateState(val checking: Boolean = false, val release: AppRelease? = null)

internal class AppUpdates(
    context: Context,
    private val scope: CoroutineScope,
    private val message: (String) -> Unit,
) {
    val installed = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    private val preferences = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)
    private val status = MutableStateFlow(AppUpdateState())
    val state = status.asStateFlow()
    private var started = false
    private var manual = false

    fun checkAtLaunch() {
        if (started) return
        started = true
        check()
    }

    fun checkManually() {
        manual = true
        check()
    }

    fun dismiss(release: AppRelease) {
        if (status.value.release != release) return
        preferences.edit().putLong("dismissed-build", release.build).apply()
        status.value = AppUpdateState()
    }

    private fun check() {
        if (status.value.checking) return
        status.value = AppUpdateState(checking = true)
        scope.launch {
            val result = try {
                Result.success(runInterruptible(Dispatchers.IO) { latestAppRelease(installed.longVersionCode) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            val requested = manual
            manual = false
            val release = result.getOrNull()?.takeIf { requested || it.build != preferences.getLong("dismissed-build", 0) }
            status.value = AppUpdateState(release = release)
            if (requested && release == null) {
                message(tr(if (result.isSuccess) R.string.app_update_current else R.string.app_update_failed))
            }
        }
    }
}

private val stableTag = Regex("""v\d+\.\d+\.\d+""")
private val versionCode = Regex("""(?m)^\s*versionCode\s*=\s*(\d+)\s*$""")
private val minSdk = Regex("""(?m)^\s*minSdk\s*=\s*(\d+)\s*$""")

private fun latestAppRelease(installedBuild: Long): AppRelease? {
    val latest = AppearanceHttp.json("https://api.github.com/repos/$project/releases/latest")
    val tag = latest.getString("tag_name")
    require(stableTag.matches(tag) && !latest.optBoolean("draft") && !latest.optBoolean("prerelease"))
    val version = tag.removePrefix("v")
    val assetPattern = Regex("""walden-${Regex.escape(version)}-([0-9a-f]{8})-([a-z0-9_-]+)-release\.apk""")
    val assets = latest.getJSONArray("assets")
    val targets = buildMap<String, Pair<JSONObject, String>> {
        for (index in 0 until assets.length()) {
            val asset = assets.getJSONObject(index)
            val match = assetPattern.matchEntire(asset.getString("name")) ?: continue
            if (asset.optString("state") == "uploaded") put(match.groupValues[2], asset to match.groupValues[1])
        }
    }
    val (asset, commit) = checkNotNull((Build.SUPPORTED_ABIS.asSequence() + "universal").firstNotNullOfOrNull(targets::get))
    val buildFile = AppearanceHttp.read("https://raw.githubusercontent.com/$project/$commit/app/build.gradle.kts") {
        val bytes = it.readNBytes(64 * 1024 + 1)
        require(bytes.size <= 64 * 1024)
        bytes.toString(Charsets.UTF_8)
    }
    // The APK filename identifies the built commit, including rebuilds of an existing release tag.
    val build = checkNotNull(versionCode.find(buildFile)?.groupValues?.get(1)?.toLongOrNull())
    val minimum = checkNotNull(minSdk.find(buildFile)?.groupValues?.get(1)?.toIntOrNull())
    if (build <= installedBuild || minimum > Build.VERSION.SDK_INT) return null
    return AppRelease(version, build, latest.optString("body").take(64 * 1024),
        "$waldenRepository/releases/tag/$tag", "$waldenRepository/releases/download/$tag/${asset.getString("name")}")
}
