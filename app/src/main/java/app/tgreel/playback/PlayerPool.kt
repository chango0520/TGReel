package app.tgreel.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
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

/**
 * 2-instance LRU ExoPlayer pool engineered for instant swipe switching & low power:
 *  - Player #1: active video (prepared + playing).
 *  - Player #2: pre-warmed adjacent next video (prepared, muted, paused) so swiping down
 *    skips codec/manifest initialization delay!
 *  - Supports [pauseKeepAlive] for tab switching (刷刷 <-> 收藏/设置) without stop/clearMediaItems
 *    so returning to 刷刷 resumes the exact frame instantly with zero re-buffer.
 *  - Releases idle players completely after [IDLE_TRIM_DELAY_MS] to reclaim native buffers.
 */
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

    @Synchronized
    fun acquire(key: String): ExoPlayer {
        mainHandler.removeCallbacks(idleTrimRunnable)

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
        return player
    }

    /**
     * Pre-warms the next video on player #2 (paused & muted) without touching player #1.
     * Safe to call repeatedly; no-op if already prepared with the same URI.
     */
    @Synchronized
    fun prewarm(key: String, fileId: Int, fileSizeBytes: Long, activeKey: String?) {
        if (key == activeKey || fileId <= 0) return
        val uri = TdLibDataSource.buildUri(fileId, fileSizeBytes)
        val existing = busy[key]
        if (existing != null && existing.currentMediaItem?.localConfiguration?.uri == uri) {
            return
        }
        // Only prewarm if doing so will NOT evict the active player!
        val canUseExtraSlot = idle.isNotEmpty() || created < maxPlayers || busy.keys.any { it != activeKey }
        if (!canUseExtraSlot) return

        // Move any stale non-active busy player out before acquiring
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
        if (exo.currentMediaItem?.localConfiguration?.uri != uri) {
            exo.setMediaItem(ExoMediaItem.fromUri(uri))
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
        busy.forEach { (k, p) ->
            recordPosition(k, p)
            p.playWhenReady = false
        }
    }

    @Synchronized
    fun releaseAll() {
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
                /* minBufferMs = */ 2_000,
                /* maxBufferMs = */ 15_000,
                /* bufferForPlaybackMs = */ 400,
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
