package dev.iptvplayer.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import dev.iptvplayer.R
import dev.iptvplayer.data.Repo
import dev.iptvplayer.remote.SetupServer
import dev.iptvplayer.work.RefreshWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

class SettingsActivity : ComponentActivity() {

    private lateinit var playlist: EditText
    private lateinit var epg: EditText
    private lateinit var ua: EditText
    private lateinit var status: TextView
    private lateinit var remote: TextView
    private lateinit var interval: Button
    private val prefs get() = Repo.prefs

    private val server = SetupServer(object : SetupServer.Callback {
        override fun current() = Triple(prefs.playlistUrl, prefs.epgUrls, prefs.userAgent)

        override fun onSave(playlist: String, epg: String, ua: String) {
            runOnUiThread {
                this@SettingsActivity.playlist.setText(playlist.trim())
                this@SettingsActivity.epg.setText(epg.trim())
                this@SettingsActivity.ua.setText(ua.trim())
                saveAndLoad()
            }
        }

        override fun onUpload(data: ByteArray): String {
            if (data.isEmpty()) return "Empty file"
            val f = File(filesDir, "uploaded.m3u")
            f.writeBytes(data)
            runOnUiThread {
                playlist.setText(Uri.fromFile(f).toString())
                saveAndLoad()
            }
            return "Uploaded ${data.size / 1024} KB — loading on the TV now."
        }
    })

    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            playlist.setText(uri.toString())
            saveAndLoad()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        playlist = findViewById(R.id.playlistUrl)
        epg = findViewById(R.id.epgUrl)
        ua = findViewById(R.id.userAgent)
        status = findViewById(R.id.status)
        remote = findViewById(R.id.remote)
        interval = findViewById(R.id.interval)

        playlist.setText(prefs.playlistUrl)
        epg.setText(prefs.epgUrls)
        ua.setText(prefs.userAgent)
        updateInterval()

        findViewById<Button>(R.id.save).setOnClickListener { saveAndLoad() }
        findViewById<Button>(R.id.refreshEpg).setOnClickListener {
            persist()
            run("Downloading guide…") { Repo.refreshEpg() }
        }
        interval.setOnClickListener {
            val opts = intArrayOf(6, 12, 24, 0)
            prefs.epgIntervalHours = opts[(opts.indexOf(prefs.epgIntervalHours) + 1) % opts.size]
            RefreshWorker.schedule(this)
            updateInterval()
        }
        findViewById<Button>(R.id.openFile).setOnClickListener {
            try {
                openDoc.launch(arrayOf("*/*"))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "No file picker on this device — upload from your phone instead (see top).", Toast.LENGTH_LONG).show()
            }
        }
        // Focus a button, not a field, so the on-screen keyboard doesn't cover the setup tip.
        findViewById<Button>(R.id.save).requestFocus()
        refreshSummary(null)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Keyboards (and the emulator) send Escape rather than Back.
        if (event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == android.view.KeyEvent.ACTION_UP) onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        val ip = SetupServer.localAddress()
        remote.text = if (server.start() && ip != null)
            "Tip: on your phone or computer, open  http://$ip:${SetupServer.PORT}  to paste URLs or upload a playlist."
        else ""
    }

    override fun onStop() {
        super.onStop()
        server.stop()
    }

    private fun persist() {
        prefs.playlistUrl = playlist.text.toString()
        prefs.epgUrls = epg.text.toString()
        prefs.userAgent = ua.text.toString()
    }

    private fun saveAndLoad() {
        persist()
        if (prefs.playlistUrl.isBlank()) {
            refreshSummary("Enter a playlist URL first.")
            return
        }
        run("Loading playlist…") {
            val a = Repo.refreshPlaylist()
            val b = runCatching { Repo.refreshEpg() }.getOrElse { "Guide: ${it.message}" }
            "$a\n$b"
        }
    }

    /** Runs in the app scope so leaving Settings doesn't cancel the refresh. */
    private fun run(label: String, block: suspend () -> String) {
        status.text = label
        lifecycleScope.launch {
            val job = Repo.scope.async { runCatching { block() } }
            val msg = job.await().getOrElse { "Error: ${it.message ?: it.javaClass.simpleName}" }
            refreshSummary(msg)
        }
    }

    private fun updateInterval() {
        val h = prefs.epgIntervalHours
        interval.text = if (h <= 0) "EPG auto-refresh: off" else "EPG auto-refresh: every $h h"
    }

    private fun refreshSummary(msg: String?) {
        lifecycleScope.launch {
            val progs = withContext(Dispatchers.IO) { runCatching { Repo.programmeCount() }.getOrDefault(0) }
            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            fun t(v: Long) = if (v == 0L) "never" else fmt.format(Date(v))
            val sb = StringBuilder()
            if (msg != null) sb.append(msg).append("\n\n")
            sb.append("Channels: ${Repo.channels.size}    Programmes: $progs\n")
            sb.append("Playlist refreshed: ${t(prefs.lastPlaylistRefresh)}\n")
            sb.append("Guide refreshed: ${t(prefs.lastEpgRefresh)}\n")
            val epgs = prefs.effectiveEpgUrls()
            sb.append("EPG sources: ${if (epgs.isEmpty()) "none" else epgs.size.toString()}")
            if (prefs.epgUrls.isBlank() && epgs.isNotEmpty()) sb.append(" (from playlist)")
            if (prefs.lastError.isNotEmpty()) sb.append("\n\nLast problem: ${prefs.lastError}")
            status.text = sb
        }
    }
}
