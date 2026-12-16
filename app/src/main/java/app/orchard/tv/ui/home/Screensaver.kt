package app.orchard.tv.ui.home

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import android.graphics.BitmapFactory
import java.net.HttpURLConnection
import java.net.URL
import app.orchard.tv.MainActivity
import app.orchard.tv.R
import app.orchard.tv.system.SystemScreensaver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.orchard.tv.ui.components.FilmSlot
import app.orchard.tv.apps.AppEntry
import app.orchard.tv.system.DiagLog
import app.orchard.tv.ui.components.Dissolve
import app.orchard.tv.ui.components.diagLayer
import app.orchard.tv.ui.theme.LocalReducedMotion
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.ui.theme.Type
import app.orchard.tv.ui.theme.Palette
import app.orchard.tv.wallpaper.AerialStream
import app.orchard.tv.wallpaper.Aerial
import app.orchard.tv.wallpaper.AerialSet
import androidx.compose.runtime.mutableStateListOf
import app.orchard.tv.settings.AerialSettings
import app.orchard.tv.wallpaper.AerialFormats
import app.orchard.tv.wallpaper.AerialQuality
import app.orchard.tv.wallpaper.Aerials
import app.orchard.tv.wallpaper.Emby
import app.orchard.tv.wallpaper.Images
import app.orchard.tv.wallpaper.ScreensaverMode
import app.orchard.tv.wallpaper.WallpaperKind
import app.orchard.tv.wallpaper.Wallpapers
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Aerial's screensaver, shown on Home after a few idle minutes, before the firmware's
 * (ad-carrying) one would start. Four kinds, chosen in Personalize:
 *
 * - Aerial: Apple TV's aerial films, streamed from Apple, with the place named as the camera moves.
 * - Photos: the owner's own photos (the daily ones when there are none), slowly drifting, each
 *   with where it was taken.
 * - Clock: a large clock over the wallpaper, moving once a minute so nothing burns in.
 * - Videos: the owner's local films, uploaded from the phone page, playing silently offline.
 * - My image host: a new picture from the owner's own host every twenty seconds, left and right
 *   asking for one at once.
 *
 * If the films cannot be reached, Aerial falls back to Photos. Right steps to the next film or
 * photo; left and every other key wake the TV. See [ScreensaverSkips].
 *
 * Until one is chosen the kind follows the wallpaper (Wallpapers.screensaver): aerial films with the
 * aerial wallpaper, photos with a picture, starting from that picture.
 *
 * With [carry], Home's own wallpaper carries on as the screensaver: the aerial wallpaper's film
 * already moving behind Home, or its picture beginning to draw in there, before the photos move on
 * from it. Home fades away around it (HomeScreen, whose clock becomes the screensaver's).
 */
@Composable
fun Screensaver(visible: Boolean, apps: List<AppEntry>, now: LocalDateTime, skips: ScreensaverSkips, carry: SaverCarry? = null) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(1200, easing = Motion.EaseOut)),
        // Leaves quickly: the viewer pressed a key and wants Home back.
        exit = fadeOut(tween(220, easing = Motion.EaseOut)),
        modifier = Modifier.fillMaxSize(),
    ) {
        // Follows Home while up (the film may fail and hand over to the screensaver's own), and
        // stays as it was through the fade out, so leaving does not start a player.
        val held = remember { mutableStateOf(carry) }
        if (visible) held.value = carry
        when (val carried = held.value) {
            is SaverCarry.Film -> { FilmCarry(carried.film, now, skips.steps); return@AnimatedVisibility }
            is SaverCarry.Video -> { VideoCarry(carried.film, skips.steps); return@AnimatedVisibility }
            is SaverCarry.Still -> { PhotoSaver(now, skips.steps, carried.wallpaper, carried); return@AnimatedVisibility }
            null -> Unit
        }
        val context = LocalContext.current
        var aerialFailed by remember { mutableStateOf(false) }
        var videosFailed by remember { mutableStateOf(false) }
        var hostFailed by remember { mutableStateOf(false) }
        var embyFailed by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (Wallpapers.screensaver) {
                ScreensaverMode.Aerial -> if (aerialFailed) PhotoSaver(now, skips.steps) else AerialSaver(
                    now, skips.steps, onUnavailable = { aerialFailed = true }, startAt = remember {
                        // A paused wallpaper film still holds the decoder (one 4K decoder, MiTV-MFTR0).
                        LiveFilm.onHome?.letDecoderGo()
                        AerialStart.start(context)
                    },
                )
                ScreensaverMode.Photos -> PhotoSaver(now, skips.steps, remember { Wallpapers.screensaverPicture() })
                ScreensaverMode.System -> ClockSaver(apps, now)
                ScreensaverMode.FlipClock -> FlipClockSaver()
                ScreensaverMode.Webhost -> if (hostFailed) PhotoSaver(now, skips.steps) else WebHostSaver(
                    now, skips.steps, onUnavailable = { hostFailed = true },
                )
                ScreensaverMode.Videos -> if (videosFailed) PhotoSaver(now, skips.steps) else VideoSaver(
                    now, skips.steps, onUnavailable = { videosFailed = true }, only = Wallpapers.screensaverVideo,
                )
                ScreensaverMode.Emby -> if (embyFailed || !Emby.configured()) PhotoSaver(now, skips.steps) else EmbySaver(
                    now, skips, onUnavailable = { embyFailed = true },
                )
            }
        }
    }
}

/**
 * Right on the remote while the screensaver is up: the next film, photo or picture. Left no longer
 * steps (it used to start a film over); every other key — left included — is left to the host
 * (MainActivity on Home, AerialDream as the system screensaver), which wakes the TV. The owner
 * wants one key only, right for the next (2026-11-14).
 *
 * On the Emby screensaver Enter plays the film on screen and a long Enter bans it instead (the
 * owner, 2026-12-15). The film's own Emby item and connection are kept beside the frame
 * ([embyNow]), not read from the shared current item, so another deal cannot change what Enter
 * plays or bans.
 */
class ScreensaverSkips {
    private val flow = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val steps: SharedFlow<Int> get() = flow

    /** The Emby screensaver's film on screen right now; null while that saver is not up. */
    @Volatile
    var embyNow: SaverFilm? = null

    private val handler = Handler(Looper.getMainLooper())
    /** An Enter press the Emby saver took: still down, already became a ban, and where toast goes. */
    private var confirmDown = false
    private var confirmBanned = false
    private var confirmContext: Context? = null

    private val confirmHeld = Runnable {
        val film = embyNow
        val ctx = confirmContext
        if (!confirmDown || film == null || ctx == null) return@Runnable
        confirmBanned = true
        ban(ctx, film)
    }

    /** [SaverKey.NONE]: not ours, the host wakes the TV or steps; [TAKEN]: consumed; [PLAYED]: a film was handed to its app. */
    fun onKey(event: KeyEvent, context: Context): SaverKey {
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (Wallpapers.screensaver == ScreensaverMode.FlipClock) return SaverKey.NONE
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) flow.tryEmit(1)
            return SaverKey.TAKEN
        }
        // Enter plays or bans only on the Emby saver, and only while a film is really on screen
        // (before the first one arrives, or on the photo fallback, it wakes the TV as before).
        if (embyNow == null || !isConfirmKey(event.keyCode)) return SaverKey.NONE
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                confirmDown = true
                confirmBanned = false
                confirmContext = context.applicationContext
                handler.postDelayed(confirmHeld, BAN_HOLD_MS)
            }
            KeyEvent.ACTION_UP -> {
                if (!confirmDown) return SaverKey.NONE
                handler.removeCallbacks(confirmHeld)
                confirmDown = false
                if (confirmBanned) {
                    confirmBanned = false
                    return SaverKey.TAKEN
                }
                val film = embyNow ?: return SaverKey.TAKEN
                return if (play(context, film)) SaverKey.PLAYED else SaverKey.TAKEN
            }
            else -> {
                if (!confirmDown) return SaverKey.NONE
                cancel()
            }
        }
        return SaverKey.TAKEN
    }

    /** Forgets an Enter press under way: the screensaver ended before the key was lifted. */
    fun cancel() {
        handler.removeCallbacks(confirmHeld)
        confirmDown = false
        confirmBanned = false
        confirmContext = null
    }

    private fun play(context: Context, film: SaverFilm): Boolean {
        val ok = Emby.play(context, film.id, film.conn)
        if (!ok) {
            DiagLog.i("emby saver: no player for ${film.id}")
            Toast.makeText(context, R.string.emby_play_unavailable, Toast.LENGTH_SHORT).show()
        }
        return ok
    }

    private fun ban(context: Context, film: SaverFilm) {
        val ok = Emby.addBan(film.name, film.id, "")
        if (ok) {
            Wallpapers.embyChanged(clearPicture = true)
            Toast.makeText(context, R.string.emby_banned, Toast.LENGTH_SHORT).show()
            DiagLog.i("emby saver: banned ${film.id}")
            // Move to the next film at once rather than leaving the banned one up for its turn.
            flow.tryEmit(1)
        } else {
            Toast.makeText(context, R.string.emby_ban_failed, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val BAN_HOLD_MS = 700L
        private fun isConfirmKey(code: Int): Boolean = when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_SELECT -> true
            else -> false
        }
    }
}

/** What a screensaver key did. */
enum class SaverKey { NONE, TAKEN, PLAYED }

/** The film the Emby screensaver shows now: what Enter plays or a long Enter bans. */
class SaverFilm(val id: String, val conn: String, val name: String)

/** What of Home's wallpaper carries on as the screensaver. */
sealed interface SaverCarry {
    /** The aerial wallpaper's film, moving on behind Home. */
    class Film(val film: LiveFilm) : SaverCarry

    /** The owner's video wallpaper, moving on behind Home in its own player. */
    class Video(val film: VideoLiveFilm) : SaverCarry

    /** The wallpaper's picture, drawing in behind Home (HomeBackground) as the photos' first. */
    class Still(val wallpaper: app.orchard.tv.wallpaper.Wallpaper) : SaverCarry {
        /** The photos have moved on over it: Home's picture can stop. */
        var covered by mutableStateOf(false)
    }
}

/**
 * What a wallpaper's picture is, for the screensaver: where it was taken, else its name. The owner's
 * own photos have no name but "My Photo", which says nothing over the photo itself.
 */
fun stillCaption(wp: app.orchard.tv.wallpaper.Wallpaper): String? =
    if (wp.kind == WallpaperKind.Photo) null else wp.caption?.takeIf { it.isNotBlank() } ?: wp.title

/** How long one slow push in (or back out) of a still wallpaper takes. */
private const val DRAW_IN_MS = 60_000

/** Pushes in and back out, slowly, for as long as the screensaver is up; from 0, the picture as Home has it. */
suspend fun drawIn(push: Animatable<Float, *>) {
    while (true) {
        push.animateTo(1f, tween(DRAW_IN_MS, easing = LinearEasing))
        push.animateTo(0f, tween(DRAW_IN_MS, easing = LinearEasing))
    }
}

/** [image] over the whole screen, [push] (0 to 1) of the way into its slow draw-in: larger by 8%, drifting right. */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDrawingIn(image: ImageBitmap, push: Float, alpha: Float = 1f) {
    val s = 1f + 0.08f * push
    // Scaled and moved by the canvas, in fractions of a pixel: placed on whole pixels, the picture
    // stood still and jumped a pixel every few frames, its edges at different times (it draws in
    // only 2-3 px a second), and read as a shake (Xiaomi MiTV-MFTR0).
    val drift = 24.dp.toPx() * push
    withTransform({
        translate(left = drift)
        scale(s, s, center)
    }) {
        drawImage(
            image,
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            alpha = alpha,
            filterQuality = FilterQuality.Low,
        )
    }
}

/**
 * Whether Home's screensaver carries the wallpaper's own player on rather than starting one of its
 * own: aerials over the aerial wallpaper in its format (not Dolby Vision chosen by hand, which the
 * wallpaper does not play), or the owner's videos over their video wallpaper. Then neither a new
 * player in Home nor the system's dream (a new window, TCL MT5879) comes between them.
 */
fun saverCarriesWallpaper(context: android.content.Context): Boolean = when {
    Wallpapers.selectedId == Wallpapers.LIVE -> Wallpapers.screensaver == ScreensaverMode.Aerial && AerialFormats.screensaverCarriesWallpaper(context)
    Wallpapers.isVideo() -> Wallpapers.screensaver == ScreensaverMode.Videos
    else -> false
}

/** Where a screensaver of aerials starts when it cannot carry Home's player on (AerialDream). */
object AerialStart {
    /**
     * Where a screensaver of aerials starts: the film and moment the aerial wallpaper or the last
     * screensaver left (one spot for both, whatever the wallpaper, so the two are always the same
     * film). It rolls forward only when the wallpaper or screensaver is left, not by the day.
     */
    fun start(context: android.content.Context): Pair<String, Long>? {
        // The held film rolls forward only when the wallpaper or screensaver is left (AerialSet.advance),
        // not by the day: the same one stays until then (owner, 2026-11-13).
        return LiveFilm.onHome?.spot() ?: Wallpapers.liveSpot()
    }

    /**
     * A few seconds before Home's screensaver: where it is to start in another format than the
     * wallpaper's (Dolby Vision chosen), that start is fetched to disk, at the moment the wallpaper's
     * film will be at [leadMs] on (AerialStream.prepareStart). The screensaver then starts there.
     */
    suspend fun prepareAhead(context: android.content.Context, leadMs: Long) {
        if (Wallpapers.screensaver != ScreensaverMode.Aerial || AerialFormats.screensaverCarriesWallpaper(context)) return
        val quality = AerialFormats.forScreensaver(context, overWallpaper = true).let { q ->
            aerialQualityCap?.takeIf { it.ordinal < q.ordinal } ?: q
        }
        val live = LiveFilm.onHome
        // The held film, from where Home left it (it rolls forward only on leaving, not by the day).
        val (id, at) = live?.spot()?.let { (id, at) -> id to at + if (live.moving) leadMs else 0L }
            ?: Wallpapers.liveSpot() ?: return
        val film = Aerials.all(context).firstOrNull { it.id == id } ?: return
        AerialStream.prepareStart(context, film, quality, aerialsOverHttp, at)
        // And the frame it starts on, as Home's picture to come back on (issue #1238).
        if (Wallpapers.selectedId == Wallpapers.LIVE) SaverFrames.prepareAhead(context, id, at)
    }

    /** A screensaver of aerials of its own is up (Home's or the dream): it moves the wallpaper's spot on. */
    @Volatile
    var running = false
}

/**
 * The aerial wallpaper's film carried on as the screensaver, one shot from Home: the same player,
 * in the wallpaper's own format, through to the films after it. Not with Dolby Vision chosen by hand
 * (AerialFormats.screensaverCarriesWallpaper): these TVs have one 4K decoder, and the switch showed
 * black for 1–3.5 s (Xiaomi MiTV-MFTR0), which only an owner who asked for Dolby Vision should get.
 */
@Composable
private fun FilmCarry(film: LiveFilm, now: LocalDateTime, steps: SharedFlow<Int>) {
    var caption by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(film.film) {
        while (true) {
            caption = film.film?.captionAt((film.positionMs / 1000).toInt())
            delay(1000)
        }
    }
    val context = LocalContext.current
    LaunchedEffect(steps) { steps.collect { film.skip(context, it) } }
    Labels(caption, now, showTime = false, shade = false)
}

/**
 * The owner's video wallpaper carried on as the screensaver: no player, no surface and no black
 * box of ours — the film simply keeps moving on Home's own surface, and Home fades its tiles out
 * around it. Only right reaches here, rolling the held video on inside that same player, so Home
 * comes back on the film now showing (owner, 2026-11-14).
 */
@Composable
private fun VideoCarry(film: VideoLiveFilm, steps: SharedFlow<Int>) {
    LaunchedEffect(steps) { steps.collect { film.skip(it) } }
}

/** Where the labels' shade ends at the top and starts at the bottom, of the screen's height. */
private const val SHADE_TOP = 0.18f
private const val SHADE_BOTTOM = 0.7f

/**
 * The labels' shade, baked small and stretched: as two full-screen gradients drawn each frame it
 * was the costliest thing on the screen over a playing film (see Images.homeShade).
 */
private val labelShadeImage by lazy { labelShade() }

private fun labelShade(): ImageBitmap {
    val h = 128f
    val out = android.graphics.Bitmap.createBitmap(4, h.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(out)
    fun black(a: Float) = android.graphics.Color.argb((a * 255).roundToInt(), 0, 0, 0)
    c.drawRect(0f, 0f, 4f, h, android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(0f, h * SHADE_BOTTOM, 0f, h, 0, black(0.45f), android.graphics.Shader.TileMode.CLAMP)
    })
    c.drawRect(0f, 0f, 4f, h, android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(0f, 0f, 0f, h * SHADE_TOP, black(0.3f), 0, android.graphics.Shader.TileMode.CLAMP)
    })
    return out.asImageBitmap()
}

/** Place name bottom-left, time top-right: how tvOS labels its screensaver. Each can be turned off in Personalize. */
@Composable
internal fun Labels(
    caption: String?,
    now: LocalDateTime,
    showTime: Boolean = true,
    /** A shade under the labels: over photos. The aerial films are left as they are, as on Home. */
    shade: Boolean = true,
    /** Overrides Personalize's clock side for one caller; null follows the setting. Emby's saver pins it right. */
    clockRight: Boolean? = null,
    /** Whether a bottom-left caption is actually up, for the shade: the place name, or the Emby film details. */
    captionShown: Boolean = caption != null && AerialSettings.screensaverCaption,
) {
    // Fades in where Home's own clock has moved to, as the photos cover it.
    val time by animateFloatAsState(if (showTime) 1f else 0f, tween(2000), label = "time")
    Box(Modifier.fillMaxSize()) {
        // Both words turned off in Personalize: nothing to read, so no shade either.
        if (shade && (AerialSettings.screensaverClock || captionShown)) Canvas(Modifier.fillMaxSize().diagLayer("shade")) {
            val shade = labelShadeImage
            // Just enough shade under the text to read it over bright sky or snow. Only its two
            // bands: the clear middle would cost the GPU as much to fill (Lite's SaverView.Shade).
            val w = size.width.roundToInt()
            val h = size.height.roundToInt()
            val top = (h * SHADE_TOP).roundToInt()
            val bottom = (h * SHADE_BOTTOM).roundToInt()
            val sh = shade.height
            drawImage(shade, srcSize = IntSize(shade.width, (sh * SHADE_TOP).roundToInt()), dstSize = IntSize(w, top), filterQuality = FilterQuality.Low)
            drawImage(
                shade, srcOffset = IntOffset(0, (sh * SHADE_BOTTOM).roundToInt()), srcSize = IntSize(shade.width, sh - (sh * SHADE_BOTTOM).roundToInt()),
                dstOffset = IntOffset(0, bottom), dstSize = IntSize(w, h - bottom), filterQuality = FilterQuality.Low,
            )
        }
        val drift = saverDrift(now)
        if (time > 0f && AerialSettings.screensaverClock) BasicText(
            timeText(now),
            style = SaverClockStyle,
            modifier = Modifier
                .align(if (clockRight ?: AerialSettings.clockRight) Alignment.TopEnd else Alignment.TopStart)
                .padding(top = SaverClockTop, start = SaverClockSide, end = SaverClockSide)
                .graphicsLayer {
                    alpha = time
                    translationX = drift.x.toPx()
                    translationY = drift.y.toPx()
                },
        )
        // Turned off in Personalize: the place name goes at once, mid-film too.
        if (AerialSettings.screensaverCaption) AnimatedContent(
            targetState = caption.orEmpty(),
            // One after the other: two names fading across each other in the same place smeared.
            transitionSpec = { fadeIn(tween(600, delayMillis = 400, easing = Motion.EaseOut)) togetherWith fadeOut(tween(400, easing = Motion.EaseOut)) },
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 44.dp)
                .graphicsLayer { translationX = drift.x.toPx(); translationY = -drift.y.toPx() },
            label = "caption",
        ) { text ->
            BasicText(
                text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = Type.Title.copy(color = Color.White.copy(alpha = 0.92f)),
                modifier = Modifier.widthIn(max = 620.dp),
            )
        }
    }
}

/**
 * The screensaver's time, top left or right as Home's clock is (Personalize): Home's clock moves
 * here when the screensaver carries on its film, and from the left it crossed the whole screen to
 * the right, a long slide for a moment that should be quiet (issue #357).
 */
/**
 * How far the screensaver's words have wandered from their place: a little, somewhere new every
 * two minutes and eased over seconds, so nothing sits on the same pixels all night (OLED panels,
 * issue #416). Too little to read as movement; the clock screensaver moves its clock by itself.
 */
@Composable
internal fun saverDrift(now: LocalDateTime): DpOffset {
    val slot = now.toLocalDate().toEpochDay() * 720 + (now.hour * 60 + now.minute) / 2
    val rnd = remember(slot) { Random(slot) }
    val target = remember(slot) { DpOffset(SaverDriftX * (rnd.nextFloat() * 2 - 1), SaverDriftY * (rnd.nextFloat() * 2 - 1)) }
    val x by animateDpAsState(target.x, tween(6000, easing = Motion.EaseInOut), label = "drift-x")
    val y by animateDpAsState(target.y, tween(6000, easing = Motion.EaseInOut), label = "drift-y")
    return DpOffset(x, y)
}

private val SaverDriftX = 24.dp
private val SaverDriftY = 14.dp

// The same style as the small clock, which grows into it, so the hand-off does not jump.
internal val SaverClockStyle = Type.SmallClock.copy(fontSize = Type.LargeTitle.fontSize * 1.3f, color = Color.White.copy(alpha = 0.92f))
internal val SaverClockTop = 40.dp
internal val SaverClockSide = 56.dp

/**
 * Before Android 7.0 network_security_config is ignored, so Apple Root CA is never trusted and
 * HTTPS to Apple's video host always fails, but only after the player has retried for about half a
 * minute (34 s on TCL 75S365C). Those versions start on HTTP. From 7.0 on this is set for the rest of
 * the process once a film fails over HTTPS.
 */
private var aerialsOverHttp by mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.N)

/** Whether [error] comes from TLS: a handshake or a certificate the TV would not accept. */
internal fun tlsFailure(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(8).any {
        it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException
    }

/**
 * The quality a decoder gave up on, for the rest of the process: the screensaver then starts one
 * step lower. A TV can list a decoder it cannot drive at that size or profile.
 */
private var aerialQualityCap: AerialQuality? = null

/**
 * [startAt]: the aerial wallpaper's film and moment to begin with, played in the wallpaper's format
 * so it goes on as the wallpaper looked, or in Dolby Vision where chosen (AerialFormats.forScreensaver).
 * Over the aerial wallpaper, the film and moment it is at are the wallpaper's to go on from
 * (Wallpapers.leaveLiveFilm): wallpaper and screensaver are one film in either format (owner,
 * 2026-10-29; until then the Dolby Vision screensaver began on any film whose start was on disk,
 * and Home came back on yet another).
 */
@Composable
private fun AerialSaver(
    now: LocalDateTime,
    steps: SharedFlow<Int>,
    onUnavailable: () -> Unit,
    startAt: Pair<String, Long>? = null,
) {
    val context = LocalContext.current
    var quality by remember {
        val wanted = AerialFormats.forScreensaver(context, overWallpaper = startAt != null)
        mutableStateOf(aerialQualityCap?.takeIf { it.ordinal < wanted.ordinal } ?: wanted)
    }
    // Where it is goes to the one spot the aerial wallpaper and the next screensaver go on from
    // (Wallpapers.leaveLiveFilm), whatever the wallpaper is now: switched to the aerial one later,
    // it begins on this film.
    val overLive = remember { Wallpapers.selectedId == Wallpapers.LIVE }
    fun leave(film: String, atMs: Long, persist: Boolean) = Wallpapers.leaveLiveFilm(film, atMs, persist)
    // The moment fetched ahead (AerialStart.prepareAhead), where it is the wallpaper's within a few
    // seconds: it plays from disk.
    @Suppress("NAME_SHADOWING")
    val startAt = remember {
        startAt?.let { (id, at) ->
            AerialStream.prepared?.takeIf { it.film == id && it.quality == quality && kotlin.math.abs(it.atMs - at) < PREPARED_SLACK_MS }
                ?.let { DiagLog.i("screensaver starts at the moment fetched ahead (${it.atMs - at} ms off)"); id to it.atMs }
                ?: (id to at)
        }
    }
    // The one film kept (AerialSet), from the wallpaper's: the wallpaper plays the same one.
    val films = remember { mutableStateListOf<Aerial>().apply { addAll(AerialSet.playlist(context, startAt?.first)) } }
    val firstAtMs = remember { startAt?.takeIf { (id, _) -> films.first().id == id }?.second ?: 0L }
    // Its decoder starts on the film's own surface, not ExoPlayer's placeholder (AerialStream.player).
    val player = remember { AerialStream.player(context, quality, decodeOnScreen = true) }
    VideoSpeed(player)
    var index by remember { mutableIntStateOf(0) }
    var failures by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var caption by remember { mutableStateOf<String?>(null) }
    // Bumped whenever a film is (re)started, so the stall check below starts over.
    var attempt by remember { mutableIntStateOf(0) }
    var shownAny by remember { mutableStateOf(false) }
    var retried by remember { mutableStateOf(false) }
    val handler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val film = films[index.mod(films.size)]

    // Black veil that lifts once the film is actually moving, and drops when the viewer skips.
    // Quickly in Dolby Vision: the TV has gone black already as it changed mode, and 1.5 s more of
    // black on top read as the screensaver being slow to start (owner, 2026-10-29).
    val liftMs = if (quality == AerialQuality.DolbyVision) DV_LIFT_MS else 1500
    val veil by animateFloatAsState(if (playing) 0f else 1f, tween(if (playing) liftMs else 400), label = "veil")

    fun load(at: Int, fromMs: Long = 0L) {
        player.setMediaItems(films.map { AerialStream.mediaItem(it, quality, aerialsOverHttp) }, at, fromMs)
        player.prepare()
        player.playWhenReady = true
    }

    /** After a film that would not play: with only one film kept, start it once more. */
    fun next() {
        playing = false
        if (films.size <= 1) load(0) else {
            player.seekToNextMediaItem()
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
    }

    /** Right replaces the kept film with a new one (AerialSet.addNew); left is no longer a step. */
    fun skip(step: Int) {
        if (step <= 0) return
        val new = AerialSet.addNew(context)
        // The running list must not grow with every skip: one film only, looped. Otherwise a few
        // right presses brought the old films back into the rotation.
        films.clear()
        films.add(new)
        index = 0
        playing = false
        load(0)
    }

    DisposableEffect(player) {
        val opened = SystemClock.elapsedRealtime()
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (!playing) {
                    DiagLog.i("first frame of ${player.currentMediaItem?.mediaId} after ${SystemClock.elapsedRealtime() - opened} ms")
                    SystemScreensaver.dreamFirstFrame()?.let { MainActivity.dreamShowedAfter(context, it) }
                }
                playing = true
                shownAny = true
                failures = 0
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) DiagLog.i("${mediaItem?.mediaId} starts over (kept film)")
                index = player.currentMediaItemIndex
                attempt++
                // A film that simply ended hands over to the next one, already loaded, without a gap.
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) playing = false
            }

            override fun onPlayerError(error: PlaybackException) {
                DiagLog.i("aerial film failed (${error.errorCodeName}): ${player.currentMediaItem?.localConfiguration?.uri}")
                playing = false
                // Before anything has shown, the decoder may still be held by Home's wallpaper film,
                // which is let go as Home goes behind the dream (TCL MT5879): once more at this
                // quality, a moment later, before going lower for good.
                if (!shownAny && !retried && error.errorCode in DECODER_ERRORS) {
                    retried = true
                    DiagLog.i("trying ${quality.key} again in $RETRY_MS ms")
                    handler.postDelayed({ load(player.currentMediaItemIndex, if (player.currentMediaItemIndex == 0) firstAtMs else 0L) }, RETRY_MS)
                    attempt++
                    return
                }
                // The decoder could not play this quality: the same film one step lower.
                if (quality != AerialQuality.Hd && error.errorCode in DECODER_ERRORS) {
                    aerialQualityCap = AerialFormats.lower(quality)
                    quality = AerialFormats.lower(quality)
                    load(player.currentMediaItemIndex)
                    attempt++
                    return
                }
                // Apple's video host chains to Apple Root CA, which Android does not ship. From 7.0 on
                // network_security_config trusts it for this host; 5.0 and 6.0 ignore that file and
                // start on HTTP. Only a TLS failure there justifies trying plain HTTP: any other
                // error once switched the process to HTTP for good, and Apple answers HTTP with a
                // 302 to HTTPS the player does not follow, leaving the screensaver on a still
                // (upstream #2003). A bad HTTP status sends it back to HTTPS — only on 7.0+, where
                // HTTPS can actually work; older versions stay on HTTP as before.
                if (!aerialsOverHttp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && tlsFailure(error)) {
                    aerialsOverHttp = true
                    DiagLog.i("aerials over HTTP after ${error.errorCodeName}")
                    load(player.currentMediaItemIndex)
                } else if (aerialsOverHttp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                    aerialsOverHttp = false
                    DiagLog.i("aerials back over HTTPS after ${error.errorCodeName}")
                    load(player.currentMediaItemIndex)
                } else {
                    failures++
                    next()
                }
                attempt++
            }
        }
        player.addListener(listener)
        load(0, firstAtMs)
        AerialStart.running = true
        onDispose {
            AerialStart.running = false
            if (shownAny) player.currentMediaItem?.mediaId?.let { leave(it, player.currentPosition, persist = true) }
            // Left the aerial screensaver: the next film is warmed and becomes the held one, so the
            // wallpaper — or the next screensaver — shows it without waiting on the network.
            AerialSet.advance(context)
            handler.removeCallbacksAndMessages(null)
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(index) {
        caption = null
        var ticks = 0
        while (true) {
            delay(1000)
            if (!playing) continue
            caption = film.captionAt((player.currentPosition / 1000).toInt())
            // Every second in memory, so Home comes back on this moment; to prefs now and then, for
            // a process that ends under the screensaver.
            leave(film.id, player.currentPosition, persist = ticks++ % 30 == 0)
        }
    }
    LaunchedEffect(steps) { steps.collect { skip(it) } }
    // A film the CDN serves slowly is passed over rather than waited for.
    LaunchedEffect(attempt, playing) {
        if (playing) return@LaunchedEffect
        delay(STALL_MS)
        DiagLog.i("no picture from ${player.currentMediaItem?.mediaId} after $STALL_MS ms; next film")
        failures++
        // Nothing has played at all this time: Apple's CDN is out of reach. Hand over to the photo
        // screensaver after two films rather than three, so the screen is not black for long
        // (Sony A8G and X90J, TCL 65S515D, issue #20).
        if (!shownAny && failures >= 2) onUnavailable() else next()
    }
    LaunchedEffect(failures) {
        if (failures >= 3) onUnavailable()
    }
    // While a film plays, get the next screensaver's first film ready on disk.
    // And the index of this film in the wallpaper's format, where that is another: Home goes on
    // from this moment with one request to Apple.
    LaunchedEffect(playing, index) {
        val home = AerialFormats.forWallpaper(context)
        if (playing && overLive && home != quality) AerialStream.prepareSeek(context, film, home, aerialsOverHttp)
    }

    // A picture wallpaper is not carried into the aerial screensaver: the two cannot blend (another
    // plane, Dolby Vision or HDR on the film), and holding the picture until the film moved kept
    // Home's wallpaper on screen for seconds (Xiaomi MiTV-MFTR0, 1.61 to 1.63).
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            FilmSlot(ctx).also {
                it.surface.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = DiagLog.i("film surface created")
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = DiagLog.i("film surface destroyed")
                })
                player.setVideoSurfaceView(it.surface)
            }
        },
        onRelease = { player.clearVideoSurfaceView(it.surface) },
    )
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(Color.Black))
    Labels(if (playing) caption ?: film.captionAt(((if (index == 0) firstAtMs else 0L) / 1000).toInt()) else null, now, shade = false)
}

/** How quickly the black lifts off a Dolby Vision film once it moves. */
private const val DV_LIFT_MS = 400

/** How far from the wallpaper's moment a start fetched ahead may be and still be used. */
private const val PREPARED_SLACK_MS = 6_000L

/** How long before a film whose decoder would not open is tried once more at the same quality. */
private const val RETRY_MS = 1_500L

/** How long a film may take to show its first frame before the next one is tried. */
private const val STALL_MS = 8_000L

private val DECODER_ERRORS = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED

/**
 * The owner's image host as a screensaver (Personalize → My Image Host): one picture at a time, a
 * new one fetched every twenty seconds — the host answers each request with a different picture.
 * Left and right ask for the next one at once. A fetch that fails keeps the picture on screen and
 * tries again, so a host that went away leaves a still rather than a black screen.
 */
@Composable
private fun WebHostSaver(now: LocalDateTime, steps: SharedFlow<Int>, onUnavailable: () -> Unit) {
    val host = remember { Wallpapers.webHostUrl().removePrefix("http://").removePrefix("https://").trimEnd('/') }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var failures by remember { mutableIntStateOf(0) }
    LaunchedEffect(round) {
        val next = withContext(Dispatchers.IO) { fetchHostPicture(Wallpapers.nextWebHostSaverUrl()) }
        if (next != null) {
            picture = next
            failures = 0
        } else {
            failures++
            DiagLog.i("image host screensaver: nothing from $host ($failures)")
            // A host that is off or on another network: the photos, rather than a black screen.
            if (failures >= 3) onUnavailable()
        }
        delay(HOST_SLIDE_MS)
        round++
    }
    LaunchedEffect(steps) { steps.collect { round++ } }
    Dissolve(targetState = picture, durationMs = 1600, easing = LinearEasing, label = "webhost") { current ->
        if (current != null) Canvas(Modifier.fillMaxSize()) {
            drawImage(
                current,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
    // The host's address stays off the screen: the label shows the time only.
    Labels(null, now)
}

/** How long one picture from the image host stays up before the next is asked for. */
private const val HOST_SLIDE_MS = 20_000L

/** One picture from [url], decoded to the screen's size; null when the host does not answer. */
private fun fetchHostPicture(url: String): ImageBitmap? = runCatching {
    val c = URL(url).openConnection() as HttpURLConnection
    c.connectTimeout = 5_000
    c.readTimeout = 20_000
    c.instanceFollowRedirects = true
    try {
        check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
        val bytes = c.inputStream.use { it.readBytes() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= Wallpapers.screenW && bounds.outHeight / (sample * 2) >= Wallpapers.screenH) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        Images.cover(bitmap, Wallpapers.screenW, Wallpapers.screenH).asImageBitmap()
    } finally {
        c.disconnect()
    }
}.getOrNull()

/** How long one film from the media library stays up before the next is dealt (the owner, 2026-12-14). */
private const val EMBY_SLIDE_MS = 30_000L

/** One dealt film's picture and its details, kept together so the caption never lags the picture. */
private data class EmbyFrame(
    val image: ImageBitmap, val info: Emby.FilmInfo?, val logo: ImageBitmap?,
    /** The film's own Emby item and connection: Enter plays this film, a long Enter bans it. */
    val id: String, val conn: String, val name: String,
)

/**
 * The Emby media library as a screensaver: a film every thirty seconds, then the next. Each turn
 * deals a film, downloads it off the drawing path and reads its details beside it; the picture
 * pushes the old one off to the left (the owner, 2026-12-14). Right on the remote asks for the next
 * film at once. The name and details sit under the clock, and both words can be switched off in
 * Personalize. A library that cannot be reached falls back to the photos, as the other online
 * screensavers do.
 */
@Composable
private fun EmbySaver(now: LocalDateTime, skips: ScreensaverSkips, onUnavailable: () -> Unit) {
    val steps = skips.steps
    var frame by remember { mutableStateOf<EmbyFrame?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var failures by remember { mutableIntStateOf(0) }
    // Keep the last few films out of the draw so a skip does not show the one just left. Emby's
    // own pool already avoids the film currently dealt, this adds a short memory on top.
    val recent = remember { ArrayDeque<String>() }

    LaunchedEffect(round) {
        val next = withContext(Dispatchers.IO) {
            val pool = Emby.drawPicks(12)
            val cur = Emby.currentItem()
            val pick = pool.firstOrNull { it.id != cur && it.id !in recent }
                ?: pool.firstOrNull { it.id != cur }
                ?: pool.firstOrNull()
                ?: return@withContext null
            if (!Emby.stage(pick)) return@withContext null
            val bmp = Emby.picture(Wallpapers.screenW, Wallpapers.screenH)
                ?: return@withContext null
            val logo = if (Emby.nameMode() == "logo") Emby.logo(640, 320)?.asImageBitmap() else null
            val info = Emby.info()
            EmbyFrame(
                bmp.asImageBitmap(), info, logo,
                pick.id, pick.conn, info?.name?.takeIf { it.isNotBlank() } ?: pick.name,
            )
        }
        if (next != null) {
            val id = Emby.currentItem()
            if (id.isNotBlank()) {
                recent.addLast(id)
                while (recent.size > 6) recent.removeFirst()
            }
            frame = next
            failures = 0
        } else {
            failures++
            DiagLog.i("emby screensaver: no film ($failures)")
            if (failures >= 3) onUnavailable()
        }
        delay(EMBY_SLIDE_MS)
        round++
    }
    LaunchedEffect(steps) { steps.collect { round++ } }

    AnimatedContent(
        targetState = frame,
        transitionSpec = {
            (
                slideInHorizontally(
                    initialOffsetX = { width -> width },
                    animationSpec = tween(900, easing = Motion.EaseOut),
                ) togetherWith slideOutHorizontally(
                    targetOffsetX = { width -> -width },
                    animationSpec = tween(900, easing = Motion.EaseOut),
                )
            ).using(null)
        },
        modifier = Modifier.fillMaxSize(),
        label = "emby-saver",
    ) { current ->
        if (current != null) Canvas(Modifier.fillMaxSize()) {
            drawImage(
                current.image,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
    }
    // The clock is pinned top-right for this screensaver (the owner, 2026-12-14); the film's name
    // and details are drawn together low left below. Labels lays the shade under the text bands.
    Labels(null, now, clockRight = true, captionShown = AerialSettings.screensaverEmbyInfo)
    val shown = frame
    if (AerialSettings.screensaverEmbyInfo && shown?.info != null) EmbySaverDetails(shown.info, shown.logo)
    // Enter plays the film on screen and a long Enter bans it; the host reads the target here.
    val onScreen = shown?.let { SaverFilm(it.id, it.conn, it.name) }
    SideEffect { skips.embyNow = onScreen }
    DisposableEffect(Unit) { onDispose { skips.embyNow = null } }
}

/**
 * The current film's name and details, low left over the picture — the screensaver's reading block.
 * Its own "film details" switch (AerialSettings.screensaverEmbyInfo) turns it on or off; the
 * "place" switch is for the aerial/photo screensavers' location line and does not touch it.
 */
@Composable
private fun EmbySaverDetails(info: Emby.FilmInfo, logo: ImageBitmap?) {
    // Same logo/title, tags, chips and justified synopsis as the Emby wallpaper's ShelfEmbySpot /
    // ShelfFilmInfo so the screensaver reads as the same film card, just low left and without the
    // interactive buttons.
    // The synopsis line height is the unit for the block's drop: the whole card sits two of these
    // lines lower than the wallpaper's, and the last synopsis line ellipsises at 80% (the owner,
    // 2026-12-14).
    val synopsisLineHeight = 14.sp
    val synopsisStyle = Type.Caption.copy(color = Palette.Label, lineHeight = synopsisLineHeight)
    val drop = with(LocalDensity.current) { (synopsisLineHeight * 2).toDp() }
    val tags = buildList {
        if (info.rating.isNotBlank()) add("★ ${info.rating}")
        if (info.year.isNotBlank()) add(info.year)
        addAll(countryChips(info.country))
        if (info.minutes > 0) add(runtimeLabel(info.minutes))
        addAll(genreChips(info.genres))
    }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = 56.dp, bottom = 44.dp)
                .offset(y = drop)
                .widthIn(max = 760.dp),
        ) {
            if (logo != null) {
                // The wallpaper's logo slot, shrunk 30% for the screensaver: at most 224 wide,
                // 84 tall, keeping the artwork's own aspect ratio.
                val logoWidth = 320.dp * 0.7f
                val logoHeight = minOf(120.dp * 0.7f, logoWidth * logo.height.toFloat() / logo.width)
                ShelfLogo(
                    logo,
                    Modifier.padding(bottom = 8.dp).width(logoWidth).height(logoHeight),
                )
            } else if (info.name.isNotBlank()) BasicText(
                info.name,
                style = Type.Title.copy(
                    color = Palette.Label,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.W900,
                    shadow = Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, 2f), blurRadius = 12f),
                ),
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
            if (tags.isNotEmpty()) TagChips(tags, false, Modifier.padding(top = 6.dp))
            if (info.overview.isNotBlank()) Box(Modifier.heightIn(max = 90.dp)) {
                OverviewText(
                    info.overview,
                    synopsisStyle,
                    maxLines = 2,
                    alignEnd = false,
                    lastLineFraction = 0.8f,
                )
            }
        }
    }
}

@Composable
private fun PhotoSaver(
    now: LocalDateTime,
    steps: SharedFlow<Int>,
    /** The wallpaper's picture, shown first. */
    first: app.orchard.tv.wallpaper.Wallpaper? = null,
    /** Home already shows [first], drawing in: the photos take over from the second. */
    carried: SaverCarry.Still? = null,
) {
    val reduced = LocalReducedMotion.current
    val pool = remember(Wallpapers.items) {
        // The owner's own photos when there are any, else the daily ones (issue #27) — pictures
        // only, never one of the cards that stand for a choice (Wallpapers.photoPictures).
        val rest = Wallpapers.photoPictures().shuffled()
        if (first == null) rest else listOf(first) + rest.filter { it.id != first.id }
    }
    var slide by remember { mutableIntStateOf(0) }
    var image by remember { mutableStateOf<Pair<Int, ImageBitmap>?>(null) }
    var missed by remember { mutableIntStateOf(0) }

    LaunchedEffect(pool) {
        DiagLog.i("photo screensaver: ${pool.size} pictures, first ${pool.firstOrNull()?.id}")
    }

    // Restarts on every slide, so a step from the remote also restarts the 18 s wait.
    LaunchedEffect(pool, slide) {
        if (pool.isEmpty()) return@LaunchedEffect
        // A slide from the daily ring counts as one of its uses (owner, 2026-11-13).
        Wallpapers.noteSaverPhoto()
        if (carried == null || slide != 0) {
            val wp = pool[slide.mod(pool.size)]
            val bmp = withContext(Dispatchers.Default) { Wallpapers.picture(wp, Wallpapers.screenW, Wallpapers.screenH)?.asImageBitmap() }
            // A picture that will not decode does not hold the screen black for its whole turn:
            // the next one comes at once (a round of them, at most).
            if (bmp == null && missed < pool.size) {
                missed++
                slide++
                return@LaunchedEffect
            }
            if (bmp != null) image = slide to bmp
        }
        delay(18_000)
        slide++
    }
    // Once a photo has crossfaded in over Home's picture, Home can stop drawing it.
    LaunchedEffect(image != null) {
        if (carried != null && image != null) {
            delay(2_100)
            carried.covered = true
        }
    }
    LaunchedEffect(steps) {
        steps.collect { slide += it }
    }

    // Each photo fades in over the last, which stays whole beneath it (no dip to black mid-way).
    Dissolve(targetState = image, durationMs = 2000, easing = LinearEasing, label = "photo") { current ->
        if (current != null) {
            // Ken Burns: a slow push in, alternating direction slide to slide.
            val push = remember { Animatable(0f) }
            LaunchedEffect(Unit) { if (!reduced) push.animateTo(1f, tween(20_000, easing = LinearEasing)) }
            val dir = if (current.first.mod(2) == 0) 1f else -1f
            Canvas(
                Modifier.fillMaxSize().graphicsLayer {
                    val s = 1.04f + 0.08f * push.value
                    scaleX = s; scaleY = s
                    translationX = dir * (push.value - 0.5f) * 40.dp.toPx()
                },
            ) {
                drawImage(current.second, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium)
            }
        }
    }
    val wp = pool.getOrNull((image?.first ?: 0).mod(pool.size.coerceAtLeast(1)))
    Labels(wp?.let(::stillCaption), now, showTime = carried == null || image != null)
}

/** A large clock that moves once a minute over the wallpaper or the apps' light. */
@Composable
private fun ClockSaver(apps: List<AppEntry>, now: LocalDateTime) {
    val minute = now.withSecond(0).withNano(0)
    val scene = remember(minute, apps.size, Wallpapers.backdrop) {
        val rnd = Random(minute.hashCode())
        Scene(
            light = Wallpapers.backdrop ?: apps.takeIf { it.isNotEmpty() }?.get(rnd.nextInt(apps.size))?.art?.backdrop,
            x = rnd.nextFloat(),
            y = rnd.nextFloat(),
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        // The light apart from the clock: with a wallpaper it is the same picture every minute, and
        // crossfaded against itself it dimmed for two seconds each time the clock moved. Opaque
        // (black under it), so a new one can fade in over the old.
        Dissolve(targetState = scene.light, durationMs = 2400, easing = Motion.EaseInOut, modifier = Modifier.fillMaxSize(), label = "clock-light") { light ->
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Color.Black)
                if (light != null) {
                    drawImage(light, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Low, alpha = 0.75f)
                }
            }
        }
        Crossfade(targetState = scene, animationSpec = tween(2400, easing = Motion.EaseInOut), label = "clock-scene") { s ->
            Box(Modifier.fillMaxSize()) {
                Column(
                    Modifier.offset(
                        x = 64.dp + (w - 64.dp * 2 - 420.dp) * s.x,
                        y = 56.dp + (h - 56.dp * 2 - 170.dp) * s.y,
                    ),
                ) { ShelfClock(now = now) }
            }
        }
    }
}

private data class Scene(val light: ImageBitmap?, val x: Float, val y: Float)
