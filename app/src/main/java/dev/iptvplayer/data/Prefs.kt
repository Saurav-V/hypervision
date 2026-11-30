package dev.iptvplayer.data

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("iptv", Context.MODE_PRIVATE)

    private fun str(k: String) = sp.getString(k, "") ?: ""
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()
    private fun putL(k: String, v: Long) = sp.edit().putLong(k, v).apply()

    var playlistUrl: String get() = str("playlist_url"); set(v) = put("playlist_url", v.trim())
    /** User-entered EPG URLs (newline separated). Overrides the playlist header. */
    var epgUrls: String get() = str("epg_urls"); set(v) = put("epg_urls", v.trim())
    /** EPG URLs found in the playlist's #EXTM3U header. */
    var headerEpgUrls: String get() = str("header_epg_urls"); set(v) = put("header_epg_urls", v)
    var userAgent: String get() = str("user_agent"); set(v) = put("user_agent", v.trim())
    var lastChannelUrl: String get() = str("last_channel"); set(v) = put("last_channel", v)
    var lastChannelId: Long get() = sp.getLong("last_channel_id", -1); set(v) = putL("last_channel_id", v)

    var epgIntervalHours: Int
        get() = sp.getInt("epg_interval", 12)
        set(v) = sp.edit().putInt("epg_interval", v).apply()

    var lastEpgRefresh: Long get() = sp.getLong("last_epg", 0); set(v) = putL("last_epg", v)
    var lastPlaylistRefresh: Long get() = sp.getLong("last_playlist", 0); set(v) = putL("last_playlist", v)
    var lastError: String get() = str("last_error"); set(v) = put("last_error", v)

    val effectiveUserAgent: String get() = userAgent.ifBlank { DEFAULT_UA }

    fun effectiveEpgUrls(): List<String> =
        epgUrls.ifBlank { headerEpgUrls }.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    companion object {
        const val DEFAULT_UA = "IPTVPlayer/1.0 (Linux; Android TV)"
    }
}
