package dev.iptvplayer.ui

import android.os.Handler
import android.os.Looper
import android.util.LruCache
import dev.iptvplayer.data.Programme
import dev.iptvplayer.data.Repo
import java.util.concurrent.LinkedBlockingDeque

/**
 * Lazily loads per-channel programme lists from SQLite on a single worker
 * thread. Requests are served newest-first so that fast scrolling always
 * loads the rows currently on screen before rows already scrolled past.
 */
class EpgCache(private val onLoaded: (String) -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val map = LruCache<String, List<Programme>>(400)
    private val inflight = HashSet<String>()
    private val queue = LinkedBlockingDeque<Pair<Int, String>>()
    @Volatile private var generation = 0
    @Volatile private var running = true

    private val worker = Thread({
        while (running) {
            val (gen, id) = try { queue.takeLast() } catch (e: InterruptedException) { break }
            if (gen != generation) continue
            val now = System.currentTimeMillis()
            val list = runCatching { Repo.programmes(id, now - 4 * HOUR, now + 8 * 24 * HOUR) }.getOrDefault(emptyList())
            main.post {
                if (gen == generation) {
                    inflight.remove(id)
                    map.put(id, list)
                    onLoaded(id)
                }
            }
        }
    }, "epg-cache").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }

    /** Returns cached programmes, or null after scheduling a load. Main thread only. */
    fun get(epgId: String): List<Programme>? {
        map.get(epgId)?.let { return it }
        if (inflight.add(epgId)) queue.addLast(generation to epgId)
        return null
    }

    fun peek(epgId: String): List<Programme>? = map.get(epgId)

    fun clear() {
        generation++
        queue.clear()
        inflight.clear()
        map.evictAll()
    }

    fun shutdown() {
        running = false
        worker.interrupt()
    }

    companion object {
        const val HOUR = 3_600_000L

        /** Programme airing at [t], via binary search over a start-sorted list. */
        fun at(list: List<Programme>, t: Long): Programme? {
            val i = lastStartAtOrBefore(list, t)
            return if (i >= 0 && list[i].stop > t) list[i] else null
        }

        fun lastStartAtOrBefore(list: List<Programme>, t: Long): Int {
            var lo = 0; var hi = list.size - 1; var ans = -1
            while (lo <= hi) {
                val m = (lo + hi) ushr 1
                if (list[m].start <= t) { ans = m; lo = m + 1 } else hi = m - 1
            }
            return ans
        }

        fun firstStopAfter(list: List<Programme>, t: Long): Int {
            var lo = 0; var hi = list.size - 1; var ans = list.size
            while (lo <= hi) {
                val m = (lo + hi) ushr 1
                if (list[m].stop > t) { ans = m; hi = m - 1 } else lo = m + 1
            }
            return ans
        }

        fun next(list: List<Programme>, p: Programme?): Programme? {
            if (p == null) return null
            val i = firstStopAfter(list, p.stop)
            return list.getOrNull(i)?.takeIf { it.start >= p.stop }
        }
    }
}
