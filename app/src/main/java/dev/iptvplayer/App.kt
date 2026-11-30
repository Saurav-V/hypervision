package dev.iptvplayer

import android.app.Application
import dev.iptvplayer.data.Repo
import dev.iptvplayer.work.RefreshWorker

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Repo.init(this)
        RefreshWorker.schedule(this)
    }
}
