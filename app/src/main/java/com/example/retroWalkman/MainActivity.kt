package com.example.retroWalkman

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private enum class Tab { LIBRARY, FOLDERS, PLAYLISTS, EQ }

    private var service: PlayerService? = null
    private var songs: List<Song> = emptyList()
    private var visibleSongs: List<Song> = emptyList()
    private var tab = Tab.LIBRARY
    private var openFolder: String? = null
    private var openPlaylist: String? = null
    private var scanned = false
    private var scanning = false
    private var seeking = false
    private var askedPermission = false

    private lateinit var feedback: Feedback
    private lateinit var playlists: PlaylistStore
    private val adapter = RowAdapter()
    private val handler = Handler(Looper.getMainLooper())
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeGroup()
    }

    private val audioPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasAudioPermission()) loadSongs() else render()
        }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as PlayerService.LocalBinder).service.also { it.listener = ::updatePlayer }
            setupEqualizer()
            updatePlayer()
        }
        override fun onServiceDisconnected(name: ComponentName) { service = null }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateProgress()
            view<View>(R.id.dial).invalidate()
            handler.postDelayed(this, 500)
        }
    }

    private fun <T : View> view(id: Int): T = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        volumeControlStream = AudioManager.STREAM_MUSIC
        feedback = Feedback(this)
        playlists = PlaylistStore(this)

        val root = view<View>(R.id.root)
        val pad = root.paddingLeft
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
            insets
        }

        view<RecyclerView>(R.id.list).also {
            it.layoutManager = LinearLayoutManager(this)
            it.adapter = adapter
        }
        view<EditText>(R.id.search).doAfterTextChanged { render() }
        view<TextView>(R.id.lcdTitle).isSelected = true
        view<VolumeDial>(R.id.dial).onStep = { feedback.press() }
        onBackPressedDispatcher.addCallback(this, backCallback)
        setupButtons()
        setupSeekBar()
        selectTab(Tab.LIBRARY)

        askedPermission = savedInstanceState?.getBoolean("asked") ?: false
        if (!askedPermission) requestPermissions()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("asked", askedPermission)
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, PlayerService::class.java), connection, Context.BIND_AUTO_CREATE)
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        if (hasAudioPermission()) loadSongs()
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        service?.listener = null
        service = null
        unbindService(connection)
        view<CassetteView>(R.id.cassette).spinning = false
        super.onStop()
    }

    override fun onDestroy() {
        feedback.release()
        super.onDestroy()
    }

    // ---- Permissions and library ----

    private fun hasAudioPermission() =
        ContextCompat.checkSelfPermission(this, audioPermission) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        askedPermission = true
        val wanted = mutableListOf(audioPermission)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(wanted.toTypedArray())
    }

    /** Rescans on every resume so newly copied files show up. */
    private fun loadSongs() {
        if (scanning) return
        scanning = true
        val appContext = applicationContext
        thread {
            val result = runCatching { MusicScanner.scan(appContext) }
            runOnUiThread {
                scanning = false
                scanned = true
                val found = result.getOrDefault(emptyList())
                if (found != songs) songs = found
                render()
            }
        }
    }

    // ---- Controls ----

    /** Every hardware key gets haptics and a click on press. */
    private fun key(id: Int, action: () -> Unit) {
        view<Button>(id).apply {
            isSoundEffectsEnabled = false
            isAllCaps = false
            setOnClickListener { feedback.press(); action() }
        }
    }

    private fun setupButtons() {
        key(R.id.btnPlay) { startOrResume() }
        key(R.id.btnPause) { service?.pause() }
        key(R.id.btnStop) { service?.stopPlayback() }
        key(R.id.btnRew) { seekBy(-10_000) }
        key(R.id.btnFf) { seekBy(10_000) }
        key(R.id.btnPrev) { service?.previous() }
        key(R.id.btnNext) { service?.next() }
        key(R.id.btnShuffle) { service?.toggleShuffle() }
        key(R.id.btnRepeat) { service?.cycleRepeat() }
        key(R.id.tabLibrary) { selectTab(Tab.LIBRARY) }
        key(R.id.tabFolders) { selectTab(Tab.FOLDERS) }
        key(R.id.tabPlaylists) { selectTab(Tab.PLAYLISTS) }
        key(R.id.tabEq) { selectTab(Tab.EQ) }
        key(R.id.btnNewPlaylist) { promptNewPlaylist(null) }
        key(R.id.btnFlat) {
            service?.fx?.let { fx ->
                for (i in AudioFx.FREQUENCIES.indices) fx.setBand(i, 0)
                fx.setBass(0)
                fx.setMegaBass(false)
                setupEqualizer()
            }
        }
        holdToWind(R.id.btnRew, -3_000)
        holdToWind(R.id.btnFf, 3_000)
    }

    /** Holding REW/FF keeps winding until released. */
    private fun holdToWind(id: Int, stepMs: Int) {
        val button = view<Button>(id)
        var wound = false
        val wind = object : Runnable {
            override fun run() {
                wound = true
                seekBy(stepMs)
                handler.postDelayed(this, 200)
            }
        }
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { wound = false; handler.postDelayed(wind, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(wind)
                    if (wound) {
                        feedback.press()
                        v.isPressed = false
                        wound = false
                        return@setOnTouchListener true // suppress the tap jump
                    }
                }
            }
            false
        }
        button.setOnLongClickListener { true }
    }

    private fun startOrResume() {
        val player = service ?: return
        if (player.current != null) player.play()
        else if (visibleSongs.isNotEmpty()) player.playQueue(visibleSongs, 0)
        else player.playQueue(songs, 0)
    }

    private fun seekBy(ms: Int) {
        val player = service ?: return
        if (player.state != PlayState.STOPPED) player.seekTo(player.position + ms)
        updateProgress()
    }

    private fun setupSeekBar() {
        view<SeekBar>(R.id.seek).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) showTime(value, bar.max)
            }
            override fun onStartTrackingTouch(bar: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(bar: SeekBar) {
                seeking = false
                service?.seekTo(bar.progress)
            }
        })
    }

    private fun updatePlayer() {
        val player = service ?: return
        val song = player.current
        val title = view<TextView>(R.id.lcdTitle)
        val text = song?.title ?: getString(R.string.no_tape)
        if (title.text.toString() != text) title.text = text
        view<TextView>(R.id.lcdArtist).text = song?.let { "${it.artist}  [${player.state}]" } ?: ""
        view<CassetteView>(R.id.cassette).apply {
            label = song?.title ?: "MIX TAPE  A"
            spinning = player.state == PlayState.PLAYING
        }
        view<View>(R.id.btnPlay).isSelected = player.state == PlayState.PLAYING
        view<View>(R.id.btnPause).isSelected = player.state == PlayState.PAUSED
        view<View>(R.id.btnShuffle).isSelected = player.shuffle
        view<Button>(R.id.btnRepeat).apply {
            isSelected = player.repeat != RepeatMode.OFF
            setText(
                when (player.repeat) {
                    RepeatMode.OFF -> R.string.repeat_off
                    RepeatMode.ALL -> R.string.repeat_all
                    RepeatMode.ONE -> R.string.repeat_one
                }
            )
        }
        updateProgress()
    }

    private fun updateProgress() {
        val player = service ?: return
        if (seeking) return
        val total = player.duration.coerceAtLeast(0)
        val now = player.position.coerceIn(0, total)
        view<SeekBar>(R.id.seek).apply { max = total; progress = now }
        view<CassetteView>(R.id.cassette).progress = if (total > 0) now.toFloat() / total else 0f
        showTime(now, total)
    }

    private fun showTime(now: Int, total: Int) {
        view<TextView>(R.id.lcdTime).text = "${formatTime(now.toLong())} / ${formatTime(total.toLong())}"
    }

    // ---- Browsing ----

    private fun selectTab(selected: Tab) {
        tab = selected
        openFolder = null
        openPlaylist = null
        listOf(R.id.tabLibrary, R.id.tabFolders, R.id.tabPlaylists, R.id.tabEq)
            .forEachIndexed { i, id -> view<View>(id).isSelected = i == tab.ordinal }
        view<View>(R.id.browser).visibility = if (tab == Tab.EQ) View.GONE else View.VISIBLE
        view<View>(R.id.eqPanel).visibility = if (tab == Tab.EQ) View.VISIBLE else View.GONE
        render()
    }

    private fun closeGroup() {
        openFolder = null
        openPlaylist = null
        render()
    }

    private fun render() {
        val query = view<EditText>(R.id.search).text.toString().trim()
        fun matches(vararg fields: String) = query.isEmpty() || fields.any { it.contains(query, ignoreCase = true) }

        val folder = openFolder
        val playlist = openPlaylist
        val inGroup = folder != null || playlist != null
        backCallback.isEnabled = inGroup
        view<View>(R.id.btnNewPlaylist).visibility =
            if (tab == Tab.PLAYLISTS && playlist == null) View.VISIBLE else View.GONE

        val rows = mutableListOf<Row>()
        visibleSongs = emptyList()
        val header: String
        if (!hasAudioPermission()) {
            header = "PERMISSION NEEDED"
            rows += Row("Allow access to audio", "Tap to grant", { requestPermissions() }, null)
            rows += Row("Open app settings", "If the prompt no longer appears", {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            })
        } else if (tab == Tab.FOLDERS && folder == null) {
            val groups = songs.groupBy { it.folder }.filterKeys { matches(it) }.toSortedMap()
            header = "${groups.size} FOLDERS"
            groups.forEach { (path, list) ->
                rows += Row("▸ ${File(path).name}", "${list.size} songs · $path", { openFolder = path; clearSearch() })
            }
        } else if (tab == Tab.PLAYLISTS && playlist == null) {
            val names = playlists.names().filter { matches(it) }
            header = "${names.size} PLAYLISTS · HOLD TO DELETE"
            names.forEach { name ->
                rows += Row("♫ $name", "${playlistSongs(name).size} songs", { openPlaylist = name; clearSearch() }, {
                    confirm("Delete playlist \"$name\"?") { playlists.delete(name); render() }
                })
            }
        } else {
            val source = when {
                playlist != null -> playlistSongs(playlist)
                folder != null -> songs.filter { it.folder == folder }
                else -> songs
            }
            visibleSongs = source.filter { matches(it.title, it.artist) }
            if (inGroup) rows += Row("◀ BACK", "", { closeGroup() })
            val count = if (!scanned) "SCANNING…" else "${visibleSongs.size} SONGS"
            val name = playlist ?: folder?.let { File(it).name }
            header = listOfNotNull(name, count, if (playlist != null) "HOLD TO REMOVE" else "HOLD TO ADD").joinToString(" · ")
            val list = visibleSongs
            list.forEachIndexed { index, song ->
                rows += Row(song.title, "${song.artist} · ${formatTime(song.durationMs)}",
                    { feedback.press(); service?.playQueue(list, index) },
                    {
                        if (playlist != null) confirm("Remove \"${song.title}\" from $playlist?") {
                            playlists.remove(playlist, song.id); render()
                        } else addToPlaylist(song)
                    })
            }
        }
        view<TextView>(R.id.header).text = header
        adapter.submit(rows)
    }

    private fun clearSearch() {
        view<EditText>(R.id.search).text.clear()
        render()
    }

    private fun playlistSongs(name: String): List<Song> {
        val byId = songs.associateBy { it.id }
        return playlists.ids(name).mapNotNull { byId[it] }
    }

    private fun addToPlaylist(song: Song) {
        val names = playlists.names()
        val options = (names + getString(R.string.new_playlist)).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Add to playlist")
            .setItems(options) { _, i ->
                if (i < names.size) { playlists.add(names[i], song.id); toast("Added to ${names[i]}") }
                else promptNewPlaylist(song)
            }
            .show()
    }

    private fun promptNewPlaylist(song: Song?) {
        val input = EditText(this).apply { hint = "Playlist name"; isSingleLine = true }
        AlertDialog.Builder(this)
            .setTitle("New playlist")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (playlists.create(name)) {
                    song?.let { playlists.add(name, it.id) }
                    render()
                } else toast("Name is empty or already used")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirm(message: String, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ---- Equalizer ----

    private fun setupEqualizer() {
        val fx = service?.fx ?: return
        val container = view<LinearLayout>(R.id.eqBands)
        container.removeAllViews()
        AudioFx.FREQUENCIES.forEachIndexed { i, hz ->
            val label = TextView(this, null, 0, R.style.Lcd)
            fun caption() {
                val name = if (hz < 1000) "$hz Hz" else "${hz / 1000.0} kHz"
                label.text = "$name  ${"%+.1f".format(fx.levels[i] / 100f)} dB"
            }
            caption()
            val bar = SeekBar(this).apply {
                max = AudioFx.RANGE_MB * 2
                progress = fx.levels[i] + AudioFx.RANGE_MB
                isEnabled = fx.available
                setOnSeekBarChangeListener(onUserChange { fx.setBand(i, it - AudioFx.RANGE_MB); caption() })
            }
            container.addView(label)
            container.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (36 * resources.displayMetrics.density).toInt()))
        }
        view<SeekBar>(R.id.bass).apply {
            setOnSeekBarChangeListener(null)
            progress = fx.bass
            isEnabled = fx.available && !fx.megaBass
            setOnSeekBarChangeListener(onUserChange { fx.setBass(it) })
        }
        view<SwitchCompat>(R.id.megaBass).apply {
            setOnCheckedChangeListener(null)
            isChecked = fx.megaBass
            isEnabled = fx.available
            isSoundEffectsEnabled = false
            setOnCheckedChangeListener { _, on ->
                feedback.press()
                fx.setMegaBass(on)
                view<SeekBar>(R.id.bass).isEnabled = !on
            }
        }
    }

    private fun onUserChange(action: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) { if (fromUser) action(value) }
        override fun onStartTrackingTouch(bar: SeekBar) {}
        override fun onStopTrackingTouch(bar: SeekBar) {}
    }
}
