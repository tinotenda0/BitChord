package com.music.bitchord.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Exists only so the home screen may read other apps' media sessions: Android
 * hands active sessions to an app that holds notification-listener access.
 * Granted once over adb (`cmd notification allow_listener`); nothing here reads
 * a notification.
 */
class MediaListener : NotificationListenerService()

/** What's playing anywhere on the TV — BitChord, Spotify, Plex — for the pill in the corner. */
class NowPlayingInfo(
    val title: String,
    val artist: String,
    val art: ImageBitmap?,
    val artUri: String?,
    val playing: Boolean,
    val packageName: String,
    val controller: MediaController,
)

private const val PAUSED_FOR = 30 * 60_000L

class NowPlaying(private val context: Context) {
    private val _state = MutableStateFlow<NowPlayingInfo?>(null)
    val state: StateFlow<NowPlayingInfo?> = _state

    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context, MediaListener::class.java)
    private var watched: MediaController? = null

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
        follow(sessions.orEmpty())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() = follow(activeSessions())
    }

    /** False when the listener access hasn't been granted; the pill then simply never shows. */
    fun start(): Boolean = try {
        manager.addOnActiveSessionsChangedListener(sessionsChanged, listener)
        follow(activeSessions())
        true
    } catch (_: SecurityException) {
        false
    }

    fun stop() {
        runCatching { manager.removeOnActiveSessionsChangedListener(sessionsChanged) }
        watched?.unregisterCallback(controllerCallback)
        watched = null
    }

    private fun activeSessions(): List<MediaController> =
        runCatching { manager.getActiveSessions(listener) }.getOrDefault(emptyList())

    /**
     * The session that's playing, or else one paused within the last half hour.
     * Apps keep a paused session alive indefinitely — Spotify still offers a
     * song from hours ago — and that isn't "now playing" any more.
     */
    private fun follow(sessions: List<MediaController>) {
        val pick = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull { it.metadata != null && it.playbackState.recentlyActive() }
        if (pick?.sessionToken != watched?.sessionToken) {
            watched?.unregisterCallback(controllerCallback)
            watched = pick
            pick?.registerCallback(controllerCallback)
        }
        publish()
    }

    private fun PlaybackState?.recentlyActive(): Boolean {
        if (this == null || state == PlaybackState.STATE_NONE || state == PlaybackState.STATE_ERROR) return false
        return SystemClock.elapsedRealtime() - lastPositionUpdateTime < PAUSED_FOR
    }

    private fun publish() {
        val controller = watched
        // A paused session ages out without any callback to say so; re-check it whenever home is drawn afresh.
        if (controller != null && controller.playbackState?.state != PlaybackState.STATE_PLAYING &&
            !controller.playbackState.recentlyActive()
        ) {
            _state.value = null
            return
        }
        val metadata = controller?.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        if (controller == null || title.isNullOrBlank()) {
            _state.value = null
            return
        }
        val art: Bitmap? = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        _state.value = NowPlayingInfo(
            title = title,
            artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: "",
            art = art?.asImageBitmap(),
            artUri = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ART_URI)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI),
            playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING,
            packageName = controller.packageName,
            controller = controller,
        )
    }
}
