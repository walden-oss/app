package com.w57736e.walden.display

import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

internal suspend fun observeGuestOutput(runtime: File, hostSocket: File, helper: File, superuser: () -> String?,
                                       save: suspend (Int) -> Unit) = coroutineScope {
    val running = AtomicReference<java.lang.Process?>()
    val watcher = launch(Dispatchers.IO) {
        var attempts = 0
        while (attempts < 40 && runtime.isDirectory) {
            delay(if (attempts++ < 10) 250 else 1000)
            val files = runtime.listFiles().orEmpty()
            val names = files.mapTo(mutableSetOf(), File::getName)
            val socket = files.singleOrNull { it != hostSocket && (it.name.startsWith("wayland-") || it.name + ".lock" in names) &&
                runCatching { OsConstants.S_ISSOCK(Os.lstat(it.path).st_mode) }.getOrDefault(false) } ?: continue
            val args = listOf(helper.path, socket.path, Process.myUid().toString())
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
