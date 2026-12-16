package app.orchard.tv.ui.home

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent as NativeKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.orchard.tv.CcPage
import app.orchard.tv.apps.SourceLooks
import app.orchard.tv.HomeViewModel
import app.orchard.tv.Overlay
import app.orchard.tv.R
import app.orchard.tv.settings.AerialSettings
import app.orchard.tv.settings.Restricted
import app.orchard.tv.guard.KidsWatch
import app.orchard.tv.apps.AppEntry
import app.orchard.tv.ui.control.ControlCenter
import app.orchard.tv.ui.wallpaper.SheetCovers
import app.orchard.tv.ui.wallpaper.WallpaperSheet
import app.orchard.tv.wallpaper.AerialFormats
import app.orchard.tv.wallpaper.Emby
import app.orchard.tv.wallpaper.ScreensaverMode
import app.orchard.tv.wallpaper.Wallpapers
import app.orchard.tv.ui.components.liquidGlass
import app.orchard.tv.ui.components.Pressable
import app.orchard.tv.ui.theme.LocalReducedMotion
import app.orchard.tv.ui.theme.Motion
import app.orchard.tv.ui.theme.Type
import app.orchard.tv.ui.components.diagLayer
import androidx.compose.runtime.snapshotFlow
import app.orchard.tv.system.DiagLog
import app.orchard.tv.system.LaunchFallback
import app.orchard.tv.system.Sounds
import app.orchard.tv.system.SystemProbe
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The plate's distance from the bottom edge with no second row peeking: as from the sides. */
private val PlateMarginBottom = 30.dp

/**
 * The gap between the two rows on one plate in two-row mode, with no names under them there: the
 * 50 dp the grid keeps for names left a wide empty band across the glass, and with four a row
 * pushed the plate up into the weather line.
 */
private val ShelfRowGap = 30.dp

/**
 * Under the second row in two-row mode without a plate: its names and a margin. As much as the
 * plate's margin and padding, so with and without the plate the rows take the same height: at
 * 70 dp the rows without one stood 20 dp higher and, four a row, pushed the clock up.
 */
private val RowNameRoom = 50.dp

/** Where the large clock's date sits: just under the status pill. */
private val LargeClockTop = 80.dp

/**
 * From the large clock's top to where the shelf may start: its weather line ends some 136 dp down
 * (216 dp from the top, MiTV-MFTR0, 1.65), and a gap.
 */
private val LargeClockHeight = 152.dp

/**
 * The highest the large clock may go to make room for two rows, level with the status pill. Only
 * at the left: at the right it would run into the pill.
 */
private val LargeClockTopMin = 28.dp

/** How much taller the glass plate grows to hold the top row's names, with the second row kept clear of it. */
private val PlateNameRoom = 28.dp

/** Control Center has been drawn once in this process (HomeScreen's warm-up). */
private object ControlCenterWarmed { var done = false }

private const val CC_WARM_AFTER_MS = 3_000L

private val GridMargin = 56.dp

/** The highest the row above may sit once Home has scrolled into the grid: clear of the status pill. */
private val RowAboveTop = 72.dp

/**
 * The gap between tiles for [columns] a row (AerialSettings.homeColumns): about a fifth of a tile,
 * as tvOS keeps it when it fits six, so four or six look like five scaled rather than packed.
 */
internal fun gridGap(columns: Int): Dp = when (columns) {
    4 -> 34.dp
    6 -> 24.dp
    else -> 28.dp
}

/** A tile's width at rest on a screen [screenW] wide; TileFaces works out the same size. */
internal fun restTileWidth(screenW: Dp, columns: Int): Dp = (screenW - GridMargin * 2 - gridGap(columns) * (columns - 1)) / columns

/** Grid geometry for the screen at hand. On a 1080p TV this is a 960×540 dp canvas. */
private class GridMetrics(screenW: Dp, screenH: Dp, val columns: Int, oneRow: Boolean, plateNames: Boolean, peek: Boolean, plate: Boolean, largeClock: Boolean, clockRight: Boolean) {
    val margin = GridMargin
    val gap = gridGap(columns)
    val tileW = restTileWidth(screenW, columns)
    val tileH = tileW * 9f / 16f
    val pitchX = tileW + gap
    val pitchY = tileH + 50.dp

    /**
     * Extra room under the top row while it is the one in focus, for names on a plate grown to
     * hold them. Down in the grid the plate is gone and the rows close up to even spacing.
     */
    val firstGap = if (plateNames) PlateNameRoom else 0.dp

    /**
     * How far the second row sits under the top row in two-row mode while both are on the shelf:
     * a grid row where names go between them (no plate, or every name shown), closer on a plate
     * with none. Not the grid's row plus [firstGap]: that stacked two names' room between them.
     */
    val shelfSecond = if (plate && !plateNames) tileH + ShelfRowGap else pitchY

    /**
     * Two rows, laid from the bottom up: under the second row the plate's margin (and its names'
     * room), or without a plate room for names; then both rows.
     */
    private val twoRowFit = screenH - (if (plate) PlateMarginBottom + PlatePadV + firstGap else RowNameRoom) - shelfSecond - tileH

    /**
     * Top of the large clock: just under the status pill, left or right, in both layouts, as on the
     * lock screen. Hung from the row it floated mid-screen in one-row mode and pressed on the plate
     * in two-row mode; up here the middle of the screen stays the wallpaper's. This is the date's
     * cap top: the clock's lines are boxed to their capitals. Two rows that do not fit under it
     * (four a row with every name) take it up beside the pill, at the left.
     */
    val clockY = if (oneRow || !largeClock) LargeClockTop else
        (twoRowFit - (if (plate) PlatePadV else 0.dp) - LargeClockHeight)
            .coerceIn(if (clockRight) LargeClockTop else LargeClockTopMin, LargeClockTop)

    /** The highest two rows may start: under the large clock's weather line. What does not fit lifts in on the second row ([shelfLift]). */
    private val twoRowFloor = if (largeClock) clockY + LargeClockHeight + if (plate) PlatePadV else 0.dp else 0.dp

    /**
     * In two-row mode both rows sit low, laid from the bottom up ([twoRowFit]). In one-row mode, or
     * when every app fits in one row, the row sits low, with only the top of any second row showing
     * under the focused app's name. Every name shown changes nothing there: the names fit in the gap
     * between the rows, or on the plate, which grows by [firstGap]. Lifting the row for them as
     * well showed the second row nearly three times as far (issue #540).
     */
    val topRowY = when {
        !oneRow -> maxOf(twoRowFit, twoRowFloor)
        peek -> screenH - pitchY - 12.dp - firstGap
        // Nothing peeks under the row, so it goes as low as it fits: the plate as far from the
        // bottom edge as from the sides, or without a plate, room for the focused app's name.
        plate -> screenH - tileH - (PlateMarginBottom + PlatePadV) - firstGap
        else -> screenH - tileH - 70.dp
    }

    /**
     * Where a row rests once you go down into the grid: the row above stays in view, its top under
     * the status pill (28 dp down, 34 tall). Four a row are tall enough that 37% of the screen put
     * that row over the pill; six still rest at 37%, five some 5 dp lower.
     */
    val restY = maxOf(screenH * 0.37f, RowAboveTop + pitchY)
    val screenH = screenH

    /**
     * How far the grid scrolls before the shelf has given way: the clock and the plate fade over
     * it, the grid's glass comes in, the film stops past half of it. The top row's way up to
     * [restY], but never less than half a row: two rows four a row sit as high as [restY] or
     * higher, and at zero or less Home counted as scrolled past the shelf while still on it,
     * and the aerial film never played.
     */
    val collapse = (topRowY - restY).coerceAtLeast(pitchY / 2)

    /**
     * How far Home lifts, still on its shelf, for the second row in two-row mode: what did not fit
     * under the large clock, so the second row and its names clear the bottom edge. Nothing in
     * almost every layout; it used to lift whenever a name went under the second row.
     */
    val shelfLift = if (oneRow) 0.dp else topRowY - twoRowFit

    /** The rows on the shelf, over the plate: the top row, and in two-row mode the second too. */
    val shelfRows = if (oneRow) 1 else 2

    fun slot(index: Int, onTop: Boolean): Pair<Dp, Dp> {
        val row = index / columns
        val y = when {
            row == 1 && onTop && shelfRows > 1 -> topRowY + shelfSecond
            else -> topRowY + pitchY * row + if (row > 0 && onTop) firstGap else 0.dp
        }
        return Pair(margin + pitchX * (index % columns), y)
    }

    fun scrollFor(row: Int, rows: Int): Dp {
        if (row <= 0) return 0.dp
        val wanted = topRowY + pitchY * row - restY
        // The last rows cannot reach restY: stopping at the bottom edge (last row plus a margin)
        // left them lower than the rows above, so the first row on screen sat below the pill and
        // the gap above it grew as the focus went down (the owner, 2026-12-04). Stop at a whole
        // row instead: the first one visible rests at restY - pitchY as anywhere else in the grid,
        // and the last still clears the bottom edge, because the row spacing above the last one
        // already leaves its room.
        val restTop = restY - pitchY
        val bottomClear = screenH - 30.dp
        var k = 0
        while (k < rows - 1 && restTop + pitchY * (rows - 1 - k) + tileH > bottomClear) k++
        val aligned = topRowY + pitchY * k - restTop
        return minOf(wanted, aligned).coerceAtLeast(0.dp)
    }
}

/** How long the screensaver waits for the wallpaper's film to move before playing its own. */
private const val FILM_SAVER_WAIT_MS = 10_000L

/** How long the large clock's time takes back from the screensaver's corner (ShelfClock waits for it). */
internal const val CLOCK_BACK_MS = 1000

/** How long Control Center takes to come in before a picture of Home stands in for it. */
private const val HOME_SHOT_AFTER_MS = 450L

/** How often that picture is taken again while Control Center stays open, for the clock. */
private const val HOME_SHOT_EVERY_MS = 30_000L

/** How often the media-library wallpaper turns to the film dealt in advance (owner, 2026-12-12). */
private const val EMBY_TURN_MS = 30_000L

/**
 * The brief window, opened by an Up press in the top row, in which the status pill may take
 * focus. Every other way focus could arrive at the pill — the window's first focus, focus
 * restored on returning to Home, a tile vanishing — leaves it unfocusable (owner, 2026-12-15).
 */
private class PillEntry {
    var allowedUntil = 0L
}

@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onLaunch: (AppEntry, Rect?) -> Unit,
    onOpen: (Intent) -> Unit,
    onAppInfo: (String) -> Unit,
    onUninstall: (String) -> Unit,
    onStartScreensaver: () -> Unit,
) {
    val apps = vm.apps
    val overlay = vm.overlay
    val moving = vm.movingKey
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val now by rememberNow()
    val scope = rememberCoroutineScope()

    val requesters = remember { HashMap<String, FocusRequester>() }
    fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }
    val pillRequester = remember { FocusRequester() }
    val pillEntry = remember { PillEntry() }
    // The film capsule is where focus lands when Home comes back. Down follows the normal
    // focus search to the first row of tiles, so the dots never steal the shelf's remote steps.
    val playRequester = remember { FocusRequester() }
    val dotRequesters = remember { List(5) { FocusRequester() } }
    // A small horizontal bump at the row's two ends, one per dot, as the tiles do at theirs.
    val dotNudges = remember { List(5) { Animatable(0f) } }
    // How many dots hold the focus: the thirty-second turn waits only while one does, rather than
    // for the rest of the visit (the owner, 2026-12-13).
    var dotsFocused by remember { mutableStateOf(0) }
    LaunchedEffect(dotsFocused) { Wallpapers.setEmbyPicksEngaged(dotsFocused > 0) }
    val appContext = LocalContext.current
    val firmwareInputPanel = remember {
        SystemProbe.tclInputPanel(appContext) != null || SystemProbe.coocaaInputPanel(appContext) ||
            SystemProbe.tianciInputPanel(appContext)
    }

    var focusedKey by remember { mutableStateOf<String?>(null) }
    // Where focus goes when the overlay closes, when that is not the tile it was on. Kept apart
    // from focusedKey: a closing menu hands focus to whatever tile lies under it first.
    var focusAfterOverlay by remember { mutableStateOf<String?>(null) }
    var indexAfterOverlay by remember { mutableStateOf(0) }
    var pillFocused by remember { mutableStateOf(false) }
    var lastFocusedIndex by remember { mutableStateOf(0) }
    val focusedIndex = apps.indexOfFirst { it.key == focusedKey }
    val columns = AerialSettings.homeColumns
    val focusedRow = if (pillFocused || focusedIndex < 0) 0 else focusedIndex / columns
    // Kids mode's lock covers Home: nothing under it takes focus.
    val kidsLock = if (Restricted.active) Restricted.lock else null
    val gridEnabled = overlay == Overlay.None && kidsLock == null

    // The aerial wallpaper's film, and how far it shows through.
    val filmCover = remember { Animatable(0f) }
    val liveFilm = remember { LiveFilm() }
    // The owner's videos have their own handle: a screensaver of them carries that player on too.
    val videoLiveFilm = remember { VideoLiveFilm() }
    DisposableEffect(liveFilm) {
        LiveFilm.onHome = liveFilm
        onDispose { if (LiveFilm.onHome === liveFilm) LiveFilm.onHome = null }
    }
    // A screensaver of aerials over the aerial wallpaper, or of the owner's videos over their video
    // wallpaper, carries the wallpaper's film on, one shot from Home to screensaver: the apps fade,
    // the clock moves to the corner (saverCarriesWallpaper). Whether the film is moving already or
    // still on its frame (Back on the top row), as long as Home shows it: on the top row with
    // nothing over it. A film that does not move within FILM_SAVER_WAIT_MS hands over to the
    // screensaver's own films.
    var filmFailed by remember(vm.screensaverVisible) { mutableStateOf(false) }
    val filmSaverChosen = remember(vm.screensaverVisible) {
        vm.screensaverVisible && saverCarriesWallpaper(appContext) &&
            (filmCover.value > 0.5f || focusedRow == 0 && overlay == Overlay.None && moving == null)
    }
    val filmSaver = filmSaverChosen && !filmFailed
    LaunchedEffect(filmSaverChosen) {
        if (!filmSaverChosen) return@LaunchedEffect
        val moved = withTimeoutOrNull(FILM_SAVER_WAIT_MS) { snapshotFlow { filmCover.value > 0.99f }.first { it } }
        if (moved == null) {
            DiagLog.i("wallpaper film did not move for the screensaver; its own films instead")
            filmFailed = true
        }
    }
    // The plate over a stopped film, once its glass is ready; out as the film moves again.
    val filmStopped by animateFloatAsState(
        if (liveFilm.stopped) 1f else 0f,
        tween(if (liveFilm.stopped) 250 else 900, easing = Motion.EaseOut), label = "film-stopped",
    )
    // A photo screensaver over a picture wallpaper carries the picture on the same way: its shading
    // lifts and it slowly draws in from just as Home shows it (HomeBackground), and the photos move
    // on from it.
    val stillSaver = remember(vm.screensaverVisible) {
        if (vm.screensaverVisible && focusedRow == 0 && overlay == Overlay.None && moving == null && Wallpapers.backdrop != null) {
            Wallpapers.screensaverPicture()
        } else null
    }
    val stillCarry = remember(stillSaver) { stillSaver?.let { SaverCarry.Still(it) } }
    var saverImage by remember { mutableStateOf<ImageBitmap?>(null) }
    val saverReveal = remember { Animatable(0f) }
    val saverPush = remember { Animatable(0f) }
    LaunchedEffect(stillSaver) {
        if (stillSaver != null) {
            saverPush.snapTo(0f)
            saverImage = withContext(Dispatchers.Default) {
                Wallpapers.picture(stillSaver, Wallpapers.screenW, Wallpapers.screenH)?.asImageBitmap()
            } ?: return@LaunchedEffect
            coroutineScope {
                val pushing = if (reduced) null else launch { drawIn(saverPush) }
                launch { saverReveal.animateTo(1f, tween(1800, easing = Motion.EaseInOut)) }
                // Covered by the next photo: nothing of it shows, so it stops drawing.
                snapshotFlow { stillCarry?.covered == true }.first { it }
                pushing?.cancel()
                saverReveal.snapTo(0f)
                saverPush.snapTo(0f)
            }
        } else if (saverImage != null) {
            // Back to Home: the picture settles back as the shading returns.
            coroutineScope {
                launch { saverPush.animateTo(0f, tween(380, easing = Motion.EaseOut)) }
                saverReveal.animateTo(0f, tween(380, easing = Motion.EaseOut))
            }
            saverImage = null
        }
    }
    val carrying = filmSaver || stillSaver != null
    val toSaver = remember { Animatable(0f) }
    LaunchedEffect(carrying) {
        when {
            reduced -> toSaver.snapTo(if (carrying) 1f else 0f)
            carrying -> toSaver.animateTo(1f, tween(2000, easing = Motion.EaseInOut))
            // A key woke it: Home comes back at once and settles in, the way it went. At 380 ms the
            // apps' part of it (60% of the way) was over in a blink and read as a cut (issue #357).
            else -> toSaver.animateTo(0f, tween(650, easing = Motion.EaseOut))
        }
    }
    // The large clock's time goes back the way it came, at half the pace. On Home's 650 ms ease-out
    // it was most of the way back in two or three frames (Xiaomi MiTV-MFTR0: 45-57 ms a frame as it
    // wakes) and leapt; out of the corner and back are one motion run both ways.
    val clockToSaver = remember { Animatable(0f) }
    LaunchedEffect(carrying) {
        when {
            reduced -> clockToSaver.snapTo(if (carrying) 1f else 0f)
            carrying -> clockToSaver.animateTo(1f, tween(2000, easing = Motion.EaseInOut))
            else -> clockToSaver.animateTo(0f, tween(CLOCK_BACK_MS, easing = Motion.EaseInOut))
        }
    }

    // Grid scroll offset (px). The remote sets it from the focused row; a finger drags it freely
    // (issue #60), and then it stays where the finger left it until the next key press.
    val scroll = remember { Animatable(0f) }
    var dragged by remember { mutableStateOf(false) }
    val movingNow by rememberUpdatedState(moving)

    fun focusApp(index: Int) {
        val app = apps.getOrNull(index.coerceIn(0, (apps.size - 1).coerceAtLeast(0))) ?: return
        runCatching { requester(app.key).requestFocus() }
    }

    // First focus once the apps are in; afterwards, put focus back wherever it was when an overlay closes.
    LaunchedEffect(vm.loaded, overlay) {
        if (!vm.loaded || overlay != Overlay.None) return@LaunchedEffect
        withFrameNanos { }
        val wanted = focusAfterOverlay
        focusAfterOverlay = null
        if (wanted != null) { focusedKey = wanted; pillFocused = false }
        val index = apps.indexOfFirst { it.key == focusedKey }
        // A tile that went while the overlay was up (hidden, put in a folder, a folder ungrouped)
        // leaves focus where it was.
        if (pillFocused && focusedKey != null) runCatching { pillRequester.requestFocus() }
        else focusApp(if (index >= 0) index else if (wanted != null) indexAfterOverlay else lastFocusedIndex)
    }
    // A folder whose last app left closes.
    LaunchedEffect(overlay, vm.folderApps) {
        val open = (overlay as? Overlay.Folder)?.id ?: (overlay as? Overlay.AppMenu)?.inFolder ?: return@LaunchedEffect
        if (vm.folderApps[open].isNullOrEmpty()) vm.overlay = Overlay.None
    }
    // An app vanished from under the focus (uninstalled or hidden): take its neighbour.
    LaunchedEffect(apps) {
        if (focusedKey != null && apps.none { it.key == focusedKey } && overlay == Overlay.None) {
            withFrameNanos { }
            focusApp(lastFocusedIndex)
        }
        // While moving, focus follows the app to its new slot.
        moving?.let { withFrameNanos { }; runCatching { requester(it).requestFocus() } }
    }
    // Moving starts from the menu, which is still on screen for a frame: focus the app once it is gone.
    LaunchedEffect(moving) {
        val key = moving ?: return@LaunchedEffect
        withFrameNanos { }
        runCatching { requester(key).requestFocus() }
    }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, vm.homeResetPending, vm.loaded) {
        if (windowFocused && vm.homeResetPending && vm.loaded) {
            withFrameNanos { }
            dragged = false
            // A new visit draws a fresh five, and focus goes straight to the film's play capsule:
            // the remote can start the film without a step through the tiles (the owner, 2026-12-12).
            dotsFocused = 0
            Wallpapers.setEmbyPicksEngaged(false)
            Wallpapers.drawEmbyPicks()
            if (Wallpapers.embyActive && Emby.showInfo() && Wallpapers.embyInfo != null)
                runCatching { playRequester.requestFocus() }
            else focusApp(0)
            vm.homeResetPending = false
        }
    }
    LaunchedEffect(vm.loaded) {
        if (vm.loaded) Wallpapers.drawEmbyPicks()
    }

    BackHandler(enabled = overlay == Overlay.None && moving == null) {
        // tvOS: Back from inside the grid returns to the top row; Back on the top row starts the
        // screensaver. A grid scrolled by touch counts as being inside it.
        val scrolled = dragged && scroll.value > 1f
        dragged = false
        // Handled even when that is turned off: unhandled, Back would close Home itself.
        if (focusedRow > 0 || scrolled) focusApp(focusedIndex.coerceAtLeast(0) % columns)
        else if (AerialSettings.backStartsScreensaver) onStartScreensaver()
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { e ->
                // The remote takes the grid back from the finger: scroll follows focus again.
                // Back leaves it to BackHandler, which needs to know the grid was dragged
                // (gesture navigation sends Back as a key too).
                if (e.nativeKeyEvent.keyCode != NativeKeyEvent.KEYCODE_BACK) dragged = false
                // Moving takes the remote here rather than on the moving tile: the tile does not
                // always get focus back when the menu closes, and focus then landed on the first
                // tile, which moved focus instead of the app (#58).
                if (moving != null) {
                    val code = e.nativeKeyEvent.keyCode
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent code != NativeKeyEvent.KEYCODE_HOME
                    when (code) {
                        NativeKeyEvent.KEYCODE_DPAD_LEFT -> vm.moveBy(-1)
                        NativeKeyEvent.KEYCODE_DPAD_RIGHT -> vm.moveBy(1)
                        NativeKeyEvent.KEYCODE_DPAD_UP -> vm.moveBy(-columns)
                        NativeKeyEvent.KEYCODE_DPAD_DOWN -> vm.moveBy(columns)
                        NativeKeyEvent.KEYCODE_BACK, NativeKeyEvent.KEYCODE_DPAD_CENTER,
                        NativeKeyEvent.KEYCODE_ENTER, NativeKeyEvent.KEYCODE_NUMPAD_ENTER -> vm.endMove()
                        else -> return@onPreviewKeyEvent false
                    }
                    return@onPreviewKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.nativeKeyEvent.keyCode) {
                    NativeKeyEvent.KEYCODE_MENU -> {
                        if (kidsLock != null) return@onPreviewKeyEvent true
                        // On an app tile, Menu opens that app's menu (AppTile): remotes whose held
                        // OK never reads as held had no other way to it (issue #28). Control
                        // Center stays one press up, on the status pill, where Menu still opens it.
                        if (overlay == Overlay.None && !pillFocused && focusedIndex >= 0) return@onPreviewKeyEvent false
                        // Inside a folder, Menu is the focused app's, as on Home.
                        if (overlay is Overlay.Folder) return@onPreviewKeyEvent false
                        vm.overlay = if (overlay is Overlay.ControlCenter) Overlay.None else Overlay.ControlCenter()
                        true
                    }
                    NativeKeyEvent.KEYCODE_SETTINGS -> {
                        // The remote's gear key reaches Home where no firmware answers it: a stock
                        // Android TV launcher opens the settings on it, and with Aerial as Home it did
                        // nothing (Riviera RLED-GLT32TPQ10, MediaTek, Android 14, issue #1190).
                        // Kids and Elders mode keeps the settings shut, as Control Center does.
                        if (kidsLock != null || Restricted.active) return@onPreviewKeyEvent true
                        vm.whenUnlocked {
                            LaunchFallback.arm(SystemProbe.settingsFallbacks(appContext))
                            onOpen(SystemProbe.settingsIntent(appContext))
                        }
                        true
                    }
                    NativeKeyEvent.KEYCODE_DPAD_UP -> {
                        // Up from the top row is the only deliberate way onto the status pill;
                        // open the pill for that move only (dots have their own Up to the play
                        // capsule, so they do not count as the top row here).
                        if (overlay == Overlay.None && moving == null && !pillFocused && kidsLock == null &&
                            dotsFocused == 0 && focusedIndex in 0 until minOf(apps.size, columns)
                        ) pillEntry.allowedUntil = SystemClock.uptimeMillis() + 400L
                        false
                    }
                    NativeKeyEvent.KEYCODE_TV_INPUT -> {
                        // Kids and Elders mode switches only to the inputs it shows, as tiles.
                        if (Restricted.active && !firmwareInputPanel) return@onPreviewKeyEvent true
                        // TCL's firmware opens its own input panel on this key; answering it here
                        // as well drew both panels at once (TCL MT5879, PR #334).
                        if (firmwareInputPanel) return@onPreviewKeyEvent false
                        // With no inputs listed to Android, the key opens the TV's own input panel,
                        // as Control Center's Inputs button does: the key reached Aerial and only
                        // showed an empty Inputs page (Philips 75PUF6393/T3, TV838, MStar, Android
                        // 6, issue #1580, the reporter's log on 1.99).
                        vm.overlay = if (vm.sources.isEmpty() && SystemProbe.openInputPicker(appContext)) Overlay.None
                        else Overlay.ControlCenter(CcPage.Inputs)
                        true
                    }
                    else -> false
                }
            },
    ) {
        val rows = (apps.size + columns - 1) / columns
        // With a single row of apps the two-row layout would leave the bottom of the screen empty.
        val oneRow = AerialSettings.oneRowHome || rows <= 1
        // In two rows the second is on screen already: down to it stays on the shelf, under the
        // same picture and plate, and only the row after it goes into the grid (issue #633: the
        // grid's frosted picture flashed up on the way to an app in the second row).
        val inGrid = focusedRow >= if (oneRow) 1 else 2
        // With every name shown, the top row's go on its glass plate, which grows to hold them.
        val plateNames = AerialSettings.showAllNames && AerialSettings.homePlate
        val peek = AerialSettings.peekNextRow
        val hasPlate = AerialSettings.homePlate
        val largeClock = AerialSettings.largeClock
        val clockRightNow = AerialSettings.clockRight
        // An Emby wallpaper can put the film's logo or name where the clock was (the owner,
        // 2026-12-11), and its details under it. Either switch takes over the clock slot.
        val nameMode = Emby.nameMode()
        val logoInsteadOfClock = Wallpapers.embyActive &&
            nameMode == "logo" && Wallpapers.embyLogo != null
        val nameInsteadOfClock = Wallpapers.embyActive &&
            nameMode == "text" && Wallpapers.embyInfo?.name?.isNotBlank() == true
        val infoInsteadOfClock = Wallpapers.embyActive &&
            Emby.showInfo() && Wallpapers.embyInfo != null
        val embySpot = logoInsteadOfClock || nameInsteadOfClock || infoInsteadOfClock
        // On a cold start selectedId is restored synchronously, so embyActive is already true on
        // the first frame, but the film's logo/info are decoded by the async refreshEmby. Until
        // they arrive embySpot is false and the ordinary clock flashes in the slot the film is
        // about to take over, then vanishes a moment later. When this Emby setup is meant to show a
        // film block, keep that slot empty while it loads rather than draw a throwaway clock; a
        // setup with no film block at all still keeps its clock.
        val embyInfoPending = Wallpapers.topSlotWantsEmby &&
            (nameMode == "logo" || nameMode == "text" || Emby.showInfo()) && !embySpot
        // The status-bar-time switch now puts HH:MM in the pill, left of WiFi, rather than in the
        // corner block; the pill's own in-grid time is suppressed so it is never shown twice.
        val embyLeadingTime = Wallpapers.embyActive && Emby.showStatusBarTime()
        val metrics = remember(maxWidth, maxHeight, columns, oneRow, plateNames, peek, hasPlate, largeClock, clockRightNow) {
            GridMetrics(maxWidth, maxHeight, columns, oneRow, plateNames, peek, hasPlate, largeClock, clockRightNow)
        }
        // The whole time/logo/info block starts at the grid's left margin and its 28 dp top line.
        // It may run as far right as the second tile's right edge, and no lower than half the
        // screen; the synopsis shows at most five lines and the play capsule follows its length.
        val embyMaxWidth = metrics.pitchX + metrics.tileW
        val embyMaxHeight = maxHeight * 0.5f - 28.dp
        val collapsePx = with(density) { metrics.collapse.toPx() }
        // The film dots are the main library wallpaper's shelf: they belong to the thirty-second
        // carousel. An "Each App" tile that chose the library is a still picture that follows the
        // tile (no dots, no timer), so the dots are only for the wallpaper itself (the owner,
        // 2026-12-14). The film's logo, details, play and ban still show for that tile via embyActive.
        val showDots = Wallpapers.selectedId == Wallpapers.EMBY && Emby.showInfo() &&
            Wallpapers.embyInfo != null && Wallpapers.embyPicks.isNotEmpty() &&
            overlay == Overlay.None && !vm.screensaverVisible && kidsLock == null && !inGrid
        // Down from the last row still on the shelf reaches the dots; in two rows that is the
        // second, in one row the first (the owner's focus order: play/ban -> first row -> dots ->
        // grid, 2026-12-13).
        val lastShelfRow = (minOf(metrics.shelfRows, rows).coerceAtLeast(1) - 1)

        // Into the grid as from one row: the first row whole at the top. Two rows go in a row
        // further down, from the second shelf row to the third, so they scroll a row less; scrolled
        // for the focused row itself, they opened on the first row cut in half under the pill.
        val target = with(density) { metrics.scrollFor(if (inGrid) focusedRow - (metrics.shelfRows - 1) else 0, rows).toPx() }
        val lift by animateFloatAsState(
            with(density) { if (focusedRow > 0 && !inGrid) metrics.shelfLift.toPx() else 0f },
            if (reduced) snap() else spring(dampingRatio = 1f, stiffness = 280f), label = "shelf-lift",
        )
        val maxScroll = with(density) { metrics.scrollFor(rows - 1, rows).toPx() }.coerceAtLeast(0f)
        LaunchedEffect(maxScroll) { scroll.updateBounds(0f, maxScroll) }
        val pastShelf by remember(collapsePx) { derivedStateOf { scroll.value > collapsePx / 2 } }
        val decay = rememberSplineBasedDecay<Float>()
        LaunchedEffect(target, dragged) {
            if (dragged) return@LaunchedEffect
            if (reduced) scroll.snapTo(target)
            // A spring keeps its velocity when a quick second press retargets it mid-flight. At 170
            // a row took about 300 ms to get 90% of the way and half a second to settle.
            else scroll.animateTo(target, spring(dampingRatio = 1f, stiffness = 280f))
        }

        // The folder open, or under its app's menu.
        val openFolder = (overlay as? Overlay.Folder)?.id ?: (overlay as? Overlay.AppMenu)?.inFolder
        val folderOpen = overlay is Overlay.HiddenApps || openFolder != null
        val ccOpen = overlay is Overlay.ControlCenter
        var sheetIn by remember { mutableStateOf(false) }
        var sheetWarm by remember { mutableStateOf(false) }
        // Folders open on Home frosted, as on tvOS; Control Center keeps Home sharp, dimmed.
        val backdropFrost by animateFloatAsState(
            if (folderOpen) 1f else 0f,
            tween(320, easing = Motion.EaseOut), label = "backdrop-frost",
        )
        val backdropVeil by animateFloatAsState(
            if (ccOpen) 1f else 0f,
            tween(320, easing = Motion.EaseOut), label = "backdrop-veil",
        )
        // With Control Center open, Home is still: once the panel is in, a picture of it stands in
        // for it, one full-screen image a frame instead of every tile again under the panel
        // (MiTV-MFTR0: GPU 18-21 ms a frame drawing Home under it, as against 9-15 ms frosted).
        // Taken again now and then for the clock. Not before Android 7: on Android 6 the picture's
        // ImageReader surface leaves a RenderNode that the finalizer thread later frees together
        // with GPU layers, and hwui aborts with "Wrong thread!" (MiTV4-ANSM0, Android 6.0.1,
        // issue #466: the reporter rebuilt the same steps in a small app and got the same 16 frames).
        val homeLayer = rememberGraphicsLayer()
        var homeShot by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(ccOpen) {
            homeShot = null
            if (!ccOpen || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return@LaunchedEffect
            delay(HOME_SHOT_AFTER_MS)
            while (true) {
                homeShot = runCatching { homeLayer.toImageBitmap() }.getOrNull()
                delay(HOME_SHOT_EVERY_MS)
            }
        }

        // "Follow App": the grid (Home's second page) keeps the light of the app the shelf was
        // left on. The owner wants that page to show the first page's focused wallpaper rather
        // than change as the focus moves among the grid's own apps (2026-11-13). Coming back to
        // the shelf and stepping to another app updates it, so the next visit shows that one.
        var shelfFocusKey by remember { mutableStateOf<String?>(null) }
        SideEffect { if (!inGrid && focusedKey != null) shelfFocusKey = focusedKey }
        val ambientApp = (if (inGrid) apps.firstOrNull { it.key == shelfFocusKey } else null)
            ?: apps.getOrNull(focusedIndex) ?: apps.firstOrNull()
        // "Each App" (Personalize): the picture chosen for the tile in focus, by the tile's place —
        // 1 is the leftmost — so it stays when the owner puts another app there. Only the first
        // row's tiles have one, up to six of them: the tiles that fall to the second row (the fifth
        // and sixth on a four-a-row Home, the sixth on a five-a-row one) leave the picture where it
        // was and Home keeps showing it, rather than taking the focused app's own light — the owner
        // asked the background not to follow the app there (MiTV-MFTR0). The first row bakes as
        // soon as Home has it, so moving along it finds each picture ready.
        val perAppSlots = minOf(columns, Wallpapers.PER_APP_SLOTS)
        val perAppSlot = focusedIndex.takeIf { it in 0 until perAppSlots }?.plus(1)
        // Tile 1 is where Home opens, so it is what shows before any tile has had the focus.
        var shownSlot by remember { mutableStateOf(1) }
        LaunchedEffect(perAppSlot) {
            if (perAppSlot != null) {
                shownSlot = perAppSlot
                Wallpapers.notePerAppShown(perAppSlot)
            }
        }
        // A narrower row (four a row, say) moves tiles 5 and 6 to the second row, where they have no
        // picture of their own: the last first-row tile's picture stands in until the focus leaves
        // the row, and stays when it does.
        LaunchedEffect(perAppSlots) {
            if (shownSlot > perAppSlots) {
                shownSlot = perAppSlots
                Wallpapers.notePerAppShown(perAppSlots)
            }
        }
        LaunchedEffect(Wallpapers.selectedId, apps, perAppSlots) {
            if (Wallpapers.selectedId == Wallpapers.PER_APP) {
                Wallpapers.preparePerApp((1..perAppSlots).toList())
            }
        }
        // The first-row tile the focus last moved to, and for which row the mode was noted. Only a
        // move to another first-row tile deals a picture: leaving the row for the grid (or a lower
        // shelf row) and coming back to the same tile must keep the picture already on screen
        // rather than draw a fresh film or image-host picture (the owner, 2026-12-15).
        var drawnTile by remember { mutableStateOf<Pair<String, Int>?>(null) }
        LaunchedEffect(Wallpapers.selectedId) {
            if (Wallpapers.selectedId != Wallpapers.PER_APP) drawnTile = null
        }
        LaunchedEffect(Wallpapers.selectedId, perAppSlot) {
            if (Wallpapers.selectedId == Wallpapers.PER_APP) perAppSlot?.let {
                val key = Wallpapers.selectedId to it
                if (drawnTile == key) return@let
                drawnTile = key
                Wallpapers.preparePerApp(listOf(it))
                // A tile of the image host or of "Daily Photo" shows the next picture dealt for
                // it in advance: stepping along the row changes the picture with the tile in the
                // same frame, with no network wait (the owner, 2026-11-04; pools 2026-11-13).
                Wallpapers.noteTileShown(it)
            }
        }
        // Pictures kept by package name before this build: moved to the tiles their apps hold now.
        LaunchedEffect(apps, perAppSlots) {
            Wallpapers.adoptPerAppByPackage(apps.take(perAppSlots).map { it.packageName })
        }
        // Only in "Each App" does a tile's own picture stand for the wallpaper. Read regardless of
        // the mode, a cache left over from a stay in it showed each tile's picture under any
        // wallpaper chosen — and the plate changed colour with every tile stepped (2026-11-06).
        val inPerApp = Wallpapers.selectedId == Wallpapers.PER_APP
        val perAppPicture = if (inPerApp) Wallpapers.perAppBackdrop(shownSlot) else null
        val perAppGlass = if (inPerApp) Wallpapers.perAppFrosted(shownSlot) else null
        // "Follow Tile": the plate keeps one glass while the mode shows. Taking each tile's own
        // made it change colour with every tile stepped to — and re-bake itself each time, a
        // plate's worth of work on every step (the owner, 2026-11-06). Frozen at the first tile's,
        // the one Home opens on — taken once, on entering the mode, and not again: every tile on
        // the image host is re-baked when a new picture is dealt (a tile stepped to deals one), so
        // following the first tile's re-bakes changed the plate at every step, and the swap's
        // moment before the new bake is ready showed the plate blank (the owner, 2026-11-06). It
        // lets go when another wallpaper is chosen.
        //
        // Emby does the same: as the main wallpaper (a new film every turn or dot) and as the
        // first tile its picture changes while the mode stays put. Following each film re-baked
        // the plate and showed as a flash on the top row; the plate keeps the glass it opened
        // with, as the image host's tile does (the owner, 2026-12-15).
        var plateGlass by remember(Wallpapers.selectedId) { mutableStateOf<ImageBitmap?>(null) }
        val firstTileGlass = Wallpapers.perAppFrosted(1)
        val firstTileEmby = Wallpapers.perAppChoice(1) == Wallpapers.EMBY
        // Only an Emby film's own glass: switching to Emby from another wallpaper keeps the
        // previous wallpaper's frosted until the film is baked, and that one must not be frozen.
        val embyGlass = Wallpapers.frosted?.takeIf { Wallpapers.backdrop != null && Wallpapers.embyGlassReady }
        fun plateSource(): ImageBitmap? = when (Wallpapers.selectedId) {
            // A first tile that chose the library has no glass of its own: the plate freezes on
            // the film's glass, never on the glass of a tile it may hold while a new film loads.
            Wallpapers.PER_APP -> if (firstTileEmby) embyGlass else firstTileGlass
            Wallpapers.EMBY -> embyGlass
            else -> null
        }
        SideEffect {
            if (plateGlass == null) plateSource()?.let { plateGlass = it }
        }
        if (plateGlass == null) plateSource()?.let { plateGlass = it }
        // A tile whose choice moves — the aerial films or the owner's videos — plays behind Home
        // (the owner, 2026-11-06): the still baked from it stands in until the film's first frame,
        // and comes back as the focus moves to a tile that does not play.
        val tileFilm = if (Wallpapers.selectedId == Wallpapers.PER_APP)
            Wallpapers.perApp[shownSlot]?.takeIf { it == Wallpapers.LIVE || Wallpapers.isVideo(it) } else null
        // A library tile plays like the main Emby wallpaper: its staged film can run its trailer
        // and the thirty-second turn applies. It takes precedence over the plain PER_APP id.
        val filmId = if (Wallpapers.embyActive) Wallpapers.EMBY else (tileFilm ?: Wallpapers.selectedId)
        // Personalize and Control Center leave the wallpaper playing under them, rather than
        // stopping it on a frame (the owner asked for it: the background went black under the
        // sheet). The owner's videos got this in web8; the aerial film joins them (2026-11-11):
        // filmMoves below no longer stops it under these two panels, filmHolds is the videos' own.
        val filmUnderPanel = overlay is Overlay.Wallpaper || overlay is Overlay.ControlCenter
        val filmHolds = Wallpapers.isVideo(filmId) && filmUnderPanel

        val dragState = rememberDraggableState { delta ->
            dragged = true
            scope.launch(start = CoroutineStart.UNDISPATCHED) { scroll.snapTo(scroll.value - delta) }
        }
        // A moving wallpaper's film, under everything; it moves on the shelf with nothing over it
        // (in two rows the second row too, which is on screen over the same film, issue #810), and
        // under the two settings panels, which leave it playing rather than stopping on a frame.
        // Beside Home rather than in it: Home is not drawn (alpha 0) under a whole frost or once
        // its picture stands in under Control Center, and a SurfaceView in a layer that is not
        // drawn cuts no hole in the window, so the paused film showed as the window's black
        // (Xiaomi MiTV-MFTR0, the aerial wallpaper under Control Center).
        val filmMoves = vm.filmFront && (overlay == Overlay.None || filmUnderPanel) &&
            !vm.screensaverVisible && !pastShelf && !inGrid && moving == null
        // The owner's own videos are set to play all the time (the owner, 2026-11-04): a key does not
        // stop them, and neither does the scroll — stopping on the second row and rising back to the
        // first let the player go and opened another, and the screen was black for the moment
        // between (a released SurfaceView is a hole in the window, Xiaomi MiTV-MFTR0).
        val videoMoves = vm.filmFront && !vm.screensaverVisible
        val sourceInput = Wallpapers.sourceInput
        // The Emby wallpaper set to play its film's trailer once the shelf has been quiet for
        // twenty seconds. A key or the grid stops it on the still backdrop.
        // Auto-trailer and the thirty-second turn belong to the main Emby wallpaper only. A tile
        // in "Each App" holds its own film until the focus moves, so turning there would replace
        // a tile's film behind the viewer's back (the owner, 2026-12-14).
        val embyMain = Wallpapers.selectedId == Wallpapers.EMBY
        val embyMoves = embyMain && filmId == Wallpapers.EMBY && Emby.autoTrailer()
        // The media-library wallpaper turns to the row's next film every thirty seconds while Home
        // is in front. A sheet, a launch or the screensaver skips the tick, and so does Home being
        // behind an app: turning there only showed a fresh picture the moment Home came back, on
        // top of the one it had just dealt (the owner, 2026-12-13: two pictures in a blink).
        val embyCarousel = embyMain && filmId == Wallpapers.EMBY
        val embyCanTurn by rememberUpdatedState(
            !vm.screensaverVisible && overlay == Overlay.None && moving == null && windowFocused,
        )
        LaunchedEffect(embyCarousel) {
            if (!embyCarousel) return@LaunchedEffect
            while (true) {
                delay(EMBY_TURN_MS)
                if (embyCanTurn) Wallpapers.turnEmby()
            }
        }
        // Whether a film plane is on screen this frame: the picture goes fully opaque the moment
        // one is gone, rather than fading in over a surface that is no longer there — a black
        // flash on every tile stepped off a video (the owner, 2026-11-06).
        val filmPlane = filmId == Wallpapers.LIVE || Wallpapers.isVideo(filmId) || sourceInput != null ||
            embyMoves
        // Nothing over Home blurs it: a paused film stays (why: at LiveWallpaper below).
        val filmStandsIn = overlay == Overlay.None || overlay is Overlay.ControlCenter || overlay is Overlay.Wallpaper ||
            (overlay is Overlay.AppMenu && overlay.inFolder == null)
        when {
            filmId == Wallpapers.LIVE -> LiveWallpaper(
                moving = filmMoves,
                keep = vm.filmFront && (!vm.screensaverVisible || filmSaver),
                cover = filmCover,
                hold = filmSaver && vm.filmFront,
                // Control Center, Personalize and an app's menu on Home leave Home sharp (dimmed,
                // above the sheet, beside the menu): the paused film stays. Swapped for its picture
                // there, the background jumped (another plane and processing; a key frame a second
                // off where the exact frame did not decode, Xiaomi MiTV-MFTR0 and TCL MT5879); the
                // menu flashed so as it opened (the owner, MFTR0). In a folder Home is frosted.
                standIn = filmStandsIn,
                panel = overlay != Overlay.None,
                otherFormatSaver = vm.screensaverVisible && !filmSaver && Wallpapers.screensaver == ScreensaverMode.Aerial &&
                    !AerialFormats.screensaverCarriesWallpaper(appContext),
                lastInputAt = { vm.lastInputAt },
                copyOnLeave = tileFilm == null,
                live = liveFilm,
            )
            // The player and its surface stay from one film's wallpaper to the next: it switches
            // them inside itself (VideoWallpaper), so a step between video tiles does not go
            // through the window's black while another player opens.
            Wallpapers.isVideo(filmId) -> VideoWallpaper(
                moving = videoMoves,
                // The screensaver carries this player on (filmSaver): do not let go of it, or the
                // surface leaves a black hole and release() rolls to another film on the way back.
                keep = vm.filmFront && (!vm.screensaverVisible || filmSaver),
                hold = filmHolds || (filmSaver && vm.filmFront),
                cover = filmCover,
                filmsId = filmId,
                copyOnLeave = tileFilm == null,
                lastInputAt = { vm.lastInputAt },
                live = videoLiveFilm,
            )
            sourceInput != null -> SourceWallpaper(sourceInput, show = vm.resumed && !vm.screensaverVisible, cover = filmCover)
            embyMoves -> EmbyWallpaper(
                moving = filmMoves,
                // The screensaver is its own show: the film goes and its backdrop stands in.
                keep = vm.filmFront && !vm.screensaverVisible,
                hold = filmUnderPanel,
                cover = filmCover,
                film = Wallpapers.embyFilm,
                lastInputAt = { vm.lastInputAt },
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .draggable(
                    dragState,
                    Orientation.Vertical,
                    enabled = gridEnabled && rows > 1,
                    onDragStopped = { velocity ->
                        if (!reduced) scroll.animateDecay(-velocity, decay)
                    },
                )
                // While moving an app, a tap on empty space ends the move, as OK does.
                .pointerInput(Unit) { detectTapGestures { if (movingNow != null) vm.endMove() } }
                .graphicsLayer {
                    // Under the frost once it is whole, Home is not drawn at all: on MFTR0 the
                    // picture, plate and tiles cost the GPU as much again as the panel over them.
                    alpha = if (backdropFrost > 0.999f || homeShot != null) 0f else 1f
                }
                // Recorded while Control Center is open, for the picture that stands in for Home.
                .drawWithContent {
                    if (ccOpen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        homeLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(homeLayer)
                    } else if (sheetIn) {
                        // Under Personalize's settled sheet, only what shows above it.
                        clipRect(bottom = size.height - SheetCovers.toPx()) { this@drawWithContent.drawContent() }
                    } else drawContent()
                },
        ) {
            // The glass plate under the top row (tvOS 26), the row's full width however few apps
            // there are, which sit at its left: sized to three apps it read as a stray panel (#284).
            // In two rows it holds both: under the top row alone, the second sat beside it on the
            // bare wallpaper, as if left off the shelf.
            val plate = if (apps.isEmpty() || !AerialSettings.homePlate) null else with(density) {
                val second = if (metrics.shelfRows > 1) metrics.shelfSecond else 0.dp
                Rect(
                    (metrics.margin - PlatePadH).toPx(),
                    (metrics.topRowY - PlatePadV).toPx(),
                    (metrics.margin + metrics.pitchX * (columns - 1) + metrics.tileW + PlatePadH).toPx(),
                    (metrics.topRowY + metrics.tileH + PlatePadV + metrics.firstGap + second).toPx(),
                )
            }
            // The film plane's kind changed — a film to a still picture, an input to a film: the
            // plane is rebuilt, so the picture shows at once rather than a black window until the
            // new film's first frame. Between two of the owner's videos the plane stays, and
            // VideoWallpaper cuts them inside itself, with no dip to the poster (2026-11-06).
            val filmBranch = when {
                filmId == Wallpapers.LIVE -> 1
                Wallpapers.isVideo(filmId) -> 2
                sourceInput != null -> 3
                embyMoves -> 4
                else -> 0
            }
            LaunchedEffect(filmBranch) { filmCover.snapTo(0f) }
            // The aerial film's own glass for the grid: the one playing or stopped, else the one
            // the picture was taken from.
            val pictureClip = remember(Wallpapers.backdrop) { Wallpapers.livePictureSpot()?.first }
            val clip = if (Wallpapers.selectedId == Wallpapers.LIVE) liveFilm.film?.id ?: pictureClip else null
            LaunchedEffect(clip) { Wallpapers.showClipGlass(clip) }
            val clipGlass = Wallpapers.clipGlass?.takeIf { it.first == clip }?.second
            // The app's artwork is the picture ONLY in "Follow App" (and for a "Follow Tile"
            // tile with no picture of its own). It used to be the unconditional fallback, so
            // choosing Aerial, "Follow Tile" or the image host — all of which leave the
            // backdrop null for a bake or a download — flashed the same fuzzy first app's
            // artwork for a frame or two (the owner, 2026-11-12). Those modes now hold the
            // last real wallpaper picture instead until their own picture is baked.
            val followsApp = Wallpapers.selectedId == Wallpapers.AUTO ||
                (Wallpapers.selectedId == Wallpapers.PER_APP && perAppPicture == null && !Wallpapers.embyActive)
            val wallpaperPicture = perAppPicture ?: Wallpapers.backdrop
            val autoArt = ambientApp?.art?.backdrop.takeIf { followsApp }
            var heldWallpaper by remember { mutableStateOf<ImageBitmap?>(null) }
            SideEffect { if (wallpaperPicture != null) heldWallpaper = wallpaperPicture }
            val rawBackdrop = wallpaperPicture ?: autoArt ?: heldWallpaper
            // "Follow App" changes the sharp picture with every step of the focus. The plate
            // used to re-bake its full-size glass on each step, so it blinked; one small glass
            // is kept for the whole stay instead. The same serves a "Follow Tile" tile with no
            // picture of its own (its default is "Follow App" now).
            //
            // The grid — Home's second page, once scrolled down — draws this glass over the whole
            // screen, not the sharp picture. Keeping one glass frozen here left that page showing
            // the first app's light whichever tile had the focus (the owner, 2026-11-13). So the
            // grid's glass follows the focus too, while the plate below still keeps the first one:
            // re-scaling the app's light to 320×180 costs little, and a plate that changed at
            // every step is what used to blink (2026-11-06).
            var autoGlass by remember { mutableStateOf<ImageBitmap?>(null) }
            var plateAutoGlass by remember { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(followsApp, autoArt) {
                if (!followsApp || autoArt == null) {
                    autoGlass = null
                    plateAutoGlass = null
                    return@LaunchedEffect
                }
                val glass = withContext(Dispatchers.Default) {
                    android.graphics.Bitmap.createScaledBitmap(autoArt.asAndroidBitmap(), 320, 180, true).asImageBitmap()
                }
                autoGlass = glass
                if (plateAutoGlass == null) plateAutoGlass = glass
            }
            HomeBackground(
                // The chosen wallpaper; in "Each App" the focused tile's own picture, and in
                // "Follow App" mode, light from the focused app.
                backdrop = rawBackdrop,
                frosted = when {
                    perAppPicture != null -> perAppGlass
                    else -> Wallpapers.frosted.takeIf { Wallpapers.backdrop != null } ?: autoGlass
                },
                plate = plate,
                scroll = { scroll.value },
                collapse = collapsePx,
                // A film plane gone: the picture is opaque from that frame, not a frame later.
                cover = { if (filmPlane) filmCover.value else 0f },
                // An input's picture gets the shade a picture has; in the grid it gives way to the
                // glass, as any wallpaper does (it cannot be blurred). Not a film, moving or not
                // (the owner, 2026-10-29): since the aerial wallpaper keeps moving under keys
                // (Wallpapers.keepsMoving) it was still shaded here, a full-screen draw each frame
                // (Xiaomi MiTV-MFTR0: GPU 9.8 -> 6.9 ms a frame moving focus over the film).
                shadeMoving = sourceInput != null,
                filmStopped = { filmStopped },
                toSaver = { toSaver.value },
                // A tile's film keeps the plate's glass fixed at the frozen one: the plate would
                // otherwise take each tile's own and change colour with every step, re-baking as
                // it went (the owner, 2026-11-06). Only while a film plays — the film plate is
                // see-through by design (FILM_FROST); a still tile keeps the opaque still plate,
                // whose glass is frozen all the same. Before the freeze is in, the tile's own
                // glass stands in.
                filmGlass = when {
                    plateGlass != null && filmPlane -> plateGlass
                    perAppPicture != null && filmPlane -> perAppGlass
                    // The Emby film has no frame of its own to frost: its backdrop, already baked
                    // as the wallpaper's glass, is the plate's, so the plate stays glass.
                    else -> if (embyMoves) Wallpapers.frosted
                    else (Wallpapers.filmFrost ?: Wallpapers.frosted)
                        .takeIf { Wallpapers.moves() && Wallpapers.backdrop != null }
                },
                plateGlass = plateGlass ?: plateAutoGlass,
                saverImage = saverImage,
                saverReveal = { saverReveal.value },
                saverPush = { saverPush.value },
                lift = { lift },
                wallpaper = if (perAppPicture != null) "perapp:$shownSlot" else Wallpapers.selectedId,
                glassAwaitsStop = Wallpapers.selectedId == Wallpapers.LIVE && clipGlass == null,
                gridGlass = clipGlass,
                // The same holds for a "Follow Tile" tile with no picture of its own: its default
                // follows the app's light, so its grid glass must follow the focus too.
                glassFollowsFocus = followsApp,
                // The picture's bottom edge sits on the middle of the first tile row and stays
                // there: the rows' scroll and the shelf's lift are left out on purpose, so the
                // picture is the same size whatever Home is doing (it swelled out of the corner
                // as Home settled when it followed them — the owner, 2026-12-12).
                posterBottom = { with(density) { (metrics.topRowY + metrics.tileH * 0.5f).toPx() } },
                // The Emby wallpaper keeps the top right corner and fills the rest with its blur
                // unless that is switched off, where the picture fills the screen as any other
                // wallpaper does (the owner, 2026-12-12: only Emby, and behind a switch).
                poster = filmId == Wallpapers.EMBY && !Emby.fullBackground(),
                // Any Emby picture slides the old one off: the main wallpaper as a dot advances,
                // and a tile that chose the library as the focus steps along it. Only a photo bed
                // dissolves in (the owner, 2026-12-14).
                push = Wallpapers.embyActive,
                // Dots run left to right: the next one pushes in from the right, the previous
                // one from the left (the owner, 2026-12-13).
                pushDirection = Wallpapers.embyPickStep,
            )

            // Before Android 7 there is no picture of Home under Control Center (issue #466), so the
            // GPU draws every tile again under the panel each frame. Lite there once let the clock and
            // tiles fade out under the veil; Home looked gone behind the panel (issue #823), so they stay.
            //
            // In the grid, rows scrolled past used to leave their bottom edge at the top of the
            // screen: only the window edge cut them, so the tail of a row already gone by sat on the
            // clock. The cut sits halfway between the status pill's bottom (28 dp in, 34 tall) and
            // the top of the row that rests, so the gap under the pill stays whole and the tail of
            // any row above it is cut in that gap (the owner, 2026-12-04).
            val rowAboveTop = metrics.restY - metrics.pitchY
            val topCutPx = with(density) { ((62.dp + rowAboveTop) / 2f).toPx() }
            Box(Modifier.fillMaxSize()) {
            // The dim wash is a diagonal shade from the screen's own top-left corner, behind
            // everything on Home, so it has no visible rectangle and does not scroll with the rows.
            EmbyCornerDim(
                visible = Wallpapers.embyActive && Emby.showDim(),
                modifier = Modifier.graphicsLayer {
                    alpha = 1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f)
                },
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .offset { IntOffset(0, -scroll.value.roundToInt()) },
            ) {
                val clockRight = AerialSettings.clockRight
                // The large clock stands over the top row; the small one is the time and weather in
                // one line, top left or beside the pill, so the wallpaper keeps the screen.
                if (embySpot) {
                    ShelfEmbySpot(
                        logo = Wallpapers.embyLogo,
                        name = Wallpapers.embyInfo?.name,
                        nameMode = nameMode,
                    info = Wallpapers.embyInfo?.takeIf { Emby.showInfo() },
                    alignEnd = clockRight,
                    maxWidth = embyMaxWidth,
                    maxHeight = embyMaxHeight,
                    playRequester = playRequester,
                    downRequester = apps.firstOrNull()?.let { requester(it.key) },
                    modifier = Modifier
                        .diagLayer("emby-logo")
                        .align(if (clockRight) Alignment.TopEnd else Alignment.TopStart)
                            .padding(horizontal = metrics.margin)
                            // The pill starts at 28 dp and centres its 17 dp icons in a 34 dp row,
                            // so an icon's top edge is 36.5 dp down — line the logo / title up with
                            // that, not with the pill's own box (the owner, 2026-12-11).
                            .padding(top = 36.5.dp)
                            .graphicsLayer {
                                alpha = 1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f)
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            },
                    )
                } else if (AerialSettings.largeClock && !embyInfoPending) {
                    ShelfClock(
                        now = now,
                        alignEnd = clockRight,
                        modifier = Modifier
                            .diagLayer("clock")
                            .align(if (clockRight) Alignment.TopEnd else Alignment.TopStart)
                            .padding(horizontal = metrics.margin)
                            .padding(top = metrics.clockY)
                            // No offscreen buffer while it fades: it would be the clock's capBox, and the
                            // Chinese, the icon and the shadows above and below it were cut off (#727).
                            .graphicsLayer {
                                alpha = 1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f)
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            },
                        toSaver = { clockToSaver.value },
                        saving = vm.screensaverVisible,
                        away = carrying,
                    )
                } else if (!clockRight && !embyInfoPending) {
                    CornerClock(
                        now = now,
                        modifier = Modifier
                            .diagLayer("clock")
                            .padding(start = metrics.margin, top = 28.dp)
                            .graphicsLayer {
                                alpha = 1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f)
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                            },
                        toSaver = { toSaver.value },
                        saving = vm.screensaverVisible,
                    )
                }
            }
            // The tiles, cut at topCutPx: the clock above stays whole even when it sits high.
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        clipRect(top = topCutPx) { this@drawWithContent.drawContent() }
                    }
                    .offset { IntOffset(0, -scroll.value.roundToInt()) },
            ) {

                // The rows below the shelf stay out of sight until Home scrolls to them: in one row
                // unless set to peek; in two rows always, as the second row already shows there are more.
                val hiddenFrom = when {
                    !oneRow -> columns * 2
                    !peek -> columns
                    else -> Int.MAX_VALUE
                }
                apps.forEachIndexed { index, app ->
                    key(app.key) {
                        val (x, y) = metrics.slot(index, onTop = !inGrid)
                        val slotPx = with(density) { IntOffset(x.roundToPx(), y.roundToPx()) }
                        val slot = animateIntOffsetAsState(
                            slotPx,
                            spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
                            label = "slot",
                        )
                        val saverFade = { ((toSaver.value - 0.05f * (index % columns)) / 0.6f).coerceIn(0f, 1f) }
                        AppTile(
                            app = app,
                            width = metrics.tileW,
                            height = metrics.tileH,
                            focusRequester = requester(app.key),
                            enabled = gridEnabled,
                            moving = moving == app.key,
                            opacity = { 1f - saverFade() },
                            onFocused = {
                                focusedKey = app.key
                                lastFocusedIndex = index
                                pillFocused = false
                            },
                            onClick = { bounds ->
                                val mover = moving
                                if (mover == null) {
                                    val folder = app.folder
                                    if (folder == null) onLaunch(app, bounds)
                                    else {
                                        // Closing the folder comes back to its tile.
                                        focusAfterOverlay = app.key
                                        indexAfterOverlay = index
                                        vm.overlay = Overlay.Folder(folder.id)
                                    }
                                }
                                // While moving, tapping a tile puts the app there; tapping the app
                                // itself is done.
                                else if (mover == app.key) vm.endMove()
                                else {
                                    vm.moveBy(index - apps.indexOfFirst { it.key == mover })
                                    runCatching { requester(mover).requestFocus() }
                                }
                            },
                            onLongPress = { bounds ->
                                // Nothing to rearrange in Kids and Elders mode (#1013), nor on a locked Home.
                                if (moving == null && !Restricted.active && !vm.noteHomeLocked()) {
                                    focusAfterOverlay = app.key
                                    indexAfterOverlay = index
                                    vm.overlay = Overlay.AppMenu(app.key, bounds ?: Rect.Zero)
                                }
                            },
                            modifier = Modifier
                                .diagLayer("tiles")
                                // Lifted on the shelf with the plate; the clock above stays put.
                                .offset { slot.value - IntOffset(0, lift.roundToInt()) }
                                // Into the screensaver, the apps go left to right, sinking a little.
                                // Opacity lives in the tile's own layers: another layer around it dropped
                                // the focus zoom and rounded clip on Android 9 (issue #725).
                                .offset { IntOffset(0, (saverFade() * 18.dp.toPx()).roundToInt()) }
                                .then(
                                    if (index >= hiddenFrom) Modifier.graphicsLayer {
                                        alpha = (scroll.value / collapsePx * 2.5f).coerceIn(0f, 1f)
                                        // No offscreen buffer: it would clip the focus frame to the tile.
                                        compositingStrategy = CompositingStrategy.ModulateAlpha
                                    } else Modifier,
                                ),
                            rowEnd = index % columns == columns - 1 || index == apps.lastIndex,
                            // Down from the shelf keeps the film on screen: land on the dot that
                            // is lit for the current wallpaper, not always the first one (the
                            // owner, 2026-12-13). showEmbyPick is a no-op on that same dot.
                            downFocusRequester = if (showDots && index / columns == lastShelfRow)
                                dotRequesters.getOrNull(
                                    Wallpapers.embyPicks.indexOfFirst { it.id == Wallpapers.embyFilm }
                                        .coerceAtLeast(0)
                                ) else null,
                            // On the glass plate only with every name shown (an earlier build showed
                            // the focused one alone there, but it sat oddly on the glass).
                            showName = plate == null || index >= columns * metrics.shelfRows || plateNames,
                            nameOnPlate = plate != null && index < columns * metrics.shelfRows,
                        )
                    }
                }
            }
            }
        }

        homeShot?.let { shot -> Canvas(Modifier.fillMaxSize()) { drawImage(shot) } }
        PanelBackdrop(Wallpapers.frosted.takeIf { Wallpapers.backdrop != null }, { backdropFrost }, { backdropVeil })

        // The pill holds only the network and Control Center. The time joins it once the clock
        // above the top row has scrolled away, so the screen never shows the time twice. The small
        // clock on the right puts the time and weather just left of the pill.
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 28.dp, end = metrics.margin - 14.dp)
                .graphicsLayer { alpha = if (overlay is Overlay.ControlCenter) 0f else 1f },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!AerialSettings.largeClock && AerialSettings.clockRight && embySpot) {
                ShelfEmbySpot(
                    logo = Wallpapers.embyLogo,
                    name = Wallpapers.embyInfo?.name,
                    nameMode = nameMode,
                    info = Wallpapers.embyInfo?.takeIf { Emby.showInfo() },
                    alignEnd = true,
                    maxWidth = embyMaxWidth,
                    maxHeight = embyMaxHeight,
                    modifier = Modifier
                        .diagLayer("emby-logo")
                        .align(Alignment.Top)
                        // The row starts at 28 dp; drop the logo/title 8.5 dp so its top lines up
                        // with the pill's 17 dp icons centred in the row's 34 dp height.
                        .padding(top = 8.5.dp, end = 14.dp)
                        .graphicsLayer {
                            alpha = 1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f)
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                )
            } else if (!AerialSettings.largeClock && AerialSettings.clockRight && !embyInfoPending) {
                CornerClock(
                    now = now,
                    modifier = Modifier
                        .diagLayer("clock")
                        .padding(end = 14.dp)
                        .graphicsLayer {
                            alpha = 1f - (scroll.value / collapsePx * 1.6f).coerceIn(0f, 1f)
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                    toSaver = { toSaver.value },
                    saving = vm.screensaverVisible,
                )
            }
            StatusPill(
                now = now,
                network = vm.network,
                showTime = !embyLeadingTime && !embySpot && (if (dragged) pastShelf else inGrid),
                leadingTime = embyLeadingTime,
                enabled = gridEnabled && moving == null,
                focusRequester = pillRequester,
                modifier = Modifier
                    .diagLayer("pill")
                    // Down goes back to the top-row tile Up came from, not to the nearest one,
                    // which under the pill is the last of the row (issue #703). Left and right do
                    // too: an elder who strayed up here pressed them and nothing moved (#1215).
                    // Without that tile, left is the row's last and right its first.
                    .focusProperties {
                        // Unfocusable unless the pill already holds focus or an Up press in the
                        // top row has just opened it: initial focus, focus restored after another
                        // app or a screensaver, and focus falling back when a tile disappears must
                        // never land on the pill (owner, 2026-12-15).
                        canFocus = pillFocused ||
                            (gridEnabled && moving == null && SystemClock.uptimeMillis() <= pillEntry.allowedUntil)
                        val key = focusedKey
                        val rowEnd = minOf(apps.size, columns) - 1
                        if (key != null && apps.indexOfFirst { it.key == key } in 0..rowEnd) {
                            down = requester(key); left = requester(key); right = requester(key)
                        } else if (rowEnd >= 0) {
                            left = requester(apps[rowEnd].key); right = requester(apps[0].key)
                        }
                    }
                    .graphicsLayer {
                        alpha = 1f - (toSaver.value * 2f).coerceIn(0f, 1f)
                        // No offscreen buffer: it would cut the focused pill's 8% growth to a box.
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                onFocused = { gained ->
                    // The window hands its first focus to the top-most control; the top row is where Home starts.
                    if (gained) {
                        if (focusedKey == null) {
                            if (apps.isNotEmpty()) focusApp(0)
                        } else if (pillFocused || SystemClock.uptimeMillis() <= pillEntry.allowedUntil) {
                            pillFocused = true
                        } else {
                            // Not asked for by an Up press: give the focus straight back to the tile.
                            pillFocused = false
                            focusApp(if (focusedIndex >= 0) focusedIndex else lastFocusedIndex)
                        }
                    } else if (vm.overlay == Overlay.None && vm.movingKey == null) {
                        pillFocused = false
                    }
                },
                onClick = {
                    // A tap focuses the pill and opens Control Center in the same frame, before
                    // onFocused hears of it: note it here so focus comes back to the pill.
                    pillFocused = true
                    vm.overlay = Overlay.ControlCenter()
                },
            )
        }

        // Once per process, while Home is idle: Control Center, then Personalize, drawn for a few
        // frames, nearly transparent, so that their first opening is not their first draw (see
        // ControlCenter, WallpaperSheet).
        var ccWarm by remember { mutableStateOf(false) }
        LaunchedEffect(vm.loaded) {
            if (!vm.loaded || ControlCenterWarmed.done) return@LaunchedEffect
            while (true) {
                delay(CC_WARM_AFTER_MS)
                val idle = SystemClock.uptimeMillis() - vm.lastInputAt > CC_WARM_AFTER_MS
                if (idle && vm.overlay == Overlay.None && !vm.screensaverVisible && vm.resumed) break
            }
            ControlCenterWarmed.done = true
            ccWarm = true
            repeat(3) { withFrameNanos { } }
            ccWarm = false
            // A frame apart, so that the two first draws do not land in the same frame.
            withFrameNanos { }
            if (vm.overlay != Overlay.None) return@LaunchedEffect
            sheetWarm = true
            repeat(3) { withFrameNanos { } }
            sheetWarm = false
        }
        ControlCenter(
            visible = overlay is Overlay.ControlCenter,
            page = (overlay as? Overlay.ControlCenter)?.page ?: CcPage.Main,
            vm = vm,
            now = now,
            onOpen = { vm.overlay = Overlay.None; onOpen(it) },
            onClose = { vm.overlay = Overlay.None },
            warm = ccWarm,
            onShelf = !pastShelf,
        )

        FolderView(
            name = openFolder?.let { id -> apps.firstOrNull { it.folder?.id == id }?.label },
            apps = openFolder?.let { vm.folderApps[it] }.orEmpty(),
            visible = openFolder != null,
            enabled = overlay is Overlay.Folder,
            movingKey = moving?.takeIf { vm.movingInFolder != null },
            tileW = metrics.tileW,
            tileH = metrics.tileH,
            gap = metrics.gap,
            columns = columns,
            onLaunch = onLaunch,
            onLongPress = { app, bounds ->
                if (!vm.noteHomeLocked()) vm.overlay = Overlay.AppMenu(app.key, bounds ?: Rect.Zero, inFolder = openFolder)
            },
            onDismiss = { vm.overlay = Overlay.None },
        )

        val menu = overlay as? Overlay.AppMenu
        // A menu opened in a folder closes back to the folder.
        fun closeMenu() { vm.overlay = menu?.inFolder?.let { Overlay.Folder(it) } ?: Overlay.None }
        AppMenu(
            app = menu?.let { vm.entry(it.key) },
            anchor = menu?.anchor,
            inFolder = menu?.inFolder != null,
            folders = vm.folders(),
            onMove = { vm.startMove(it, menu?.inFolder) },
            onHide = { key ->
                closeMenu()
                vm.hide(key)
            },
            onInfo = { closeMenu(); onAppInfo(it) },
            onUninstall = { closeMenu(); onUninstall(it) },
            onUnpin = { key ->
                closeMenu()
                vm.entry(key)?.source?.let { vm.setSourcePinned(it, false) }
            },
            onResetIcon = { key ->
                closeMenu()
                vm.resetIcon(key)
            },
            onBootTarget = { key ->
                closeMenu()
                val entry = vm.entry(key)
                val source = entry?.source
                when {
                    source != null -> vm.chooseBootTarget(sourceId = source.id.takeIf { it != AerialSettings.bootSource })
                    entry != null -> vm.chooseBootTarget(pkg = key.takeIf { it != AerialSettings.bootApp })
                }
            },
            onSourceDevice = { id, device ->
                closeMenu()
                SourceLooks.chooseDevice(id, device)
            },
            onToFolder = { key, id ->
                val folderKey = vm.putInFolder(key, id)
                // From Home, focus goes to the folder the app went into.
                if (menu?.inFolder == null) focusAfterOverlay = folderKey
                closeMenu()
            },
            onOutOfFolder = { key ->
                vm.takeOutOfFolder(key)
                closeMenu()
            },
            onRenameFolder = { id, name ->
                vm.renameFolder(id, name)
                closeMenu()
            },
            onUngroup = { id ->
                vm.ungroup(id)
                closeMenu()
            },
            onDismiss = { closeMenu() },
        )

        // Over an open folder too, where an app can move as well (issue #1344).
        AnimatedVisibility(
            visible = moving != null,
            enter = fadeIn(tween(200, easing = Motion.EaseOut)) + slideInVertically(tween(260, easing = Motion.EaseOut)) { it / 2 },
            exit = fadeOut(tween(150, easing = Motion.EaseOut)) + slideOutVertically(tween(150, easing = Motion.EaseOut)) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp),
        ) {
            // Screens that can be touched also say how to move with a finger.
            val touch = LocalConfiguration.current.touchscreen != Configuration.TOUCHSCREEN_NOTOUCH
            BasicText(
                stringResource(if (touch) R.string.move_hint_touch else R.string.move_hint),
                style = Type.Body,
                modifier = Modifier
                    .liquidGlass(20.dp)
                    .height(40.dp)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }

        KidsSetupSheet(
            visible = overlay is Overlay.Kids,
            candidates = vm.kidsCandidates,
            onStart = {
                if (!Restricted.enabled) Restricted.chooseEnabled(true)
                Restricted.start()
                vm.overlay = Overlay.None
                vm.homeResetPending = true
                KidsWatch.poke()
            },
            onDismiss = { vm.overlay = Overlay.Wallpaper },
        )

        // Locked mid-panel (the day's time ran out with Control Center open): the lock is all there is.
        LaunchedEffect(kidsLock != null) {
            if (kidsLock != null && vm.overlay !is Overlay.Pin) vm.overlay = Overlay.None
        }
        KidsLockScreen(
            lock = kidsLock,
            pinOpen = overlay is Overlay.Pin,
            onParent = { right -> vm.overlay = Overlay.Pin(PinMode.Verify) { vm.overlay = Overlay.None; right() } },
            onLeave = { Restricted.suspend(); KidsWatch.poke() },
        )

        HiddenAppsSheet(
            visible = overlay is Overlay.HiddenApps,
            apps = vm.hiddenApps,
            onUnhide = { key ->
                vm.unhide(key)
                if (vm.hiddenApps.isEmpty()) vm.overlay = Overlay.Wallpaper
            },
            // Hidden apps are reached from Personalization, and Back returns there.
            onDismiss = { vm.overlay = Overlay.Wallpaper },
        )

        WallpaperSheet(
            visible = overlay is Overlay.Wallpaper,
            onSettled = { sheetIn = it },
            warm = sheetWarm,
            onDismiss = { vm.overlay = Overlay.ControlCenter() },
            hiddenCount = vm.hiddenApps.size,
            // "Each App" offers the tiles of Home's first row, by place — 1 at the left — since only
            // they change the picture: a narrower row gives fewer of them (Wallpapers.PER_APP_SLOTS).
            tiles = apps.take(perAppSlots).map { it.packageName to it.label },
            onHiddenApps = { vm.whenUnlocked { vm.overlay = Overlay.HiddenApps } },
            // Locking needs nothing; unlocking, the PIN where one is set.
            onHomeLock = { on ->
                if (on == AerialSettings.homeLocked) Unit
                else if (on) AerialSettings.chooseHomeLocked(true)
                else vm.whenUnlocked { AerialSettings.chooseHomeLocked(false); vm.overlay = Overlay.Wallpaper }
            },
            onKids = vm::setUpKidsMode,
            onStartScreensaver = {
                vm.overlay = Overlay.None
                onStartScreensaver()
            },
            onPin = { on ->
                if (on) vm.overlay = Overlay.Pin(PinMode.Create) { vm.overlay = Overlay.Wallpaper }
                // Kids mode cannot be left without a PIN: it goes with it.
                else vm.whenUnlocked { AerialSettings.choosePin(null); Restricted.chooseEnabled(false); vm.overlay = Overlay.Wallpaper }
            },
        )

        val pin = overlay as? Overlay.Pin
        PinPad(
            visible = pin != null,
            mode = pin?.mode,
            onDone = { pin?.onDone?.invoke() },
            onCancel = { vm.overlay = Overlay.None },
        )

        // Five film dots sit halfway between the bottom of the first row's plate and the screen's
        // bottom edge. They belong to the shelf: down in the grid they go away. Stepping onto one
        // switches the whole film block and holds the thirty-second turn while the dots have the
        // focus; leaving them lets the turn go on again.
        val plateBottom = metrics.topRowY + metrics.tileH +
            if (AerialSettings.homePlate && apps.isNotEmpty()) PlatePadV else 0.dp
        val dotTop = (plateBottom + maxHeight) / 2f - 8.dp
        // Down from the dots enters the grid at its first row, one step below the shelf.
        val gridStart = columns * metrics.shelfRows
        val gridRequester = apps.getOrNull(gridStart)?.let { requester(it.key) }
        if (showDots) {
            val picks = Wallpapers.embyPicks.take(5)
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = dotTop.coerceAtLeast(0.dp))
                    .height(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                picks.forEachIndexed { i, pick ->
                    // Light the dot of the film actually on the wallpaper, whichever path dealt it:
                    // a dot, the thirty-second turn or a refresh. Deriving from the film id keeps the
                    // highlight locked to the picture even while the picks are being redrawn.
                    val lit = pick.id == Wallpapers.embyFilm
                    Pressable(
                        onClick = { Wallpapers.showEmbyPick(i) },
                        focusRequester = dotRequesters.getOrNull(i),
                        enabled = gridEnabled,
                        // At the two ends, Left/Right behave like a tile's wall: the focus stays,
                        // a limit sound and a small bump say there is nothing beyond. Returning
                        // true consumes the key so Compose's default search cannot wander off.
                        onKey = { e ->
                            val atLeft = i == 0 && e.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DPAD_LEFT
                            val atRight = i == picks.lastIndex && e.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DPAD_RIGHT
                            if (atLeft || atRight) {
                                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                                    Sounds.limit()
                                    scope.launch {
                                        val nudge = dotNudges[i]
                                        nudge.snapTo(0f)
                                        nudge.animateTo(if (atLeft) -8f else 8f, tween(90, easing = Motion.EaseOut))
                                        nudge.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 520f))
                                    }
                                }
                                true
                            } else false
                        },
                        modifier = Modifier
                            .offset { IntOffset(dotNudges[i].value.roundToInt(), 0) }
                            .focusProperties {
                                up = playRequester
                                if (gridRequester != null) down = gridRequester
                                // Only the ends get a wall: the rest keep their normal left/right
                                // search so the remote can walk the row.
                                if (i == 0) left = FocusRequester.Cancel
                                if (i == picks.lastIndex) right = FocusRequester.Cancel
                            }
                            .onFocusChanged {
                                if (it.isFocused) {
                                    dotsFocused += 1
                                    Wallpapers.showEmbyPick(i)
                                } else {
                                    dotsFocused = (dotsFocused - 1).coerceAtLeast(0)
                                }
                            },
                    ) { state ->
                        // Keep the focusable box at 10.dp, but draw a dot half that size so the
                        // remote still has a comfortable target while the mark itself stays small.
                        // Focused, the dot itself stretches into a capsule twice as wide but the
                        // same height; no extra outline around the row.
                        Canvas(Modifier.size(width = 16.dp, height = 10.dp)) {
                            // One fixed radius for both states so the plain dot never changes size.
                            // The focused capsule is a single round rect (no stitched shapes: that
                            // seam showed as jaggies on the TV): 50% longer than the old 4r capsule,
                            // and 2 physical px shorter. Corner radius is half the height so the
                            // ends stay true half-circles. The wide canvas only gives the longer
                            // capsule room to draw; the focus target stays comfortable either way.
                            val r = 2.5.dp.toPx()
                            // Main Emby wallpaper: plain dots sit at 30% white, the dot of the
                            // film on screen and the remote-focused capsule at 70% (owner,
                            // 2026-12-15).
                            val alpha = if (state.focused || lit) 0.70f else 0.30f
                            if (state.focused) {
                                val w = 12.dp.toPx()
                                val h = r * 2f - 2f
                                drawRoundRect(
                                    color = Color.White.copy(alpha = alpha),
                                    topLeft = Offset((size.width - w) / 2f, (size.height - h) / 2f),
                                    size = Size(w, h),
                                    cornerRadius = CornerRadius(h / 2f),
                                )
                            } else {
                                drawCircle(
                                    color = Color.White.copy(alpha = alpha),
                                    radius = r,
                                )
                            }
                        }
                    }
                }
            }
        }

        NoticeBanner(vm.notice, Modifier.align(Alignment.TopCenter).padding(top = 24.dp), vm.noticeGlyph)

        Screensaver(visible = vm.screensaverVisible, apps = apps, now = now, skips = vm.screensaverSkips, carry = when {
                // A video wallpaper has its own player, not the aerials' LiveFilm: handing that
                // empty handle to FilmCarry was what blacked the screen out and left right doing
                // nothing (owner, 2026-11-14).
                filmSaver && Wallpapers.isVideo(filmId) -> SaverCarry.Video(videoLiveFilm)
                filmSaver -> SaverCarry.Film(liveFilm)
                stillCarry != null -> stillCarry
                else -> null
            },
        )
    }
}
