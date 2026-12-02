package com.w57736e.walden.driver

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import com.w57736e.walden.DriverCatalog
import com.w57736e.walden.DriverState
import com.w57736e.walden.R
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.store.WorkspaceSettingsStore
import com.w57736e.walden.tr

internal class DriverLibrary(
    private val context: Context,
    private val scope: CoroutineScope,
    private val depot: MesaDepot,
    private val preferences: WorkspaceSettingsStore,
    private val readState: () -> DriverState,
    private val updateState: ((DriverState) -> DriverState) -> Unit,
    private val canRemove: () -> Boolean,
    private val settingsChanged: () -> Unit,
    private val message: (String?) -> Unit,
) {
    fun detectDriverDevice() {
        if (readState().device != null) return
        scope.launch(Dispatchers.IO) {
            val device = DriverDevice.detect
            updateState { it.copy(device = device) }
        }
    }

    fun refreshDrivers(source: MesaSource) = loadDrivers(source, refresh = true)

    fun olderDrivers(source: MesaSource) = loadDrivers(source, refresh = false)

    private fun loadDrivers(source: MesaSource, refresh: Boolean) = perform(tr(R.string.driver_check_releases)) {
        val existing = readState().catalogs[source] ?: DriverCatalog()
        val first = if (refresh) 1 else existing.nextPage ?: return@perform
        // Load recent versions on entry and continue paging as the user opens more results.
        val count = if (refresh) 3 else 1
        var catalog = if (refresh) DriverCatalog(nextPage = first) else existing
        try {
            repeat(count) {
                val page = catalog.nextPage ?: return@repeat
                val batch = runInterruptible(Dispatchers.IO) { depot.releases(source, page) }
                catalog = DriverCatalog((catalog.releases + batch.releases).distinctBy { it.file.url },
                    nextPage = if (batch.more) page + 1 else null)
                publishCatalog(source, catalog)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val available = if (catalog.releases.isEmpty()) existing else catalog
            publishCatalog(source, available.copy(error = error.localizedMessage ?: tr(R.string.text_driver_action_failed)))
        }
    }

    private fun publishCatalog(source: MesaSource, catalog: DriverCatalog) {
        updateState { it.copy(catalogs = it.catalogs + (source to catalog)) }
    }

    fun downloadDriver(release: MesaRelease) = perform(tr(R.string.text_download_1, release.tag)) {
        var reported = -1L
        val result = runInterruptible(Dispatchers.IO) {
            depot.download(release) { bytes ->
                val percent = bytes * 100 / release.bytes
                if (percent != reported) {
                    reported = percent
                    updateState { it.copy(progress = tr(R.string.text_downloading_1_2, release.tag, percent)) }
                }
            }
        }
        savedDriver(result)
    }

    fun importDriver(uri: Uri, target: String, gpu: MesaGpu, architecture: GuestArchitecture) = perform(tr(R.string.text_verify_local_driver)) {
        val result = runInterruptible(Dispatchers.IO) {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { depot.import(it, target, gpu, architecture) }
        }
        savedDriver(result)
    }

    fun removeDriver(install: MesaInstall) {
        if (!canRemove()) return
        perform(tr(R.string.driver_removing)) {
            updateState { it.copy(removing = true) }
            try {
                runInterruptible(Dispatchers.IO) {
                    preferences.forgetDriver(install.id)
                    depot.remove(install.id)
                }
            } finally {
                updateState { it.copy(installed = depot.installed(), removing = false) }
                settingsChanged()
            }
        }
    }

    fun exportDriver(uri: Uri, install: MesaInstall) {
        val archive = install.downloadFile ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    archive.inputStream().use { input ->
                        requireNotNull(context.contentResolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
                    }
                }
            }.onSuccess { message(tr(R.string.driver_exported)) }.onFailure { message(it.localizedMessage) }
        }
    }

    private fun savedDriver(install: MesaInstall) {
        updateState { it.copy(installed = depot.installed()) }
        message(tr(R.string.text_1_cached, install.label))
    }

    fun perform(label: String, work: suspend () -> Unit) {
        if (readState().progress != null) return
        updateState { it.copy(progress = label, error = null) }
        scope.launch {
            try {
                work()
            } catch (error: Exception) {
                updateState { it.copy(error = error.localizedMessage ?: tr(R.string.text_driver_action_failed)) }
            } finally {
                updateState { it.copy(progress = null) }
            }
        }
    }
}
