package dev.iptvplayer.data

import java.io.BufferedReader

/**
 * Streaming parser for extended M3U playlists (#EXTM3U / #EXTINF).
 *
 * Supports tvg-id, tvg-name, tvg-logo, tvg-chno, group-title, #EXTGRP,
 * #EXTVLCOPT http-user-agent / http-referrer, Kodi-style "url|User-Agent=..",
 * and url-tvg / x-tvg-url in the header. VOD entries (Xtream /movie/ and
 * /series/ URLs) are skipped to keep the live channel list lean.
 */
object M3uParser {

    class Result(val channels: List<ParsedChannel>, val epgUrls: List<String>)

    private val attrRe = Regex("""([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"""")

    fun parse(reader: BufferedReader, skipVod: Boolean = true): Result {
        val out = ArrayList<ParsedChannel>()
        val epg = LinkedHashSet<String>()
        var info: String? = null
        var extGroup: String? = null
        var ua: String? = null
        var ref: String? = null
        var first = true

        while (true) {
            var line = reader.readLine() ?: break
            if (first) {
                line = line.removePrefix("﻿")
                first = false
            }
            line = line.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    val a = attrs(line)
                    for (k in arrayOf("url-tvg", "x-tvg-url", "tvg-url")) {
                        a[k]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.forEach { epg.add(it) }
                    }
                }
                line.startsWith("#EXTINF", ignoreCase = true) -> info = line
                line.startsWith("#EXTGRP:", ignoreCase = true) -> extGroup = line.substring(8).trim()
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val opt = line.substring(11)
                    val eq = opt.indexOf('=')
                    if (eq > 0) {
                        val v = opt.substring(eq + 1).trim()
                        when (opt.substring(0, eq).trim().lowercase()) {
                            "http-user-agent" -> ua = v
                            "http-referrer", "http-referer" -> ref = v
                        }
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val inf = info
                    if (inf != null) {
                        var url = line
                        var lineUa = ua
                        var lineRef = ref
                        val pipe = url.indexOf('|')
                        if (pipe > 0) {
                            for (part in url.substring(pipe + 1).split('&')) {
                                val eq = part.indexOf('=')
                                if (eq <= 0) continue
                                val v = java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                                when (part.substring(0, eq).lowercase()) {
                                    "user-agent" -> lineUa = v
                                    "referer", "referrer" -> lineRef = v
                                }
                            }
                            url = url.substring(0, pipe)
                        }
                        if (!(skipVod && isVod(url))) {
                            val (a, title) = parseExtinf(inf)
                            val name = title.ifEmpty { a["tvg-name"].orEmpty() }.ifEmpty { url }
                            out += ParsedChannel(
                                name = name,
                                group = a["group-title"]?.takeIf { it.isNotBlank() } ?: extGroup ?: "Uncategorised",
                                logo = a["tvg-logo"]?.takeIf { it.isNotBlank() },
                                url = url,
                                tvgId = a["tvg-id"]?.takeIf { it.isNotBlank() },
                                tvgName = a["tvg-name"]?.takeIf { it.isNotBlank() },
                                number = a["tvg-chno"]?.trim()?.toIntOrNull() ?: a["channel-number"]?.trim()?.toIntOrNull(),
                                userAgent = lineUa ?: a["user-agent"],
                                referrer = lineRef,
                            )
                        }
                    }
                    info = null; extGroup = null; ua = null; ref = null
                }
            }
        }
        return Result(out, epg.toList())
    }

    private fun isVod(url: String) = url.contains("/movie/") || url.contains("/series/")

    private fun attrs(s: String): Map<String, String> {
        val m = HashMap<String, String>()
        for (r in attrRe.findAll(s)) m[r.groupValues[1].lowercase()] = r.groupValues[2].trim()
        return m
    }

    /** Splits `#EXTINF:-1 k="v",Title` at the first comma outside quotes. */
    internal fun parseExtinf(line: String): Pair<Map<String, String>, String> {
        var inQ = false
        var idx = -1
        for (i in 8 until line.length) {
            val c = line[i]
            if (c == '"') inQ = !inQ else if (c == ',' && !inQ) { idx = i; break }
        }
        val head = if (idx >= 0) line.substring(0, idx) else line
        val title = if (idx >= 0) line.substring(idx + 1).trim() else ""
        return attrs(head) to title
    }
}
