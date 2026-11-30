package dev.iptvplayer.data

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

object Net {

    /** Opens http(s), content:// or file sources, transparently gunzipping .gz payloads. */
    fun open(ctx: Context, url: String, ua: String): InputStream {
        val raw: InputStream = when {
            url.startsWith("content://") ->
                ctx.contentResolver.openInputStream(Uri.parse(url)) ?: throw IOException("Cannot open file")
            url.startsWith("file://") -> FileInputStream(Uri.parse(url).path ?: throw IOException("Bad file URL"))
            url.startsWith("/") -> FileInputStream(url)
            else -> http(url, ua)
        }
        val bin = BufferedInputStream(raw, 64 * 1024)
        bin.mark(4)
        val b1 = bin.read()
        val b2 = bin.read()
        bin.reset()
        return if (b1 == 0x1f && b2 == 0x8b) BufferedInputStream(GZIPInputStream(bin, 64 * 1024), 64 * 1024) else bin
    }

    private fun http(start: String, ua: String): InputStream {
        var url = start
        repeat(8) {
            val c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept", "*/*")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without Location")
                url = URL(URL(url), loc).toString()
                c.disconnect()
                return@repeat
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("HTTP $code from ${redact(url)}")
            }
            return c.inputStream
        }
        throw IOException("Too many redirects")
    }

    /** IPTV URLs often embed credentials; keep them out of error messages. */
    fun redact(url: String): String = runCatching { URL(url).host }.getOrNull() ?: "source"
}
