package com.w57736e.walden.launcher

import com.w57736e.walden.preset.GuestCommand
import java.util.Locale

internal data class DesktopEntry(
    val id: String,
    val name: String,
    val icon: String?,
    val keywords: String,
    val command: GuestCommand,
    val terminal: Boolean,
) {
    private val terms = listOf(name, id.removeSuffix(".desktop"), keywords).map { it.lowercase(Locale.ROOT) }

    fun score(query: List<String>): Int? {
        var total = 0
        for (word in query) {
            var best = Int.MAX_VALUE
            for ((field, term) in terms.withIndex()) {
                val start = term.indexOf(word)
                val score = if (start >= 0) field * 16 + (if (start == 0) 0 else 4) + (if (term == word) 0 else 1)
                else {
                    var offset = -1
                    for (letter in word) {
                        offset = term.indexOf(letter, offset + 1)
                        if (offset < 0) break
                    }
                    if (offset < 0) continue
                    64 + field * 16 + offset
                }
                if (score < best) best = score
            }
            if (best == Int.MAX_VALUE) return null
            total += best
        }
        return total
    }

    companion object {
        fun parse(id: String, path: String, source: String, locale: Locale, desktops: Set<String>, home: String,
                  executable: (String) -> String?): DesktopEntry? {
            val fields = iniGroup(source, "Desktop Entry")
            if (fields["Type"] != "Application" || listOf("Hidden", "NoDisplay").any {
                    fields[it].equals("true", ignoreCase = true)
                }) return null
            if (fields["OnlyShowIn"]?.split(';')?.none(desktops::contains) == true ||
                fields["NotShowIn"]?.split(';')?.any(desktops::contains) == true) return null
            fun local(key: String): String? = listOf(locale.toString(), locale.language).firstNotNullOfOrNull {
                fields["$key[$it]"]
            } ?: fields[key]
            val name = local("Name")?.let(::unescape)?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) } ?: return null
            val icon = fields["Icon"]?.let(::unescape)?.takeIf(String::isNotBlank)
            fields["TryExec"]?.let { if (executable(unescape(it)) == null) return null }
            val words = arguments(unescape(fields["Exec"] ?: return null)) ?: return null
            val argv = mutableListOf<String>()
            for (word in words) {
                when (word) {
                    "%f", "%F", "%u", "%U", "%d", "%D", "%n", "%N", "%v", "%m" -> continue
                    "%i" -> if (icon != null) argv.addAll(listOf("--icon", icon))
                    else -> {
                        val argument = StringBuilder()
                        var i = 0
                        while (i < word.length) {
                            val c = word[i++]
                            if (c != '%') argument.append(c)
                            else when (word.getOrNull(i++)) {
                                '%' -> argument.append('%')
                                'c' -> argument.append(name)
                                'k' -> argument.append(path)
                                else -> return null
                            }
                        }
                        argv.add(argument.toString())
                    }
                }
            }
            if (argv.isEmpty() || argv.any { '\u0000' in it }) return null
            argv[0] = executable(argv.first()) ?: return null
            val directory = fields["Path"]?.let(::unescape)?.takeIf(String::isNotBlank) ?: home
            if (!directory.startsWith('/') || directory.any(Char::isISOControl)) return null
            return DesktopEntry(id, name, icon, listOfNotNull(local("GenericName"), local("Keywords")).joinToString(" "),
                GuestCommand(argv, workingDirectory = directory), fields["Terminal"].equals("true", ignoreCase = true))
        }

        private fun arguments(value: String): List<String>? {
            val result = mutableListOf<String>()
            val word = StringBuilder()
            var quoted = false
            var started = false
            var i = 0
            while (i < value.length) {
                val c = value[i++]
                when {
                    c == '"' -> { quoted = !quoted; started = true }
                    c == '\\' -> {
                        val next = value.getOrNull(i++) ?: return null
                        if (quoted && next !in "\"\\$\u0060") word.append('\\')
                        word.append(next)
                        started = true
                    }
                    c.isWhitespace() && !quoted -> if (started) {
                        result.add(word.toString())
                        word.clear()
                        started = false
                    }
                    else -> { word.append(c); started = true }
                }
            }
            if (quoted) return null
            if (started) result.add(word.toString())
            return result
        }

        private fun unescape(value: String) = buildString {
            var i = 0
            while (i < value.length) {
                val c = value[i++]
                if (c != '\\' || i == value.length) append(c)
                else when (val escaped = value[i++]) {
                    's' -> append(' ')
                    'n' -> append('\n')
                    't' -> append('\t')
                    'r' -> append('\r')
                    '\\' -> append('\\')
                    else -> { append('\\'); append(escaped) }
                }
            }
        }
    }
}

internal fun iniGroup(source: String, group: String): Map<String, String> = buildMap {
    var active = false
    for (line in source.lineSequence()) {
        if (line.startsWith('[')) {
            if (active) break
            active = line.trimEnd() == "[$group]"
        } else if (active && !line.startsWith('#')) {
            val equals = line.indexOf('=')
            if (equals > 0) put(line.substring(0, equals).trim(), line.substring(equals + 1).trim())
        }
    }
}
