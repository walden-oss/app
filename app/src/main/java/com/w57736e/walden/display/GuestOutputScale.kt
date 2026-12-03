package com.w57736e.walden.display

import kotlin.math.roundToInt

private val kdlTokens = Regex("""(?s)/\*.*?\*/|//[^\n]*|/-|"(?:\\.|[^"\\])*"|[{};\n]|[^\s{};"/]+""")
private val nestedOutputs = setOf("winit", "android-1", "wl-1", "wayland", "wayland0", "windowed")

internal fun guestOutputScale(home: String, environment: Map<String, String>, read: (String) -> String?): Int {
    fun percent(value: String?) = value?.toDoubleOrNull()?.takeIf { it in 0.5..4.0 }?.let { (it * 100).roundToInt() }
    val config = environment["XDG_CONFIG_HOME"]?.takeIf { it.startsWith('/') } ?: "$home/.config"
    val visited = mutableSetOf<String>()
    fun niri(path: String): Int? {
        if (visited.size >= 16 || !visited.add(path)) return null
        val source = read(path) ?: return null
        val words = mutableListOf<String>()
        val nested = mutableListOf<Boolean>()
        var result: Int? = null
        fun node() {
            if (nested.lastOrNull() == true && words.firstOrNull() == "scale")
                percent(words.getOrNull(1))?.let { result = it }
            if (nested.isEmpty() && words.firstOrNull() == "include") words.getOrNull(1)?.let {
                val file = it.removeSurrounding("\"")
                niri(if (file.startsWith('/')) file else path.substringBeforeLast('/') + "/" + file)?.let { scale -> result = scale }
            }
        }
        for (match in kdlTokens.findAll(source)) when (val word = match.value) {
            "{" -> {
                nested.add(nested.isEmpty() && words.firstOrNull() == "output" &&
                    words.getOrNull(1)?.removeSurrounding("\"")?.lowercase() in nestedOutputs)
                words.clear()
            }
            "}", ";", "\n" -> {
                node()
                words.clear()
                if (word == "}") nested.removeLastOrNull()
            }
            else -> if (!word.startsWith("//") && !word.startsWith("/*")) words.add(word)
        }
        node()
        return result
    }
    val niriPaths = listOfNotNull(environment["NIRI_CONFIG"]?.takeIf { it.startsWith('/') },
        "$config/niri/config.kdl", "/etc/niri/config.kdl")
    for (path in niriPaths) niri(path)?.let { return it }
    for (path in listOf("$config/weston.ini", "/etc/xdg/weston/weston.ini")) {
        val sections = read(path)?.split(Regex("""(?m)^\s*\[output]\s*$"""))?.drop(1).orEmpty()
        for (section in sections) {
            val fields = section.lineSequence().map(String::trim).takeWhile { !it.startsWith('[') }
                .filter { '=' in it && !it.startsWith('#') }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
            if (fields["name"]?.lowercase() in nestedOutputs) percent(fields["scale"])?.let { return it }
        }
    }
    return percent(environment["GDK_SCALE"]) ?: 100
}
