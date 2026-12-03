package com.w57736e.walden.launcher

import android.graphics.Bitmap
import com.w57736e.walden.R
import com.w57736e.walden.tr
import com.w57736e.walden.display.decodeWorkspaceIcon
import java.io.Closeable
import java.io.DataInputStream
import java.util.Locale
import kotlin.math.abs

internal class CatalogFiles(command: ProcessBuilder) : Closeable {
    private val child = command.start()
    private val input = DataInputStream(child.inputStream.buffered())
    private val output = child.outputStream.bufferedWriter()
    private val directories = HashMap<String, Set<String>>()

    private fun request(op: Char, path: String): ByteArray? {
        if (Thread.interrupted()) throw InterruptedException()
        if (!path.startsWith('/') || path.any(Char::isISOControl) || path.toByteArray().size >= 4096) return null
        output.write("$op$path\n")
        output.flush()
        val length = input.readInt()
        if (length == -1) return null
        require(length in 0..512 * 1024)
        return ByteArray(length).also(input::readFully)
    }

    fun read(path: String) = request('F', path)
    fun list(path: String) = directories.getOrPut(path) {
        request('D', path)?.decodeToString()?.split('\u0000')?.filter(String::isNotEmpty)?.toSet().orEmpty()
    }
    fun executable(path: String) = request('X', path) != null

    override fun close() {
        try { output.close() } finally {
            child.destroy()
            input.close()
            child.errorStream.close()
        }
    }
}

internal data class LauncherApp(val entry: DesktopEntry, val icon: Bitmap?)

internal data class LauncherCatalog(val apps: List<LauncherApp>, val mangoHud: String?) {
    fun command(app: LauncherApp, withMangoHud: Boolean) = app.entry.command.let { command ->
        if (withMangoHud) command.copy(argv = listOf(requireNotNull(mangoHud) {
            tr(R.string.launcher_mangohud_missing)
        }) + command.argv) else command
    }
}

internal fun scanDesktopApps(files: CatalogFiles, home: String, environment: Map<String, String>, locale: Locale,
                             onlyId: String? = null): LauncherCatalog {
    val roots = (listOf(environment["XDG_DATA_HOME"]?.takeIf { it.startsWith('/') } ?: "$home/.local/share") +
        (environment["XDG_DATA_DIRS"]?.takeIf(String::isNotEmpty) ?: "/usr/local/share:/usr/share").split(':'))
        .filter { it.startsWith('/') }.map { it.trimEnd('/') }.distinct()
    val desktops = environment["XDG_CURRENT_DESKTOP"].orEmpty().split(':').filter(String::isNotEmpty).toSet()
    val path = (environment["PATH"] ?: "/usr/local/bin:/usr/bin:/bin:/usr/local/sbin:/usr/sbin:/sbin")
        .split(':').filter { it.startsWith('/') }
    val programs = mutableMapOf<String, String?>()
    fun executable(name: String): String? {
        if (name !in programs) programs[name] = when {
            name.startsWith('/') -> name.takeIf(files::executable)
            '/' in name || name.isEmpty() -> null
            else -> path.firstOrNull { files.executable("$it/$name") }?.let { "$it/$name" }
        }
        return programs[name]
    }

    val seen = mutableSetOf<String>()
    val entries = mutableListOf<DesktopEntry>()
    fun visit(base: String, relative: String, depth: Int) {
        if (depth > 12 || seen.size >= 8192) return
        val directory = "$base/applications/$relative".trimEnd('/')
        for (leaf in files.list(directory).sorted()) {
            if (leaf.endsWith('/')) { visit(base, relative + leaf, depth + 1); continue }
            if (!leaf.endsWith(".desktop")) continue
            val id = relative.replace('/', '-') + leaf
            if ((onlyId != null && id != onlyId) || !seen.add(id)) continue
            val guestPath = "$directory/$leaf"
            val source = files.read(guestPath)?.decodeToString() ?: continue
            DesktopEntry.parse(id, guestPath, source, locale, desktops, home, ::executable)?.let(entries::add)
        }
    }
    roots.forEach { visit(it, "", 0) }
    val icons = ThemeIcons(files, roots, home)
    val apps = entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { entry: DesktopEntry -> entry.name })
        .map { entry -> LauncherApp(entry, entry.icon?.let(icons::get)) }
    return LauncherCatalog(apps, executable("mangohud"))
}

private class ThemeIcons(private val files: CatalogFiles, roots: List<String>, home: String) {
    private val themes = (listOf("$home/.icons") + roots.map { "$it/icons" }).distinct()
    private val pixmaps = roots.map { "$it/pixmaps" }
    private val cache = mutableMapOf<String, Bitmap?>()
    private val directories by lazy {
        val paths = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        fun theme(name: String) {
            if (!safeName(name) || !visited.add(name) || visited.size > 32) return
            val bases = themes.map { "$it/$name" }
            val index = bases.firstNotNullOfOrNull { files.read("$it/index.theme")?.decodeToString() }.orEmpty()
            val meta = iniGroup(index, "Icon Theme")
            val dirs = (meta["Directories"].orEmpty() + "," + meta["ScaledDirectories"].orEmpty())
                .split(',').map(String::trim).filter { it.isNotEmpty() && it.split('/').all(::safeName) }.distinct()
            val ranked = dirs.map { dir ->
                val section = iniGroup(index, dir)
                val size = section["Size"]?.toIntOrNull() ?: 48
                val scale = section["Scale"]?.toIntOrNull() ?: 1
                val distance = if (section["Type"] == "Scalable") 0 else abs(96 - size * scale)
                dir to (distance + if (section["Context"] == "Applications" || dir.endsWith("/apps")) 0 else 10000)
            }.sortedBy { it.second }.map { it.first }
            for (dir in ranked.ifEmpty { listOf("96x96/apps", "scalable/apps", "64x64/apps", "48x48/apps", "32x32/apps") })
                for (base in bases) paths.add("$base/$dir")
            meta["Inherits"]?.split(',')?.forEach { theme(it.trim()) }
        }
        val settings = files.read("$home/.config/gtk-3.0/settings.ini")?.decodeToString().orEmpty()
        theme(iniGroup(settings, "Settings")["gtk-icon-theme-name"] ?: "default")
        theme("hicolor")
        paths + themes + pixmaps
    }

    fun get(name: String): Bitmap? {
        if (name !in cache) {
            val bytes = if (name.startsWith('/')) files.read(name) else if (safeName(name)) {
                val names = if (name.endsWith(".png") || name.endsWith(".svg")) listOf(name)
                    else listOf("$name.png", "$name.svg")
                directories.firstNotNullOfOrNull { path ->
                    names.firstOrNull { it in files.list(path) }?.let { files.read("$path/$it") }
                }
            } else null
            cache[name] = bytes?.let { runCatching { decodeWorkspaceIcon(it) }.getOrNull() }
        }
        return cache[name]
    }

    private fun safeName(value: String) = value.isNotBlank() && value != "." && value != ".." &&
        '/' !in value && value.none(Char::isISOControl)
}
