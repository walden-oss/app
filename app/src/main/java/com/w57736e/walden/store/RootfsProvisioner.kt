package com.w57736e.walden.store

import android.content.Context
import android.net.ConnectivityManager
import com.w57736e.walden.R
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.model.RuntimeMode
import com.w57736e.walden.preset.PresetInstaller
import com.w57736e.walden.runtime.GuestEngine
import com.w57736e.walden.terminal.TerminalBuffer
import com.w57736e.walden.tr

internal class RootfsProvisioner(
    private val context: Context,
    private val store: WorkspaceStore,
    private val rootfsDepot: RootfsDepot,
    private val installer: PresetInstaller,
    private val engines: Map<RuntimeMode, GuestEngine>,
    private val requireChroot: () -> String,
) {
    fun install(
        plan: RootfsInstall,
        output: TerminalBuffer,
        stage: (String, Boolean) -> Unit,
        progress: (Float) -> Unit,
        record: (ByteArray, Int) -> Unit,
        onChrootReady: () -> Unit,
    ): Distribution {
        val guestSteps = (plan.configuration.recipe?.steps ?: 0) + if (plan.installRuntimePackages) 1 else 0
        val alreadyInstalled = store.publishedRootfs(plan)
        if (alreadyInstalled != null) return alreadyInstalled
        if (plan.runtimePin == RuntimeMode.Chroot && guestSteps > 0)
            requireChroot()
        stage(tr(R.string.workspace_install_download), false)
        var lastPercent = -1
        val archive = rootfsDepot.acquire(store.images, plan.image, { count, size ->
            val percent = size?.let { (count * 100 / it).toInt().coerceIn(0, 100) }
            if (percent != null && lastPercent != percent) {
                lastPercent = percent
                progress(percent / 100f)
            }
        }, verifying = { stage(tr(R.string.workspace_install_verify), false) })
        stage(tr(R.string.workspace_install_unpack), false)
        return store.install(plan, archive, nameservers(),
            provision = { distribution, rootfs ->
                val mode = when (val pin = distribution.runtime(RuntimeMode.PRoot)) {
                    RuntimeMode.Auto -> RuntimeMode.PRoot
                    else -> pin
                }
                installer.install(engines.getValue(mode), distribution, rootfs, output, record) { step ->
                    stage(tr(R.string.workspace_guest_preset_provisioning, step), true)
                }
                if (mode == RuntimeMode.Chroot && guestSteps > 0)
                    onChrootReady()
            },
            onPublish = { stage(tr(R.string.workspace_install_publish), false) })
    }

    private fun nameservers(): List<String> {
        val addresses = runCatching {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            connectivity.getLinkProperties(connectivity.activeNetwork)?.dnsServers.orEmpty()
        }.getOrDefault(emptyList())
        return addresses.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress || it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress?.substringBefore('%') }.distinct().take(3)
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
    }
}
