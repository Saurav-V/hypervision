package dev.iptvplayer.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "iptv.db", null, 1) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE channels(id INTEGER PRIMARY KEY, num INTEGER, name TEXT, grp TEXT, logo TEXT, url TEXT," +
                " tvg_id TEXT, tvg_name TEXT, ua TEXT, referrer TEXT, epg_id TEXT)"
        )
        db.execSQL("CREATE TABLE favorites(url TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE epg_names(id TEXT, norm TEXT)")
        db.execSQL("CREATE TABLE programmes(id INTEGER PRIMARY KEY, ch TEXT, start INTEGER, stop INTEGER, title TEXT, descr TEXT)")
        db.execSQL("CREATE INDEX prog_ch_start ON programmes(ch, start)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun loadChannels(): List<Channel> {
        val out = ArrayList<Channel>()
        readableDatabase.rawQuery(
            "SELECT c.id,c.num,c.name,c.grp,c.logo,c.url,c.tvg_id,c.tvg_name,c.ua,c.referrer,c.epg_id," +
                " (f.url IS NOT NULL) FROM channels c LEFT JOIN favorites f ON f.url=c.url ORDER BY c.id",
            null
        ).use { c ->
            out.ensureCapacity(c.count)
            while (c.moveToNext()) {
                out += Channel(
                    id = c.getLong(0), number = c.getInt(1), name = c.getString(2), group = c.getString(3),
                    logo = c.getString(4), url = c.getString(5), tvgId = c.getString(6), tvgName = c.getString(7),
                    userAgent = c.getString(8), referrer = c.getString(9), epgId = c.getString(10),
                    favorite = c.getInt(11) != 0,
                )
            }
        }
        return out
    }

    fun replaceChannels(list: List<ParsedChannel>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("channels", null, null)
            val st = db.compileStatement(
                "INSERT INTO channels(num,name,grp,logo,url,tvg_id,tvg_name,ua,referrer) VALUES(?,?,?,?,?,?,?,?,?)"
            )
            list.forEachIndexed { i, ch ->
                st.clearBindings()
                st.bindLong(1, (ch.number ?: (i + 1)).toLong())
                st.bindString(2, ch.name)
                st.bindString(3, ch.group)
                bind(st, 4, ch.logo)
                st.bindString(5, ch.url)
                bind(st, 6, ch.tvgId)
                bind(st, 7, ch.tvgName)
                bind(st, 8, ch.userAgent)
                bind(st, 9, ch.referrer)
                st.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Re-links channels to EPG ids using the names stored by the last EPG import. */
    fun remapEpg(channels: List<Channel>) {
        val ids = HashSet<String>()
        val names = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT id, norm FROM epg_names", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                ids += id
                val n = c.getString(1)
                if (!n.isNullOrEmpty()) names.putIfAbsent(n, id)
            }
        }
        writeEpgIds(writableDatabase, channels, ids, names)
    }

    fun programmes(epgId: String, from: Long, to: Long): List<Programme> {
        val out = ArrayList<Programme>()
        readableDatabase.rawQuery(
            "SELECT id,start,stop,title FROM programmes WHERE ch=? AND start<? AND stop>? ORDER BY start",
            arrayOf(epgId, to.toString(), from.toString())
        ).use { c ->
            while (c.moveToNext()) out += Programme(c.getLong(0), epgId, c.getLong(1), c.getLong(2), c.getString(3))
        }
        return out
    }

    /**
     * Looked up by (channel, start) rather than row id: the programmes table is rebuilt on every
     * EPG refresh, so row ids are renumbered and a cached Programme could otherwise pick up
     * another programme's description. Uses the prog_ch_start index.
     */
    fun description(ch: String, start: Long): String? =
        readableDatabase.rawQuery(
            "SELECT descr FROM programmes WHERE ch=? AND start=? AND descr IS NOT NULL LIMIT 1",
            arrayOf(ch, start.toString())
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun programmeCount(): Long =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM programmes", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0 }

    fun setFavorite(url: String, fav: Boolean) {
        if (fav) writableDatabase.execSQL("INSERT OR IGNORE INTO favorites(url) VALUES(?)", arrayOf(url))
        else writableDatabase.delete("favorites", "url=?", arrayOf(url))
    }

    companion object {
        fun bind(st: android.database.sqlite.SQLiteStatement, i: Int, v: String?) {
            if (v == null) st.bindNull(i) else st.bindString(i, v)
        }

        fun writeEpgIds(db: SQLiteDatabase, channels: List<Channel>, ids: Set<String>, names: Map<String, String>) {
            db.beginTransaction()
            try {
                val st = db.compileStatement("UPDATE channels SET epg_id=? WHERE id=?")
                for (ch in channels) {
                    st.clearBindings()
                    bind(st, 1, EpgMapper.resolve(ch.tvgId, ch.tvgName, ch.name, ids, names))
                    st.bindLong(2, ch.id)
                    st.executeUpdateDelete()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }
}
