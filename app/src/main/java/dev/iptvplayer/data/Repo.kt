package dev.iptvplayer.data

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Process-wide data access. All heavy work runs on Dispatchers.IO. */
object Repo {
    lateinit var prefs: Prefs; private set
    private lateinit var app: Context
    private lateinit var db: Db

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    @Volatile var channels: List<Channel> = emptyList(); private set

    /**
     * Groups stay in playlist order; within a group channels run in ascending
     * number order. Numbers can repeat across groups, so they aren't sorted globally.
     */
    private fun ordered(list: List<Channel>): List<Channel> {
        val groupRank = HashMap<String, Int>()
        for (c in list) groupRank.getOrPut(c.group) { groupRank.size }
        return list.sortedWith(compareBy<Channel>({ groupRank[it.group] }, { it.number }))
    }
    /** Bumped whenever the channel list changes. */
    val channelsVersion = MutableStateFlow(0)
    /** Bumped whenever programme data changes. */
    val epgVersion = MutableStateFlow(0)
    /** Non-null while a background refresh is running. */
    val busy = MutableStateFlow<String?>(null)
    val loaded = MutableStateFlow(false)

    fun init(ctx: Context) {
        if (::db.isInitialized) return
        app = ctx.applicationContext
        prefs = Prefs(app)
        db = Db(app)
        scope.launch {
            channels = ordered(db.loadChannels())
            loaded.value = true
            channelsVersion.value++
            startupRefresh()
        }
    }

    private suspend fun startupRefresh() {
        if (prefs.playlistUrl.isBlank()) return
        val now = System.currentTimeMillis()
        if (channels.isEmpty() || now - prefs.lastPlaylistRefresh > 24 * EpgImporter.HOUR) {
            runCatching { refreshPlaylist() }
        }
        val h = prefs.epgIntervalHours
        refreshEpgIfStale(if (h > 0) h * EpgImporter.HOUR else 24 * EpgImporter.HOUR)
    }

    suspend fun refreshPlaylist(): String = withContext(Dispatchers.IO) {
        lock.withLock {
            busy.value = "Loading playlist…"
            try {
                val url = prefs.playlistUrl
                require(url.isNotBlank()) { "No playlist set" }
                val res = Net.open(app, url, prefs.effectiveUserAgent).use { M3uParser.parse(it.bufferedReader()) }
                require(res.channels.isNotEmpty()) { "The playlist contains no live channels" }
                db.replaceChannels(res.channels)
                prefs.headerEpgUrls = res.epgUrls.joinToString("\n")
                db.remapEpg(db.loadChannels())
                channels = ordered(db.loadChannels())
                prefs.lastPlaylistRefresh = System.currentTimeMillis()
                prefs.lastError = ""
                channelsVersion.value++
                epgVersion.value++
                "Loaded ${channels.size} channels"
            } catch (e: Exception) {
                prefs.lastError = "Playlist: ${e.message ?: e.javaClass.simpleName}"
                throw e
            } finally {
                busy.value = null
            }
        }
    }

    suspend fun refreshEpgIfStale(maxAgeMs: Long): String? {
        if (System.currentTimeMillis() - prefs.lastEpgRefresh < maxAgeMs) return null
        return runCatching { refreshEpg() }.getOrNull()
    }

    suspend fun refreshEpg(): String = withContext(Dispatchers.IO) {
        lock.withLock {
            busy.value = "Updating guide…"
            try {
                val urls = prefs.effectiveEpgUrls()
                require(urls.isNotEmpty()) { "No EPG URL. Add one in Settings, or use a playlist with url-tvg." }
                val chans = channels
                val w = db.writableDatabase
                val errors = ArrayList<String>()
                var count = 0
                w.beginTransaction()
                try {
                    val imp = EpgImporter(w, chans, System.currentTimeMillis())
                    imp.clear()
                    var ok = 0
                    for (u in urls) {
                        try {
                            Net.open(app, u, prefs.effectiveUserAgent).use { XmltvParser(Xml.newPullParser()).parse(it, imp) }
                            ok++
                        } catch (e: Exception) {
                            errors += "${Net.redact(u)}: ${e.message ?: e.javaClass.simpleName}"
                        }
                    }
                    if (ok == 0) throw IllegalStateException("EPG failed — " + errors.joinToString("; "))
                    imp.finish()
                    count = imp.programmes
                    w.setTransactionSuccessful()
                } finally {
                    w.endTransaction()
                }
                channels = ordered(db.loadChannels())
                prefs.lastEpgRefresh = System.currentTimeMillis()
                prefs.lastError = if (errors.isEmpty()) "" else "EPG: " + errors.joinToString("; ")
                channelsVersion.value++
                epgVersion.value++
                "Guide updated: $count programmes"
            } catch (e: Exception) {
                prefs.lastError = e.message ?: "EPG failed"
                throw e
            } finally {
                busy.value = null
            }
        }
    }

    fun programmes(epgId: String, from: Long, to: Long) = db.programmes(epgId, from, to)
    fun description(p: Programme) = db.description(p.ch, p.start)
    fun programmeCount() = db.programmeCount()

    fun toggleFavorite(ch: Channel): Boolean {
        val fav = !ch.favorite
        db.setFavorite(ch.url, fav)
        channels = channels.map { if (it.url == ch.url) it.copy(favorite = fav) else it }
        channelsVersion.value++
        return fav
    }
}
