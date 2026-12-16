package app.orchard.tv.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.getSystemService
import app.orchard.tv.apps.AppCatalog
import app.orchard.tv.apps.FOLDER_KEY_PREFIX
import app.orchard.tv.apps.AppEntry
import app.orchard.tv.apps.AppNames
import app.orchard.tv.apps.CustomIcons
import app.orchard.tv.apps.IconLibrary
import app.orchard.tv.apps.OwnerIcons
import app.orchard.tv.apps.SourceDevice
import app.orchard.tv.apps.SourceIcons
import app.orchard.tv.apps.SourceLooks
import app.orchard.tv.apps.TileArtFactory
import app.orchard.tv.settings.AerialSettings
import app.orchard.tv.settings.KidsLock
import app.orchard.tv.settings.Restricted
import app.orchard.tv.settings.RestrictedKind
import app.orchard.tv.settings.RestrictedRules
import app.orchard.tv.guard.HomeGuardService
import app.orchard.tv.guard.KidsWatch
import android.os.SystemClock
import app.orchard.tv.system.Diagnostics
import app.orchard.tv.update.SelfCompile
import app.orchard.tv.system.currentNetwork
import app.orchard.tv.settings.FocusStyle
import app.orchard.tv.weather.Weather
import androidx.core.graphics.createBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.URLDecoder

/**
 * The page a phone opens after scanning the TV's QR code: choose a wallpaper and the screensaver,
 * send photos, give an app's tile a picture of one's own, and name the weather's city. Choosing
 * pictures or typing a place with a remote is slow; with a phone it is not.
 *
 * It listens on the local network while Aerial runs (see [listen]) at one fixed address,
 * http://<tv-ip>:8790/Aerial (the owner, 2026-11-13), so the page can be bookmarked once and
 * stays the same after a reinstall or a change of the TV's IP. A token address saved by an
 * older build is still accepted, so bookmarks made before this change keep working.
 */
class PhoneServer private constructor(
    private val context: Context,
    private val legacyToken: String?,
) : NanoHTTPD(PORT) {

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val prefixes = listOfNotNull("/$PATH", legacyToken?.let { "/$it" })
        // A whole segment: /AerialOther is not the panel, and /aerial is as good as /Aerial.
        val prefix = prefixes.firstOrNull { p -> uri.equals(p, true) || uri.startsWith("$p/", true) }
            ?: return text(Response.Status.NOT_FOUND, "Not found")
        val path = uri.substring(prefix.length).ifEmpty { "/" }
        return runCatching {
            // In Kids and Elders mode the page changes nothing without the parental PIN: anyone on
            // the network with the address (a child with a phone) could otherwise undo the mode.
            // The page sends it with each change once it is entered (header X-Aerial-Pin).
            if (session.method == Method.POST && path != "/api/kids/unlock" && (Restricted.active || path.startsWith("/api/kids/")) &&
                path != "/api/kids/start" && !pinOk(session.headers["x-aerial-pin"])
            ) return json(state().put("saved", false).put("kidsLocked", true))
            when {
                path == "/" -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page())
                session.method == Method.POST && path == "/api/kids/unlock" -> {
                    val ok = pinOk(form(session)["pin"])
                    json(state().put("saved", ok).put("pinRight", ok))
                }
                session.method == Method.POST && path == "/api/kids/allow" -> {
                    val minutes = form(session)["minutes"]?.toIntOrNull()
                    onMain { Restricted.allow(minutes?.takeIf { it > 0 }); KidsWatch.poke() }
                    json(state().put("saved", true))
                }
                session.method == Method.POST && path == "/api/kids/config" -> kidsConfig(form(session))
                session.method == Method.POST && path == "/api/kids/leave" -> {
                    onMain { Restricted.suspend(); KidsWatch.poke() }
                    json(state().put("saved", true))
                }
                session.method == Method.POST && path == "/api/kids/start" -> {
                    val can = Restricted.enabled && Restricted.allowed.isNotEmpty()
                    if (can) onMain { Restricted.start(); KidsWatch.poke() }
                    json(state().put("saved", can))
                }
                path == "/api/state" -> json(state())
                path == "/api/config/export" -> json(exportConfig())
                session.method == Method.POST && path == "/api/config/import" -> {
                    val raw = form(session)["data"].orEmpty()
                    val saved = raw.isNotEmpty() && raw.length <= CONFIG_MAX && importConfig(raw)
                    // Every part reads its preferences at start: restart Home once the answer is out.
                    if (saved) Handler(Looper.getMainLooper()).postDelayed({ SelfCompile.restartHome(context) }, 900)
                    json(JSONObject().put("saved", saved))
                }
                path == "/api/diagnostics" -> text(Response.Status.OK, Diagnostics.report(context))
                path.startsWith("/thumb/") -> thumb(path.removePrefix("/thumb/"))
                session.method == Method.POST && path == "/api/wallpaper" -> {
                    val id = form(session)["id"].orEmpty()
                    onMain { Wallpapers.select(id) }
                    json(state())
                }
                session.method == Method.POST && path == "/api/perapp" -> {
                    // One of Home's first tiles takes a picture, or follows the wallpaper again.
                    // Films are not a tile's business: the wallpaper's own videos play behind Home.
                    val f = form(session)
                    val slot = f["slot"]?.toIntOrNull() ?: 0
                    val id = f["id"].orEmpty()
                    val ok = slot in 1..Wallpapers.PER_APP_SLOTS &&
                        (id.isEmpty() || id == Wallpapers.LATEST_DAILY ||
                            Wallpapers.items.any { it.id == id && !Wallpapers.isVideo(it.id) })
                    if (ok) onMain { Wallpapers.setPerApp(slot, id.ifEmpty { null }) }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/webhost" -> {
                    // The owner's links, each with a name. Which one feeds the wallpaper or the
                    // screensaver is a separate pick (/api/webhostpick). The phone sends "hosts"
                    // as a JSON array; "urls" (newline-separated) and "url" are the old shapes,
                    // still accepted so an older page cannot wipe the list.
                    val f = form(session)
                    val hosts = mutableListOf<WebHost>()
                    val rawHosts = f["hosts"]?.takeIf { it.isNotBlank() }
                    if (rawHosts != null) {
                        runCatching {
                            val arr = JSONArray(rawHosts)
                            (0 until arr.length()).forEach { i ->
                                val o = arr.optJSONObject(i) ?: return@forEach
                                hosts.add(WebHost(
                                    name = o.optString("name"),
                                    url = o.optString("url"),
                                ))
                            }
                        }
                    } else {
                        val raw = f["urls"]?.takeIf { it.isNotBlank() } ?: f["url"].orEmpty()
                        raw.lines().map { it.trim() }.filter { it.isNotBlank() }
                            .forEach { hosts.add(WebHost(name = "", url = it)) }
                    }
                    var ok = false
                    if (hosts.isNotEmpty()) onMain { ok = Wallpapers.setWebHosts(hosts) }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/webhostpick" -> {
                    // Any number of hosts for the wallpaper or the screensaver. "ids" is a JSON
                    // array; the old single "id" still works and an empty list aggregates them all.
                    val f = form(session)
                    val wallpaper = f["use"] != "saver"
                    val ids = runCatching {
                        f["ids"]?.let { arr ->
                            val ja = JSONArray(arr)
                            (0 until ja.length()).mapNotNull { ja.optString(it).takeIf { s -> s.isNotBlank() } }
                        }
                    }.getOrNull() ?: f["id"]?.takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
                    var ok = false
                    onMain { ok = Wallpapers.setWebHostSelected(wallpaper, ids) }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/emby-libraries" -> {
                    // The pick list for the phone: names and IDs of the libraries this login can see.
                    // Uses the values typed, not the saved ones, so it works before the first save.
                    val f = form(session)
                    val c = Emby.typed(
                        f["id"].orEmpty(), f["name"].orEmpty(), f["url"].orEmpty(),
                        f["user"].orEmpty(), f["password"].orEmpty(), picked(f)
                    )
                    val libs = if (c != null) Emby.libraries(c) else emptyList()
                    val arr = JSONArray()
                    libs.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("count", it.count)) }
                    json(state().put("embyLibs", arr)
                        .put("embyLibError", if (c == null) "地址无法使用" else (Emby.lastError ?: "")))
                }
                session.method == Method.POST && path == "/api/emby" -> {
                    // Adds or edits one "server + account" connection, then tests it. Kept even when
                    // the NAS is off now (it may be on later); the test says whether it answered.
                    val f = form(session)
                    val c = Emby.typed(
                        f["id"].orEmpty(), f["name"].orEmpty(), f["url"].orEmpty(),
                        f["user"].orEmpty(), f["password"].orEmpty(), picked(f)
                    )
                    if (c == null || !c.usable()) {
                        json(state().put("saved", false).put("embyOk", false).put("embyError", "请填地址和登录信息"))
                    } else {
                        val test = Emby.test(c, c.libs)
                        var saved = false
                        onMain {
                            saved = Emby.upsert(c)
                            if (saved) Wallpapers.embyChanged(clearPicture = test.ok)
                        }
                        json(state().put("saved", saved).put("embyOk", test.ok)
                            .put("embyCount", test.count).put("embyError", test.error ?: ""))
                    }
                }
                session.method == Method.POST && path == "/api/emby-delete" -> {
                    val id = form(session)["id"].orEmpty()
                    var ok = false
                    onMain {
                        Emby.remove(id)
                        ok = true
                        Wallpapers.embyChanged(clearPicture = true)
                    }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/emby-active" -> {
                    val f = form(session)
                    val id = f["id"].orEmpty()
                    val on = f["on"] != "0"
                    var ok = false
                    onMain {
                        ok = Emby.setActive(id, on)
                        if (ok) Wallpapers.embyChanged(clearPicture = true)
                    }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/emby-ban-search" -> {
                    // Search the saved connections' picked libraries by title, Item ID or TMDB ID.
                    val q = form(session)["q"].orEmpty()
                    val arr = JSONArray()
                    Emby.search(q).forEach {
                        arr.put(JSONObject()
                            .put("name", it.name).put("id", it.id).put("tmdb", it.tmdb)
                            .put("libId", it.libId).put("conn", it.conn))
                    }
                    json(state().put("embyBanHits", arr))
                }
                session.method == Method.POST && path == "/api/emby-ban-add" -> {
                    val f = form(session)
                    val ok = Emby.addBan(f["name"].orEmpty(), f["id"].orEmpty(), f["tmdb"].orEmpty())
                    if (ok) onMain { Wallpapers.embyChanged(clearPicture = true) }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/emby-ban-remove" -> {
                    val f = form(session)
                    val ok = Emby.removeBan(f["name"].orEmpty(), f["id"].orEmpty(), f["tmdb"].orEmpty())
                    if (ok) onMain { Wallpapers.embyChanged(clearPicture = true) }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/emby-ban-clear" -> {
                    onMain {
                        Emby.clearBans()
                        Wallpapers.embyChanged(clearPicture = true)
                    }
                    json(state().put("saved", true))
                }
                session.method == Method.POST && path == "/api/emby-ban-enable" -> {
                    val on = form(session)["on"] == "1"
                    onMain {
                        Emby.setBanEnabled(on)
                        Wallpapers.embyChanged(clearPicture = true)
                    }
                    json(state().put("saved", true))
                }
                session.method == Method.POST && path == "/api/screensaver" -> {
                    val mode = ScreensaverMode.of(form(session)["mode"])
                    onMain { Wallpapers.chooseScreensaver(mode) }
                    json(state())
                }
                session.method == Method.POST && path == "/api/savervideo" -> {
                    // The videos screensaver loops one of the films; an empty id is all of them in turn.
                    val id = form(session)["id"].orEmpty()
                    val known = id.isEmpty() || ScreensaverVideos.all(context).any { it.id == id }
                    if (known) onMain { Wallpapers.chooseScreensaverVideo(id.ifEmpty { null }) }
                    json(state().put("saved", known))
                }
                session.method == Method.POST && path == "/api/setting" -> {
                    // The few on/off settings the phone page shows, as Personalize does.
                    val f = form(session)
                    val on = f["on"] == "1"
                    val known = when (f["key"]) {
                        "wallpaperAlwaysMoves" -> { onMain { AerialSettings.chooseWallpaperAlwaysMoves(on) }; true }
                        "showWeather" -> { onMain { AerialSettings.chooseShowWeather(on) }; true }
                        "screensaverClock" -> { onMain { AerialSettings.chooseScreensaverClock(on) }; true }
                        "screensaverCaption" -> { onMain { AerialSettings.chooseScreensaverCaption(on) }; true }
                        "screensaverEmbyInfo" -> { onMain { AerialSettings.chooseScreensaverEmbyInfo(on) }; true }
                        "pauseSaver" -> { onMain { AerialSettings.choosePauseSaver(on) }; true }
                        else -> false
                    }
                    json(state().put("saved", known))
                }
                session.method == Method.POST && path == "/api/focus" -> {
                    val style = FocusStyle.of(form(session)["style"])
                    onMain { AerialSettings.chooseFocusStyle(style) }
                    json(state())
                }
                session.method == Method.POST && path == "/api/delete" -> {
                    val id = form(session)["id"].orEmpty()
                    onMain { Wallpapers.deletePhoto(id) }
                    json(state())
                }
                session.method == Method.POST && path == "/api/upload" -> upload(session)
                session.method == Method.POST && path == "/api/videos/send" -> video(session)
                session.method == Method.POST && path == "/api/videos/delete" -> {
                    val removed = ScreensaverVideos.delete(context, form(session)["id"].orEmpty())
                    if (removed) onMain { Wallpapers.videosChanged() }
                    json(state().put("removed", removed))
                }
                path.startsWith("/tile/") -> tile(java.net.URLDecoder.decode(path.removePrefix("/tile/"), "UTF-8"), own = session.parameters["art"]?.firstOrNull() == "own")
                path.startsWith("/library/") -> libraryPicture(java.net.URLDecoder.decode(path.removePrefix("/library/"), "UTF-8"), session.parameters["c"]?.firstOrNull())
                session.method == Method.POST && path == "/api/icon" -> icon(session)
                session.method == Method.POST && path == "/api/source/name" -> {
                    val f = form(session)
                    val source = AppCatalog.pinnedSources.firstOrNull { it.key == f["app"] }?.source
                    // On the main thread before answering, so the state sent back has the new name.
                    if (source != null) runBlocking(Dispatchers.Main) { SourceLooks.rename(source.id, f["name"]) }
                    json(state())
                }
                session.method == Method.POST && path == "/api/app/name" -> {
                    val f = form(session)
                    val key = f["app"].orEmpty()
                    val source = AppCatalog.pinnedSources.firstOrNull { it.key == key }?.source
                    // On the main thread before answering, so the state sent back has the new name.
                    val saved = when {
                        source != null -> { runBlocking(Dispatchers.Main) { SourceLooks.rename(source.id, f["name"]) }; true }
                        AppCatalog.loaded.any { it.key == key } -> { runBlocking(Dispatchers.Main) { AppNames.rename(key, f["name"]) }; true }
                        else -> false
                    }
                    json(state().put("saved", saved))
                }
                session.method == Method.POST && path == "/api/layout" -> layout(form(session))
                session.method == Method.POST && path == "/api/source/device" -> {
                    val f = form(session)
                    val source = AppCatalog.pinnedSources.firstOrNull { it.key == f["app"] }?.source
                    // As from the tile's menu: a device names the tile after it, "" goes back to the plain input.
                    if (source != null) runBlocking(Dispatchers.Main) { SourceLooks.chooseDevice(source.id, SourceDevice.of(f["device"])) }
                    json(state().put("saved", source != null))
                }
                session.method == Method.POST && path == "/api/source/pin" -> {
                    val f = form(session)
                    val id = f["id"].orEmpty()
                    val pin = AppCatalog.pinSource
                    val known = AppCatalog.sources.any { it.id == id }
                    if (known && pin != null) runBlocking(Dispatchers.Main) { pin(id, f["pinned"] == "1") }
                    json(state().put("saved", known && pin != null))
                }
                session.method == Method.POST && path == "/api/folder/name" -> {
                    val f = form(session)
                    val id = f["id"].orEmpty()
                    val name = f["name"].orEmpty().trim().take(FOLDER_NAME_MAX)
                    val rename = AppCatalog.renameFolder
                    val known = AppCatalog.folders.any { it.folder?.id == id }
                    // On the main thread before answering, so the state sent back has the new name.
                    if (known && name.isNotEmpty() && rename != null) runBlocking(Dispatchers.Main) { rename(id, name) }
                    json(state().put("saved", known && name.isNotEmpty() && rename != null))
                }
                session.method == Method.POST && path == "/api/icon/pick" -> {
                    // One of the library's pictures or the app's own art for one app; either
                    // replaces a picture sent from the phone.
                    val f = form(session)
                    val pkg = f["app"].orEmpty()
                    val pick = when (f["pick"]) {
                        "library" -> IconLibrary.Pick.Library
                        "own" -> IconLibrary.Pick.Own
                        else -> null
                    }
                    val choice = f["choice"]?.takeIf { it.isNotEmpty() }
                    val ok = installed(pkg) && pick != null && (pick != IconLibrary.Pick.Library ||
                        IconLibrary.choices(pkg).any { choice == null || it.id == choice })
                    if (ok) {
                        CustomIcons.clear(pkg)
                        // Kept even for the library, which most apps use anyway: a firmware app
                        // drawn as Aerial's own tile takes it only when picked.
                        IconLibrary.choose(pkg, pick, choice)
                        runBlocking(Dispatchers.Main) { CustomIcons.changed(); IconLibrary.changed() }
                    }
                    json(state().put("saved", ok))
                }
                session.method == Method.POST && path == "/api/icon/pick-all" -> {
                    // One tap on the phone page: every app the library has a picture for uses it,
                    // including firmware tiles Aerial draws itself (they take a picture only once
                    // picked). Apps outside the library are left alone; a picture the owner picked
                    // among an app's choices is kept, but a picture uploaded from the phone is
                    // replaced. One changed() redraws Home once, however many apps were affected.
                    var replaced = 0
                    AppCatalog.loaded.forEach { a ->
                        val pkg = a.key
                        if (IconLibrary.choices(pkg).isEmpty()) return@forEach
                        val hadCustom = CustomIcons.has(pkg)
                        val already = IconLibrary.pick(pkg) == IconLibrary.Pick.Library
                        if (!hadCustom && already) return@forEach
                        if (hadCustom) CustomIcons.clear(pkg)
                        IconLibrary.choose(pkg, IconLibrary.Pick.Library, IconLibrary.chosen(pkg)?.id)
                        replaced++
                    }
                    if (replaced > 0) runBlocking(Dispatchers.Main) { CustomIcons.changed(); IconLibrary.changed() }
                    json(state().put("saved", true).put("replaced", replaced))
                }
                session.method == Method.POST && path == "/api/icon/reset" -> {
                    val pkg = form(session)["app"].orEmpty()
                    if (installed(pkg)) { CustomIcons.clear(pkg); onMain { CustomIcons.changed() } }
                    json(state())
                }
                session.method == Method.POST && path == "/api/weather/city" -> {
                    val name = form(session)["name"].orEmpty()
                    val found = name.isNotBlank() && runBlocking(Dispatchers.Main) { Weather.choose(name) }
                    json(state().put("found", found))
                }
                session.method == Method.POST && path == "/api/weather/auto" -> {
                    onMain { Weather.useNetworkLocation() }
                    json(state())
                }
                else -> text(Response.Status.NOT_FOUND, "Not found")
            }
        }.getOrElse {
            Log.w(TAG, "request failed", it)
            text(Response.Status.INTERNAL_ERROR, "error")
        }
    }

    /**
     * The owner's setup as one JSON file: the preference files behind the wallpaper, screensaver,
     * Emby, layout, settings, weather and icon picks. Photos, videos and icon files are media and
     * stay on the TV. Each value carries its type so an imported file lands exactly as exported.
     */
    private fun exportConfig(): JSONObject {
        val prefs = JSONObject()
        CONFIG_PREFS.forEach { name ->
            val o = JSONObject()
            for ((k, v) in context.getSharedPreferences(name, Context.MODE_PRIVATE).all) {
                val e = JSONObject()
                when (v) {
                    is String -> e.put("t", "s").put("v", v)
                    is Boolean -> e.put("t", "b").put("v", v)
                    is Int -> e.put("t", "i").put("v", v)
                    is Long -> e.put("t", "l").put("v", v)
                    is Float -> e.put("t", "f").put("v", v.toDouble())
                    is Set<*> -> e.put("t", "S").put("v", JSONArray(v.map { it.toString() }))
                    else -> continue
                }
                o.put(k, e)
            }
            prefs.put(name, o)
        }
        return JSONObject()
            .put("app", "Aerial")
            .put("format", CONFIG_FORMAT)
            .put("exportedAt", System.currentTimeMillis())
            .put("prefs", prefs)
    }

    /** Replaces the config preference files with those in [raw]; false for anything not ours. */
    private fun importConfig(raw: String): Boolean = try {
        val root = JSONObject(raw)
        val prefs = root.optJSONObject("prefs")
        if (root.optInt("format") != CONFIG_FORMAT || prefs == null) false
        else {
            val found = CONFIG_PREFS.filter { prefs.optJSONObject(it) != null }
            if (found.isEmpty()) false
            else {
                found.forEach { name ->
                    val o = prefs.optJSONObject(name)!!
                    val ed = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
                    val keys = o.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val e = o.optJSONObject(k) ?: continue
                        when (e.optString("t")) {
                            "s" -> ed.putString(k, e.optString("v"))
                            "b" -> ed.putBoolean(k, e.optBoolean("v"))
                            "i" -> ed.putInt(k, e.optInt("v"))
                            "l" -> ed.putLong(k, e.optLong("v"))
                            "f" -> ed.putFloat(k, e.optDouble("v").toFloat())
                            "S" -> {
                                val a = e.optJSONArray("v") ?: JSONArray()
                                val set = HashSet<String>()
                                for (i in 0 until a.length()) set.add(a.optString(i))
                                ed.putStringSet(k, set)
                            }
                        }
                    }
                    ed.commit()
                }
                true
            }
        }
    } catch (e: Exception) { false }

    private fun page(): String = context.assets.open("web/index.html").bufferedReader().use { it.readText() }
        .replace("{{DEVICE}}", Build.MODEL.replace("_", " "))

    private fun state(): JSONObject {
        val list = JSONArray()
        val selected = Wallpapers.selectedId
        Wallpapers.items.forEach { w ->
            list.put(JSONObject().put("id", w.id).put("kind", w.kind.name.lowercase()).put("title", w.title).put("caption", w.caption ?: ""))
        }
        return JSONObject()
            .put("selected", selected)
            .put("latestDaily", Wallpapers.LATEST_DAILY)
            .put("rotatePhotos", Wallpapers.ROTATE_PHOTOS)
            .put("perApp", JSONObject().apply { Wallpapers.perApp.forEach { (slot, id) -> put(slot.toString(), id) } })
            .put("perAppSlots", Wallpapers.PER_APP_SLOTS)
            .put("webhostUrl", Wallpapers.webHostUrl())
            .put("webhostUrls", JSONArray(Wallpapers.webHostUrls()))
            .put("webhostHosts", JSONArray().apply {
                Wallpapers.webHosts().forEach { h ->
                    put(JSONObject().put("name", h.name).put("url", h.url))
                }
            })
            .put("webhostWallpaperPick", Wallpapers.webHostPick(true))
            .put("webhostSaverPick", Wallpapers.webHostPick(false))
            .put("webhostWallpaperSelected", JSONArray(Wallpapers.webHostSelected(true).toList()))
            .put("webhostSaverSelected", JSONArray(Wallpapers.webHostSelected(false).toList()))
            // Emby connections on the TV. Passwords stay on the TV: a blank box on the phone
            // keeps the saved one when that connection is edited.
            .put("embyConns", JSONArray().apply {
                Emby.all().forEach {
                    put(JSONObject()
                        .put("id", it.id)
                        .put("name", it.name)
                        .put("base", it.base)
                        .put("user", it.user)
                        .put("active", it.id in Emby.activeIds())
                        .put("available", Emby.available(it))
                        .put("libs", JSONArray(it.libs.toList())))
                }
            })
            .put("embyActiveId", Emby.activeId())
            .put("embyConfigured", Emby.configured())
            .put("embyBanEnabled", Emby.banEnabled())
            .put("embyBans", JSONArray().apply {
                Emby.bans().forEach {
                    put(JSONObject().put("name", it.name).put("id", it.id).put("tmdb", it.tmdb))
                }
            })
            .put("screensaver", Wallpapers.screensaver.key)
            .put("saverVideo", Wallpapers.screensaverVideo ?: "")
            .put("screensaverFollows", Wallpapers.screensaverFollows)
            .put("videos", JSONArray().apply {
                ScreensaverVideos.all(context).forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
            })
            .put("videoRoom", ScreensaverVideos.room(context))
            .put("focusStyle", AerialSettings.focusStyle.key)
            .put("kids", kidsState())
            .put("wallpaperAlwaysMoves", AerialSettings.wallpaperAlwaysMoves)
            .put("showWeather", AerialSettings.showWeather)
            .put("screensaverClock", AerialSettings.screensaverClock)
            .put("screensaverCaption", AerialSettings.screensaverCaption)
            .put("screensaverEmbyInfo", AerialSettings.screensaverEmbyInfo)
            .put("pauseSaver", AerialSettings.pauseSaver)
            .put("wallpapers", list)
            .put("apps", JSONArray().apply {
                // Pinned inputs first, then apps by the name Home shows. [default] is the name a
                // blank one goes back to; [name] is the one typed on this page, if any.
                val apps = AppCatalog.loaded.map { it to (AppNames.of(it.key) ?: it.label) }.sortedBy { it.second }
                AppCatalog.pinnedSources.forEach { a ->
                    val src = a.source ?: return@forEach
                    // An input's label as Home will show it once it has arranged the new look.
                    val look = SourceLooks.of(src.id)
                    val label = look?.let { it.name ?: it.device?.let { d -> context.getString(d.label) } } ?: src.label
                    // Its picture in the owner's library has a plain name (SourceIcons); [file] is
                    // sent so the page can show which file to add there.
                    val alias = SourceIcons.name(src)
                    val custom = CustomIcons.has(a.key)
                    val owner = !custom && OwnerIcons.has(alias)
                    // The stamp makes the phone fetch the tile again once its picture changes.
                    put(JSONObject().put("key", a.key).put("label", label).put("default", src.label)
                        .put("custom", custom).put("owner", owner)
                        .put("icon", when { custom -> "custom"; owner -> "owner"; else -> "own" })
                        .put("file", alias)
                        .put("stamp", CustomIcons.stamp(a.key) + OwnerIcons.stamp(alias))
                        .put("source", true).put("port", src.label).put("name", look?.name ?: "").put("device", look?.device?.key ?: "").put("look", look.hashCode()))
                }
                apps.forEach { (a, label) ->
                    // [icon] is where the tile's picture comes from now; [library] whether the icon
                    // library has one for this app, which the phone can pick instead; [owner] whether
                    // the owner's GitHub library has one, which no pick here can override.
                    val custom = CustomIcons.has(a.key)
                    val owner = OwnerIcons.has(a.key)
                    val icon = when {
                        custom -> "custom"
                        owner -> "owner"
                        IconLibrary.has(a.key) && AppCatalog.usesLibrary(a.key) -> "library"
                        else -> "own"
                    }
                    put(JSONObject().put("key", a.key).put("label", label).put("default", a.label).put("name", AppNames.of(a.key) ?: "")
                        .put("custom", custom).put("library", IconLibrary.has(a.key)).put("owner", owner).put("icon", icon)
                        .put("choices", libraryChoices(a.key, icon == "library"))
                        .put("stamp", CustomIcons.stamp(a.key) + OwnerIcons.stamp(a.key) + IconLibrary.stamp(a.key) + icon.hashCode()))
                }
            })
            .put("layout", layoutState())
            .put("devices", JSONArray().apply { SourceDevice.entries.forEach { put(JSONObject().put("key", it.key).put("label", context.getString(it.label))) } })
            .put("inputs", JSONArray().apply {
                // Every input Home knows of, for pinning to Home from the phone.
                AppCatalog.sources.forEach { src ->
                    val look = SourceLooks.of(src.id)
                    put(JSONObject().put("id", src.id).put("port", src.label).put("device", src.deviceName ?: "")
                        .put("name", look?.let { it.name ?: it.device?.let { d -> context.getString(d.label) } } ?: "")
                        .put("pinned", src.id in AerialSettings.pinnedSources))
                }
            })
            .put("folders", JSONArray().apply {
                AppCatalog.folders.forEach { e ->
                    val f = e.folder ?: return@forEach
                    put(JSONObject().put("id", f.id).put("key", e.key).put("name", f.name).put("count", f.apps.size).put("stamp", e.art.hashCode()))
                }
            })
            .put("weather", JSONObject().apply {
                put("place", Weather.place ?: "")
                put("chosen", Weather.chosen)
                Weather.now?.let { put("celsius", it.celsius); put("kind", it.kind.name.lowercase()); put("day", it.day) }
            })
    }

    /** Home in order, each folder's apps and the hidden apps, by the names Home shows. */
    private fun layoutState(): JSONObject {
        fun tile(e: AppEntry) = JSONObject().put("key", e.key).put("label", e.label)
            .put("kind", when { e.folder != null -> "folder"; e.source != null -> "source"; else -> "app" })
            // Folder and input art changes without a picture from the phone (contents, chosen
            // device), an app's with the icon library too.
            .put("stamp", if (e.folder != null || e.source != null) e.art.hashCode().toLong() else CustomIcons.stamp(e.key) + IconLibrary.stamp(e.key))
            .apply { e.folder?.let { put("id", it.id) }; e.source?.let { put("port", it.label) } }
        val folders = JSONObject()
        AppCatalog.folderApps.forEach { (id, apps) -> folders.put(id, JSONArray().apply { apps.forEach { put(tile(it)) } }) }
        // With the parental PIN on, hidden apps stay hidden from here: on the TV, seeing them takes the PIN.
        val locked = AerialSettings.locked
        return JSONObject()
            .put("home", JSONArray().apply { AppCatalog.home.forEach { put(tile(it)) } })
            .put("folders", folders)
            .put("hidden", JSONArray().apply { if (!locked) AppCatalog.hiddenApps.forEach { put(tile(it)) } })
            .put("hiddenCount", AppCatalog.hiddenApps.size)
            .put("columns", AerialSettings.homeColumns)
            .put("locked", locked)
            .put("ready", AppCatalog.layout != null)
    }

    /**
     * One step of arranging Home from the phone: [op] is move, movein, hide, unhide, folder (into
     * [folder], or a new one when it is empty), unfolder or ungroup. Done on the main thread before
     * answering, so the state sent back shows it.
     */
    private fun layout(f: Map<String, String>): Response {
        val ops = AppCatalog.layout ?: return json(state().put("saved", false))
        val key = f["key"].orEmpty()
        val target = f["target"].orEmpty()
        val folder = f["folder"].orEmpty()
        val known = (AppCatalog.home + AppCatalog.folderApps.values.flatten() + AppCatalog.hiddenApps).map { it.key }.toSet()
        val step: (() -> Unit)? = when (f["op"]) {
            "move" -> if (key in known && target in known) ({ ops.move(key, target) }) else null
            "movein" -> if (key in known && target in known) ({ ops.moveInFolder(key, target) }) else null
            "hide" -> if (key in known) ({ ops.hide(key) }) else null
            "unhide" -> if (key in known && !AerialSettings.locked) ({ ops.unhide(key) }) else null
            "folder" -> if (key in known && !key.startsWith(FOLDER_KEY_PREFIX)) ({ ops.toFolder(key, folder.ifEmpty { null }) }) else null
            "unfolder" -> if (key in known) ({ ops.outOfFolder(key) }) else null
            "ungroup" -> if (folder in AppCatalog.folderApps) ({ ops.ungroup(folder) }) else null
            else -> null
        }
        if (step != null) runBlocking(Dispatchers.Main) { step() }
        return json(state().put("saved", step != null))
    }

    /** An app on the TV or a pinned input: the only tiles a picture may be sent for. */
    /** An app, a firmware shortcut such as Xiaomi's children's mode (issue #530), or a pinned input. */
    private fun installed(pkg: String) =
        pkg.isNotEmpty() && (AppCatalog.loaded.any { it.key == pkg } || AppCatalog.pinnedSources.any { it.key == pkg })

    /** The tile as Home shows it; with [own], as the app's own art would draw it. */
    private fun tile(pkg: String, own: Boolean = false): Response {
        val app = (AppCatalog.pinnedSources + AppCatalog.loaded + AppCatalog.folders).firstOrNull { it.key == pkg } ?: return text(Response.Status.NOT_FOUND, "")
        // An upload or a pick replies before Home's asynchronous reload has finished. Draw from the
        // saved picture or the pick directly, so the phone cannot cache the old tile under the new
        // versioned URL (a library pick showed the previous picture until the next change).
        val isApp = app.source == null && app.folder == null
        val library = isApp && !own && IconLibrary.has(pkg)
        // An input's picture in the owner's library lives under its plain name (SourceIcons), not
        // its id, which no file on the site can be called.
        val alias = app.source?.let { SourceIcons.name(it) }
        // The same order as Home (Apps.entry): a picture sent from the phone, then the owner's
        // GitHub library, then the upstream library. The owner's was missing here, so an app that
        // both libraries have (YouTube, say) showed the upstream picture on this page while Home
        // drew the owner's (the owner, 2026-12-04).
        val custom = if (isApp && !own) CustomIcons.load(pkg) else null
        val owner = if (custom == null && !own) {
            if (isApp) OwnerIcons.load(pkg) else alias?.let { OwnerIcons.load(it) }
        } else null
        val picked = when {
            own -> null
            custom != null -> custom
            owner != null -> owner
            library && AppCatalog.usesLibrary(pkg) -> IconLibrary.load(pkg)
            else -> null
        }
        val bmp = picked ?: run {
            // The app's own art when asked for, or when the library has a picture it does not use.
            val art = if (isApp && (own || library)) AppCatalog.ownArt(context, app) ?: app.art else app.art
            TileArtFactory.flatten(art)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        val bytes = out.toByteArray()
        return newFixedLengthResponse(Response.Status.OK, "image/jpeg", ByteArrayInputStream(bytes), bytes.size.toLong()).apply {
            addHeader("Cache-Control", "no-store")
        }
    }

    /**
     * The icon library's pictures of an app on this TV, the default first: [id], [by] (the source's
     * names: "name" and a name per language) and [on] for the one its tile uses ([inUse]: the tile
     * uses the library at all).
     */
    private fun libraryChoices(pkg: String, inUse: Boolean) = JSONArray().apply {
        val on = IconLibrary.chosen(pkg)?.id
        IconLibrary.choices(pkg).forEach { c ->
            put(JSONObject().put("id", c.id).put("by", IconLibrary.credits.optJSONObject(c.by) ?: JSONObject())
                .put("on", inUse && c.id == on))
        }
    }

    /** The icon library's picture of an app, as downloaded: [choice]'s, or the one its tile uses. */
    private fun libraryPicture(pkg: String, choice: String?): Response {
        val f = IconLibrary.file(pkg, choice) ?: return text(Response.Status.NOT_FOUND, "")
        val type = if (f.name.endsWith(".png")) "image/png" else "image/jpeg"
        return newFixedLengthResponse(Response.Status.OK, type, f.inputStream(), f.length()).apply {
            addHeader("Cache-Control", "max-age=600")
        }
    }

    private fun icon(session: IHTTPSession): Response {
        if (tooLarge(session)) return text(Response.Status.BAD_REQUEST, "too large")
        val files = HashMap<String, String>()
        session.parseBody(files)
        val pkg = session.parameters["app"]?.firstOrNull().orEmpty()
        if (!installed(pkg)) return text(Response.Status.BAD_REQUEST, "unknown app")
        val f = files.values.map(::File).firstOrNull { it.exists() && it.length() > 0 }
            ?: return text(Response.Status.BAD_REQUEST, "no picture")
        val saved = f.inputStream().use { CustomIcons.save(pkg, it, context.cacheDir) }
        if (saved) onMain { CustomIcons.changed() }
        return json(state().put("saved", saved))
    }

    private fun thumb(id: String): Response {
        val bmp = Wallpapers.thumbnail(java.net.URLDecoder.decode(id, "UTF-8")) ?: return text(Response.Status.NOT_FOUND, "")
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
        val bytes = out.toByteArray()
        return newFixedLengthResponse(Response.Status.OK, "image/jpeg", ByteArrayInputStream(bytes), bytes.size.toLong()).apply {
            addHeader("Cache-Control", "max-age=600")
        }
    }

    private fun upload(session: IHTTPSession): Response {
        if (tooLarge(session)) return text(Response.Status.BAD_REQUEST, "too large")
        val files = HashMap<String, String>()
        session.parseBody(files)
        var added = 0
        // NanoHTTPD keys each part by its field name and stores the bytes in a temp file.
        // The phone puts the original file name, percent-encoded so any script survives,
        // after the first colon in that field name (the owner, 2026-11-13).
        files.entries.forEach { (field, path) ->
            val f = File(path)
            if (f.exists() && f.length() > 0) {
                val encoded = field.takeIf { it.startsWith("photo") }?.substringAfter(':', "").orEmpty()
                val name = if (encoded.isEmpty()) "" else runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault("")
                val id = f.inputStream().use { input -> runBlocking(Dispatchers.Main) { Wallpapers.addPhoto(input, name) } }
                if (id != null) added++
            }
        }
        return json(state().put("added", added))
    }

    /**
     * One film per request, its bytes as the body and its name in the address. Not through
     * [IHTTPSession.parseBody]: that writes the body to the cache, copies the file part out again and
     * maps the whole body into memory, which a 2 GB film on a 32-bit TV cannot afford (#1164).
     */
    private fun video(session: IHTTPSession): Response {
        val length = session.headers["content-length"]?.toLongOrNull() ?: 0L
        val name = session.parameters["name"]?.firstOrNull().orEmpty()
        val saved = ScreensaverVideos.receive(context, session.inputStream, length, name) != null
        if (saved) onMain { Wallpapers.videosChanged() }
        // A refused or broken film leaves unread bytes behind; do not read them as the next request.
        return json(state().put("saved", saved)).apply { if (!saved) closeConnection(true) }
    }

    // NanoHTTPD writes the whole body to the cache before we see it; keep a stray or hostile
    // upload from filling the TV's storage (#57).
    private fun tooLarge(session: IHTTPSession): Boolean =
        (session.headers["content-length"]?.toLongOrNull() ?: 0L) > MAX_UPLOAD

    private fun form(session: IHTTPSession): Map<String, String> {
        session.parseBody(HashMap())
        return session.parameters.mapValues { it.value.firstOrNull().orEmpty() }
    }

    /** Comma-separated library IDs from a form; empty means every library. */
    private fun picked(f: Map<String, String>): Set<String> =
        (f["libs"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun onMain(block: () -> Unit) = runBlocking(Dispatchers.Main) { block() }

    /**
     * The parental PIN, from the phone. Five wrong in a row and none is taken for a minute, so that
     * the 10 000 four-digit PINs cannot be tried from a phone in a few minutes.
     */
    private fun pinOk(pin: String?): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (pin.isNullOrEmpty() || now < pinRestUntil) return false
        if (AerialSettings.pinMatches(pin)) { pinMisses = 0; return true }
        if (++pinMisses >= 5) { pinMisses = 0; pinRestUntil = now + 60_000L }
        return false
    }
    @Volatile private var pinMisses = 0
    @Volatile private var pinRestUntil = 0L

    /** Kids and Elders mode as the page shows it: on or not, the day's time, a lock. */
    private fun kidsState(): JSONObject {
        val r = Restricted
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("enabled", r.enabled)
            .put("active", r.active)
            .put("kind", r.kind.key)
            .put("pinSet", AerialSettings.pinSet)
            .put("pinArrows", AerialSettings.pinArrows)
            .put("usedMin", r.usage.usedMs / 60_000L)
            .put("limitMin", r.limitToday(now))
            .put("allowUntil", r.usage.allowUntil.takeIf { it > now } ?: 0L)
            .put("lock", when (r.lock) { is KidsLock.Break -> "break"; KidsLock.DayUsed -> "day"; KidsLock.Late -> "late"; null -> "" })
            .put("startMinute", r.rules.startMinute)
            .put("endMinute", r.rules.endMinute)
            // The whole setup, for the page's editor; changing it takes the PIN.
            .put("blockOthers", r.blockOthers)
            .put("guard", HomeGuardService.isRunning)
            .put("weekdayMinutes", r.rules.weekdayMinutes)
            .put("weekendMinutes", r.rules.weekendMinutes)
            .put("breakEvery", r.rules.breakEvery)
            .put("breakMinutes", r.rules.breakMinutes)
            .put("allowed", JSONArray(r.allowed))
            .put("candidates", JSONArray().apply {
                AppCatalog.kidsCandidates.forEach { e ->
                    put(JSONObject().put("key", e.key).put("label", e.label).put("source", e.source != null))
                }
            })
    }

    /**
     * The mode set up from the phone, all at once: who it is for, other apps, any number of
     * minutes, any window, the break, the tiles in order (keys one per line) and on or off.
     * Turned on here it starts at once: the parent is not at the TV. Nothing is kept unless all
     * of it is valid.
     */
    private fun kidsConfig(f: Map<String, String>): Response {
        fun int(key: String, default: Int) = f[key]?.trim()?.toIntOrNull() ?: default
        val current = Restricted.rules
        val rules = RestrictedRules(
            weekdayMinutes = int("weekday", current.weekdayMinutes),
            weekendMinutes = int("weekend", current.weekendMinutes),
            startMinute = int("start", current.startMinute),
            endMinute = int("end", current.endMinute),
            breakEvery = int("breakEvery", current.breakEvery),
            breakMinutes = int("breakMinutes", current.breakMinutes),
        )
        val known = AppCatalog.kidsCandidates.mapTo(HashSet()) { it.key }
        val allowed = f["allowed"]?.split('\n')?.map { it.trim() }?.filter { it in known }?.distinct() ?: Restricted.allowed
        val on = f["enabled"]?.let { it == "1" } ?: Restricted.enabled
        val kind = f["kind"]?.let { RestrictedKind.of(it) } ?: Restricted.kind
        if (!rules.valid || (on && allowed.isEmpty())) return json(state().put("saved", false))
        onMain {
            Restricted.chooseKind(kind)
            f["block"]?.let { Restricted.chooseBlockOthers(it == "1") }
            Restricted.chooseRules(rules)
            Restricted.chooseAllowed(allowed)
            if (on != Restricted.enabled) {
                Restricted.chooseEnabled(on)
                if (on) Restricted.start()
            }
            KidsWatch.poke()
        }
        return json(state().put("saved", true))
    }

    private fun json(o: JSONObject) = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", o.toString())

    private fun text(status: Response.Status, msg: String) = newFixedLengthResponse(status, "text/plain; charset=utf-8", msg)

    companion object {
        const val PORT = 8790
        /** The fixed path of the phone page: http://<tv-ip>:8790/Aerial (the owner, 2026-11-13). */
        const val PATH = "Aerial"
        private const val TAG = "AerialPhone"
        /** Enough for a batch of phone photos at full size. */
        private const val MAX_UPLOAD = 200L * 1024 * 1024
        private const val CONFIG_FORMAT = 1
        private const val CONFIG_MAX = 1024 * 1024
        /** The preference files a config backup carries: the owner's setup, never runtime state. */
        private val CONFIG_PREFS = listOf("settings", "wallpaper", "layout", "emby", "weather", "icon_library")
        /** As for an input's name: Home's caption has room for about this much. */
        private const val FOLDER_NAME_MAX = 24

        @Volatile
        private var running: PhoneServer? = null

        /**
         * Listens for as long as Aerial runs, from Home's start (MainActivity.startWork), so a
         * computer can open the page at any time without Personalize open on the TV. On every
         * interface: the address the TV has may change, the page stays the same.
         */
        @Synchronized
        fun listen(context: Context): PhoneServer? {
            running?.let { if (it.isAlive) return it }
            return runCatching {
                PhoneServer(context.applicationContext, legacyToken(context)).also {
                    it.start(SOCKET_READ_TIMEOUT, true)
                    running = it
                }
            }.onFailure { Log.w(TAG, "could not listen", it) }.getOrNull()
        }

        /** The address to put in the QR code, listening first if need be, or null offline. */
        fun start(context: Context): String? {
            val ip = lanAddress(context) ?: return null
            listen(context) ?: return null
            return "http://$ip:$PORT/$PATH"
        }

        /** A bookmark made before the address became fixed still opens the page after an upgrade. */
        private fun legacyToken(context: Context): String? {
            val prefs = context.getSharedPreferences("phone_page", Context.MODE_PRIVATE)
            return prefs.getString("token", null)?.takeIf { it.length == 8 && it != PATH }
        }

        fun lanAddress(context: Context): String? {
            val cm = context.getSystemService<ConnectivityManager>() ?: return null
            val current = cm.currentNetwork()
            // Under a proxy app's VPN the default network is the tunnel, whose address the phone
            // cannot reach (Clash and the like use 198.18.0.1; Xiaomi S55, issue #667). The Wi-Fi
            // or Ethernet network under it is still in allNetworks: take its address first.
            val networks = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
            val lan = networks.filter { n ->
                val caps = runCatching { cm.getNetworkCapabilities(n) }.getOrNull() ?: return@filter false
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }.sortedByDescending { it == current }
            return (lan + listOfNotNull(current)).firstNotNullOfOrNull { n ->
                runCatching { cm.getLinkProperties(n) }.getOrNull()?.linkAddresses?.map { it.address }
                    ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress && !isBenchmark(it) }
            }?.hostAddress
        }

        /** 198.18.0.0/15, the range proxy apps put their tunnel in; never a home network. */
        private fun isBenchmark(address: java.net.InetAddress): Boolean {
            val b = address.address
            return b.size == 4 && (b[0].toInt() and 0xff) == 198 && (b[1].toInt() and 0xfe) == 18
        }

        /** A QR code, dark modules on white, each module [scale] pixels square. */
        fun qr(text: String, scale: Int = 8): Bitmap {
            val matrix = QRCodeWriter().encode(
                text, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
            )
            val n = matrix.width
            val bmp = createBitmap(n * scale, n * scale)
            for (y in 0 until n) for (x in 0 until n) {
                if (matrix[x, y]) for (dy in 0 until scale) for (dx in 0 until scale) bmp.setPixel(x * scale + dx, y * scale + dy, Color.BLACK)
                else for (dy in 0 until scale) for (dx in 0 until scale) bmp.setPixel(x * scale + dx, y * scale + dy, Color.WHITE)
            }
            return bmp
        }
    }
}
