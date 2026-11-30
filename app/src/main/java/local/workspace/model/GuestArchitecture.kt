package local.workspace.model

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal enum class GuestArchitecture(val machine: Int, val bits: Int, val nameOnLinux: String, val emulator: String?) {
    ARM64(183, 2, "aarch64", null),
    ARM(40, 1, "armv7l", "arm"),
    X86(3, 1, "i686", "i386"),
    X86_64(62, 2, "x86_64", "x86_64"),
    RISCV64(243, 2, "riscv64", "riscv64");

    companion object {
        fun detect(rootfs: File): GuestArchitecture? = sequenceOf("/bin/sh", "/usr/bin/sh", "/bin/bash", "/usr/bin/bash")
            .mapNotNull { path -> guestFile(rootfs.toPath(), path) }
            .mapNotNull { path -> runCatching { Files.newInputStream(path).use { it.readNBytes(64) } }.getOrNull() }
            .firstNotNullOfOrNull(::identify)

        fun identify(header: ByteArray): GuestArchitecture? {
            if (header.size < 52 || header.take(4) != listOf<Byte>(127, 69, 76, 70) || header[5] != 1.toByte())
                return null
            val kind = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getShort(18).toInt()
            return entries.firstOrNull { it.machine == kind && it.bits == header[4].toInt() }
        }

        private fun guestFile(root: Path, filename: String): Path? = runCatching {
            var path = Path.of(filename)
            repeat(40) {
                var physical = root
                var changed = false
                for ((index, part) in path.withIndex()) {
                    physical = physical.resolve(part.toString())
                    if (Files.isSymbolicLink(physical)) {
                        val target = Files.readSymbolicLink(physical)
                        val remaining = if (index + 1 < path.nameCount) path.subpath(index + 1, path.nameCount) else Path.of("")
                        val parent = if (index == 0) Path.of("/") else Path.of("/").resolve(path.subpath(0, index))
                        path = parent.resolve(target).resolve(remaining).normalize()
                        changed = true
                        break
                    }
                }
                if (!changed) return@runCatching physical.takeIf { Files.isRegularFile(it, NOFOLLOW_LINKS) }
            }
            null
        }.getOrNull()
    }
}
