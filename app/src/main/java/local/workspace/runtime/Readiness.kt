package local.workspace.runtime

import local.workspace.R
import local.workspace.model.RuntimeMode
import local.workspace.preset.GuestAction
import local.workspace.tr
import java.io.File
import java.util.concurrent.TimeUnit

internal data class ReadinessCheck(val key: String, val label: String, val passed: Boolean, val required: Boolean = false)

internal data class ReadinessReport(
    val distributionId: String,
    val mode: RuntimeMode,
    val checks: List<ReadinessCheck> = emptyList(),
    val detail: String? = null,
    val checking: Boolean = false,
    val authorization: Boolean = false,
) {
    val ready get() = checks.isNotEmpty() && detail == null && checks.none { it.required && !it.passed }
    fun failed(key: String) = checks.any { it.key == key && !it.passed }
}

internal class GuestReadiness(private val cache: File) {
    fun inspect(engine: GuestEngine, request: SessionRequest, actions: List<GuestAction>,
                legacyDesktop: Pair<String, String>?): ReadinessReport {
        val mode = engine.mode
        val id = request.distribution.id
        val checks = linkedMapOf(
            "shell" to (tr(R.string.workspace_check_shell) to true),
            "pty" to (tr(R.string.workspace_check_pty) to true),
            "ttyname" to (tr(R.string.workspace_check_tty) to false),
            "processes" to (tr(R.string.workspace_check_processes) to false),
            "disk" to (tr(R.string.workspace_check_disk) to false),
            "cpuinfo" to ("/proc/cpuinfo" to false),
            "shm" to ("/dev/shm" to false),
        )
        val paths = actions.flatMap { action ->
            val key = "action:" + action.id
            checks[key] = action.label to true
            val config = action.command.argv.zipWithNext().firstOrNull { (flag, path) ->
                flag == "--config" && path.startsWith('/') && path.none(Char::isISOControl)
            }?.second
            listOf(key, action.command.argv.first(), action.command.workingDirectory,
                (action.requiredFiles + listOfNotNull(config)).distinct().joinToString("\n"))
        } + legacyDesktop?.let { (program, config) ->
            checks["legacy-desktop"] = "Niri" to false
            listOf("legacy-desktop", program, "/", config)
        }.orEmpty()
        val log = File.createTempFile("readiness-", ".log", cache)
        val process = try {
            engine.start(request.copy(command = listOf("/bin/sh", "-c", probe, "workspace-probe") + paths))
                .redirectOutput(log).start()
        } catch (error: Exception) {
            log.delete()
            throw error
        }
        try {
            val finished = process.waitFor(if (mode == RuntimeMode.Chroot) 20 else 8, TimeUnit.SECONDS)
            val output = log.inputStream().use { it.readNBytes(32 * 1024) }.decodeToString()
            val results = output.lineSequence().mapNotNull { line ->
                val parts = line.trimEnd('\r').split('\t')
                if (parts.size == 3 && parts[0] == "WS_PROBE" && parts[2] in setOf("ok", "fail"))
                    parts[1] to (parts[2] == "ok") else null
            }.toMap()
            val detail = when {
                !finished -> tr(R.string.workspace_check_timeout)
                process.exitValue() != 0 || results["shell"] != true ->
                    output.lines().lastOrNull { it.isNotBlank() && !it.startsWith("WS_PROBE") }?.take(500)
                        ?: tr(R.string.text_session_exited_with_status_1_see_log, process.exitValue())
                checks.any { (key, description) -> description.second && key !in results } ->
                    tr(R.string.workspace_check_incomplete)
                else -> null
            }
            return ReadinessReport(id, mode, results.mapNotNull { (key, passed) ->
                checks[key]?.let { (label, required) -> ReadinessCheck(key, label, passed, required) }
            }, detail)
        } finally {
            runCatching { process.outputStream.close() }
            if (process.isAlive) process.destroyForcibly()
            log.delete()
        }
    }

    private companion object {
        val probe = """
            report() {
                key=${'$'}1
                shift
                if "${'$'}@"; then value=ok; else value=fail; fi
                printf 'WS_PROBE\t%s\t%s\n' "${'$'}key" "${'$'}value"
            }
            report shell true
            report pty test -t 0
            if command -v tty >/dev/null; then
                report ttyname sh -c 'tty >/dev/null 2>&1'
            fi
            report processes sh -c 'test -r "/proc/$$/stat" && ps >/dev/null 2>&1'
            report disk sh -c 'df -P / >/dev/null 2>&1'
            report cpuinfo test -r /proc/cpuinfo
            report shm sh -c 'p=${'$'}(mktemp /dev/shm/.workspace-check.XXXXXX) && rm -f -- "${'$'}p"'
            action() {
                test -x "${'$'}1" && test -d "${'$'}2" || return 1
                test -z "${'$'}3" && return 0
                while IFS= read -r path; do
                    test -r "${'$'}path" || return 1
                done <<EOF
            ${'$'}3
            EOF
            }
            while [ "${'$'}#" -ge 4 ]; do
                report "${'$'}1" action "${'$'}2" "${'$'}3" "${'$'}4"
                shift 4
            done
        """.trimIndent()
    }
}
