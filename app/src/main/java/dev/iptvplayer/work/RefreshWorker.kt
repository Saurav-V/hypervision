package dev.iptvplayer.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.iptvplayer.data.EpgImporter
import dev.iptvplayer.data.Repo
import java.util.concurrent.TimeUnit

/** Periodic EPG (and daily playlist) refresh. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        Repo.init(applicationContext)
        val p = Repo.prefs
        if (p.playlistUrl.isBlank()) return Result.success()
        val hours = p.epgIntervalHours.takeIf { it > 0 } ?: return Result.success()
        return try {
            if (System.currentTimeMillis() - p.lastPlaylistRefresh > 24 * EpgImporter.HOUR) {
                runCatching { Repo.refreshPlaylist() }
            }
            // Slack so a run that fires slightly early still refreshes.
            Repo.refreshEpgIfStale(hours * EpgImporter.HOUR - 30 * 60_000L)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val NAME = "epg-refresh"

        fun schedule(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            val hours = Repo.prefs.epgIntervalHours
            if (hours <= 0) {
                wm.cancelUniqueWork(NAME)
                return
            }
            val req = PeriodicWorkRequestBuilder<RefreshWorker>(hours.toLong(), TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
