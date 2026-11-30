package dev.iptvplayer.data

import android.database.sqlite.SQLiteDatabase

/**
 * Writes XMLTV data into SQLite. Only programmes for channels that exist in
 * the playlist, inside a [-6h, +8d] window, are stored, which keeps the
 * database small even for provider EPGs covering tens of thousands of channels.
 */
class EpgImporter(
    private val db: SQLiteDatabase,
    private val channels: List<Channel>,
    private val now: Long,
) : XmltvParser.Sink {

    val ids = HashSet<String>()
    val names = HashMap<String, String>()
    var programmes = 0
        private set

    private var wanted: Set<String> = emptySet()
    private var dirty = true
    private val tvgIds = channels.mapNotNullTo(HashSet()) { it.tvgId?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
    private val insProg = db.compileStatement("INSERT INTO programmes(ch,start,stop,title,descr) VALUES(?,?,?,?,?)")
    private val insName = db.compileStatement("INSERT INTO epg_names(id,norm) VALUES(?,?)")
    private val minStop = now - 6 * HOUR
    private val maxStart = now + 8 * 24 * HOUR

    fun clear() {
        db.delete("programmes", null, null)
        db.delete("epg_names", null, null)
    }

    override fun channel(id: String, names: List<String>) {
        val lid = id.lowercase()
        if (!ids.add(lid)) return
        val seen = HashSet<String>()
        for (n in names) {
            val k = EpgMapper.norm(n)
            if (k.isEmpty() || !seen.add(k)) continue
            insName.clearBindings()
            insName.bindString(1, lid)
            insName.bindString(2, k)
            insName.executeInsert()
            this.names.putIfAbsent(k, lid)
        }
        if (names.isEmpty()) {
            insName.clearBindings(); insName.bindString(1, lid); insName.bindNull(2); insName.executeInsert()
        }
        dirty = true
    }

    override fun programme(channel: String, start: Long, stop: Long, title: String, desc: String?) {
        if (stop < minStop || start > maxStart) return
        if (dirty) {
            val w = HashSet<String>(tvgIds)
            for (ch in channels) EpgMapper.resolve(ch.tvgId, ch.tvgName, ch.name, ids, names)?.let { w += it }
            wanted = w
            dirty = false
        }
        val lid = channel.lowercase()
        if (lid !in wanted) return
        insProg.clearBindings()
        insProg.bindString(1, lid)
        insProg.bindLong(2, start)
        insProg.bindLong(3, stop)
        insProg.bindString(4, title)
        Db.bind(insProg, 5, desc)
        insProg.executeInsert()
        programmes++
    }

    fun finish() = Db.writeEpgIds(db, channels, ids, names)

    companion object {
        const val HOUR = 3_600_000L
    }
}
