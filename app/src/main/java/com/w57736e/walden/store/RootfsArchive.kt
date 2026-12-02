package com.w57736e.walden.store

import android.system.Os
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import com.w57736e.walden.R
import com.w57736e.walden.tr
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.tukaani.xz.XZInputStream

internal class RootfsArchive(private val nativeDirectory: File) {
    fun extract(archive: InputStream, root: Path) {
        val source = BufferedInputStream(archive)
        source.mark(6)
        val header = source.readNBytes(6)
        source.reset()
        val input = when {
            GzipCompressorInputStream.matches(header, header.size) -> GZIPInputStream(source)
            XZCompressorInputStream.matches(header, header.size) -> XZInputStream(source, 128 * 1024)
            BZip2CompressorInputStream.matches(header, header.size) -> BZip2CompressorInputStream(source)
            else -> source
        }
        val pendingLinks = mutableListOf<Pair<Path, Path>>()
        val directories = mutableMapOf<Path, Pair<Int, FileTime>>()
        var files = 0
        var expanded = 0L
        TarArchiveInputStream(input).use { tar ->
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val entry = tar.nextEntry ?: break
                if (entry.name == "." || entry.name == "./") continue
                require(++files <= 300000 && entry.size in 0..(4L * 1024 * 1024 * 1024 - expanded)) {
                    "Root filesystem archive exceeds the unpacked size limit"
                }
                expanded += entry.size
                val destination = entryPath(root, entry.name)
                ensureRootfsParents(root, destination.parent)
                when {
                    entry.isDirectory -> {
                        if (!Files.exists(destination, NOFOLLOW_LINKS)) Files.createDirectory(destination)
                        require(Files.isDirectory(destination, NOFOLLOW_LINKS)) { tr(R.string.text_another_archive_entry_occupies_this_directory) }
                        directories[destination] = entry.mode to entry.lastModifiedTime
                    }
                    entry.isSymbolicLink -> Files.createSymbolicLink(destination, Path.of(entry.linkName))
                    entry.isLink -> pendingLinks += destination to entryPath(root, entry.linkName)
                    entry.isFile -> {
                        Files.newOutputStream(destination, java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE).use { tar.copyTo(it) }
                        Os.chmod(destination.toString(), (entry.mode and 0x1ff) or 0x180)
                        Files.setLastModifiedTime(destination, entry.lastModifiedTime)
                    }
                }
            }
        }
        restoreHardLinks(root, pendingLinks)
        for ((directory, attributes) in directories.entries.sortedByDescending { it.key.nameCount }) {
            val (mode, modified) = attributes
            Os.chmod(directory.toString(), (mode and 0x3ff) or 0x1c0)
            Files.setLastModifiedTime(directory, modified)
        }
    }

    private fun restoreHardLinks(root: Path, pending: List<Pair<Path, Path>>) {
        if (pending.isEmpty()) return
        val links = pending.toMap()
        require(links.size == pending.size) { tr(R.string.text_invalid_hard_link_target) }
        val sources = links.mapValues { (_, origin) ->
            var target = origin
            val visited = mutableSetOf<Path>()
            while (target in links) {
                require(visited.add(target)) { tr(R.string.text_invalid_hard_link_target) }
                target = links.getValue(target)
            }
            ensureRootfsParents(root, target.parent)
            require(Files.isRegularFile(target, NOFOLLOW_LINKS)) { tr(R.string.text_invalid_hard_link_target) }
            target
        }
        val helper = File(nativeDirectory, "libwalden_archive_links.so")
        val process = ProcessBuilder(helper.path, root.toString())
            .redirectErrorStream(true).start()
        try {
            val write = runCatching {
                process.outputStream.buffered().use { output ->
                    for ((destination, source) in sources) {
                        require(!Files.exists(destination, NOFOLLOW_LINKS)) { tr(R.string.text_invalid_hard_link_target) }
                        for (entry in listOf(source, destination)) {
                            output.write(root.relativize(entry).toString().encodeToByteArray())
                            output.write(0)
                        }
                    }
                }
            }
            check(process.waitFor(90, TimeUnit.SECONDS)) { tr(R.string.text_invalid_hard_link_target) }
            check(process.exitValue() == 0) {
                process.inputStream.bufferedReader().use { it.readText().trim() }.ifEmpty {
                    tr(R.string.text_invalid_hard_link_target)
                }
            }
            write.getOrThrow()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun entryPath(root: Path, name: String): Path {
        val relative = Path.of(name)
        require(!relative.isAbsolute && relative.none { it.toString() == ".." }) { tr(R.string.text_archive_entry_escapes_the_root_filesystem) }
        return root.resolve(relative).normalize().also { require(it != root && it.startsWith(root)) }
    }
}

internal fun ensureRootfsParents(root: Path, destination: Path) {
    var cursor = root
    for (element in root.relativize(destination)) {
        cursor = cursor.resolve(element)
        if (!Files.exists(cursor, NOFOLLOW_LINKS)) Files.createDirectory(cursor)
        require(Files.isDirectory(cursor, NOFOLLOW_LINKS)) { tr(R.string.text_archive_directory_traverses_a_symbolic_link) }
    }
}
