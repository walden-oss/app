package local.workspace.preset

import android.content.Context
import local.workspace.model.Distribution
import local.workspace.runtime.PRootEngine
import local.workspace.runtime.SessionRequest
import java.io.File
import java.util.concurrent.TimeUnit

internal class PresetInstaller(private val context: Context, private val proot: PRootEngine) {
    fun install(distribution: Distribution, rootfs: File, step: (String) -> Unit) {
        val preset = checkNotNull(distribution.preset)
        for (command in preset.prepare) run(distribution, rootfs, command, step)
        preset.packageCommand?.let { run(distribution, rootfs, it, step) }
        for (file in preset.files) {
            val content = file.text?.toByteArray() ?: context.assets.open(checkNotNull(file.asset)).use {
                it.readNBytes(256 * 1024 + 1).also { data -> require(data.size <= 256 * 1024) }
            }
            val command = GuestCommand(listOf("/bin/sh", "-c", writeFile, "workspace-file", file.path,
                if (file.replace) "replace" else "create"), emptyMap(), "/")
            run(distribution, rootfs, command, step, file.path, content)
        }
        for (commands in listOf(preset.setup, preset.verify, preset.cleanup)) {
            for (command in commands) run(distribution, rootfs, command, step)
        }
    }

    private fun run(distribution: Distribution, rootfs: File, command: GuestCommand, step: (String) -> Unit,
                    label: String = command.argv.first(), input: ByteArray? = null) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        step(label)
        val log = File.createTempFile("preset-", ".log", context.cacheDir)
        try {
            val args = listOf("/usr/bin/env") + command.environment.map { (key, value) -> "$key=$value" } + command.argv
            val request = SessionRequest(distribution, rootfs, args, workingDirectory = command.workingDirectory)
            val process = proot.provision(request).redirectOutput(log).start()
            try {
                process.outputStream.use { stream -> if (input != null) stream.write(input) }
                check(process.waitFor(30, TimeUnit.MINUTES)) { "$label: timed out" }
                check(process.exitValue() == 0) {
                    val tail = java.io.RandomAccessFile(log, "r").use { file ->
                        val length = minOf(file.length(), 4096).toInt()
                        file.seek(file.length() - length)
                        ByteArray(length).also(file::readFully).toString(Charsets.UTF_8)
                    }
                    "$label: exit ${process.exitValue()}\n$tail"
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            log.delete()
        }
    }

    private companion object {
        val writeFile = """
            set -eu
            path=${'$'}1
            directory=${'$'}{path%/*}
            directory=${'$'}{directory:-/}
            mkdir -p -- "${'$'}directory"
            if [ "${'$'}2" != replace ] && { [ -e "${'$'}path" ] || [ -L "${'$'}path" ]; }; then
                printf '%s\n' "Preset target already exists: ${'$'}path" >&2
                exit 1
            fi
            [ ! -d "${'$'}path" ]
            umask 077
            temporary=${'$'}(mktemp "${'$'}directory/.workspace-preset.XXXXXX")
            trap 'rm -f -- "${'$'}temporary"' EXIT
            cat > "${'$'}temporary"
            mv -f -- "${'$'}temporary" "${'$'}path"
        """.trimIndent()
    }
}
