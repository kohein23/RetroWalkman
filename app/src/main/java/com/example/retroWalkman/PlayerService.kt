package com.example.retroWalkman

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import androidx.media.app.NotificationCompat.MediaStyle

enum class PlayState { STOPPED, PLAYING, PAUSED }
enum class RepeatMode { OFF, ALL, ONE }

class PlayerService : Service() {
    companion object {
        private const val CHANNEL = "playback"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE = "toggle"
        private const val ACTION_NEXT = "next"
        private const val ACTION_PREV = "prev"
        private const val ACTION_STOP = "stop"
    }

    inner class LocalBinder : Binder() { val service get() = this@PlayerService }

    var listener: (() -> Unit)? = null
    var state = PlayState.STOPPED
        private set
    var shuffle = false
        private set
    var repeat = RepeatMode.OFF
        private set
    lateinit var fx: AudioFx
        private set

    private var queue: List<Song> = emptyList()
    private var order: List<Int> = emptyList()
    private var cursor = 0
    private var prepared = false
    private var pendingSeek = 0
    private var failures = 0
    private var resumeOnFocus = false

    private val player = MediaPlayer()
    private lateinit var audio: AudioManager
    private lateinit var session: MediaSessionCompat
    private lateinit var focusRequest: AudioFocusRequestCompat

    val current: Song? get() = order.getOrNull(cursor)?.let { queue.getOrNull(it) }
    val position: Int get() = if (prepared) player.currentPosition else pendingSeek
    val duration: Int get() = if (prepared) player.duration else current?.durationMs?.toInt() ?: 0

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sessionId = audio.generateAudioSessionId()
        player.audioSessionId = sessionId
        player.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
        player.setOnPreparedListener {
            prepared = true
            failures = 0
            if (pendingSeek > 0) it.seekTo(pendingSeek)
            pendingSeek = 0
            if (state == PlayState.PLAYING) it.start()
            publish()
        }
        player.setOnCompletionListener { onTrackEnd() }
        player.setOnErrorListener { _, _, _ -> onTrackError(); true }
        fx = AudioFx(this, sessionId)

        focusRequest = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributesCompat.Builder()
                    .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                        if (state == PlayState.PLAYING) { pause(); resumeOnFocus = true }
                    AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocus) play()
                }
            }
            .build()

        session = MediaSessionCompat(this, "RetroWalkman")
        session.setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() = play()
            override fun onPause() = pause()
            override fun onStop() = stopPlayback()
            override fun onSkipToNext() = next()
            override fun onSkipToPrevious() = previous()
            override fun onSeekTo(pos: Long) = seekTo(pos.toInt())
        })

        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW)
            )
        }
        ContextCompat.registerReceiver(
            this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onBind(intent: Intent?): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            ACTION_TOGGLE -> if (state == PlayState.PLAYING) pause() else play()
            ACTION_NEXT -> next()
            ACTION_PREV -> previous()
            ACTION_STOP -> stopPlayback()
        }
        if (state == PlayState.STOPPED) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (state != PlayState.PLAYING) stopPlayback()
    }

    override fun onDestroy() {
        unregisterReceiver(noisy)
        AudioManagerCompat.abandonAudioFocusRequest(audio, focusRequest)
        fx.release()
        player.release()
        session.release()
        super.onDestroy()
    }

    // ---- Transport ----

    fun playQueue(songs: List<Song>, start: Int) {
        if (songs.isEmpty()) return
        queue = songs.toList()
        buildOrder(start.coerceIn(songs.indices))
        failures = 0
        load()
    }

    fun play() {
        if (current == null) return
        if (!requestFocus()) return
        resumeOnFocus = false
        if (state == PlayState.STOPPED && !prepared) { load(); return }
        state = PlayState.PLAYING
        if (prepared) player.start()
        startSelf()
        publish()
    }

    fun pause() {
        resumeOnFocus = false
        if (state != PlayState.PLAYING) return
        state = PlayState.PAUSED
        if (prepared) player.pause()
        publish()
    }

    fun stopPlayback() {
        resumeOnFocus = false
        state = PlayState.STOPPED
        prepared = false
        pendingSeek = 0
        player.reset()
        AudioManagerCompat.abandonAudioFocusRequest(audio, focusRequest)
        publish()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    fun next() = skip(1)

    fun previous() {
        if (position > 3000) seekTo(0) else skip(-1)
    }

    fun seekTo(ms: Int) {
        val target = ms.coerceIn(0, duration.coerceAtLeast(0))
        if (prepared) player.seekTo(target) else pendingSeek = target
        publish(target)
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        order.getOrNull(cursor)?.let { buildOrder(it) }
        publish()
    }

    fun cycleRepeat() {
        repeat = RepeatMode.entries[(repeat.ordinal + 1) % RepeatMode.entries.size]
        publish()
    }

    private fun skip(step: Int) {
        if (order.isEmpty()) return
        cursor = Math.floorMod(cursor + step, order.size)
        if (state == PlayState.STOPPED) {
            prepared = false
            pendingSeek = 0
            player.reset()
            publish()
        } else load(state == PlayState.PLAYING)
    }

    private fun buildOrder(first: Int) {
        if (shuffle) {
            order = listOf(first) + (queue.indices - first).shuffled()
            cursor = 0
        } else {
            order = queue.indices.toList()
            cursor = first
        }
    }

    private fun load(autoPlay: Boolean = true) {
        val song = current ?: return
        if (autoPlay && !requestFocus()) return
        prepared = false
        pendingSeek = 0
        state = if (autoPlay) PlayState.PLAYING else PlayState.PAUSED
        try {
            player.reset()
            player.setDataSource(this, song.uri)
            player.prepareAsync()
        } catch (e: Exception) {
            onTrackError()
            return
        }
        if (autoPlay) startSelf()
        publish()
    }

    private fun onTrackEnd() {
        when {
            repeat == RepeatMode.ONE -> { player.seekTo(0); player.start(); publish(0) }
            cursor < order.lastIndex || repeat == RepeatMode.ALL -> skip(1)
            else -> stopPlayback()
        }
    }

    private fun onTrackError() {
        prepared = false
        if (++failures >= order.size) stopPlayback() else skip(1)
    }

    private fun requestFocus() =
        AudioManagerCompat.requestAudioFocus(audio, focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    // ---- MediaSession and notification ----

    private fun startSelf() {
        runCatching { ContextCompat.startForegroundService(this, Intent(this, PlayerService::class.java)) }
    }

    private fun publish(at: Int = position) {
        val song = current
        session.isActive = state != PlayState.STOPPED
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, song?.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, song?.artist)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration.toLong())
                .build()
        )
        val compatState = when (state) {
            PlayState.PLAYING -> PlaybackStateCompat.STATE_PLAYING
            PlayState.PAUSED -> PlaybackStateCompat.STATE_PAUSED
            PlayState.STOPPED -> PlaybackStateCompat.STATE_STOPPED
        }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_SEEK_TO
                )
                .setState(compatState, at.toLong(), if (state == PlayState.PLAYING) 1f else 0f, SystemClock.elapsedRealtime())
                .build()
        )
        if (state != PlayState.STOPPED) {
            // Silently ignored if the user denied notifications.
            runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification()) }
        }
        listener?.invoke()
    }

    private fun goForeground() {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
    }

    private fun action(name: String): PendingIntent = PendingIntent.getService(
        this, name.hashCode(), Intent(this, PlayerService::class.java).setAction(name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val playing = state == PlayState.PLAYING
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_note)
            .setContentTitle(current?.title ?: getString(R.string.app_name))
            .setContentText(current?.artist ?: "")
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setColor(ContextCompat.getColor(this, R.color.blue))
            .addAction(R.drawable.ic_prev, "Previous", action(ACTION_PREV))
            .addAction(if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (playing) "Pause" else "Play", action(ACTION_TOGGLE))
            .addAction(R.drawable.ic_next, "Next", action(ACTION_NEXT))
            .addAction(R.drawable.ic_stop, "Stop", action(ACTION_STOP))
            .setStyle(MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }
}
