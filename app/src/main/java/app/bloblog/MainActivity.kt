package app.bloblog

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/** Home: person view (spec §5.1). */
class MainActivity : ComponentActivity() {
    private val zone get() = ZoneId.systemDefault() // can change while the app is running
    private val dayFmt = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    internal var createdTheme = AppTheme.COLOURFUL
    private var setupShowing = false
    private var askedNotifications = false
    private var hcAvailable = false
    private var hcConnected = false
    internal var tab = 0L // person id; -1 is Compare (Task 8)
    internal var range = Range.MONTH
    private var month: YearMonth? = null // the user's pick; null is the newest, so History moves on with a new month
    private var shownPts = emptyList<Pt>()
    private var person: Person? = null
    internal val rows = RowActions(this) { render() }
    private var items = mutableListOf<HomeItem>() // what the list is showing
    // the Snoring row as last drawn: the nap recording then, its start and the minutes shown
    private var shownRunning: Long? = null
    private var listeningSince = 0L
    private var shownMinutes = 0L
    private val handler = Handler(Looper.getMainLooper())

    /** The service starts and stops a moment after it is asked, and a nap can end by itself. */
    private val poll = object : Runnable {
        override fun run() {
            follow()
            handler.postDelayed(this, POLL_MS)
        }
    }

    private val hcPermission = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        lifecycleScope.launch { checkHc(); render() }
    }
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        scanState = Scanner.start(this); render(); offerFindScale()
    }
    // Android throttles >5 scan starts per 30 s and a throttled scan silently stops background capture,
    // so start the scan only on resume and on permission grant, never from render().
    private var scanState = Scanner.State.NO_PERMISSION
    private var askingNotifications = false // Find your scale waits, so it doesn't cover the system's question
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        askingNotifications = false; offerFindScale()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppTheme()
        createdTheme = ThemePrefs.get(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder) =
                if ((rv.adapter as? HomeAdapter)?.readingIdAt(vh.bindingAdapterPosition) == null) 0 else super.getSwipeDirs(rv, vh)
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {
                val adapter = list.adapter as HomeAdapter
                val pos = vh.bindingAdapterPosition
                rows.confirmDelete(adapter.readingIdAt(pos) ?: return) { adapter.notifyItemChanged(pos) }
            }
        }).attachToRecyclerView(list)
        savedInstanceState?.let { s ->
            tab = s.getLong("tab")
            range = Range.valueOf(s.getString("range") ?: Range.MONTH.name)
            month = s.getString("month")?.let { YearMonth.parse(it) }
        }
        if (savedInstanceState == null) openRequested(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("tab", tab)
        outState.putString("range", range.name)
        month?.let { outState.putString("month", it.toString()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openRequested(intent)
    }

    /** Opened from the "Whose weigh-in?" notification. */
    private fun openRequested(intent: Intent) {
        val id = intent.getLongExtra(Notifications.EXTRA_READING_ID, -1)
        if (id >= 0) rows.openRowSheet(id)
    }

    private val savedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            render()
            val db = Db.get(this@MainActivity)
            val r = db.reading(intent.getLongExtra(Notifications.EXTRA_READING_ID, -1)) ?: return
            val p = db.people().firstOrNull { it.id == r.personId } ?: return // unassigned: no message (spec §5.6)
            if (db.readingsFor(p.id, 0, Long.MAX_VALUE).size == 1) rows.showFirst(p) else rows.showSaved(p.name, r.weightCentiKg)
        }
    }

    // Lint: API 31-32 has no flag overload; the sender uses setPackage, so only this app can deliver.
    override fun onStart() {
        super.onStart()
        // ContextCompat keeps the receiver private on Android 12 too (adds a signature permission below API 33).
        androidx.core.content.ContextCompat.registerReceiver(
            this, savedReceiver, IntentFilter(ACTION_READING_SAVED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStop() {
        unregisterReceiver(savedReceiver)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Settings changed the theme: recreate so the new theme applies; tab/range/month come back via savedInstanceState.
        if (ThemePrefs.get(this) != createdTheme) return recreate()
        scanState = Scanner.start(this)
        ScanKeepJob.ensure(this)
        Bedtime.schedule(this) // force-stop clears alarms
        val db = Db.get(this)
        db.closeInterruptedNaps(SnoreService.runningNap).forEach(ClipStore(this, db)::deleteNap)
        render()
        poll.run()
        offerFindScale()
        lifecycleScope.launch { HealthConnect.syncPending(this@MainActivity); checkHc(); render() }
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    private fun follow() {
        val running = SnoreService.runningNap
        if (running != shownRunning || (running != null && minutesListening() != shownMinutes)) redrawSnoringRow()
        SnoreService.problem?.let {
            SnoreService.problem = null
            rows.toast(problemText(it), null)
        }
    }

    private fun minutesListening() = (System.currentTimeMillis() - listeningSince).coerceAtLeast(0) / 60_000

    private fun snoringItem(db: Db, p: Person): HomeItem.Snoring {
        val naps = db.naps() // newest first
        val running = SnoreService.runningNap
        shownRunning = running
        if (running != null) {
            listeningSince = naps.firstOrNull { it.id == running }?.startedAt ?: System.currentTimeMillis()
            shownMinutes = minutesListening()
            return HomeItem.Snoring("Listening · ${lengthText(shownMinutes * 60_000)}", recording = true)
        }
        val last = naps.firstOrNull { it.who == p.id || it.who == BOTH }
        val line = if (last == null) "Record a nap or a night to hear if you snore."
            else "Last recorded ${dayFmt.format(Instant.ofEpochMilli(last.startedAt).atZone(zone))} · ${minText(last.snoreMs)}"
        return HomeItem.Snoring(line, recording = false)
    }

    /** Only the row changes, so the list keeps its place and the headline whatever the graph put there. */
    private fun redrawSnoringRow() {
        val i = items.indexOfFirst { it is HomeItem.Snoring }
        val p = person
        if (i < 0 || p == null) { shownRunning = SnoreService.runningNap; return }
        items[i] = snoringItem(Db.get(this), p)
        findViewById<RecyclerView>(R.id.list).adapter?.notifyItemChanged(i, Unit) // a payload: no cross-fade
    }

    /** Opens Find your scale by itself, once: the owner exists, we're listening and no scale is paired. */
    private fun offerFindScale() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (askingNotifications || scanState != Scanner.State.LISTENING || prefs.getBoolean("find_scale_shown", false)) return
        if (Db.get(this).me() == null || ScalePrefs.get(this) != null) return
        prefs.edit().putBoolean("find_scale_shown", true).apply()
        startActivity(Intent(this, FindScaleActivity::class.java))
    }

    private suspend fun checkHc() {
        hcAvailable = HealthConnect.client(this) != null
        hcConnected = hcAvailable && HealthConnect.hasPermission(this)
    }

    private var showAllRows = false

    internal fun selectTab(personId: Long) {
        tab = personId; month = null; showAllRows = false
        if (personId == -1L && range == Range.DAY) range = Range.WEEK // Compare has no Day pill
        render()
    }

    private fun render() {
        val db = Db.get(this)
        if (db.me() == null) showSetup(db)
        if (Build.VERSION.SDK_INT >= 33 && scanState == Scanner.State.LISTENING && !askedNotifications &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            askingNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val mode = ModePrefs.get(this, db)
        val people = db.activePeople(mode)
        val compare = tab == -1L && people.size >= 2
        val p = if (compare) null else people.firstOrNull { it.id == tab } ?: people.firstOrNull().also { tab = it?.id ?: 0 }
        person = p
        showChips(people, p, mode)
        showStrip(db, p?.isMe == true)
        (findViewById<View>(R.id.headlineWeight).parent as View).visibility = if (compare) View.GONE else View.VISIBLE
        val list = findViewById<RecyclerView>(R.id.list)
        if (compare) {
            val now = System.currentTimeMillis()
            val from = rangeStart(range, now, zone)
            // 7 days before the range start feed the first averages and the baseline
            val pts = people.map { q -> db.readingsFor(q.id, from - 7 * 86_400_000L, now + 1).map { Pt(it.takenAt, it.weightCentiKg) }
                .let { l -> if (l.any { it.at >= from }) l else emptyList() } }
            val series = pts.map { compareSeries(it, from, now, zone) }
            items = mutableListOf(HomeItem.Compare(range, people, pts, series, from, zone))
            keepScroll(list, HomeAdapter(items, { range = it; render() }, {}, {}, {}, {}))
            return
        }
        if (p == null) { items = mutableListOf(); list.adapter = null; return }

        val now = System.currentTimeMillis()
        val from = rangeStart(range, now, zone)
        val pts = db.readingsFor(p.id, from - 7 * 86_400_000L, now + 1).map { Pt(it.takenAt, it.weightCentiKg) } // chart trims to the range
        shownPts = pts.filter { it.at >= from }
        showHeadline(db, p, null)

        val months = db.months(p.id, zone)
        items = mutableListOf(HomeItem.Graph(pts, range, p, db.startWeight(p.id), now, latestWeighIn(db, p)?.second), snoringItem(db, p))
        if (months.isEmpty()) items.add(HomeItem.Empty) else {
            val m = month?.takeIf { it in months } ?: months.last()
            val rows = db.historyMonth(p.id, m, zone)
            items.add(HomeItem.HistoryHeader(rows.count { it.personId != null }, m))
            items.add(HomeItem.Months(months, m))
            val shown = if (showAllRows) rows else rows.take(5)
            val details = db.details()
            shown.forEachIndexed { i, r ->
                val last = i == shown.lastIndex
                items.add(if (r.personId == null) HomeItem.WhoseRow(r, last) else HomeItem.Row(r, p.isMe && !r.written, last, details[r.id]?.let(::detailsText)))
            }
            if (shown.size < rows.size) items.add(HomeItem.More(rows.size - shown.size))
        }
        keepScroll(list, HomeAdapter(items,
            onRange = { range = it; render() },
            onMonth = { month = it.takeIf { m -> m != months.last() }; showAllRows = false; render() },
            onRow = rows::openRowSheet,
            onScrub = { showHeadline(db, p, it) },
            onMore = { showAllRows = true; render() },
            onSnoring = { startActivity(Intent(this, SnoreActivity::class.java)) },
            onSnoringButton = {
                if (shownRunning != null) SnoreService.stop(this)
                else startActivity(Intent(this, SnoreActivity::class.java).putExtra(SnoreActivity.EXTRA_START, true))
            }))
    }

    /** A new adapter would otherwise send the list back to the top. */
    private fun keepScroll(list: RecyclerView, adapter: HomeAdapter) {
        val state = list.layoutManager?.onSaveInstanceState()
        list.adapter = adapter
        list.layoutManager?.onRestoreInstanceState(state)
    }

    private fun showChips(people: List<Person>, current: Person?, mode: PeopleMode) {
        val row = findViewById<LinearLayout>(R.id.chips)
        row.removeAllViews()
        val solo = mode == PeopleMode.SOLO
        row.visibility = if (solo) View.GONE else View.VISIBLE
        findViewById<View>(R.id.headlineSettings).apply {
            visibility = if (solo) View.VISIBLE else View.GONE
            fill(R.attr.bl_surfaceGrey, 20, inset = true)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        if (solo) return
        fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(token(if (selected) R.attr.bl_onPersonSelected else R.attr.bl_onGrey))
            fill(if (selected) R.attr.bl_personSelectedBg else R.attr.bl_surfaceGrey, 20, inset = true)
            setOnClickListener { onClick() }
            row.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        }
        people.forEach { p -> chip(p.name, p.id == current?.id) { selectTab(p.id) } }
        if (people.size >= 2) chip("Compare", current == null) { selectTab(-1) }
        TextView(this).apply {
            text = "⚙"; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(token(R.attr.bl_onGrey)); fill(R.attr.bl_surfaceGrey, 20, inset = true)
            contentDescription = "Settings"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            row.addView(this, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
    }

    private fun showStrip(db: Db, ownerTab: Boolean) {
        val unassigned = db.unassigned()
        val newest = unassigned.lastOrNull()
        val notice = noticeFor(scanState, unassigned.size, hcAvailable, hcConnected, ownerTab)
        val strip = findViewById<View>(R.id.strip)
        strip.visibility = if (notice == null) View.GONE else View.VISIBLE
        if (notice == null) return
        val button = findViewById<TextView>(R.id.stripButton)
        val chevron = findViewById<View>(R.id.stripChevron)
        val label = when (notice) {
            Notice.NEED_BT_PERMISSION -> "Blob-log listens for your scale in the background."
            Notice.BT_OFF -> "Bluetooth is off. Turn it on, then reopen Blob-log."
            Notice.LISTEN_FAILED -> "Couldn't start listening. Reopen Blob-log to try again."
            Notice.WHOSE -> if (unassigned.size == 1) "Whose is %.2f kg on %s?".format(Locale.ROOT, newest!!.weightCentiKg / 100.0,
                dayFmt.format(Instant.ofEpochMilli(newest.takenAt).atZone(zone))) else "${unassigned.size} weigh-ins need a name"
            Notice.HC_NOT_CONNECTED -> "Health Connect isn't connected. Readings are saved here but not sent."
        }
        val buttonText = when (notice) { Notice.NEED_BT_PERMISSION -> "Allow Bluetooth"; Notice.HC_NOT_CONNECTED -> "Connect"; else -> null }
        findViewById<ImageView>(R.id.stripIcon).setImageResource(when (notice) {
            Notice.NEED_BT_PERMISSION, Notice.BT_OFF -> R.drawable.blob_bluetooth
            Notice.LISTEN_FAILED -> R.drawable.blob_sleep
            Notice.WHOSE -> R.drawable.blob_question
            Notice.HC_NOT_CONNECTED -> R.drawable.blob_heart
        })
        findViewById<TextView>(R.id.stripText).text = label
        button.text = buttonText
        button.visibility = if (buttonText == null) View.GONE else View.VISIBLE
        button.fill(R.attr.bl_select, 20, inset = true)
        button.setOnClickListener {
            if (notice == Notice.HC_NOT_CONNECTED) hcPermission.launch(HealthConnect.PERMISSIONS)
            else bluetoothPermission.launch(Manifest.permission.BLUETOOTH_SCAN)
        }
        chevron.visibility = if (notice == Notice.WHOSE) View.VISIBLE else View.GONE
        strip.setOnClickListener { if (notice == Notice.WHOSE) rows.openRowSheet(newest!!.id) }
        strip.isClickable = notice == Notice.WHOSE
    }

    /** The person's latest weigh-in and the 7-day average ending at it, for the headline and the goal line. */
    private fun latestWeighIn(db: Db, p: Person): Pair<Pt, Double>? {
        val r = db.readingsFor(p.id, 0, Long.MAX_VALUE).lastOrNull() ?: return null
        val week = db.readingsFor(p.id, r.takenAt - 7 * 86_400_000L + 1, r.takenAt + 1)
        return Pt(r.takenAt, r.weightCentiKg) to week.map { it.weightCentiKg / 100.0 }.average()
    }

    /** Headline: the person's latest weigh-in, or the weigh-in under the finger while scrubbing ([scrub] is an index into [shownPts]). */
    private fun showHeadline(db: Db, p: Person, scrub: Int?) {
        val weight = findViewById<TextView>(R.id.headlineWeight)
        val line2 = findViewById<TextView>(R.id.headlineLine2)
        findViewById<TextView>(R.id.headlineName).text = p.name
        val point = scrub?.let { shownPts.getOrNull(it) }
        val newest = if (point == null) latestWeighIn(db, p) else null
        val latest = point ?: newest?.first
        weight.setTextColor(token(if (point != null) p.textAttr() else R.attr.bl_text))
        if (latest == null) { weight.text = "–"; line2.text = "No weigh-ins yet"; return }
        weight.text = "%.2f kg".format(Locale.ROOT, latest.centi / 100.0)
        val at = Instant.ofEpochMilli(latest.at).atZone(zone)
        if (point != null) { line2.text = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.ENGLISH).format(at); return }
        val day = if (at.toLocalDate() == java.time.LocalDate.now(zone)) "today" else dayFmt.format(at)
        line2.text = "$day · 7-day avg %.2f".format(Locale.ROOT, newest!!.second)
    }

    private fun showSetup(db: Db) {
        if (setupShowing) return
        setupShowing = true
        personDialog(null, firstPerson = true) { _, _ -> setupShowing = false; render(); offerFindScale() }
    }
}
