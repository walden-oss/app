package com.w57736e.walden.runtime

import android.content.Context
import com.w57736e.walden.R
import com.w57736e.walden.model.GuestArchitecture
import com.w57736e.walden.tr
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSignatureList
import org.bouncycastle.openpgp.PGPUtil
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection

internal data class PRootRelease(val version: String, val path: String, val bytes: Int, val sha256: String)

internal class TermuxPRootRepository(private val context: Context) {
    fun latest(): PRootRelease {
        val release = repository("dists/stable/Release") { it.bounded(256 * 1024) }
        val signature = repository("dists/stable/Release.gpg") { it.bounded(64 * 1024) }
        verifyRelease(release, signature)
        val architecture = checkNotNull(GuestArchitecture.host.termuxArch)
        val compressedPath = "main/binary-$architecture/Packages.gz"
        val compressed = release.decodeToString().substringAfter("\nSHA256:\n", "").lineSequence()
            .takeWhile { it.startsWith(' ') }.map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size == 3 && it.last() == compressedPath }
            ?: error(tr(R.string.proot_invalid_package))
        val maximum = compressed[1].toInt()
        require(maximum in 1..indexLimit) { tr(R.string.proot_invalid_package) }
        val index = repository("dists/stable/$compressedPath") { it.bounded(maximum) }
        require(index.size == maximum && index.sha256() == compressed[0]) { tr(R.string.proot_invalid_package) }
        val packages = GZIPInputStream(index.inputStream()).use { it.bounded(indexLimit).decodeToString() }
        val fields = packages.split("\n\n").firstOrNull { it.startsWith("Package: proot\n") }
            ?.lineSequence()?.mapNotNull { line ->
                val split = line.indexOf(": ")
                if (split < 1) null else line.substring(0, split) to line.substring(split + 2)
            }?.toMap() ?: error(tr(R.string.proot_release_missing))
        val path = fields.getValue("Filename")
        val bytes = fields.getValue("Size").toInt()
        val sha256 = fields.getValue("SHA256")
        require(fields["Architecture"] == architecture &&
            path.matches(Regex("""pool/main/p/proot/proot_[A-Za-z0-9.+~%_-]+_${architecture}\.deb""")) &&
            bytes in 1..prootBinaryLimit && sha256.matches(Regex("[0-9a-f]{64}"))) {
            tr(R.string.proot_invalid_package)
        }
        return PRootRelease(fields.getValue("Version"), path, bytes, sha256)
    }

    fun download(release: PRootRelease): ByteArray = repository(release.path) { it.bounded(release.bytes) }.also {
        require(it.size == release.bytes && it.sha256() == release.sha256) { tr(R.string.proot_invalid_package) }
    }

    private fun verifyRelease(release: ByteArray, signature: ByteArray) {
        val fingerprintCalculator = BcKeyFingerprintCalculator()
        val keys = context.assets.open("termux-autobuilds.gpg").use {
            PGPPublicKeyRingCollection(it, fingerprintCalculator)
        }
        val signed = PGPUtil.getDecoderStream(signature.inputStream()).use { decoded ->
            val objects = PGPObjectFactory(decoded, fingerprintCalculator)
            generateSequence { objects.nextObject() }.filterIsInstance<PGPSignatureList>().any { signatures ->
                signatures.any signature@{ sign ->
                    val key = keys.getPublicKey(sign.keyID)
                    if (key == null || sign.hashAlgorithm !in listOf(HashAlgorithmTags.SHA256,
                            HashAlgorithmTags.SHA384, HashAlgorithmTags.SHA512)) return@signature false
                    sign.init(BcPGPContentVerifierBuilderProvider(), key)
                    sign.update(release)
                    sign.verify()
                }
            }
        }
        require(signed) { tr(R.string.proot_invalid_signature) }
    }

    private fun <T> repository(path: String, read: (InputStream) -> T): T {
        val connection = URL("https://packages.termux.dev/apt/termux-main/$path").openConnection() as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        try {
            require(connection.responseCode == 200) { tr(R.string.proot_http_error, connection.responseCode) }
            return connection.inputStream.buffered().use(read)
        } finally {
            connection.disconnect()
        }
    }

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

    private companion object {
        const val indexLimit = 16 * 1024 * 1024
    }
}

internal const val prootBinaryLimit = 8 * 1024 * 1024

internal fun InputStream.bounded(limit: Int): ByteArray = readNBytes(limit + 1).also {
    require(it.size <= limit) { tr(R.string.proot_invalid_package) }
}
