package dev.iptvplayer.data

/** A channel as stored in the database and shown in the guide. */
data class Channel(
    val id: Long,
    val number: Int,
    val name: String,
    val group: String,
    val logo: String?,
    val url: String,
    val tvgId: String?,
    val tvgName: String?,
    val userAgent: String?,
    val referrer: String?,
    val epgId: String?,
    val favorite: Boolean,
)

/** Lightweight programme record; descriptions are loaded on demand. */
class Programme(val rowId: Long, val ch: String, val start: Long, val stop: Long, val title: String) {
    fun isLive(now: Long) = now >= start && now < stop
}

/** A channel straight out of the M3U parser. */
data class ParsedChannel(
    val name: String,
    val group: String,
    val logo: String?,
    val url: String,
    val tvgId: String?,
    val tvgName: String?,
    val number: Int?,
    val userAgent: String?,
    val referrer: String?,
)

/** Channel number shown to the user, zero-padded to three digits (e.g. 007). */
val Channel.numberText: String get() = number.toString().padStart(3, '0')
