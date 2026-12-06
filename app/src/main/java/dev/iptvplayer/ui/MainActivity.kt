package dev.iptvplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.iptvplayer.R
import dev.iptvplayer.data.Channel
import dev.iptvplayer.data.numberText
import dev.iptvplayer.data.Programme
import dev.iptvplayer.data.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * Single-screen UI: the guide is an overlay with a live preview window, and
 * playback goes fullscreen behind it. Back toggles between the two.
 */
class MainActivity : ComponentActivity(), EpgView.Listener {

    private lateinit var root: FrameLayout
    private lateinit var guide: View
    private lateinit var previewSlot: View
    private lateinit var previewMask: View
    private lateinit var guideBg: GuideBackground
    private lateinit var playerView: PlayerView
    private lateinit var epg: EpgView
    private lateinit var groupsRv: RecyclerView
    private lateinit var emptyView: TextView
    private lateinit var infoChannel: TextView
    private lateinit var infoTitle: TextView
    private lateinit var infoTime: TextView
    private lateinit var infoProgress: ProgressLine
    private lateinit var infoDesc: TextView
    private lateinit var clock: TextView
    private lateinit var clockDate: TextView
    private lateinit var busy: TextView
    private lateinit var infoBar: View
    private lateinit var barNumber: TextView
    private lateinit var barLogo: ImageView
    private lateinit var barName: TextView
    private lateinit var barNow: TextView
    private lateinit var barProgress: ProgressLine
    private lateinit var barNext: TextView
    private lateinit var numberEntry: TextView
    private lateinit var status: TextView

    private lateinit var cache: EpgCache
    private lateinit var logos: LogoLoader
    private lateinit var pc: PlayerController
    private lateinit var groupAdapter: GroupAdapter

    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt by lazy { android.text.format.DateFormat.getTimeFormat(this) }

    private var guideVisible = true
    private var selectedGroup = ALL
    private var searchQuery = ""
    private var visible: List<Channel> = emptyList()
    private var zapList: List<Channel> = emptyList()
    private var barChannel: Channel? = null
    private var previousChannel: Channel? = null
    private var restored = false
    private var descJob: Job? = null
    /** EPG version the guide cache was last built from (-1 = nothing cached yet). */
    private var cacheEpgVersion = -1
    private val digits = StringBuilder()
    private var swallowUp = -1

    private val hideBar = Runnable { infoBar.visibility = View.GONE }
    private val commitDigits = Runnable { commitNumber() }
    private val pendingGroup = arrayOfNulls<String>(1)
    private val applyGroup = Runnable { pendingGroup[0]?.let { selectGroup(it, focusEpg = false) } }
    private var pendingZap: Channel? = null
    private val startZap = Runnable { pendingZap?.let { startPlayback(it) } }
    private val ticker = object : Runnable {
        override fun run() {
            updateClock()
            epg.refresh()
            if (infoBar.visibility == View.VISIBLE) barChannel?.let(::bindInfoBar)
            handler.postDelayed(this, 30_000L - System.currentTimeMillis() % 30_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root)
        guide = findViewById(R.id.guide)
        guideBg = GuideBackground(this)
        guide.background = guideBg
        previewSlot = findViewById(R.id.previewSlot)
        previewMask = findViewById<CornerMask>(R.id.previewMask).also { it.source = guideBg }
        playerView = findViewById(R.id.player)
        epg = findViewById(R.id.epg)
        groupsRv = findViewById(R.id.groups)
        emptyView = findViewById(R.id.empty)
        infoChannel = findViewById(R.id.infoChannel)
        infoTitle = findViewById(R.id.infoTitle)
        infoTime = findViewById(R.id.infoTime)
        infoProgress = findViewById(R.id.infoProgress)
        infoDesc = findViewById(R.id.infoDesc)
        // The description takes whatever height is left in the panel; show only the lines
        // that fit there in full, ending the last with an ellipsis when the text runs on.
        infoDesc.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            val tv = v as TextView
            val lines = ((tv.height - tv.paddingTop - tv.paddingBottom) / tv.lineHeight).coerceAtLeast(1)
            if (tv.maxLines != lines) tv.post { tv.maxLines = lines }
        }
        clock = findViewById(R.id.clock)
        clockDate = findViewById(R.id.clockDate)
        val separator = findViewById<View>(R.id.clockSeparator)
        // Resize after the layout pass: size changes made during one are dropped.
        findViewById<View>(R.id.clockColumn).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            separator.post { fitClockSeparator(separator) }
        }
        busy = findViewById(R.id.busy)
        infoBar = findViewById(R.id.infoBar)
        barNumber = findViewById(R.id.barNumber)
        barLogo = findViewById(R.id.barLogo)
        barName = findViewById(R.id.barName)
        barNow = findViewById(R.id.barNow)
        barProgress = findViewById(R.id.barProgress)
        barNext = findViewById(R.id.barNext)
        numberEntry = findViewById(R.id.numberEntry)
        status = findViewById(R.id.status)

        cache = EpgCache { id ->
            epg.refresh()
            if (barChannel?.epgId == id && infoBar.visibility == View.VISIBLE) barChannel?.let(::bindInfoBar)
        }
        logos = LogoLoader(this, (56 * resources.displayMetrics.density).toInt()) {
            epg.invalidate()
            barChannel?.let { ch -> if (barLogo.drawable == null) logos.get(ch.logo)?.let(barLogo::setImageBitmap) }
        }
        epg.cache = cache
        epg.logos = logos
        epg.listener = this
        pc = PlayerController(this, playerView, ::showStatus)

        groupAdapter = GroupAdapter(onFocus = ::onGroupFocused, onClick = ::onGroupClicked)
        groupsRv.layoutManager = LinearLayoutManager(this)
        groupsRv.adapter = groupAdapter
        groupsRv.itemAnimator = null
        groupsRv.addItemDecoration(GroupDivider(groupAdapter, SETTINGS, getColor(R.color.cell_row), resources.displayMetrics.density))

        onBackPressedDispatcher.addCallback(this) { onBack() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { Repo.channelsVersion.collect { reloadChannels() } }
                launch {
                    // Compare against the version the cache was built from. The collector restarts
                    // every time the activity is started, so a guide refresh that happened while
                    // we were stopped (Settings, background worker) must still clear the cache.
                    Repo.epgVersion.collect { v ->
                        if (v != cacheEpgVersion) {
                            val stale = cacheEpgVersion != -1
                            cacheEpgVersion = v
                            if (stale) { cache.clear(); epg.refresh() }
                        }
                    }
                }
                launch { Repo.busy.collect { busy.text = it ?: "" } }
            }
        }

        showGuide()
    }

    override fun onStart() {
        super.onStart()
        pc.resume()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
        pc.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        pc.release()
        cache.shutdown()
        logos.shutdown()
    }

    // ---- channels & groups ---------------------------------------------------------------------

    private fun reloadChannels() {
        val all = Repo.channels
        val items = ArrayList<GroupItem>()
        items += GroupItem(SEARCH, if (searchQuery.isEmpty()) "Search" else "Search: $searchQuery",
            action = searchQuery.isEmpty(), icon = R.drawable.ic_search)
        items += GroupItem(SETTINGS, "Settings", action = true, icon = R.drawable.ic_settings)
        val favs = all.count { it.favorite }
        if (favs > 0) items += GroupItem(FAVORITES, "Favourites  ·  $favs")
        items += GroupItem(ALL, "All  ·  ${all.size}")
        val counts = LinkedHashMap<String, Int>()
        for (c in all) counts[c.group] = (counts[c.group] ?: 0) + 1
        for ((g, n) in counts) items += GroupItem(GROUP + g, "$g  ·  $n")
        if (items.none { it.key == selectedGroup }) selectedGroup = ALL
        groupAdapter.submit(items, selectedGroup)
        applyFilter(keep = epg.focusedChannel() ?: pc.current)

        if (Repo.loaded.value && all.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            emptyView.text = if (Repo.prefs.playlistUrl.isBlank()) "No playlist yet — opening Settings…" else
                "No channels loaded.\n${Repo.prefs.lastError.ifEmpty { "Check the playlist in Settings." }}"
            if (Repo.prefs.playlistUrl.isBlank() && !restored) {
                restored = true
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        } else emptyView.visibility = View.GONE

        if (!restored && all.isNotEmpty()) {
            restored = true
            val p = Repo.prefs
            (all.firstOrNull { it.id == p.lastChannelId && it.url == p.lastChannelUrl }
                ?: all.firstOrNull { it.url == p.lastChannelUrl })?.let { play(it, fullscreen = true) }
        }
        // Keep the playing channel's metadata (id, logo, EPG link) current after a refresh.
        pc.current?.let { cur -> all.firstOrNull { it.id == cur.id && it.url == cur.url } ?: all.firstOrNull { it.url == cur.url } }
            ?.let { barChannel = it; pc.adopt(it); epg.playingId = it.id }
    }

    /** Channels for the selected group (already in group, then number, order). */
    private fun filtered(): List<Channel> {
        val all = Repo.channels
        return when {
            selectedGroup == ALL -> all
            selectedGroup == FAVORITES -> all.filter { it.favorite }
            selectedGroup == SEARCH -> all.filter { it.name.contains(searchQuery, ignoreCase = true) }
            selectedGroup.startsWith(GROUP) -> selectedGroup.substring(GROUP.length).let { g -> all.filter { it.group == g } }
            else -> all
        }
    }

    private fun applyFilter(keep: Channel?) {
        visible = filtered()
        epg.setChannels(visible, keep)
        epg.playingId = pc.current?.id ?: -1
    }

    private fun onGroupFocused(item: GroupItem) {
        if (item.action || item.key == selectedGroup) return
        pendingGroup[0] = item.key
        handler.removeCallbacks(applyGroup)
        handler.postDelayed(applyGroup, 120)
    }

    private fun onGroupClicked(item: GroupItem) {
        when (item.key) {
            SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
            SEARCH -> showSearch()
            else -> selectGroup(item.key, focusEpg = true)
        }
    }

    private fun selectGroup(key: String, focusEpg: Boolean) {
        handler.removeCallbacks(applyGroup)
        if (key != selectedGroup) {
            selectedGroup = key
            groupAdapter.select(key)
            applyFilter(keep = null)
        }
        if (focusEpg) epg.requestFocus()
    }

    private fun showSearch() {
        val input = EditText(this).apply {
            hint = "Channel name"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setText(searchQuery)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Search channels")
            .setView(input)
            .setPositiveButton("Search") { _, _ -> doSearch(input.text.toString()) }
            .setNegativeButton("Cancel", null)
            .create()
        input.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH || id == EditorInfo.IME_ACTION_DONE) {
                dlg.dismiss(); doSearch(input.text.toString()); true
            } else false
        }
        dlg.show()
    }

    private fun doSearch(q: String) {
        searchQuery = q.trim()
        selectedGroup = if (searchQuery.isEmpty()) ALL else SEARCH
        reloadChannels()
        epg.requestFocus()
    }

    // ---- EpgView.Listener ----------------------------------------------------------------------

    override fun onFocus(channel: Channel?, programme: Programme?) {
        descJob?.cancel()
        if (channel == null) {
            infoChannel.text = ""; infoTitle.text = ""; infoTime.text = ""; infoDesc.text = ""
            infoProgress.visibility = View.INVISIBLE
            return
        }
        infoChannel.text = "${channel.numberText}  ·  ${channel.name}"
        if (programme == null) {
            val loading = channel.epgId != null && cache.peek(channel.epgId) == null
            infoTitle.text = if (loading) "" else channel.name
            infoTime.text = if (loading) "" else "No programme information"
            infoDesc.text = ""
            infoProgress.visibility = View.INVISIBLE
            return
        }
        val now = System.currentTimeMillis()
        infoTitle.text = programme.title
        infoTime.text = timeRange(programme, now)
        if (programme.isLive(now)) {
            infoProgress.visibility = View.VISIBLE
            infoProgress.progress = progress(programme, now)
        } else infoProgress.visibility = View.INVISIBLE
        infoDesc.text = ""
        descJob = lifecycleScope.launch {
            val d = withContext(Dispatchers.IO) { Repo.description(programme) }
            infoDesc.text = d ?: ""
        }
    }

    override fun onSelect(channel: Channel) {
        if (pc.current?.id == channel.id) showFullscreen() else play(channel, fullscreen = true)
    }

    override fun onProgrammeDetails(channel: Channel, programme: Programme) {
        val d = android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
        d.setContentView(R.layout.dialog_programme)
        d.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((760 * resources.displayMetrics.density).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.6f)
        }
        val now = System.currentTimeMillis()
        val mins = (programme.stop - programme.start) / 60_000
        val dur = if (mins >= 60) "${mins / 60} h" + (if (mins % 60 > 0) " ${mins % 60} min" else "") else "$mins min"
        d.findViewById<TextView>(R.id.dChannel).text = "${channel.numberText}  ·  ${channel.name}"
        d.findViewById<TextView>(R.id.dTitle).text = programme.title
        // Fixed facts only (day, times, length): nothing here counts down, so it can't drift
        // out of step with the live info panel while the dialog is open.
        val range = "${timeFmt.format(Date(programme.start))} – ${timeFmt.format(Date(programme.stop))}"
        d.findViewById<TextView>(R.id.dTime).text = android.text.SpannableStringBuilder("${dayName(programme.start, now)}  ·  $range")
            .append(dim("  ·  $dur"))
        val desc = d.findViewById<TextView>(R.id.dDesc)
        desc.text = ""
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) { Repo.description(programme) }
            desc.text = text ?: "No description available."
        }
        val watch = d.findViewById<android.widget.Button>(R.id.dWatch)
        watch.text = if (programme.isLive(now)) "Watch now" else "Watch channel"
        watch.setOnClickListener { d.dismiss(); onSelect(channel) }
        d.findViewById<android.widget.Button>(R.id.dClose).setOnClickListener { d.dismiss() }
        d.setOnKeyListener { _, code, e ->
            if (code == KeyEvent.KEYCODE_ESCAPE && e.action == KeyEvent.ACTION_UP) { d.dismiss(); true } else false
        }
        d.show()
        watch.requestFocus()
    }

    private fun dayName(t: Long, now: Long): String {
        fun day(x: Long) = java.time.Instant.ofEpochMilli(x).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return when (java.time.temporal.ChronoUnit.DAYS.between(day(now), day(t))) {
            0L -> "Today"
            1L -> "Tomorrow"
            -1L -> "Yesterday"
            else -> android.text.format.DateFormat.format("EEE d MMM", t).toString()
        }
    }

    override fun onToggleFavorite(channel: Channel) {
        // The star in the row fills/empties as feedback; reload keeps focus on this channel.
        Repo.toggleFavorite(channel)
    }

    override fun onExitLeft(): Boolean {
        val pos = groupAdapter.indexOf(selectedGroup).coerceAtLeast(0)
        val vh = groupsRv.findViewHolderForAdapterPosition(pos)
        if (vh != null) vh.itemView.requestFocus() else {
            groupsRv.scrollToPosition(pos)
            groupsRv.post { groupsRv.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
        return true
    }

    // ---- playback ------------------------------------------------------------------------------

    private fun play(ch: Channel, fullscreen: Boolean) {
        zapList = if (visible.any { it.id == ch.id }) visible else Repo.channels
        startPlayback(ch)
        if (fullscreen) showFullscreen()
    }

    private fun startPlayback(ch: Channel) {
        handler.removeCallbacks(startZap)
        pendingZap = null
        if (pc.current?.id != ch.id) {
            pc.current?.let { previousChannel = it }
            pc.play(ch)
            Repo.prefs.lastChannelUrl = ch.url
            Repo.prefs.lastChannelId = ch.id
        }
        barChannel = ch
        epg.playingId = ch.id
        playerView.visibility = View.VISIBLE
    }

    private fun zap(dir: Int) {
        val list = zapList.ifEmpty { Repo.channels }
        if (list.isEmpty()) return
        val cur = pendingZap ?: pc.current
        val idx = list.indexOfFirst { it.id == cur?.id }
        val next = list[((if (idx < 0) 0 else idx + dir) % list.size + list.size) % list.size]
        // Update the info bar instantly but only tune once zapping settles.
        pendingZap = next
        showInfoBar(next)
        handler.removeCallbacks(startZap)
        handler.postDelayed(startZap, 350)
    }

    private fun showFullscreen() {
        guideVisible = false
        guide.visibility = View.GONE
        previewMask.visibility = View.GONE
        emptyView.visibility = View.GONE
        playerView.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        pc.current?.let(::showInfoBar)
    }

    private fun showGuide() {
        guideVisible = true
        handler.removeCallbacks(hideBar)
        infoBar.visibility = View.GONE
        guide.visibility = View.VISIBLE
        if (pc.current == null) playerView.visibility = View.INVISIBLE
        previewSlot.post { placePreview() }
        pc.current?.let { epg.focusChannel(it) }
        epg.requestFocus()
    }

    private fun placePreview() {
        if (!guideVisible) return
        val a = IntArray(2); val b = IntArray(2)
        previewSlot.getLocationInWindow(a)
        root.getLocationInWindow(b)
        val lp = { FrameLayout.LayoutParams(previewSlot.width, previewSlot.height).apply {
            leftMargin = a[0] - b[0]
            topMargin = a[1] - b[1]
        } }
        playerView.layoutParams = lp()
        previewMask.layoutParams = lp()
        previewMask.visibility = View.VISIBLE
    }

    private fun showInfoBar(ch: Channel) {
        barChannel = ch
        bindInfoBar(ch)
        infoBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideBar)
        handler.postDelayed(hideBar, 5_000)
    }

    private fun bindInfoBar(ch: Channel) {
        barNumber.text = ch.numberText
        barName.text = ch.name
        barLogo.setImageBitmap(logos.get(ch.logo))
        barLogo.visibility = if (ch.logo == null) View.GONE else View.VISIBLE
        val now = System.currentTimeMillis()
        val list = ch.epgId?.let { cache.get(it) }
        val cur = list?.let { EpgCache.at(it, now) }
        val nxt = list?.let { EpgCache.next(it, cur) }
        if (cur != null) {
            barNow.text = cur.title
            barProgress.visibility = View.VISIBLE
            barProgress.progress = progress(cur, now)
        } else {
            barNow.text = ch.name
            barProgress.visibility = View.INVISIBLE
        }
        barNext.text = when {
            nxt != null -> "Next  ${timeFmt.format(Date(nxt.start))}  ${nxt.title}"
            cur != null -> timeRange(cur, now)
            else -> if (list == null && ch.epgId != null) "" else "No programme information"
        }
    }

    private fun showStatus(msg: String?) {
        status.text = msg ?: ""
        status.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    // ---- keys ----------------------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // Keyboards (and the emulator) send Escape rather than Back.
        if (code == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) onBackPressedDispatcher.onBackPressed()
            return true
        }
        if (isDigit(code)) {
            if (event.action == KeyEvent.ACTION_DOWN) onDigit(digitOf(code))
            return true
        }
        // A key pressed in fullscreen may switch to the guide; swallow its release so the
        // guide doesn't also act on it (e.g. OK opening the guide, then re-selecting).
        if (event.action == KeyEvent.ACTION_UP && code == swallowUp) {
            swallowUp = -1
            return true
        }
        if (!guideVisible && code != KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
            if (handleFullscreenKey(code)) {
                swallowUp = code
                return true
            }
        }
        if (guideVisible && event.action == KeyEvent.ACTION_DOWN) {
            when (code) {
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                    startActivity(Intent(this, SettingsActivity::class.java)); return true
                }
                KeyEvent.KEYCODE_SEARCH -> { showSearch(); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleFullscreenKey(code: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> zap(+1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> zap(-1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_MENU -> showGuide()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO -> {
                if (infoBar.visibility == View.VISIBLE) {
                    handler.removeCallbacks(hideBar); infoBar.visibility = View.GONE
                } else (pendingZap ?: pc.current)?.let(::showInfoBar)
            }
            KeyEvent.KEYCODE_LAST_CHANNEL -> previousChannel?.let { play(it, fullscreen = true) }
            else -> return false
        }
        return true
    }

    private fun onBack() {
        when {
            digits.isNotEmpty() -> { digits.clear(); numberEntry.visibility = View.GONE }
            !guideVisible -> showGuide()
            !epg.hasFocus() && visible.isNotEmpty() -> epg.requestFocus()
            pc.current != null -> showFullscreen()
            else -> finish()
        }
    }

    private fun isDigit(code: Int) =
        code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9

    private fun digitOf(code: Int) =
        if (code <= KeyEvent.KEYCODE_9) code - KeyEvent.KEYCODE_0 else code - KeyEvent.KEYCODE_NUMPAD_0

    private fun onDigit(d: Int) {
        if (digits.length >= 5) digits.clear()
        digits.append(d)
        numberEntry.text = digits
        numberEntry.visibility = View.VISIBLE
        handler.removeCallbacks(commitDigits)
        handler.postDelayed(commitDigits, 1_500)
    }

    private fun commitNumber() {
        val n = digits.toString().toIntOrNull()
        digits.clear()
        numberEntry.visibility = View.GONE
        val ch = n?.let { num -> Repo.channels.firstOrNull { it.number == num } } ?: run {
            Toast.makeText(this, "No channel $n", Toast.LENGTH_SHORT).show(); return
        }
        if (guideVisible) {
            if (!epg.focusChannel(ch)) {
                selectGroup(ALL, focusEpg = true)
                epg.focusChannel(ch)
            }
        } else play(ch, fullscreen = true)
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** "8:30 – 9:30 PM" in the main text colour, followed by a dimmed "· 48 min left". */
    private fun timeRange(p: Programme, now: Long): CharSequence {
        val range = "${timeFmt.format(Date(p.start))} – ${timeFmt.format(Date(p.stop))}"
        val rest = when {
            p.isLive(now) -> "${(p.stop - now + 59_999) / 60_000} min left"
            p.start > now -> {
                val mins = (p.start - now) / 60_000
                when {
                    mins < 1 -> "starting now"
                    mins >= 60 -> "in ${mins / 60} h ${mins % 60} min"
                    else -> "in $mins min"
                }
            }
            else -> return range
        }
        return android.text.SpannableStringBuilder(range).append(dim("  ·  $rest"))
    }

    private fun dim(s: String) = android.text.SpannableString(s).apply {
        setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.text_dim)), 0, s.length, 0)
    }

    private val glyph = android.graphics.Rect()

    /**
     * Sizes the separator beside the clock so it runs from the top of the time's digits
     * to the bottom of the date's capitals, not to the text boxes (which include line spacing).
     */
    private fun fitClockSeparator(sep: View) {
        if (clock.layout == null || clockDate.layout == null) return
        clock.paint.getTextBounds("0123456789", 0, 10, glyph)
        val top = clock.top + clock.baseline + glyph.top
        val date = clockDate.text.toString().ifEmpty { "SAT" }
        clockDate.paint.getTextBounds(date, 0, date.length, glyph)
        val bottom = clockDate.top + clockDate.baseline + glyph.bottom
        val lp = sep.layoutParams as android.widget.LinearLayout.LayoutParams
        if (lp.topMargin != top || lp.height != bottom - top) {
            lp.topMargin = top
            lp.height = bottom - top
            sep.layoutParams = lp
        }
        // Anchor the background arc to the clock: its centre, and the middle of the gap
        // between the time's baseline and the top of the date's capitals.
        val timeBottom = clock.top + clock.baseline
        val dateTop = clockDate.top + clockDate.baseline + glyph.top   // glyph = date bounds here
        val col = clock.parent as View
        val c = IntArray(2); val g = IntArray(2)
        col.getLocationInWindow(c); guide.getLocationInWindow(g)
        val ox = (c[0] - g[0]).toFloat(); val oy = (c[1] - g[1]).toFloat()
        val left = minOf(clock.left, clockDate.left)
        val right = maxOf(clock.right, clockDate.right)
        guideBg.setClock(ox + (left + right) / 2f, oy + (timeBottom + dateTop) / 2f)
        previewMask.invalidate()   // its corners show the same background
    }

    /** Large time with a small, dimmed AM/PM, and the date in spaced capitals underneath. */
    private fun updateClock() {
        val now = Date()
        val t = timeFmt.format(now)
        // Split off a trailing AM/PM marker (12-hour locales); 24-hour times have none.
        val cut = t.indexOfLast { it == ' ' || it == '\u202F' || it == '\u00A0' }
        clock.text = if (cut > 0 && t.substring(cut + 1).any { it.isLetter() }) {
            android.text.SpannableStringBuilder(t.substring(0, cut)).append(
                android.text.SpannableString(" " + t.substring(cut + 1)).apply {
                    setSpan(android.text.style.RelativeSizeSpan(0.45f), 0, length, 0)
                    setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.text_dim)), 0, length, 0)
                },
            )
        } else t
        clockDate.text = android.text.format.DateFormat.format("EEE d MMM", now).toString().uppercase()
    }

    private fun progress(p: Programme, now: Long) =
        (((now - p.start).toDouble() / (p.stop - p.start)) * 1000).toInt().coerceIn(0, 1000)

    companion object {
        private const val ALL = "\u0000all"
        private const val FAVORITES = "\u0000fav"
        private const val SEARCH = "\u0000search"
        private const val SETTINGS = "\u0000settings"
        private const val GROUP = "g:"
    }
}
