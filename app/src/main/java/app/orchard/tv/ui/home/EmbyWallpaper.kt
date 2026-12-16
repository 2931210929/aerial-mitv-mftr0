package app.orchard.tv.ui.home

import android.os.SystemClock
import android.view.SurfaceView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.orchard.tv.system.DiagLog
import app.orchard.tv.ui.components.FilmSlot
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.wallpaper.Emby
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The current Emby film moving behind Home (the owner, 2026-12-12): the film's own trailer where
 * the library has one, or a stretch of the film itself, played silent under the tiles. The still
 * backdrop Home already has stands in until the first frame, and comes back whenever the film
 * stops (into the grid, behind an app, with a screensaver up), so nothing is ever black or blank.
 *
 * It streams the file with the login token in the address (`static=true`, no transcoding), which
 * is the only way to play a library film without Emby's own app: this TV has one 4K decoder and
 * the film is let go the moment something else needs it.
 */
@Composable
fun EmbyWallpaper(
    /** The film plays: Home is on its shelf, nothing else has the screen. */
    moving: Boolean,
    /** False once a screensaver is up or Home is behind an app: the decoder goes at once. */
    keep: Boolean,
    /** A panel is over Home (Personalize, Control Center): the film plays on under it. */
    hold: Boolean = false,
    cover: Animatable<Float, *>,
    /** The item the wallpaper is showing: a new one reopens the player on that film. */
    film: String = "",
    /** When the remote was last used (uptime millis): a trailer waits for a quiet wallpaper. */
    lastInputAt: () -> Long = { 0L },
) {
    val context = LocalContext.current
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var surface by remember { mutableStateOf<SurfaceView?>(null) }
    var showing by remember { mutableStateOf(false) }
    var rendered by remember { mutableStateOf(false) }
    var surfaceFramed by remember { mutableStateOf(false) }
    var surfaceLost by remember { mutableIntStateOf(0) }
    // Bumped whenever the player is let go: with the film set to keep moving, play stays true and
    // without this the effect never ran again to open a new player.
    var released by remember { mutableIntStateOf(0) }
    // What was opened: the clip's address, where it starts, how long one stretch is, and where the
    // current stretch ends. A stretch that runs out moves to another moment of the same film.
    var plan by remember { mutableStateOf<Emby.Play?>(null) }
    // Both a key and a new picture count as activity: twenty quiet seconds from the later of them.
    var lastFilmAt by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    var quiet by remember { mutableStateOf(false) }
    // The film was tried and this TV could not play it: keep the still picture rather than retry.
    var failed by remember { mutableStateOf(false) }
    // The item the player was opened for, so a new film closes it rather than playing on.
    var openedFor by remember { mutableStateOf("") }
    val play = (moving || hold) && quiet
    val keepNow by rememberUpdatedState(keep)
    val scope = rememberCoroutineScope()

    fun release() {
        player?.release()
        player = null
        plan = null
        showing = false
        rendered = false
        surfaceFramed = false
        released++
    }

    suspend fun open(): ExoPlayer? {
        val source = withContext(Dispatchers.IO) {
            runCatching { Emby.playback() }.getOrElse { e ->
                DiagLog.i("emby wallpaper: no source (${e.javaClass.simpleName})")
                null
            }
        } ?: return null
        plan = source
        openedFor = film
        rendered = false
        return ExoPlayer.Builder(context).build().apply {
            volume = 0f
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            repeatMode = Player.REPEAT_MODE_ONE
            videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            // Home is drawn over the film: the display keeps its rate (see LiveWallpaper).
            videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    rendered = true
                    surfaceFramed = true
                    showing = isPlaying
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    showing = isPlaying && rendered
                }

                override fun onPlayerError(error: PlaybackException) {
                    DiagLog.i("emby wallpaper failed (${error.errorCodeName})")
                    failed = true
                    showing = false
                }
            })
            setMediaItem(
                MediaItem.Builder().setUri(source.uri).setMediaId(source.uri).build(),
                source.startMs,
            )
            surface?.let { setVideoSurfaceView(it) }
            prepare()
        }
    }

    // Let go as Aerial stops, not at the next frame, which does not come then (rememberStops).
    val stops = rememberStops {
        if (player == null) return@rememberStops false
        release()
        scope.launch { cover.snapTo(0f) }
        true
    }

    // A new film on the wallpaper may be one this TV can play: give it its own try. Its picture
    // arriving is activity too, so a trailer does not start the moment a new still appears.
    LaunchedEffect(film) {
        failed = false
        lastFilmAt = SystemClock.uptimeMillis()
    }

    LaunchedEffect(Unit) {
        while (true) {
            val since = SystemClock.uptimeMillis() - maxOf(lastInputAt(), lastFilmAt)
            quiet = since >= Emby.TRAILER_QUIET_MS
            delay(if (quiet) 1_000L else (Emby.TRAILER_QUIET_MS - since).coerceAtLeast(100L))
        }
    }

    LaunchedEffect(failed) {
        if (!failed) return@LaunchedEffect
        cover.animateTo(0f, tween(300, easing = Motion.EaseOut))
        release()
    }

    LaunchedEffect(play, stops, released, film) {
        if (failed) return@LaunchedEffect
        // The backdrop moved on to another film: the stretch on screen belongs to the one before.
        if (player != null && openedFor != film) {
            release()
            cover.snapTo(0f)
            return@LaunchedEffect
        }
        if (play) {
            val p = player ?: open()?.also { player = it } ?: return@LaunchedEffect
            DiagLog.i("emby wallpaper starts at ${p.currentPosition} ms")
            if (p.playbackState == Player.STATE_IDLE) p.prepare()
            p.playWhenReady = true
            snapshotFlow { showing }.first { it }
            cover.animateTo(1f, tween(1200, easing = Motion.EaseOut))
        } else {
            val p = player ?: return@LaunchedEffect
            p.pause()
            // The picture Home already has is this film's backdrop: show it again while stopped.
            if (cover.value > 0f) cover.animateTo(0f, tween(400, easing = Motion.EaseOut))
            if (!keepNow) {
                release()
                return@LaunchedEffect
            }
            delay(KEEP_STOPPED_MS)
            release()
        }
    }

    // Standby or the lock screen takes the surface away and leaves a black hole in the window.
    LaunchedEffect(surfaceLost) {
        if (surfaceLost == 0 || player == null || !keepNow) return@LaunchedEffect
        cover.snapTo(0f)
        withTimeoutOrNull(SURFACE_FRAME_WAIT_MS) { snapshotFlow { surfaceFramed }.first { it } }
        if (!keepNow) return@LaunchedEffect
        cover.animateTo(1f, tween(SURFACE_FADE_MS, easing = Motion.EaseOut))
    }

    DisposableEffect(Unit) {
        onDispose {
            DiagLog.i("emby wallpaper view gone")
            release()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            FilmSlot(ctx, onSurfaceLost = { surfaceFramed = false; surfaceLost++ })
                .also { surface = it.surface; player?.setVideoSurfaceView(it.surface) }
        },
        onRelease = { player?.clearVideoSurfaceView(it.surface); surface = null },
    )
}
