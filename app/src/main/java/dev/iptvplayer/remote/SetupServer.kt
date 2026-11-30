package dev.iptvplayer.remote

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * A tiny HTTP server, alive only while Settings is open, that lets the user
 * paste playlist/EPG URLs or upload an .m3u file from a phone or computer on
 * the same network — far nicer than typing long URLs with a TV remote.
 */
class SetupServer(private val cb: Callback) {

    interface Callback {
        fun current(): Triple<String, String, String>
        fun onSave(playlist: String, epg: String, ua: String)
        fun onUpload(data: ByteArray): String
    }

    @Volatile private var server: ServerSocket? = null

    fun start(): Boolean {
        if (server != null) return true
        val s = runCatching { ServerSocket(PORT) }.getOrNull() ?: return false
        server = s
        thread(name = "setup-server", isDaemon = true) {
            while (!s.isClosed) {
                val sock = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(sock) }; runCatching { sock.close() } }
            }
        }
        return true
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun handle(sock: Socket) {
        sock.soTimeout = 30_000
        val inp = BufferedInputStream(sock.getInputStream())
        val requestLine = readLine(inp) ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        var length = 0
        while (true) {
            val h = readLine(inp) ?: return
            if (h.isEmpty()) break
            val c = h.indexOf(':')
            if (c > 0 && h.substring(0, c).trim().equals("content-length", true)) {
                length = h.substring(c + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (length > MAX_BODY) return respond(sock, 413, "text/plain", "File too large")
        val body = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = inp.read(body, off, length - off)
            if (n < 0) break
            off += n
        }
        when {
            method == "GET" && path == "/" -> respond(sock, 200, "text/html; charset=utf-8", page(null))
            method == "POST" && path == "/save" -> {
                val f = parseForm(String(body, Charsets.UTF_8))
                cb.onSave(f["playlist"].orEmpty(), f["epg"].orEmpty(), f["ua"].orEmpty())
                respond(sock, 200, "text/html; charset=utf-8", page("Saved — loading on the TV now."))
            }
            method == "POST" && path == "/upload" -> respond(sock, 200, "text/plain; charset=utf-8", cb.onUpload(body))
            else -> respond(sock, 404, "text/plain", "Not found")
        }
    }

    private fun readLine(inp: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
            if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
            b.write(c)
            if (b.size() > 16_384) return null
        }
    }

    private fun parseForm(s: String): Map<String, String> = s.split('&').mapNotNull {
        val i = it.indexOf('=')
        if (i <= 0) null else URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8")
    }.toMap()

    private fun respond(sock: Socket, code: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n"
        sock.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(msg: String?): String {
        val (pl, epg, ua) = cb.current()
        return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>HyperVision setup</title><style>
body{font-family:system-ui,sans-serif;background:#0e1116;color:#e8eaed;margin:0;padding:24px;max-width:720px}
h1{font-size:22px}label{display:block;margin:18px 0 6px;color:#9aa0a6;font-size:14px}
input,textarea{width:100%;box-sizing:border-box;padding:12px;border-radius:8px;border:1px solid #2a3140;background:#1a1f27;color:#e8eaed;font-size:15px}
button{margin-top:18px;padding:12px 20px;border:0;border-radius:8px;background:#3d7bfd;color:#fff;font-size:15px}
.msg{background:#1a2a1a;padding:12px;border-radius:8px;margin-bottom:12px}hr{border:0;border-top:1px solid #2a3140;margin:28px 0}
</style></head><body><h1>HyperVision setup</h1>
${if (msg != null) "<div class=msg>${esc(msg)}</div>" else ""}
<form method="post" action="/save">
<label>Playlist URL (.m3u)</label><input name="playlist" value="${esc(pl)}" autocomplete="off">
<label>EPG / XMLTV URL(s) — one per line; empty = use playlist's url-tvg</label><textarea name="epg" rows="3">${esc(epg)}</textarea>
<label>User-Agent (optional)</label><input name="ua" value="${esc(ua)}" autocomplete="off">
<button type="submit">Save &amp; load on TV</button></form>
<hr><label>…or upload a playlist file from this device</label>
<input type="file" id="f" accept=".m3u,.m3u8,audio/x-mpegurl,text/plain"><button onclick="up()">Upload</button>
<p id="s"></p>
<script>async function up(){const f=document.getElementById('f').files[0];if(!f)return;
document.getElementById('s').textContent='Uploading…';
const r=await fetch('/upload',{method:'POST',body:f});document.getElementById('s').textContent=await r.text();}</script>
</body></html>"""
    }

    companion object {
        const val PORT = 8723
        private const val MAX_BODY = 64 * 1024 * 1024

        fun localAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}
