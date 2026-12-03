package com.w57736e.walden.display

import android.os.Process
import java.io.IOException
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

internal suspend fun observeGuestOutput(hostSocket: File, helper: File, runtimeDirectory: () -> File?, superuser: () -> String?,
                                       save: suspend (Int) -> Unit) = coroutineScope {
    val running = AtomicReference<java.lang.Process?>()
    val watcher = launch(Dispatchers.IO) {
        var failed = 0
        while (failed < 40 && hostSocket.parentFile?.isDirectory == true) {
            delay(if (failed++ < 10) 250 else 1000)
            val runtime = try { runtimeDirectory() } catch (_: IOException) { null } ?: continue
            val args = listOf(helper.path, runtime.path, hostSocket.name, Process.myUid().toString(), hostSocket.path)
            val command = superuser()?.let { su -> listOf(su, "-c", "exec " + args.joinToString(" ") {
                "'" + it.replace("'", "'\\''") + "'"
            }) } ?: args
            val child = runCatching { ProcessBuilder(command).start() }.getOrNull() ?: continue
            running.set(child)
            try {
                ensureActive()
                child.inputStream.bufferedReader().use { stream ->
                    while (true) {
                        val value = stream.readLine()?.toIntOrNull() ?: break
                        if (value == 0 || value in 50..400) save(if (value == 0) 100 else value)
                    }
                }
                val exit = child.waitFor()
                if (exit == 0 || exit == 128 + android.system.OsConstants.SIGALRM) return@launch
            } catch (_: IOException) {
                ensureActive()
            } finally {
                running.compareAndSet(child, null)
                child.destroy()
            }
        }
    }
    try { watcher.join() } finally {
        watcher.cancel()
        running.getAndSet(null)?.destroy()
    }
}
