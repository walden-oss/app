package com.w57736e.walden.appearance

import com.w57736e.walden.R
import com.w57736e.walden.tr
import org.json.JSONObject
import java.io.InputStream
import java.net.URI
import javax.net.ssl.HttpsURLConnection

internal object AppearanceHttp {
    fun json(url: String, limit: Int = 1024 * 1024): JSONObject = read(url) { input ->
        val content = input.readNBytes(limit + 1)
        require(content.size <= limit) { tr(R.string.appearance_catalog_invalid) }
        JSONObject(content.toString(Charsets.UTF_8))
    }

    fun <T> read(url: String, consume: (InputStream) -> T): T {
        var uri = URI(url)
        repeat(6) {
            require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.host in hosts)
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 12000
                connection.readTimeout = 20000
                connection.setRequestProperty("User-Agent", "Wayland-Workspace")
                when (val status = connection.responseCode) {
                    200 -> return connection.inputStream.use(consume)
                    301, 302, 303, 307, 308 -> uri = uri.resolve(checkNotNull(connection.getHeaderField("Location")))
                    else -> error(tr(R.string.appearance_catalog_http, status))
                }
            } finally {
                connection.disconnect()
            }
        }
        error(tr(R.string.appearance_catalog_invalid))
    }

    private val hosts = setOf("api.github.com", "raw.githubusercontent.com", "github.com", "avatars.githubusercontent.com",
        "release-assets.githubusercontent.com", "objects.githubusercontent.com")
}
