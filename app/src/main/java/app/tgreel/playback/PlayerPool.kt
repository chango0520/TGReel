package app.tgreel.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.tgreel.data.td.TdRepository

/** Main-thread pool for one active item and one muted, prepared neighbour. */
@OptIn(UnstableApi::class)
class PlayerPool(
    private val context: Context,
    private val td: TdRepository,
    private val maxPlayers: Int = 2
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dataSourceFactory = TdLibDataSource.Factory(td)
    private val idle = ArrayDeque<ExoPlayer>()
    private val busy = LinkedHashMap<String, ExoPlayer>()
    private val lastPositions = LinkedHashMap<String, Long>()
    private var created = 0

    private val idleTrimRunnable = Runnable { trimIdle() }
    private val backgroundTrim = Runnable { releaseAll() }
    var warmKey by mutableStateOf<String?>(null)
        private set

    fun activate(key: String?) {
        mainHandler.removeCallbacks(backgroundTrim)
        warmKey = null
        busy.keys.filter { it != key }.forEach { release(it) }
    }

    @Synchronized
    fun acquire(key: String): ExoPlayer {
        mainHandler.removeCallbacks(backgroundTrim)

        busy.remove(key)?.let { existing ->
            busy[key] = existing
            return existing
        }

        val player = when {
            idle.isNotEmpty() -> idle.removeLast()
            created < maxPlayers -> createPlayer().also { created++ }
            busy.isNotEmpty() -> {
                val oldest = busy.entries.first()
                recordPosition(oldest.key, oldest.value)
                busy.remove(oldest.key)
                // Reuse the evicted instance after stopping it cleanly instead of tearing down
                // and recreating native codec threads every swipe.
                oldest.value.apply {
                    playWhenReady = false
                    stop()
                    clearMediaItems()
                }
            }
            else -> createPlayer().also { created++ }
        }

        busy[key] = player
        if (idle.isEmpty()) mainHandler.removeCallbacks(idleTrimRunnable)
        return player
    }

    /**
     * Pre-warms the next video on player #2 (paused & muted) without touching player #1.
     * Safe to call repeatedly; no-op if already prepared with the same URI.
     */
    @Synchronized
    fun prewarm(key: String, fileId: Int, fileSizeBytes: Long, activeKey: String?) {
        if (key == activeKey || fileId <= 0) return
        warmKey?.takeIf { it != key && it != activeKey }?.let { release(it) }
        warmKey = key
        val existing = busy[key]
        if (existing != null && existing.currentMediaItem?.localConfiguration?.uri?.lastPathSegment == fileId.toString()) {
            return
        }
        val canUseExtraSlot = idle.isNotEmpty() || created < maxPlayers || busy.keys.any { it != activeKey }
        if (!canUseExtraSlot) {
            warmKey = null
            return
        }

        if (busy.size >= maxPlayers && activeKey != null) {
            val staleKey = busy.keys.firstOrNull { it != activeKey && it != key }
            if (staleKey != null) {
                release(staleKey)
            }
        }

        val exo = acquire(key)
        exo.volume = 0f
        exo.playWhenReady = false
        exo.playbackParameters = PlaybackParameters(1.0f)
        if (exo.currentMediaItem?.localConfiguration?.uri?.lastPathSegment != fileId.toString()) {
            exo.setMediaItem(ExoMediaItem.fromUri(TdLibDataSource.buildUri(fileId, fileSizeBytes)))
            exo.prepare()
        }
    }

    @Synchronized
    fun peek(key: String): ExoPlayer? = busy[key]

    @Synchronized
    fun peekPosition(key: String): Long {
        val active = busy[key]
        if (active != null && active.currentPosition > 0L) {
            return active.currentPosition
        }
        return lastPositions[key] ?: 0L
    }

    /** Pauses without stopping/clearing so returning from another tab resumes instantly. */
    @Synchronized
    fun pauseKeepAlive(key: String) {
        val player = busy[key] ?: return
        recordPosition(key, player)
        player.playWhenReady = false
    }

    @Synchronized
    fun release(key: String) {
        if (warmKey == key) warmKey = null
        val player = busy.remove(key) ?: return
        recordPosition(key, player)
        player.playWhenReady = false
        player.stop()
        player.clearMediaItems()
        idle.addLast(player)
        scheduleIdleTrim()
    }

    @Synchronized
    fun pauseAll() {
        mainHandler.removeCallbacks(backgroundTrim)
        mainHandler.postDelayed(backgroundTrim, IDLE_TRIM_DELAY_MS)
        busy.forEach { (k, p) ->
            recordPosition(k, p)
            p.playWhenReady = false
        }
    }

    @Synchronized
    fun releaseAll() {
        warmKey = null
        mainHandler.removeCallbacks(backgroundTrim)
        mainHandler.removeCallbacks(idleTrimRunnable)
        busy.forEach { (k, p) ->
            recordPosition(k, p)
            destroy(p)
        }
        busy.clear()
        while (idle.isNotEmpty()) {
            destroy(idle.removeFirst())
        }
    }

    private fun scheduleIdleTrim() {
        mainHandler.removeCallbacks(idleTrimRunnable)
        mainHandler.postDelayed(idleTrimRunnable, IDLE_TRIM_DELAY_MS)
    }

    @Synchronized
    private fun trimIdle() {
        while (idle.isNotEmpty()) {
            destroy(idle.removeFirst())
        }
    }

    private fun recordPosition(key: String, player: ExoPlayer) {
        val pos = player.currentPosition
        if (pos > 0L) {
            lastPositions.remove(key)
            lastPositions[key] = pos
            while (lastPositions.size > MAX_POSITION_LEDGER) {
                val first = lastPositions.entries.first().key
                lastPositions.remove(first)
            }
        }
    }

    private fun createPlayer(): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 3_000,
                /* maxBufferMs = */ 10_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 1_200
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .setUsage(C.USAGE_MEDIA)
            .build()

        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
            }
    }

    private fun destroy(player: ExoPlayer) {
        runCatching { player.release() }
        created = (created - 1).coerceAtLeast(0)
    }

    companion object {
        private const val IDLE_TRIM_DELAY_MS = 25_000L
        private const val MAX_POSITION_LEDGER = 120
    }
}
