package dev.iptvplayer.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import dev.iptvplayer.data.Prefs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Tiny memory + disk image cache for channel logos, decoded at display size. */
class LogoLoader(ctx: Context, private val targetPx: Int, private val onLoaded: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val mem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val failed = HashSet<String>()
    private val inflight = HashSet<String>()
    private val exec = Executors.newFixedThreadPool(3)
    private val dir = File(ctx.cacheDir, "logos").apply { mkdirs() }
    private var pendingNotify = false

    fun get(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        mem.get(url)?.let { return it }
        if (url in failed || !inflight.add(url)) return null
        exec.execute {
            val bmp = runCatching { load(url) }.getOrNull()
            main.post {
                inflight.remove(url)
                if (bmp != null) {
                    mem.put(url, bmp)
                    // Coalesce redraws when many logos land at once.
                    if (!pendingNotify) {
                        pendingNotify = true
                        main.postDelayed({ pendingNotify = false; onLoaded() }, 50)
                    }
                } else failed += url
            }
        }
        return null
    }

    fun shutdown() = exec.shutdownNow()

    private fun load(url: String): Bitmap? {
        val f = File(dir, sha1(url))
        if (!f.exists()) {
            val tmp = File(dir, f.name + ".tmp")
            if (url.startsWith("http")) {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 10000
                c.setRequestProperty("User-Agent", Prefs.DEFAULT_UA)
                try {
                    if (c.responseCode !in 200..299) return null
                    c.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
                } finally { c.disconnect() }
            } else return null
            if (tmp.length() == 0L || tmp.length() > 4_000_000) { tmp.delete(); return null }
            tmp.renameTo(f)
        }
        return decode(f)
    }

    private fun decode(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) { f.delete(); return null }
        var s = 1
        while (o.outHeight / (s * 2) >= targetPx && o.outWidth / (s * 2) >= targetPx) s *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        if (b.height <= targetPx * 3 / 2) return b
        val w = (b.width * targetPx / b.height.toFloat()).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(b, w, targetPx, true).also { if (it !== b) b.recycle() }
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
