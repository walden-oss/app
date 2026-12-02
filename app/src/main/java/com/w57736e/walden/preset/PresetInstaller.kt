package com.w57736e.walden.preset

import android.content.Context
import com.w57736e.walden.R
import com.w57736e.walden.tr
import com.w57736e.walden.model.Distribution
import com.w57736e.walden.runtime.GuestEngine
import com.w57736e.walden.runtime.GuestOutput
import com.w57736e.walden.runtime.SessionHandle
import com.w57736e.walden.runtime.SessionRequest
import com.w57736e.walden.terminal.TerminalBuffer
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal class PresetInstaller(private val context: Context, private val configAssets: ConfigAssets) {
    @Volatile private var pty: SessionHandle? = null

    fun resize(rows: Int, columns: Int) {
        val current = pty ?: return
        runCatching { current.resize(rows, columns) }
    }

    fun install(engine: GuestEngine, distribution: Distribution, rootfs: File, terminal: TerminalBuffer,
                output: (ByteArray, Int) -> Unit, step: (String) -> Unit) {
        val configuration = distribution.configuration
        val preset = configuration.recipe
        for (command in preset?.prepare.orEmpty()) run(engine, distribution, rootfs, command, terminal, output, step)
        if (distribution.installRuntimePackages) installRuntimePackages(engine, distribution, rootfs, terminal, output, step)
        if (preset == null) return
        preset.packageCommand?.let { run(engine, distribution, rootfs, it, terminal, output, step) }
        for (file in preset.files) {
            val content = file.text?.encodeToByteArray() ?: readAsset(checkNotNull(file.asset), configuration.assetDigests)
            val command = GuestCommand(listOf("/bin/sh", "-c", writeFile, "workspace-file", file.path,
                if (file.replace) "replace" else "create"), emptyMap(), "/")
            run(engine, distribution, rootfs, command, terminal, output, step, file.path, content)
        }
        for (commands in listOf(preset.setup, preset.verify, preset.cleanup)) {
            for (command in commands) run(engine, distribution, rootfs, command, terminal, output, step)
        }
    }

    private fun readAsset(name: String, digests: Map<String, String>?): ByteArray =
        if (digests != null) configAssets.read(digests.getValue(name))
        else context.assets.open(name).use { it.readConfigBytes(ConfigAssetLimit) }

    fun installRuntimePackages(engine: GuestEngine, distribution: Distribution, rootfs: File, terminal: TerminalBuffer,
        output: (ByteArray, Int) -> Unit, step: (String) -> Unit = {},
    ) {
        val label = tr(R.string.workspace_runtime_packages)
        val packages = RuntimePackages.forDistribution(distribution.release?.id)
        if (packages == null) {
            step(label)
            val notice = (tr(R.string.workspace_runtime_packages_unsupported) + "\r\n").encodeToByteArray()
            output(notice, notice.size)
            return
        }
        run(engine, distribution, rootfs, packages.command(), terminal, output, step, label)
    }

    private fun run(engine: GuestEngine, distribution: Distribution, rootfs: File, command: GuestCommand, terminal: TerminalBuffer,
                    output: (ByteArray, Int) -> Unit, step: (String) -> Unit, label: String = command.argv.first(), input: ByteArray? = null) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        step(label)
        val tty = input == null
        val args = listOf("/usr/bin/env") + command.environment.map { (key, value) -> "$key=$value" } + command.argv
        val request = SessionRequest(distribution, rootfs, args, workingDirectory = command.workingDirectory)
        val process = engine.provision(request, tty).start()
        val terminalPty = if (tty) SessionHandle(process) else null
        pty = terminalPty
        if (terminalPty != null) terminal.sendSize()
        val reader = thread(isDaemon = true, name = "workspace-preset-output") {
            runCatching {
                GuestOutput(process.inputStream).use { stream ->
                    val bytes = ByteArray(8192)
                    while (true) {
                        val count = stream.read(bytes)
                        if (count < 0) break
                        output(bytes, count)
                    }
                }
            }
        }
        try {
            if (input != null) process.outputStream.use { it.write(input) }
            check(process.waitFor(30, TimeUnit.MINUTES)) { "$label: timed out" }
            reader.join(2000)
            check(process.exitValue() == 0) { "$label: exit ${process.exitValue()}" }
        } finally {
            if (pty === terminalPty) pty = null
            runCatching { process.outputStream.close() }
            if (process.isAlive) {
                process.destroy()
                runCatching { if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly() }
                    .onFailure { process.destroyForcibly() }
            }
            runCatching { process.inputStream.close() }
            runCatching { reader.join(2000) }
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
            chmod 0644 "${'$'}temporary"
            mv -f -- "${'$'}temporary" "${'$'}path"
        """.trimIndent()
    }
}
