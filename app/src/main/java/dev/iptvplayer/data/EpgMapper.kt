package dev.iptvplayer.data

/** Matches playlist channels to XMLTV channel ids: tvg-id first, then fuzzy name. */
object EpgMapper {

    private val brackets = Regex("""[\[(].*?[\])]""")
    private val prefix = Regex("""^[a-z]{2,4}\s*[:|]\s*""")
    private val quality = Regex("""\b(uhd|fhd|hd|sd|4k|8k|hevc|h265|h\.265|1080p|720p|50fps|60fps)\b""")
    private val nonAlnum = Regex("""[^\p{L}\p{N}]+""")

    fun norm(s: String): String {
        var t = s.lowercase().trim()
        t = brackets.replace(t, " ")
        t = prefix.replace(t, "")
        t = quality.replace(t, " ")
        return nonAlnum.replace(t, "")
    }

    /**
     * @param ids lower-cased XMLTV channel ids
     * @param names normalised display-name -> lower-cased id
     */
    fun resolve(tvgId: String?, tvgName: String?, name: String, ids: Set<String>, names: Map<String, String>): String? {
        val tid = tvgId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (tid != null && tid in ids) return tid
        for (n in arrayOf(tvgName, name)) {
            if (n.isNullOrBlank()) continue
            val k = norm(n)
            if (k.isNotEmpty()) names[k]?.let { return it }
        }
        return tid
    }
}
