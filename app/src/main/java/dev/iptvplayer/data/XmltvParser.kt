package dev.iptvplayer.data

import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

/**
 * Streaming XMLTV parser. Never builds a DOM, so 100MB+ guides parse in
 * constant memory. The pull parser is injected so it can run on the JVM in tests.
 */
class XmltvParser(private val p: XmlPullParser) {

    interface Sink {
        fun channel(id: String, names: List<String>)
        fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?)
    }

    fun parse(input: InputStream, sink: Sink) {
        runCatching { p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) }
        p.setInput(input, null)
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "channel" -> readChannel(sink)
                    "programme" -> readProgramme(sink)
                }
            }
            ev = p.next()
        }
    }

    private fun readChannel(sink: Sink) {
        val id = p.getAttributeValue(null, "id")
        val names = ArrayList<String>(2)
        val depth = p.depth
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == depth) break
            if (ev == XmlPullParser.START_TAG && p.name == "display-name") {
                names += p.nextText().trim()
            }
        }
        if (!id.isNullOrBlank()) sink.channel(id.trim(), names)
    }

    private fun readProgramme(sink: Sink) {
        val ch = p.getAttributeValue(null, "channel")
        val start = parseTime(p.getAttributeValue(null, "start"))
        var stop = parseTime(p.getAttributeValue(null, "stop"))
        var title: String? = null
        var desc: String? = null
        val depth = p.depth
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == depth) break
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "title" -> if (title == null) title = p.nextText().trim() else skip()
                    "desc" -> if (desc == null) desc = p.nextText().trim() else skip()
                    else -> skip()
                }
            }
        }
        if (ch.isNullOrBlank() || start == INVALID) return
        if (stop == INVALID || stop <= start) stop = start + 30 * 60_000L
        sink.programme(ch.trim(), start, stop, title.orEmpty().ifEmpty { "Untitled" }, desc?.ifEmpty { null })
    }

    private fun skip() {
        var d = 1
        while (d > 0) {
            when (p.next()) {
                XmlPullParser.START_TAG -> d++
                XmlPullParser.END_TAG -> d--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    companion object {
        const val INVALID = Long.MIN_VALUE

        /** Parses "YYYYMMDDhhmmss +HHMM" (seconds and offset optional) to epoch millis. */
        fun parseTime(s: String?): Long {
            if (s == null) return INVALID
            val t = s.trim()
            if (t.length < 12) return INVALID
            fun num(from: Int, len: Int): Int {
                var v = 0
                for (i in from until from + len) {
                    val c = t[i]
                    if (c < '0' || c > '9') return -1
                    v = v * 10 + (c - '0')
                }
                return v
            }
            val y = num(0, 4); val mo = num(4, 2); val d = num(6, 2)
            val h = num(8, 2); val mi = num(10, 2)
            if (y < 0 || mo !in 1..12 || d !in 1..31 || h < 0 || mi < 0) return INVALID
            var sec = 0
            var i = 12
            if (t.length >= 14 && t[12].isDigit() && t[13].isDigit()) { sec = num(12, 2); i = 14 }
            var offset = 0
            while (i < t.length && t[i] == ' ') i++
            if (i + 5 <= t.length && (t[i] == '+' || t[i] == '-')) {
                val oh = num(i + 1, 2); val om = num(i + 3, 2)
                if (oh >= 0 && om >= 0) offset = (oh * 3600 + om * 60) * (if (t[i] == '-') -1 else 1)
            }
            val days = daysFromCivil(y, mo, d)
            return ((days * 86400L) + h * 3600L + mi * 60L + sec - offset) * 1000L
        }

        private fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
            val y = if (m <= 2) y0 - 1 else y0
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val doy = (153 * (m + if (m > 2) -3 else 9) + 2) / 5 + d - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146097L + doe - 719468L
        }
    }
}
