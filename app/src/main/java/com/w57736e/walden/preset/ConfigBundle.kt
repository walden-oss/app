package com.w57736e.walden.preset

import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import java.io.InputStream
import java.util.zip.CRC32

internal object ConfigBundle {
    fun read(input: InputStream): PreparedConfig {
        val bytes = input.readConfigBytes(ConfigManifestLimit + 33 * ConfigAssetLimit)
        val files = linkedMapOf<String, ByteArray>()
        val names = mutableSetOf<String>()
        ZipFile.builder().setSeekableByteChannel(SeekableInMemoryByteChannel(bytes)).get().use { zip ->
            for (entry in zip.entries.iterator()) {
                val name = entry.name.removeSuffix("/")
                val fileType = entry.unixMode and 0xf000
                require(names.size < 128 && names.add(name) && validConfigPath(name) &&
                    (fileType == 0 || fileType == if (entry.isDirectory) 0x4000 else 0x8000)) {
                    "Invalid or duplicate configuration bundle entry"
                }
                if (entry.isDirectory) {
                    require(name == "assets" || name.startsWith("assets/"))
                    continue
                }
                val limit = when {
                    name == "config.json" -> ConfigManifestLimit
                    name.startsWith("assets/") -> ConfigAssetLimit
                    else -> error("Unexpected configuration bundle file: $name")
                }
                require(files.size < 33 && entry.size in 0..limit.toLong() && zip.canReadEntryData(entry))
                val content = zip.getInputStream(entry).use { it.readConfigBytes(limit) }
                require(content.size.toLong() == entry.size && CRC32().apply { update(content) }.value == entry.crc) {
                    "Corrupt configuration bundle file: $name"
                }
                files[name] = content
            }
        }
        val manifest = ConfigManifest.decode(requireNotNull(files.remove("config.json")) { "Bundle needs config.json" })
        return PreparedConfig(manifest, files)
    }
}
