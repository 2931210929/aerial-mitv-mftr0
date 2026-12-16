package app.orchard.tv.ui.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.text.format.DateFormat
import android.widget.Toast
import android.graphics.PorterDuff
import android.graphics.Matrix
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import app.orchard.tv.ui.components.smoothBorder
import app.orchard.tv.ui.components.smoothBackground
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.TextUnit
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.orchard.tv.R
import app.orchard.tv.settings.AerialSettings
import app.orchard.tv.settings.ClockHours
import app.orchard.tv.wallpaper.Emby
import app.orchard.tv.wallpaper.Images
import app.orchard.tv.system.NetKind
import app.orchard.tv.system.NetworkStatus
import app.orchard.tv.ui.components.Pressable
import app.orchard.tv.ui.components.frozen
import app.orchard.tv.ui.components.PanelGlassTint
import app.orchard.tv.ui.components.glassEdge
import app.orchard.tv.ui.components.rememberFrostSwap
import app.orchard.tv.ui.components.smoothMask
import app.orchard.tv.ui.theme.Glyph
import app.orchard.tv.ui.theme.GlyphIcon
import app.orchard.tv.ui.theme.LocalReducedMotion
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.wallpaper.Wallpapers
import app.orchard.tv.ui.theme.Palette
import app.orchard.tv.ui.theme.Type
import app.orchard.tv.ui.components.diagLayer
import app.orchard.tv.weather.Weather
import app.orchard.tv.weather.WeatherKind
import app.orchard.tv.weather.WeatherNow
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Tick on the minute and refresh immediately after waking or a system clock correction. */
@Composable
fun rememberNow(): State<LocalDateTime> {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now = remember { mutableStateOf(LocalDateTime.now()) }
    DisposableEffect(context, lifecycle) {
        fun refresh() { now.value = LocalDateTime.now() }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        var registered = false
        fun stop() {
            if (registered) {
                context.unregisterReceiver(receiver)
                registered = false
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                    registered = true
                    refresh()
                }
                Lifecycle.Event.ON_RESUME -> refresh()
                Lifecycle.Event.ON_STOP -> stop()
                else -> Unit
            }
        }
        // A minute-long coroutine delay survives standby with its old value on Hisense VIDAA.
        // Adding the observer also dispatches ON_START/ON_RESUME if already in the foreground.
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }
    return now
}

/**
 * The time, 24- or 12-hour as chosen in Personalize ([ClockHours]). 12-hour time has no AM/PM, as on
 * tvOS and the iPhone's lock screen: the screensaver's clock takes over from Home's, and the two
 * must read the same.
 */
@Composable
fun timeText(now: LocalDateTime): String {
    val twelve = twelveHour(LocalContext.current, AerialSettings.clockHours)
    return now.format(DateTimeFormatter.ofPattern(if (twelve) "h:mm" else "H:mm"))
}

/** Whether to show 12-hour time: as chosen, or as the TV is set (24-hour where it says nothing). */
fun twelveHour(context: Context, hours: ClockHours): Boolean = when (hours) {
    ClockHours.H24 -> false
    ClockHours.H12 -> true
    ClockHours.System -> runCatching { android.provider.Settings.System.getString(context.contentResolver, android.provider.Settings.System.TIME_12_24) }.getOrNull() == "12"
}

@Composable
fun dateText(now: LocalDateTime): String {
    val locale = Locale.getDefault()
    // zh's best pattern runs the weekday into the date ("M月d日EEEE"); a space keeps them apart.
    val pattern = remember(locale) {
        DateFormat.getBestDateTimePattern(locale, "MMMMdEEEE")
            .replace(Regex("(?<=[^\\s,，'])EEEE"), " EEEE")
            .replace(Regex("EEEE(?=[^\\s,，'])"), "EEEE ")
    }
    // Android's SimpleDateFormat (ICU), not java.time: through desugaring, java.time gave the month
    // its stand-alone form, "23 октябрь" in Russian where a date needs "23 октября".
    val millis = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return SimpleDateFormat(pattern, locale).format(Date(millis))
}

/**
 * The home background, in two states as on tvOS 26. Focus in the top row: the picture itself, with
 * a plate of Liquid Glass under the row ([plate], in px at scroll 0). Focus down in the grid: the
 * whole screen turns to the plate's glass, the picture frosted and milky, not darkened (issue
 * #727: a darkened picture read as another background), so the plate spreads into it.
 *
 * Everything follows [scroll] (the grid's scroll, [collapse] being where the grid has fully come
 * in), so the change is exactly as fast as the movement that causes it. Nothing is blurred live:
 * the plate shows the part of a frosted copy baked small ahead of time (Images.frost) that lies
 * under it, stretched over the screen through a shader; the grid draws that same small glass
 * stretched. At rest a frame is one full-screen draw (plus the plate in the top row); both
 * pictures are drawn only through the middle of the scroll, since each frame that draws both costs
 * a second full-screen fill (Xiaomi MiTV-MFTR0: 90th percentile 20 -> 30 ms when the crossfade
 * ran end to end). Not the sharp picture dimmed by a colour filter instead: stretching the
 * full-size picture each frame made scrolling slower (MFTR0: median 40 -> 65 ms).
 */
@Composable
fun HomeBackground(
    backdrop: ImageBitmap?,
    frosted: ImageBitmap?,
    plate: Rect?,
    scroll: () -> Float,
    collapse: Float,
    /** How far the aerial wallpaper's film shows through (LiveWallpaper): picture and plate give way to it. */
    cover: () -> Float = { 0f },
    /**
     * Shade what shows through as a picture is shaded: an input's picture, which cannot be shaded
     * ahead. A film is not shaded, moving or stopped, nor is its picture (Wallpapers): shaded, the
     * aerials looked grey, and the screensaver carrying the film on was shaded twice (the owner,
     * Xiaomi MiTV-MFTR0).
     */
    shadeMoving: Boolean = false,
    /**
     * How far the film is stopped (0 to 1) with its glass ready ([frosted]) but its frame not yet
     * the picture, which takes a moment more where the frame is decoded again (Xiaomi
     * MiTV-MFTR0). Meanwhile the plate stands over the paused film, so the top row is back on
     * its glass with the rest of Home, the same plate it keeps once the picture is in.
     */
    filmStopped: () -> Float = { 0f },
    /** How far Home has given way to the screensaver carrying its wallpaper on: the plate goes. */
    toSaver: () -> Float = { 0f },
    /**
     * The glass for a moving film (Wallpapers.filmFrost, or [frosted] until it has one): the plate
     * stays over the film on it. Null where the film has none (an input's picture): the plate is
     * the smoke and the lit edge alone.
     */
    filmGlass: ImageBitmap? = null,
    /** The wallpaper's picture unshaded, shown [saverReveal] of the way and [saverPush] into its draw-in. */
    saverImage: ImageBitmap? = null,
    saverReveal: () -> Float = { 0f },
    saverPush: () -> Float = { 0f },
    /** How far Home is lifted on its shelf, apart from [scroll]: the plate goes up with the row, nothing fades. */
    lift: () -> Float = { 0f },
    /** The chosen wallpaper: a new [frosted] of the same one waits for the top row (see Pictures). */
    wallpaper: String? = null,
    /**
     * The film is the aerial wallpaper's, whose glass for where it stopped is ready once
     * [filmStopped]: until then the grid shows [filmGlass], the glass it had while it moved.
     */
    glassAwaitsStop: Boolean = false,
    /** The grid's own glass, where it is not the picture's ([frosted]): the aerial film's (Wallpapers.clipGlass). */
    gridGlass: ImageBitmap? = null,
    /**
     * The plate's glass where it is not to follow [frosted]: "Follow Tile" keeps one, so stepping
     * along the row does not change the plate's colour and re-bake it at every tile (the owner,
     * 2026-11-06). Null: the plate takes the picture's glass as before.
     */
    plateGlass: ImageBitmap? = null,
    /**
     * "Follow App": the grid's glass belongs to the app in focus and changes with every step. The
     * usual hold — a new glass of the same wallpaper waits until the grid is out of sight (a film
     * stopped on a new frame) — would keep the first app's light on the second page forever.
     */
    glassFollowsFocus: Boolean = false,
    /**
     * The picture's bottom edge in px, at rest: the middle of the first tile row. Not tied to the
     * scroll or the shelf's lift, so the picture keeps its size while Home moves — following them
     * made it swell out of the corner as Home settled (the owner, 2026-12-12). The left and the
     * foot of the screen take its colours as a blur (see [drawPoster]).
     */
    posterBottom: () -> Float = { 0f },
    /**
     * The picture keeps the top right corner and the wash fills the rest, as on the Emby wallpaper;
     * any other wallpaper is drawn whole, as it always was (the owner, 2026-12-12: only Emby).
     */
    poster: Boolean = false,
    /** The new picture slides the old one off, as on the main Emby wallpaper; otherwise it dissolves in. */
    push: Boolean = false,
    /** 1: the new picture pushes in from the right; -1: from the left (the film dots). */
    pushDirection: Int = 1,
) {
    val shade = remember { Images.homeShade.asImageBitmap() }
    Box(Modifier.fillMaxSize()) {
        // Over an input's picture, under the pictures: the shading a picture has.
        if (shadeMoving) Canvas(Modifier.fillMaxSize().diagLayer("shade")) {
            val stopped = maxOf(filmStopped(), cover())
            // Deep in the grid its glass covers everything.
            if (stopped < 0.01f || cover() < 0.01f || scroll() > collapse * 0.7f) return@Canvas
            drawImage(shade, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Low, alpha = stopped)
        }
        Box(Modifier.fillMaxSize().diagLayer("picture")) {
            Pictures(backdrop, gridGlass ?: frosted, filmGlass.takeIf { glassAwaitsStop }, wallpaper, scroll, collapse, cover, filmStopped, toSaver, glassFollowsFocus, posterBottom, poster, push, pushDirection)
        }
        if (saverImage != null) Canvas(Modifier.fillMaxSize()) {
            val a = saverReveal()
            if (a > 0.01f) drawDrawingIn(saverImage, saverPush(), a)
        }
        Box(Modifier.fillMaxSize().diagLayer("plate")) {
            // Where the film's frames cannot be had (Wallpapers.filmGlassless), the plate is the one
            // over a still picture, of the picture's glass, over the film moving or stopped: the
            // picture is the frame decoded where the film was let go, and the film goes on from it
            // (LiveWallpaper.goOnFromPicture; owner, TCL MT5879, issue #1238).
            // Its glass follows the film where frames of it are decoded in the app while it moves
            // ([filmGlass], every 15 s), so it is not the colours of a shot long gone.
            val still = Wallpapers.filmGlassless && Wallpapers.moves() && (frosted ?: backdrop) != null
            val film = filmGlass.takeUnless { Wallpapers.filmGlassless }
            val glass = plateGlass ?: if (still) filmGlass ?: frosted ?: backdrop else frosted ?: backdrop
            Plate(glass, film, film != null, Wallpapers.filmGlassless, plate, scroll, collapse, cover, filmStopped, toSaver, lift, still)
        }
    }
}

/**
 * The sharp picture and the grid's glass. A new picture on the main Emby wallpaper pushes the old
 * one off (the owner, 2026-12-13): from the right for the next film dot, from the left for the
 * previous one. Every other wallpaper — a photo bed, a tile that chose the library — keeps its old
 * dissolve, the new picture fading in over the whole old one (the owner, 2026-12-14: the push was
 * meant for the film dots only, but had been applied to every wallpaper change).
 *
 * The glass the grid shows stays while it shows (issue #727): a new [frosted] of the same
 * [wallpaper] (the aerial film stopped somewhere new: the exact frame's glass a few seconds after
 * it stopped) waits until the glass is out of sight, on the top row, where the plate takes it over
 * with its own fade. A film that has just stopped shows [filmGlass], the glass it had moving, until
 * the glass of where it stopped is in, which is mostly that same frame's (LiveWallpaper): holding
 * the grid's glass back meanwhile showed the film sharp as the grid came in, then frosted.
 */
@Composable
private fun Pictures(
    backdrop: ImageBitmap?,
    frosted: ImageBitmap?,
    filmGlass: ImageBitmap?,
    wallpaper: String?,
    scroll: () -> Float,
    collapse: Float,
    cover: () -> Float,
    filmStopped: () -> Float,
    toSaver: () -> Float,
    glassFollowsFocus: Boolean = false,
    posterBottom: () -> Float = { 0f },
    poster: Boolean = false,
    push: Boolean = false,
    pushDirection: Int = 1,
) {
    // The grid's glass goes as the film carries on into the screensaver, as the apps do: the
    // screensaver over it is see-through, and the film showed frosted under it.
    fun gridGlass(): Float = (((scroll() / collapse).coerceIn(0f, 1f) - 0.3f) / 0.4f).coerceIn(0f, 1f) * (1f - toSaver())
    fun moving(): Boolean = filmGlass != null && cover() > 0.01f && filmStopped() < 0.99f
    var held by remember { mutableStateOf(frosted to wallpaper) }
    LaunchedEffect(frosted, wallpaper) {
        // "Follow App": every step of the focus has its own glass. The wallpaper's key stays the
        // same ("auto"), and AnimatedContent below keys on it — a new glass under that same key
        // would not start a transition and the first app's light would stay on the second page.
        if (glassFollowsFocus) {
            held = frosted to "$wallpaper/${System.identityHashCode(frosted)}"
            return@LaunchedEffect
        }
        // A new glass of the same wallpaper waits until the grid is out of sight, where a film
        // stopped on a new frame may have one.
        if (wallpaper == held.second) snapshotFlow { gridGlass() < 0.01f || moving() }.first { it }
        held = frosted to wallpaper
    }
    val reducedMotion = LocalReducedMotion.current
    AnimatedContent(
        targetState = backdrop,
        transitionSpec = {
            if (reducedMotion) {
                (fadeIn(snap()) togetherWith ExitTransition.None).using(null)
            } else if (!push) {
                // Every wallpaper but the main film dots dissolves in: the new picture fades over
                // the whole old one, which stays beneath it, so the screen never dips to black
                // half-way through (Dissolve's rule). This is how a photo bed always changed.
                (
                    fadeIn(tween(650, easing = Motion.EaseOut)) togetherWith
                        ExitTransition.KeepUntilTransitionsFinished
                ).using(null)
            } else {
                // The film dots: the new picture enters from the right as the old leaves to the
                // left, so one always covers the half of the screen the other has just given up.
                (
                    slideInHorizontally(
                        initialOffsetX = { width -> if (pushDirection >= 0) width else -width },
                        animationSpec = tween(650, easing = Motion.EaseOut),
                    ) togetherWith slideOutHorizontally(
                        targetOffsetX = { width -> if (pushDirection >= 0) -width else width },
                        animationSpec = tween(650, easing = Motion.EaseOut),
                    )
                ).using(null)
            }
        },
        modifier = Modifier.fillMaxSize(),
        label = "ambient",
    ) { bmp ->
        // In "Follow App" mode there is no frosted copy: the app's light is small and soft
        // already, so it makes the glass itself, changing with it.
        val own = remember(bmp, frosted == null) { bmp?.takeIf { frosted == null }?.let(::plateTinted) }
        // The picture's own colours, blurred, for what it no longer covers. Made once per picture,
        // as Images.frost is: it is only ever seen as a wash.
        val wash = remember(bmp, poster) { if (poster) bmp?.let(::washOf) else null }
        Canvas(Modifier.fillMaxSize()) {
            val film = cover()
            // On the top row, the film alone through the window: nothing of Compose's full-screen.
            if (film > 0.99f && scroll() < collapse * 0.3f) return@Canvas
            if (bmp == null) {
                drawRect(Color.Black)
                return@Canvas
            }
            val full = IntSize(size.width.roundToInt(), size.height.roundToInt())
            // The sharp picture and the grid's glass cross only through the middle of the
            // scroll; each end is one full-screen draw.
            val g = gridGlass()
            if (g < 0.99f && film < 0.99f) {
                val bottom = posterBottom()
                if (!poster || wash == null || bottom < 8f) {
                    drawImage(bmp, dstSize = full, filterQuality = FilterQuality.Low, alpha = 1f - film)
                } else {
                    // The picture in the corner over its own blur filling the screen: nothing to
                    // join, so nothing to read as a seam (see [drawPoster]).
                    drawPoster(bmp, wash, bottom, 1f - film)
                }
            }
            if (own != null && g > 0.01f) drawImage(own, dstSize = full, filterQuality = FilterQuality.Low, alpha = g)
        }
    }
    // The glass of the chosen wallpaper: a new wallpaper fades in, a new glass of the same one is
    // put in only where it does not show.
    AnimatedContent(
        targetState = held,
        contentKey = { it.second },
        transitionSpec = {
            // "Follow App" swaps the grid's glass at every step of the focus. A 450 ms fade there
            // would draw two full-screen glasses for as long as keys keep coming (MFTR0: 90th
            // percentile 20 -> 30 ms a frame); the glass is a soft colour, so a cut reads fine.
            val ms = if (glassFollowsFocus) 0 else 450
            val exit = if (glassFollowsFocus) ExitTransition.None else ExitTransition.KeepUntilTransitionsFinished
            (fadeIn(tween(ms, easing = Motion.EaseOut)) togetherWith exit).using(null)
        },
        modifier = Modifier.fillMaxSize(),
        label = "glass",
    ) { (frost, _) ->
        val glass = remember(frost) { frost?.let(::plateTinted) }
        val moved = remember(filmGlass) { filmGlass?.let(::plateTinted) }
        Canvas(Modifier.fillMaxSize()) {
            val g = gridGlass()
            if (g < 0.01f) return@Canvas
            val src = (if (moving()) moved else null) ?: glass ?: return@Canvas
            drawImage(src, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Low, alpha = g)
        }
    }
}

/**
 * The picture blurred, to stand behind the sharp one over the whole screen. An eighth of the
 * picture first, so the passes are cheap; three box passes at that size, wide enough that no
 * highlight survives as a spot — shrunk to a handful of pixels and stretched back up, a few bright
 * pixels came back as bright crosses (the owner, 2026-12-12). Drawn back up, it is its own colours
 * with nothing in them to catch the eye.
 */
private fun washOf(bmp: ImageBitmap): ImageBitmap {
    val src = bmp.asAndroidBitmap()
    val w = (src.width / 8).coerceIn(32, 480)
    val h = (src.height / 8).coerceIn(18, 270)
    val mid = android.graphics.Bitmap.createScaledBitmap(src, w, h, true)
    val px = IntArray(w * h)
    mid.getPixels(px, 0, w, 0, 0, w, h)
    mid.recycle()
    boxBlur(px, w, h, (h / 7).coerceAtLeast(2), 3)
    val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out.asImageBitmap()
}

/** [passes] box blurs of [px], [radius] either side, rows then columns: a blur wide and smooth. */
private fun boxBlur(px: IntArray, w: Int, h: Int, radius: Int, passes: Int) {
    if (radius < 1 || passes < 1) return
    val line = IntArray(maxOf(w, h))
    repeat(passes) {
        for (y in 0 until h) {
            val row = y * w
            System.arraycopy(px, row, line, 0, w)
            blurLine(line, w, radius)
            System.arraycopy(line, 0, px, row, w)
        }
        for (x in 0 until w) {
            for (y in 0 until h) line[y] = px[y * w + x]
            blurLine(line, h, radius)
            for (y in 0 until h) px[y * w + x] = line[y]
        }
    }
}

/** A running sum either way along [n] of [px], edges held: one pass of a box blur, in place. */
private fun blurLine(px: IntArray, n: Int, radius: Int) {
    if (n < 1) return
    val span = radius * 2 + 1
    var r = 0
    var g = 0
    var b = 0
    for (i in -radius..radius) {
        val c = px[i.coerceIn(0, n - 1)]
        r += c ushr 16 and 0xFF
        g += c ushr 8 and 0xFF
        b += c and 0xFF
    }
    val out = IntArray(n)
    for (i in 0 until n) {
        out[i] = (0xFF shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
        val add = px[(i + radius + 1).coerceIn(0, n - 1)]
        val sub = px[(i - radius).coerceIn(0, n - 1)]
        r += (add ushr 16 and 0xFF) - (sub ushr 16 and 0xFF)
        g += (add ushr 8 and 0xFF) - (sub ushr 8 and 0xFF)
        b += (add and 0xFF) - (sub and 0xFF)
    }
    System.arraycopy(out, 0, px, 0, n)
}

/**
 * The sharp picture in the screen's top right corner, its right edge on the screen's and its bottom
 * edge at [bottom] — the middle of the first tile row — its aspect kept, over the same picture
 * blurred ([wash]) filling the whole screen. One blur under one picture: the left of the screen and the
 * foot are the picture carried on as its own soft colours, with no column or row stretched out
 * beside it to meet it at a line (the owner, 2026-12-12: the joined bands read as a seam). The
 * picture fades out over [POSTER_FEATHER] of its own width and height on the two edges that face
 * the open screen, so the sharp end and the blur are one continuous field.
 */
private fun DrawScope.drawPoster(bmp: ImageBitmap, wash: ImageBitmap, bottom: Float, alpha: Float) {
    val screenW = size.width.roundToInt()
    val screenH = size.height.roundToInt()
    if (screenW < 4 || screenH < 4) return
    var h = bottom.coerceIn(1f, size.height)
    var w = h * bmp.width / bmp.height
    if (w > size.width) {
        w = size.width
        h = w * bmp.height / bmp.width
    }
    val x1 = (size.width - w).roundToInt().coerceIn(0, screenW)
    val y1 = h.roundToInt().coerceIn(0, screenH)
    val low = FilterQuality.Low
    // The whole screen: the picture's own colours, blurred. Stretched to it, since a blur has no
    // shape to keep, and drawn first so nothing is left to fill afterwards. Held down [POSTER_DIM]
    // of the way, so the picture stands out of it and the eye rests on the picture.
    drawImage(wash, dstSize = IntSize(screenW, screenH), filterQuality = low, alpha = alpha)
    drawRect(Color.Black, alpha = POSTER_DIM * alpha)
    if (x1 >= screenW - 4 || y1 < 8) return
    // The picture itself, in a layer of its own for the fade: an alpha gradient only reaches the
    // drawing through BlendMode.DstIn on one.
    val featherX = (screenW - x1) * POSTER_FEATHER
    val featherY = y1 * POSTER_FEATHER
    drawIntoCanvas { canvas ->
        canvas.saveLayer(Rect(x1.toFloat(), 0f, screenW.toFloat(), y1.toFloat()), Paint())
        drawImage(
            bmp, dstOffset = IntOffset(x1, 0), dstSize = IntSize(screenW - x1, y1),
            filterQuality = low, alpha = alpha,
        )
        // Clear at the picture's left edge, whole a feather in.
        drawRect(
            brush = Brush.horizontalGradient(
                0f to Color.Transparent, 1f to Color.Black,
                startX = x1.toFloat(), endX = x1 + featherX,
            ),
            topLeft = Offset(x1.toFloat(), 0f),
            size = Size(featherX, y1.toFloat()),
            blendMode = BlendMode.DstIn,
        )
        // The same upward from the foot.
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Black, 1f to Color.Transparent,
                startY = y1 - featherY, endY = y1.toFloat(),
            ),
            topLeft = Offset(x1.toFloat(), y1 - featherY),
            size = Size((screenW - x1).toFloat(), featherY),
            blendMode = BlendMode.DstIn,
        )
        canvas.restore()
    }
}

/** How much of the picture's width and height its left and bottom edges fade out over. */
private const val POSTER_FEATHER = 0.28f

/** How far the blur behind the picture is held down, so the picture still stands out of it. */
private const val POSTER_DIM = 0.38f

/**
 * The plate under the top row, one layer over whatever is behind it: the picture, or the film
 * once stopped. It gives way only to a moving film, so the swap from the paused film to its
 * picture leaves it as it is. A new glass fades in over the old one, which stays whole beneath
 * it: two plates fading against each other let what is behind show through halfway.
 *
 * Under it, while a film moves, the film's plate ([film]): a film under the window cannot be
 * blurred, so a small key frame of it, frosted, a few seconds old (LiveWallpaper), lies
 * [FILM_FROST] of the way over the film, and a smoke tint and the lit edge over both. The film
 * shows through moving, so the frame's lag reads as the glass's softness. With no [film] (an
 * input's picture) only the smoke and the edge. Drawn only as the plate
 * moves or a new frame fades in, every [GLASS_EVERY_MS]: the film plays with Compose all but still.
 */
@Composable
private fun Plate(glass: ImageBitmap?, film: ImageBitmap?, filmPlate: Boolean, deepSmoke: Boolean, plate: Rect?, scroll: () -> Float, collapse: Float, cover: () -> Float, filmStopped: () -> Float, toSaver: () -> Float, lift: () -> Float, stillOverFilm: Boolean = false) {
    // `shownGlass` is the source whose bake is now in `top`, not necessarily the newest source:
    // a new glass is only put on screen once its plate has been baked (see below).
    var shownGlass by remember { mutableStateOf<ImageBitmap?>(null) }
    var top by remember { mutableStateOf<ImageBitmap?>(null) }
    var under by remember { mutableStateOf<ImageBitmap?>(null) }
    val swap = remember { Animatable(1f) }
    fun visibility(): Float {
        val rest = 1f - smooth(((scroll() / collapse).coerceIn(0f, 1f) / 0.55f).coerceIn(0f, 1f))
        // [stillOverFilm]: the still plate over the film too, moving or not.
        return rest * (if (stillOverFilm) 1f else 1f - cover() * (1f - filmStopped())) * (1f - toSaver())
    }
    // Each glass is baked off the main thread. Baked while drawing, the glass of a film that had
    // just stopped took the main thread for about 37 ms of a menu's opening (Xiaomi MiTV-MFTR0).
    // [filmPlate] keys the bake: over a film nothing is baked (the film plate below), and once the
    // wallpaper is a picture again the same glass must bake then — keyed on the glass alone, the
    // plate stayed blank until a tile stepped and the glass changed (the owner, 2026-11-06).
    val density = LocalDensity.current
    var screen by remember { mutableStateOf(Size.Zero) }
    suspend fun baked(glass: ImageBitmap?): ImageBitmap? {
        // A film's plate is never the still glass (below): nothing to bake.
        if (glass == null || plate == null || screen == Size.Zero || filmPlate) return null
        val size = screen
        return withContext(Dispatchers.Default) {
            bakePlate(plateTinted(glass, PlateTint), size, plate, with(density) { PlateCorner.toPx() }, with(density) { 1.2.dp.toPx() })
        }
    }
    LaunchedEffect(glass, plate, screen, filmPlate) {
        val next = baked(glass)
        if (glass === shownGlass) {
            // Same glass, freshly baked because the plate or the screen size changed: no fade.
            top = next
            under = null
            swap.snapTo(1f)
            return@LaunchedEffect
        }
        // Not on screen (a moving film, or the grid), or nothing on screen yet: no fade.
        if (visibility() < 0.05f || (shownGlass == null && top == null)) {
            shownGlass = glass
            top = next
            under = null
            swap.snapTo(1f)
            return@LaunchedEffect
        }
        // Keep the last plate whole until the new one is ready. The old code cleared `top` while
        // baking, so every wallpaper change blanked the plate for a frame (the owner, 2026-12-13).
        under = top.takeIf { swap.value > 0.5f } ?: under
        shownGlass = glass
        top = next
        swap.snapTo(0f)
        swap.animateTo(1f, tween(450, easing = Motion.EaseOut))
        under = null
    }
    var filmTop by remember { mutableStateOf<ImageBitmap?>(null) }
    var filmBottom by remember { mutableStateOf<ImageBitmap?>(null) }
    var smoke by remember { mutableStateOf<ImageBitmap?>(null) }
    val filmSwap = remember { Animatable(1f) }
    LaunchedEffect(plate, screen, deepSmoke) {
        if (plate == null || screen == Size.Zero) return@LaunchedEffect
        smoke = withContext(Dispatchers.Default) { bakePlate(smokeGlass(if (deepSmoke) FILM_SMOKE_ALONE else FILM_SMOKE), screen, plate, with(density) { PlateCorner.toPx() }, with(density) { 1.2.dp.toPx() }) }
    }
    LaunchedEffect(film, plate, screen) {
        if (film == null || plate == null || screen == Size.Zero) {
            filmTop = null
            filmBottom = null
            return@LaunchedEffect
        }
        val baked = withContext(Dispatchers.Default) { bakePlate(plateTinted(film, FilmPlateTint), screen, plate, with(density) { PlateCorner.toPx() }, 0f, edge = false) }
        // Not on screen: the new frame simply takes over.
        if (filmTop == null || cover() < 0.01f) {
            filmTop = baked
            filmBottom = null
            filmSwap.snapTo(1f)
            return@LaunchedEffect
        }
        filmBottom = filmTop.takeIf { filmSwap.value > 0.5f } ?: filmBottom
        filmTop = baked
        filmSwap.snapTo(0f)
        filmSwap.animateTo(1f, tween(FILM_SWAP_MS, easing = Motion.EaseOut))
        filmBottom = null
    }
    val frostPaint = remember { androidx.compose.ui.graphics.Paint() }

    Canvas(Modifier.fillMaxSize().onSizeChanged { screen = Size(it.width.toFloat(), it.height.toFloat()) }) {
        if (plate == null) return@Canvas
        // A film's plate stays the film's, moving or stopped: switched to the still glass as the
        // film stopped (a menu, Control Center, the grid), it turned from see-through to frosted
        // all over, another colour (the owner, Xiaomi MiTV-MFTR0).
        val alpha = if (filmPlate) 0f else visibility()
        // The film's plate, while the film shows and the plate over a picture does not hide it.
        // With no frame to frost (an input's picture, which cannot be copied) it is the smoke and
        // the lit edge alone, so the top row keeps a plate over anything.
        val base = (1f - smooth(((scroll() / collapse).coerceIn(0f, 1f) / 0.55f).coerceIn(0f, 1f))) * (1f - toSaver())
        val frame = filmTop
        val edge = smoke
        if (!stillOverFilm && edge != null && (filmPlate || cover() > 0.01f) && alpha < 0.99f && base > 0.01f) {
            val p = (scroll() / collapse).coerceIn(0f, 1f)
            val r = plate.translate(0f, -scroll() - lift()).inflate(PlateSwell.toPx() * smooth((p / 0.55f).coerceIn(0f, 1f)))
            val t = filmSwap.value
            val under = filmBottom
            // The old frame whole under the new, both in one layer laid over the film at FILM_FROST.
            if (frame != null && t < 1f && under != null) {
                frostPaint.alpha = FILM_FROST * base
                drawContext.canvas.saveLayer(r, frostPaint)
                drawBaked(under, r, 1f)
                drawBaked(frame, r, t)
                drawContext.canvas.restore()
            } else if (frame != null) {
                drawBaked(frame, r, FILM_FROST * base)
            }
            drawBaked(edge, r, base)
        }

        // The plate rides with its row and dissolves into the frosted background: it fades
        // over the first half of the scroll, swelling a little as if lifting off, and settles
        // back the same way when focus returns to the top row. Kept small on purpose: the
        // whole screen shrinking back into the plate read as too much.
        val p = (scroll() / collapse).coerceIn(0f, 1f)
        val rest = 1f - smooth((p / 0.55f).coerceIn(0f, 1f))
        if (alpha < 0.01f) return@Canvas
        val grow = PlateSwell.toPx() * (1f - rest)
        val r = plate.translate(0f, -scroll() - lift()).inflate(grow)
        val t = swap.value
        val below = under
        if (t < 1f) below?.let { drawBaked(it, r, alpha) }
        top?.let { drawBaked(it, r, if (below != null) alpha * t else alpha) }
    }
}

/** A plate baked at its resting place, drawn stretched to [at]. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBaked(image: ImageBitmap, at: Rect, alpha: Float) = drawImage(
    image,
    dstOffset = IntOffset(at.left.roundToInt(), at.top.roundToInt()),
    dstSize = IntSize(at.width.roundToInt(), at.height.roundToInt()),
    alpha = alpha,
    filterQuality = FilterQuality.Low,
)

private fun smooth(x: Float) = x * x * (3f - 2f * x)

/** The film plate's tint over the film and its frosted frame, as one pixel the plate stretches. */
private fun smokeGlass(color: Int): ImageBitmap =
    android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        .apply { eraseColor(color) }.asImageBitmap()

/** How much of the film plate is its frosted key frame; the rest is the film itself, moving. */
private const val FILM_FROST = 0.45f

/**
 * The film plate's smoke: a milky white veil now (the plate's glass went white, 2026-11-06), so
 * the tiles keep a bright ground over any film. Deeper where no frosted frame is under it. Both
 * eased with the plate (the owner asked for it more see-through, 2026-11-06).
 */
private val FILM_SMOKE = android.graphics.Color.argb(36, 255, 255, 255)

/**
 * With no frosted frame under it (Wallpapers.filmGlassless): a milkier white veil. Black (40%)
 * made the plate a dark slab over the film, nothing like glass (the owner, TCL MT5879,
 * 2026-11-01). White lifts it as glass lit from within, as Tigris and CleanTV do with no blur;
 * the lit edge does the rest.
 */
private val FILM_SMOKE_ALONE = android.graphics.Color.argb(56, 255, 255, 255)

/** A new key frame fades in over the last: slow, as the glass is soft, and seldom (GLASS_EVERY_MS). */
private const val FILM_SWAP_MS = 700

/** The Liquid Glass plate under the top row: how far it reaches past the tiles, and its corners. */
val PlatePadH = 26.dp
val PlatePadV = 20.dp
private val PlateCorner = 32.dp

/** Panels' background (PanelBackdrop): the frosted picture under this much black. */
private const val GRID_SHADE = 0.55f

/** How much the plate swells as it dissolves into the grid's background. */
private val PlateSwell = 14.dp

/**
 * The grid glass's tint: the panels' glass ([PanelGlassTint]), as the plate is. The plate dissolves
 * into this as the grid comes in; tinted milkier (0.8, lifted 30) it lightened as it went, one
 * material turning into another (2026-11-06, the plate went over to the panels' glass).
 */
private val GridTint = PanelGlassTint

/**
 * The plate's own glass: the frosted picture lifted to a milky white, drawn at half, so the sharp
 * picture shows through it (the owner, 2026-11-06: white frost, half — settled on after trying
 * thirty and sixty). White takes far less of it than the panels' grey did — at the grey's six
 * tenths it was a slab — and the panels and the grid glass stay whole, the grey they are.
 */
private val PlateTint = floatArrayOf(
    0.45f, 0f, 0f, 0f, 145f,
    0f, 0.45f, 0f, 0f, 145f,
    0f, 0f, 0.45f, 0f, 145f,
    0f, 0f, 0f, 0.50f, 0f,
)

/**
 * The film plate's frost, the same white but whole: it is drawn at [FILM_FROST] over the moving
 * film itself, so its strength lives in that draw, not in the bitmap. At [PlateTint]'s three
 * tenths the frost thinned to about a seventh of what it was and the film's plate lost its body
 * (2026-11-06).
 */
private val FilmPlateTint = PlateTint.copyOf().also { it[18] = 1f }

/**
 * [PlateTint] applied to [src] ahead of the bake, so the plate is one plain draw.
 *
 * Drawn into a blank bitmap, not over a copy of [src]: over a copy, the copy's whole pixels stay
 * under the filtered ones and the alpha row does nothing — a plate meant to be three tenths read
 * as a solid frost over a picture (the owner, 2026-11-06). Over a film it looked right only because
 * the film's plate is drawn at [FILM_FROST] on top of the moving film. A tint at full alpha comes
 * out the same either way.
 */
private fun plateTinted(src: ImageBitmap, tint: FloatArray = GridTint): ImageBitmap {
    val out = android.graphics.Bitmap.createBitmap(src.width, src.height, android.graphics.Bitmap.Config.ARGB_8888)
    val paint = android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(tint) }
    android.graphics.Canvas(out).drawBitmap(src.asAndroidBitmap(), 0f, 0f, paint)
    return out.frozen().asImageBitmap()
}

/**
 * The part of [glass] (stretched over [screen]) under [plate], cut to the plate's outline, with its
 * lit edge: glass, continuous outline and lit edge baked into one picture at the plate's resting
 * place and size, stretched as it swells and riding up with its row as it fades. The GPU draws one
 * image. Composing them in shaders while drawing (1.27) came out solid white on older GPUs (Xiaomi
 * MiTV-ASTP0, Android 9, Mali-G31, issue #183; a HuiQu projector, #181) and drawn apart they cost
 * 3 ms more a frame than the plain rounded plate.
 */
private fun bakePlate(glass: ImageBitmap, screen: Size, plate: Rect, radius: Float, rim: Float, edge: Boolean = true): ImageBitmap {
    val w = plate.width.roundToInt().coerceAtLeast(1)
    val h = plate.height.roundToInt().coerceAtLeast(1)
    // Baked at twice the plate's size and brought back down: the lit rim is about two pixels
    // wide, and drawn at 1:1 its antialiasing and the outline's left the corners ragged (the
    // owner, 2026-11-06). The 2x draw gives the downscale four samples a pixel to smooth with.
    val ss = 2
    val big = android.graphics.Bitmap.createBitmap(w * ss, h * ss, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(big)
    canvas.drawBitmap(
        glass.asAndroidBitmap(),
        Matrix().apply {
            setScale(ss * screen.width / glass.width, ss * screen.height / glass.height)
            postTranslate(-ss * plate.left, -ss * plate.top)
        },
        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
    )
    canvas.drawBitmap(smoothMask(w * ss, h * ss, radius * ss), 0f, 0f, android.graphics.Paint().apply { xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
    if (edge) canvas.drawBitmap(glassEdge(w * ss, h * ss, radius * ss, rim * ss).asAndroidBitmap(), 0f, 0f, null)
    val out = android.graphics.Bitmap.createScaledBitmap(big, w, h, true)
    big.recycle()
    return out.frozen().asImageBitmap()
}

/**
 * What Home shows behind panels. Folders and Hidden Apps open on Home frosted, as on tvOS: the
 * grid's frosted background fading over it [frost] of the way, one full-screen draw of a small
 * picture (in "Follow App" mode, which has none, a dark veil). Control Center keeps Home sharp
 * under a dark [veil], its own panel the glass (1.41 frosted all of Home behind it too, which
 * owners took for everything gone blurry).
 */
@Composable
fun PanelBackdrop(frosted: ImageBitmap?, frost: () -> Float, veil: () -> Float) {
    val (shown, under, swap) = rememberFrostSwap(frosted)
    val dark = remember(shown) { shown?.let { darkened(it, GRID_SHADE) } }
    val darkUnder = remember(under) { under?.let { darkened(it, GRID_SHADE) } }
    Canvas(Modifier.fillMaxSize()) {
        val f = frost()
        if (f >= 0.01f) {
            val full = IntSize(size.width.roundToInt(), size.height.roundToInt())
            val t = swap()
            if (dark == null) drawRect(Color.Black, alpha = 0.55f * f)
            else if (darkUnder != null && t < 1f) {
                drawImage(darkUnder, dstSize = full, filterQuality = FilterQuality.Low, alpha = f)
                drawImage(dark, dstSize = full, filterQuality = FilterQuality.Low, alpha = f * t)
            } else drawImage(dark, dstSize = full, filterQuality = FilterQuality.Low, alpha = f)
        }
        val v = veil()
        if (v >= 0.01f) drawRect(Color.Black, alpha = 0.45f * v)
    }
}

/** A small picture darkened ahead of time, so the grid's background costs no tint per frame. */
private fun darkened(src: ImageBitmap, alpha: Float): ImageBitmap {
    val out = src.asAndroidBitmap().copy(android.graphics.Bitmap.Config.ARGB_8888, true)
    android.graphics.Canvas(out).drawColor(android.graphics.Color.argb((alpha * 255).roundToInt(), 0, 0, 0))
    return out.asImageBitmap()
}

/**
 * The large clock, as on the lock screen: the date (in Chinese, with the lunar one) over the time
 * in heavy digits, and under it the weather, the city it is for (issue #59) and today's high and
 * low. Left or right, the three lines share one edge, the tiles' edge. Each line's box is its
 * capitals' height ([capBox]), so the gaps between them are the gaps a reader sees. A soft shadow
 * keeps them readable on bright photos. The clock screensaver shows the same.
 */
@Composable
fun ShelfClock(
    now: LocalDateTime,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
    /** How far the time has moved to the screensaver's place ([toSaverClock]); the date and weather go. */
    toSaver: () -> Float = { 0f },
    /** The screensaver is up over Home, carrying this clock: it wanders as the screensaver's does. */
    saving: Boolean = false,
    /** The screensaver is carrying Home's wallpaper on: the date and weather go before the time moves. */
    away: Boolean = false,
) {
    val drift = heldDrift(saving, now)
    val shadow = Shadow(Color.Black.copy(alpha = 0.28f), Offset(0f, 2f), blurRadius = 18f)
    // The Chinese calendar's date and the weather's details in white too, only lighter in weight:
    // dimmed, they faded into an unshaded film (the owner, Xiaomi MiTV-MFTR0).
    val second = SpanStyle(fontWeight = FontWeight.W500)
    // Gone in the first 400 ms, while the time has barely set off (its 2 s ease-in-out). Fading
    // along its progress (1.52), they were still there as the time rose through the date, and over
    // a moving film, at 8-10 frames a second on Xiaomi MiTV-MFTR0, they read as cut away in steps.
    // Back on Home they return once the time is nearly in place (CLOCK_BACK_MS), as they went.
    val reduced = LocalReducedMotion.current
    val asideGone by animateFloatAsState(
        if (away) 1f else 0f,
        if (reduced) snap() else if (away) tween(400, easing = Motion.EaseOut) else tween(400, delayMillis = CLOCK_BACK_MS * 7 / 10, easing = Motion.EaseOut),
        label = "clock-aside",
    )
    val aside = Modifier.graphicsLayer {
        alpha = 1f - asideGone
        // No offscreen buffer: it would be the line's capBox, and while the line faded the Chinese,
        // the icon and the shadow above and below it were cut off, the whole line springing open
        // as the fade ended (the owner, Xiaomi MiTV-MFTR0).
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
    Column(modifier, horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start) {
        // On a TV set to Chinese, the Chinese calendar's date follows, as on the iPhone's lock screen.
        val lunar = if (Locale.getDefault().language == "zh") Lunar.text(now.toLocalDate()) else null
        BasicText(
            buildAnnotatedString {
                append(dateText(now))
                if (lunar != null) withStyle(second) { append("  $lunar") }
            },
            style = Type.ClockDate.copy(shadow = shadow),
            modifier = aside.capBox(Type.ClockDate.fontSize),
        )
        BasicText(
            timeText(now),
            style = Type.Clock.copy(shadow = shadow),
            modifier = Modifier.padding(top = 16.dp)
                .toSaverClock(toSaver, Type.Clock.fontSize, 0.dp, drift)
                .capBox(Type.Clock.fontSize),
        )
        Weather.now?.takeIf { AerialSettings.showWeather }?.let { w ->
            val place = Weather.place?.takeIf { it.length <= 12 }
            val range = if (w.high != null && w.low != null) stringResource(R.string.weather_high_low, w.high, w.low) else null
            val detail = listOfNotNull(place, stringResource(conditionName(w.kind)), range).joinToString(" · ")
            Row(aside.padding(top = 18.dp).capBox(Type.ClockDetail.fontSize), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(glyphFor(w), Color.White, 18.dp, Modifier.padding(end = 7.dp))
                BasicText(
                    buildAnnotatedString {
                        append(stringResource(R.string.weather_temperature, w.celsius))
                        withStyle(second) { append("  $detail") }
                    },
                    style = Type.ClockDetail.copy(shadow = shadow),
                )
            }
        }
    }
}

/**
 * The current Emby film's logo, drawn where Home's clock was when the owner turns that switch on:
 * fitted whole inside [modifier]'s box, kept at its own aspect, on the same side as the clock.
 * Pinned to the box's top so its upper edge lines up with the status pill's upper edge; the caller
 * sizes the box to the logo's aspect, leaving no gap above the details under it.
 */
@Composable
fun ShelfLogo(logo: ImageBitmap, modifier: Modifier = Modifier, alignEnd: Boolean = false) {
    Canvas(modifier) {
        val scale = minOf(size.width / logo.width, size.height / logo.height)
        val w = logo.width * scale
        val h = logo.height * scale
        val left = if (alignEnd) size.width - w else 0f
        drawImage(
            logo,
            dstOffset = IntOffset(left.roundToInt(), 0),
            dstSize = IntSize(w.roundToInt(), h.roundToInt()),
            filterQuality = FilterQuality.High,
        )
    }
}

/** Home's tag line uses short country codes, as in the owner's example (`USA`). */
internal val CountryCode = mapOf(
    "usa" to "USA", "us" to "USA", "united states" to "USA", "united states of america" to "USA", "america" to "USA",
    "uk" to "UK", "united kingdom" to "UK", "great britain" to "UK", "england" to "UK",
    "china" to "CHN", "hong kong" to "HK", "macao" to "MO", "macau" to "MO", "taiwan" to "TW",
    "japan" to "JPN", "south korea" to "KOR", "korea" to "KOR", "north korea" to "PRK",
    "france" to "FRA", "germany" to "GER", "italy" to "ITA", "spain" to "ESP", "canada" to "CAN",
    "australia" to "AUS", "new zealand" to "NZL", "russia" to "RUS", "india" to "IND",
    "sweden" to "SWE", "norway" to "NOR", "denmark" to "DEN", "finland" to "FIN", "netherlands" to "NED",
    "belgium" to "BEL", "switzerland" to "SUI", "austria" to "AUT", "poland" to "POL", "ireland" to "IRL",
    "brazil" to "BRA", "mexico" to "MEX", "argentina" to "ARG", "chile" to "CHI", "colombia" to "COL",
    "singapore" to "SGP", "thailand" to "THA", "malaysia" to "MAS", "indonesia" to "INA",
    "philippines" to "PHI", "vietnam" to "VIE", "turkey" to "TUR", "israel" to "ISR",
    "egypt" to "EGY", "south africa" to "RSA",
    // Emby sometimes stores the Chinese full name instead of the English one.
    "中国" to "CHN", "中国大陆" to "CHN", "中国大陆地区" to "CHN",
    "中国香港特别行政区" to "HK", "中国香港" to "HK", "香港" to "HK", "香港特别行政区" to "HK",
    "中国澳门特别行政区" to "MO", "中国澳门" to "MO", "澳门" to "MO", "澳门特别行政区" to "MO",
    "中国台湾" to "TW", "中国台湾省" to "TW", "台湾" to "TW",
    "美国" to "USA", "英国" to "UK", "日本" to "JPN", "韩国" to "KOR", "朝鲜" to "PRK",
    "法国" to "FRA", "德国" to "GER", "意大利" to "ITA", "西班牙" to "ESP", "加拿大" to "CAN",
    "澳大利亚" to "AUS", "新西兰" to "NZL", "俄罗斯" to "RUS", "印度" to "IND",
    "瑞典" to "SWE", "挪威" to "NOR", "丹麦" to "DEN", "芬兰" to "FIN", "荷兰" to "NED",
    "比利时" to "BEL", "瑞士" to "SUI", "奥地利" to "AUT", "波兰" to "POL", "爱尔兰" to "IRL",
    "巴西" to "BRA", "墨西哥" to "MEX", "阿根廷" to "ARG", "智利" to "CHI", "哥伦比亚" to "COL",
    "新加坡" to "SGP", "泰国" to "THA", "马来西亚" to "MAS", "印度尼西亚" to "INA",
    "菲律宾" to "PHI", "越南" to "VIE", "土耳其" to "TUR", "以色列" to "ISR",
    "埃及" to "EGY", "南非" to "RSA",
)

internal val GenreZh = mapOf(
    "action" to "动作", "adventure" to "冒险", "animation" to "动画", "biography" to "传记",
    "comedy" to "喜剧", "crime" to "犯罪", "documentary" to "纪录片", "drama" to "剧情",
    "family" to "家庭", "fantasy" to "奇幻", "film-noir" to "黑色电影", "history" to "历史",
    "horror" to "恐怖", "kids" to "儿童", "music" to "音乐", "musical" to "歌舞",
    "mystery" to "悬疑", "news" to "新闻", "reality tv" to "真人秀", "romance" to "爱情",
    "sci-fi" to "科幻", "science fiction" to "科幻", "soap" to "肥皂剧", "sport" to "运动",
    "sports" to "运动", "talk show" to "脱口秀", "thriller" to "惊悚", "war" to "战争",
    "western" to "西部", "tv movie" to "电视电影", "action adventure" to "动作冒险",
)

/** One chip per country and per genre, so a film with two of either shows two separate chips. */
internal fun countryChips(raw: String): List<String> = raw.split('/', '、').mapNotNull { part ->
    val key = part.trim().lowercase(Locale.ROOT)
    (CountryCode[key] ?: key.uppercase(Locale.ROOT)).takeIf { it.isNotBlank() }
}

internal fun genreChips(raw: String): List<String> = raw.split('/').mapNotNull { part ->
    val key = part.trim().lowercase(Locale.ROOT)
    (GenreZh[key] ?: part.trim()).takeIf { it.isNotBlank() }
}

internal fun runtimeLabel(minutes: Int): String = if (minutes < 60) "${minutes}M"
else {
    val hours = minutes / 60
    val rest = minutes % 60
    if (rest == 0) "${hours}H" else "${hours}H${rest}M"
}

/** One thin rounded frame per value; countries and genres arrive as several values. */
@Composable
internal fun TagChips(tags: List<String>, alignEnd: Boolean, modifier: Modifier = Modifier) {
    if (tags.isEmpty()) return
    val style = Type.Callout.copy(color = Palette.Label)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = 6.dp
    val inset = 12.dp // the two horizontal 6 dp paddings inside a frame
    BoxWithConstraints(modifier) {
        val maxPx = with(density) { maxWidth.toPx() }
        val gapPx = with(density) { gap.toPx() }
        val insetPx = with(density) { inset.toPx() }
        // Chips past the edge are dropped whole: no wrapping, no ellipsis, no half frame.
        val shown = mutableListOf<String>()
        var used = 0f
        for (tag in tags) {
            val width = measurer.measure(AnnotatedString(tag), style = style).size.width + insetPx
            val need = width + if (shown.isEmpty()) 0f else gapPx
            if (used + need > maxPx) break
            used += need
            shown.add(tag)
        }
        Row(
            Modifier.align(if (alignEnd) Alignment.TopEnd else Alignment.TopStart),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            shown.forEach { tag ->
                Box(
                    Modifier
                        .smoothBorder(1.dp, Color.White.copy(alpha = 0.45f), 6.dp)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(tag, style = style, maxLines = 1, overflow = TextOverflow.Clip)
                }
            }
        }
    }
}

/**
 * The synopsis in the height left to it. Wrapped lines are justified to both edges; the final line
 * is drawn on its own, flush left inside a box 60% of the block's width with an ellipsis, so it is
 * always left-aligned and stops at 60% however the text happens to break.
 */
@Composable
internal fun OverviewText(
    text: String,
    style: TextStyle,
    maxLines: Int,
    alignEnd: Boolean,
    /** Fraction of the block the ellipsised last line may fill — wallpaper 0.6, Emby saver 0.8. */
    lastLineFraction: Float = 0.6f,
) {
    val measurer = rememberTextMeasurer()
    val justified = style.copy(textAlign = TextAlign.Justify)
    BoxWithConstraints {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.roundToInt().coerceAtLeast(1)
        val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(0f)
        // Lay the whole text out once to learn where the real line breaks fall. Alignment does not
        // change wrapping, so measure with the plain style. Use the layout's own line bottoms to
        // decide what fits: measuring a single glyph underestimates the last line by a pixel or two
        // and cut the bottom off the fourth line on the TV.
        val natural = measurer.measure(
            AnnotatedString(text), style = style,
            constraints = Constraints(maxWidth = widthPx),
        )
        var show = minOf(natural.lineCount, maxLines)
        while (show > 0 && natural.getLineBottom(show - 1) > heightPx) show--
        if (show > 0) {
            val beforeLast = if (show > 1) natural.getLineEnd(show - 2) else 0
            val lastRaw = text.substring(beforeLast)
            Column {
                if (show > 1) {
                    // The whole text laid out and then clipped at the bottom of the line above the
                    // last, rather than cut to a substring: a substring is a paragraph of its own,
                    // so its final line is a paragraph's final line and Justify leaves it ragged —
                    // the line above the synopsis's last came out left-aligned (the owner,
                    // 2026-12-13). Laid out whole, every line but the true last is stretched, and
                    // the ones below the clip are simply not seen.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(with(density) { natural.getLineBottom(show - 2).toDp() })
                            .clipToBounds(),
                    ) {
                        BasicText(
                            text, style = justified,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                // Its own line, its own lastLineFraction-wide box: flush left, ellipsised there.
                BasicText(
                    lastRaw, style = style.copy(textAlign = TextAlign.Start),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(lastLineFraction),
                )
            }
        }
    }
}

/** The capsule under the synopsis: tapping it hands the film to the Emby app. */
@Composable
private fun PlayButton(
    playRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Pressable(
        onClick = {
            if (!Emby.play(context)) {
                Toast.makeText(context, R.string.emby_play_unavailable, Toast.LENGTH_SHORT).show()
            }
        },
        focusRequester = playRequester,
        modifier = modifier.padding(top = 8.dp),
    ) { state ->
        // Inverted on focus: white pill with dark contents, clear pill with a white outline at rest.
        val fg = if (state.focused) Color.Black else Color.White
        Row(
            Modifier
                .then(if (state.focused) Modifier.smoothBackground(Color.White, 50.dp) else Modifier)
                .smoothBorder(if (state.focused) 0.dp else 1.dp, fg, 50.dp)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            GlyphIcon(Glyph.Play, fg, 17.dp)
            BasicText(stringResource(R.string.emby_play), style = Type.Callout.copy(color = fg))
        }
    }
}

/**
 * The current film's details under its logo on Home: one row of bordered chips, then the synopsis,
 * then the play capsule. No scrim: the text's left edge is the block's left edge, level with the
 * logo and the first tile's. Chips that do not fit the row are omitted. The capsule is measured
 * before the synopsis area, so a tall logo can only shorten the synopsis (to five lines at most),
 * never squeeze the capsule into a line; a short synopsis still lets the capsule move up.
 */
@Composable
fun ShelfFilmInfo(
    info: Emby.FilmInfo,
    alignEnd: Boolean,
    playRequester: FocusRequester? = null,
    downRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val tags = buildList {
        if (info.rating.isNotBlank()) add("★ ${info.rating}")
        if (info.year.isNotBlank()) add(info.year)
        addAll(countryChips(info.country))
        if (info.minutes > 0) add(runtimeLabel(info.minutes))
        addAll(genreChips(info.genres))
    }
    Column(
        modifier,
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        if (tags.isNotEmpty()) TagChips(tags, alignEnd, Modifier.padding(bottom = 4.dp))
        // Non-weighted children are measured first: the capsule keeps its full height, and this
        // weighted box gets only what is left. fill = false lets it shrink to the text, so the
        // capsule still follows a short synopsis instead of being pinned to the block's bottom.
        Box(Modifier.weight(1f, fill = false)) {
            if (info.overview.isNotBlank()) {
                OverviewText(
                    info.overview,
                    Type.Caption.copy(color = Palette.Label),
                    maxLines = 5,
                    alignEnd = alignEnd,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayButton(playRequester)
            // Both the play capsule and the ban button step down to the first row of tiles; the
            // film dots are reached from the last row on the shelf (the owner's focus order,
            // 2026-12-13).
            BanButton(info.name, downRequester)
        }
    }
}

/**
 * The broken-heart button beside [PlayButton]: bans the film on Home so it never turns up in the
 * wallpaper again. The film's name and its current item id both go into the rule (either matches),
 * and the wallpaper advances straight away so the banned picture is gone at once. A short bubble
 * confirms; the details stay in the server log only.
 */
@Composable
private fun BanButton(name: String, downRequester: FocusRequester? = null, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val below = downRequester
    Pressable(
        onClick = {
            val ok = Emby.addBan(name, Emby.currentItem(), "")
            if (ok) {
                Wallpapers.embyChanged(clearPicture = true)
                Toast.makeText(context, R.string.emby_banned, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, R.string.emby_ban_failed, Toast.LENGTH_SHORT).show()
            }
        },
        modifier = modifier
            .then(if (below != null) Modifier.focusProperties { down = below } else Modifier)
            .padding(top = 8.dp),
    ) { state ->
        // A square box with a full-radius corner is a circle. Kept a little shorter than the
        // adjacent play capsule: a full circle reads taller than a pill of the same box height.
        // Focusing fills it white and turns the broken heart red.
        val focused = state.focused
        Box(
            Modifier
                .width(28.dp)
                .height(28.dp)
                .then(if (focused) Modifier.smoothBackground(Color.White, 50.dp) else Modifier)
                .smoothBorder(if (focused) 0.dp else 1.dp, Color.White, 50.dp),
            contentAlignment = Alignment.Center,
        ) {
            GlyphIcon(Glyph.HeartBroken, if (focused) Palette.Red else Color.White, 15.dp)
        }
    }
}

/** `HH:MM`, in the clock's own 12/24-hour setting. */
@Composable
fun statusBarTimeText(now: LocalDateTime): String = timeText(now)

/**
 * The Emby clock slot: the film's logo or its title as text, and the film details, as one block.
 * Its left and top edges come from the caller; [maxWidth] ends it at the second tile's right edge
 * and [maxHeight] is the block's height, half the screen. The synopsis shows at most five lines,
 * giving way to the play capsule when a tall logo leaves less room.
 */
@Composable
fun ShelfEmbySpot(
    logo: ImageBitmap?,
    name: String?,
    nameMode: String,
    info: Emby.FilmInfo?,
    alignEnd: Boolean,
    maxWidth: Dp,
    maxHeight: Dp,
    playRequester: FocusRequester? = null,
    downRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .widthIn(max = maxWidth)
            .height(maxHeight),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        when {
            nameMode == "logo" && logo != null -> {
                val logoWidth = minOf(320.dp, maxWidth)
                val logoHeight = minOf(120.dp, logoWidth * logo.height.toFloat() / logo.width)
                ShelfLogo(logo, Modifier.width(logoWidth).height(logoHeight), alignEnd)
            }
            nameMode == "text" && !name.isNullOrBlank() -> {
                BasicText(
                    name,
                    style = Type.Title.copy(
                        color = Palette.Label,
                        fontSize = 40.sp,
                        fontWeight = FontWeight.W900,
                        shadow = Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, 2f), blurRadius = 12f),
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
        if (info != null) {
            ShelfFilmInfo(
                info, alignEnd, playRequester, downRequester,
                Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * The owner's "dim" wash, drawn full-screen behind Home's top-left contents: a black wash at 40%
 * in the very corner, falling away along the diagonal so there is no hard edge or rectangle.
 */
@Composable
fun EmbyCornerDim(visible: Boolean, modifier: Modifier = Modifier) {
    if (!visible) return
    Canvas(modifier.fillMaxSize().diagLayer("emby-dim")) {
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(Color.Black.copy(alpha = 0.40f), Color.Black.copy(alpha = 0f)),
                start = Offset.Zero,
                end = Offset(size.width * 0.7f, size.height * 0.7f),
            ),
        )
    }
}

/**
 * How far the clock has wandered with the screensaver ([saverDrift]), held once it ends: the time
 * goes back from where it was, the wander shrinking with the rest of the way ([toSaverClock]).
 * Dropped at once on waking, the time jumped up to 24 dp in the first frame of its way back.
 */
@Composable
private fun heldDrift(saving: Boolean, now: LocalDateTime): DpOffset {
    var held by remember { mutableStateOf(DpOffset.Zero) }
    if (saving) held = saverDrift(now)
    return held
}

/** Inter's cap top below the top of a line of natural height, as a share of the font size. */
private const val CAP_TOP = 0.242f

/** Inter's cap height (and its digits' height), as a share of the font size. */
private const val CAP_HEIGHT = 0.727f

/**
 * Carries Home's time to where the screensaver shows it, top right and at its size, as [progress]
 * goes from 0 to 1: when the screensaver carries on the aerial wallpaper's film, Home's clock
 * becomes the screensaver's rather than one fading out and another in. [fontSize] is the time's
 * size on Home and [capTop] where its digits' cap top lies in this element's box.
 */
private fun Modifier.toSaverClock(progress: () -> Float, fontSize: TextUnit, capTop: Dp, drift: DpOffset = DpOffset.Zero): Modifier = composed {
    // Where Home lays the time out, read before this element's own transform.
    var placed by remember { mutableStateOf<Pair<Rect, Float>?>(null) }
    onGloballyPositioned { placed = it.boundsInRoot() to it.findRootCoordinates().size.width.toFloat() }
        .graphicsLayer {
            val p = progress()
            val (box, rootW) = placed ?: return@graphicsLayer
            if (p <= 0f) return@graphicsLayer
            val s = SaverClockStyle.fontSize.toPx() / fontSize.toPx()
            val k = 1f + (s - 1f) * p
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = k
            scaleY = k
            val targetCapTop = SaverClockTop.toPx() + SaverClockStyle.fontSize.toPx() * CAP_TOP
            val targetLeft = if (AerialSettings.clockRight) rootW - SaverClockSide.toPx() - box.width * s else SaverClockSide.toPx()
            translationX = p * (targetLeft - box.left + drift.x.toPx())
            translationY = p * (targetCapTop - s * capTop.toPx() - box.top + drift.y.toPx())
            // The screensaver shows no time: Home's goes as the screensaver comes.
            if (!AerialSettings.screensaverClock) alpha = 1f - p
            // Its shadow lies outside the capBox: an offscreen buffer would cut it as it fades.
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
}

/**
 * Lays a line of text out as just its capitals' height, from their top to the baseline, drawn where
 * it was: so a line's box is the ink a reader sees, and lines line up by their tops and baselines.
 * Descenders and accents hang outside the box.
 */
private fun Modifier.capBox(fontSize: TextUnit) = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val baseline = p[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: p.height
    val top = (baseline - fontSize.toPx() * CAP_HEIGHT).roundToInt().coerceAtLeast(0)
    layout(p.width, baseline - top) { p.place(0, -top) }
}

private fun conditionName(kind: WeatherKind): Int = when (kind) {
    WeatherKind.Clear -> R.string.weather_clear
    WeatherKind.PartlyCloudy -> R.string.weather_partly_cloudy
    WeatherKind.Cloudy -> R.string.weather_cloudy
    WeatherKind.Fog -> R.string.weather_fog
    WeatherKind.Rain -> R.string.weather_rain
    WeatherKind.Snow -> R.string.weather_snow
    WeatherKind.Thunder -> R.string.weather_thunder
}

/**
 * The small clock: the time and the weather in one quiet line in the top left, level with the status
 * pill, so the wallpaper keeps the rest of the screen. A soft shadow keeps it readable on photos.
 * No date: tried for issue #104, the owner found the line too busy (2026-11-08).
 */
@Composable
fun CornerClock(now: LocalDateTime, modifier: Modifier = Modifier, toSaver: () -> Float = { 0f }, saving: Boolean = false) {
    val drift = heldDrift(saving, now)
    val dim = Color.White.copy(alpha = 0.92f)
    val shadow = Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 8f)
    // The weather goes as the time moves to the screensaver's place.
    val aside = Modifier.graphicsLayer {
        alpha = 1f - (toSaver() * 2.5f).coerceIn(0f, 1f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
    Row(modifier.height(34.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            timeText(now), style = Type.SmallClock.copy(fontSize = Type.Title.fontSize, color = dim, shadow = shadow),
            modifier = Modifier.toSaverClock(toSaver, Type.Title.fontSize, Type.Title.fontSize.value.dp * CAP_TOP, drift),
        )
        Weather.now?.takeIf { AerialSettings.showWeather }?.let { w ->
            GlyphIcon(glyphFor(w), dim, 18.dp, aside.padding(start = 16.dp, end = 6.dp))
            val place = Weather.place?.takeIf { it.length <= 12 }
            BasicText(listOfNotNull(place, stringResource(R.string.weather_temperature, w.celsius)).joinToString(" "), style = Type.Headline.copy(color = dim, shadow = shadow), modifier = aside)
        }
    }
}

private fun glyphFor(w: WeatherNow): Glyph = when (w.kind) {
    WeatherKind.Clear -> if (w.day) Glyph.Sun else Glyph.Moon
    WeatherKind.PartlyCloudy -> if (w.day) Glyph.CloudSun else Glyph.Cloud
    WeatherKind.Cloudy -> Glyph.Cloud
    WeatherKind.Fog -> Glyph.CloudFog
    WeatherKind.Rain -> Glyph.CloudRain
    WeatherKind.Snow -> Glyph.CloudSnow
    WeatherKind.Thunder -> Glyph.CloudBolt
}

/** "VPN" in a thin frame beside the network glyph while a VPN is up, as iOS's status bar has it (issue #809). */
@Composable
fun VpnBadge(color: Color, modifier: Modifier = Modifier, fontSize: TextUnit = 10.sp) {
    BasicText(
        stringResource(R.string.net_vpn),
        style = Type.Caption.copy(color = color, fontSize = fontSize, fontWeight = FontWeight.W700, letterSpacing = 0.04.em),
        modifier = modifier
            .smoothBorder(1.2.dp, color, 4.dp)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/**
 * Top right: network and, once the shelf clock has scrolled away, the time. Focusable: it is
 * where Up from the top row leads, and it opens Control Center.
 */
@Composable
fun StatusPill(
    now: LocalDateTime,
    network: NetworkStatus,
    showTime: Boolean,
    /** Show the time as the pill's first glyph, left of WiFi, when Emby owns the status-bar time. */
    leadingTime: Boolean = false,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onFocused: (Boolean) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Pressable(
        onClick = onClick,
        enabled = enabled,
        focusRequester = focusRequester,
        focusedScale = 1.08f,
        modifier = modifier,
    ) { state ->
        LaunchedEffect(state.focused) { onFocused(state.focused) }
        val bg by animateColorAsState(
            if (state.focused) Palette.Focus else Color.Transparent,
            tween(160, easing = Motion.EaseOut), label = "pill-bg",
        )
        val fg = if (state.focused) Palette.OnFocus else Color.White.copy(alpha = 0.9f)
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .drawBehind { drawRect(bg) }
                .height(34.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (leadingTime) {
                BasicText(timeText(now), style = Type.Headline.copy(color = fg, fontSize = 16.sp))
            }
            val glyph = when (network.kind) {
                NetKind.Wifi -> Glyph.Wifi
                NetKind.Ethernet -> Glyph.Ethernet
                NetKind.Offline -> Glyph.Offline
            }
            GlyphIcon(glyph, fg, 17.dp, level = network.level)
            if (network.vpn) VpnBadge(fg)
            if (showTime) {
                BasicText(timeText(now), style = Type.Headline.copy(color = fg))
            }
            GlyphIcon(Glyph.Switches, fg, 17.dp)
        }
    }
}
