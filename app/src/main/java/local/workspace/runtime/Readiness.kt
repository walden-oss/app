package local.workspace.runtime

import local.workspace.R
import local.workspace.model.RuntimeMode
import local.workspace.model.GuestRelease
import local.workspace.preset.GuestAction
import local.workspace.tr
import java.io.File
import java.util.concurrent.TimeUnit

internal data class ReadinessCheck(
    val key: String,
    val label: String,
    val passed: Boolean?,
    val detail: String,
    val required: Boolean = false,
    val badge: String? = null,
    val evidence: String? = null,
)

internal data class ReadinessReport(
    val distributionId: String,
    val mode: RuntimeMode,
    val checks: List<ReadinessCheck> = emptyList(),
    val detail: String? = null,
    val checking: Boolean = false,
    val authorization: Boolean = false,
    val releaseVersion: String? = null,
) {
    val blocked get() = detail != null || checks.any { it.required && it.passed == false }
    val ready get() = checks.any { it.key == "shell" && it.passed == true } && !blocked &&
        checks.none { it.passed == false }
    fun failed(key: String) = checks.any { it.key == key && it.passed == false }
}

internal data class LaunchReadiness(
    val distributionId: String,
    val startedAt: Long,
    val checks: List<ReadinessCheck> = emptyList(),
)

internal const val systemBusCheckKey = "system-bus"

internal fun systemBusCheck(event: GuestEvent?, enabled: Boolean = true, failure: String? = null): ReadinessCheck {
    val notice = event?.notice
    val detail = when {
        !enabled -> R.string.workspace_check_bus_disabled
        failure != null -> R.string.workspace_check_bus_bridge_failed
        notice == GuestNotice.DBUS_READY -> R.string.workspace_check_bus_ready
        notice == GuestNotice.DBUS_MISSING -> R.string.workspace_check_bus_missing
        notice == GuestNotice.DBUS_START_FAILED -> R.string.workspace_check_bus_start_failed
        notice == GuestNotice.DBUS_PYTHON_MISSING -> R.string.workspace_check_bus_python_missing
        notice == GuestNotice.DBUS_PROVIDERS_FAILED -> R.string.workspace_check_bus_provider_failed
        else -> R.string.workspace_check_bus_no_report
    }
    val passed = if (enabled) notice == GuestNotice.DBUS_READY && failure == null else null
    return ReadinessCheck(systemBusCheckKey, tr(R.string.workspace_check_bus), passed, tr(detail), evidence = failure ?: event?.evidence)
}

internal val GuestNotice.isBusStatus get() = when (this) {
    GuestNotice.CHROOT_READY, GuestNotice.CHROOT_PROC_FALLBACK -> false
    else -> true
}

internal class GuestReadiness(private val cache: File) {
    fun checks(actions: List<GuestAction>): List<ReadinessCheck> {
        fun check(key: String, label: Int, detail: Int, required: Boolean = false) =
            ReadinessCheck(key, tr(label), null, tr(detail), required)
        return listOf(
            check("shell", R.string.workspace_check_shell, R.string.workspace_check_shell_detail, required = true),
            check("pty", R.string.workspace_check_pty, R.string.workspace_check_pty_detail, required = true),
            check("ttyname", R.string.workspace_check_tty, R.string.workspace_check_tty_detail),
            check("processes", R.string.workspace_check_processes, R.string.workspace_check_processes_detail),
            check("disk", R.string.workspace_check_disk, R.string.workspace_check_disk_detail),
            ReadinessCheck("cpuinfo", "/proc/cpuinfo", null, tr(R.string.workspace_check_cpuinfo_detail)),
            ReadinessCheck("shm", "/dev/shm", null, tr(R.string.workspace_check_shm_detail)),
        ) + actions.map { action ->
            ReadinessCheck("action:" + action.id, action.label, null,
                tr(R.string.workspace_check_action_detail, action.command.argv.first(), action.command.workingDirectory),
                required = true)
        }
    }

    fun inspect(engine: GuestEngine, request: SessionRequest, actions: List<GuestAction>): ReadinessReport {
        val mode = engine.mode
        val id = request.distribution.id
        val checks = checks(actions)
        val paths = actions.flatMap { action ->
            val config = action.command.argv.zipWithNext().firstOrNull { (flag, path) ->
                flag == "--config" && path.startsWith('/') && path.none(Char::isISOControl)
            }?.second
            listOf("action:" + action.id, action.command.argv.first(), action.command.workingDirectory,
                (action.requiredFiles + listOfNotNull(config)).distinct().joinToString("\n"))
        }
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
            var bus: GuestEvent? = null
            val output = GuestOutput(log.inputStream()) { if (it.notice.isBusStatus) bus = it }
                .use { it.readNBytes(32 * 1024) }.decodeToString()
            val results = output.lineSequence().mapNotNull { line ->
                val parts = line.trimEnd('\r').split('\t', limit = 4)
                if (parts.size >= 3 && parts[0] == "WS_PROBE" && parts[2] in setOf("ok", "fail")) {
                    val evidence = parts.getOrNull(3)?.filterNot(Char::isISOControl)?.take(500)?.ifBlank { null }
                    parts[1] to ((parts[2] == "ok") to evidence)
                } else null
            }.toMap()
            val detail = when {
                !finished -> tr(R.string.workspace_check_timeout)
                process.exitValue() != 0 || results["shell"]?.first != true ->
                    output.lines().lastOrNull { it.isNotBlank() && !it.startsWith("WS_PROBE") }?.take(500)
                        ?: tr(R.string.text_session_exited_with_status_1_see_log, process.exitValue())
                checks.any { it.required && it.key !in results } ->
                    tr(R.string.workspace_check_incomplete)
                else -> null
            }
            val completed = checks.map { check ->
                results[check.key]?.let { (passed, evidence) -> check.copy(passed = passed, evidence = evidence) } ?: check
            }
            val version = if (finished && process.exitValue() == 0) output.lineSequence().firstNotNullOfOrNull {
                it.trimEnd('\r').takeIf { line -> line.startsWith("WS_RELEASE\t") }
                    ?.substringAfter('\t')?.let(GuestRelease::exactVersion)
            } else null
            return ReadinessReport(id, mode, completed +
                listOfNotNull(request.systemBus?.let { systemBusCheck(bus) }), detail, releaseVersion = version)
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
                if evidence=${'$'}("${'$'}@" 2>&1); then value=ok; else value=fail; fi
                first=${'$'}{evidence%%'
            '*}
                printf 'WS_PROBE\t%s\t%s\t%s\n' "${'$'}key" "${'$'}value" "${'$'}first"
            }
            report shell true
            report pty test -t 0
            report ttyname tty
            report processes sh -c 'test -r "/proc/$$/stat" && ps >/dev/null'
            report disk sh -c 'df -P / >/dev/null'
            report cpuinfo test -r /proc/cpuinfo
            report shm sh -c 'p=${'$'}(mktemp /dev/shm/.workspace-check.XXXXXX) && rm -f -- "${'$'}p"'
            action() {
                test -x "${'$'}1" || { printf '%s\n' "${'$'}1"; return 1; }
                test -d "${'$'}2" || { printf '%s\n' "${'$'}2"; return 1; }
                test -z "${'$'}3" && return 0
                while IFS= read -r path; do
                    test -r "${'$'}path" || { printf '%s\n' "${'$'}path"; return 1; }
                done <<EOF
            ${'$'}3
            EOF
            }
            while [ "${'$'}#" -ge 4 ]; do
                report "${'$'}1" action "${'$'}2" "${'$'}3" "${'$'}4"
                shift 4
            done
            if command -v lsb_release >/dev/null 2>&1; then
                if command -v timeout >/dev/null 2>&1; then set -- timeout 2 lsb_release
                else set -- lsb_release; fi
                if release=${'$'}("${'$'}@" -rs 2>/dev/null); then
                    printf 'WS_RELEASE\t%s\n' "${'$'}release"
                fi
            fi
        """.trimIndent()
    }
}
