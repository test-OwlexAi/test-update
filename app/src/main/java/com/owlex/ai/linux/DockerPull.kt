package com.owlex.ai.linux

import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads a public image from Docker Hub without an account: finds the linux/arm64
 * variant and hands each of its layers (gzip tar) to the caller, base layer first.
 */
object DockerPull {
    private const val REGISTRY = "https://registry-1.docker.io/v2"

    private const val ACCEPT = "application/vnd.oci.image.index.v1+json, " +
        "application/vnd.docker.distribution.manifest.list.v2+json, " +
        "application/vnd.oci.image.manifest.v1+json, " +
        "application/vnd.docker.distribution.manifest.v2+json"

    class Layer(val digest: String, val size: Long, val mediaType: String)

    /** The layers of [image]:[tag] for linux/arm64. */
    fun layers(image: String, tag: String): Pair<String, List<Layer>> {
        val token = token(image)
        var manifest = get("$REGISTRY/$image/manifests/$tag", token)
        if (manifest.has("manifests")) {
            val list = manifest.getJSONArray("manifests")
            val arm = (0 until list.length()).map { list.getJSONObject(it) }.firstOrNull {
                val p = it.optJSONObject("platform") ?: return@firstOrNull false
                p.optString("os") == "linux" && p.optString("architecture") == "arm64"
            } ?: error("$image:$tag has no version for ARM64 phones")
            manifest = get("$REGISTRY/$image/manifests/${arm.getString("digest")}", token)
        }
        val layers = manifest.getJSONArray("layers")
        return token to (0 until layers.length()).map {
            val l = layers.getJSONObject(it)
            Layer(l.getString("digest"), l.optLong("size"), l.optString("mediaType"))
        }
    }

    /** Opens a layer's bytes. The registry redirects to a storage server, which gets no token. */
    fun open(image: String, token: String, layer: Layer): InputStream {
        var url = "$REGISTRY/$image/blobs/${layer.digest}"
        var auth: String? = token
        repeat(5) {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                auth?.let { setRequestProperty("Authorization", "Bearer $it") }
            }
            when (c.responseCode) {
                200 -> return c.inputStream
                301, 302, 303, 307, 308 -> {
                    url = c.getHeaderField("Location") ?: error("Redirect without a location")
                    auth = null
                    c.disconnect()
                }
                else -> error("Download failed: HTTP ${c.responseCode}")
            }
        }
        error("Too many redirects")
    }

    private fun token(image: String): String {
        val url = "https://auth.docker.io/token?service=registry.docker.io&scope=repository:$image:pull"
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
        }
        if (c.responseCode != 200) error("Docker Hub refused: HTTP ${c.responseCode}")
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getString("token")
    }

    private fun get(url: String, token: String): JSONObject {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", ACCEPT)
        }
        if (c.responseCode != 200) error("Docker Hub: HTTP ${c.responseCode} for ${url.substringAfter("/v2/")}")
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    }
}
