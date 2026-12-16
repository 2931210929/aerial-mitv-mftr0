package app.orchard.tv.wallpaper

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.graphics.Bitmap
import android.net.Uri
import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.content.edit
import app.orchard.tv.R
import app.orchard.tv.system.DiagLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * The owner's Emby library as a wallpaper: one film's backdrop each time Home comes back. Several
 * "server + account" connections can be kept on the TV; one is active and supplies the pictures.
 * Sign-in is by user name and password only — the API-key mode was removed at the owner's request
 * (2026-12-11) because a key follows its maker's rights and hid libraries / undercounted films.
 *
 * Only the picture is fetched, at 1920 wide, and only one is kept: a library of thousands of films
 * must not fill the TV's storage.
 */
object Emby {
    private const val TAG = "AerialEmby"
    private const val PREFS = "emby"

    /** A backdrop at 1920 wide is about 0.2-1 MB; 16 MB is far past any real one. */
    private const val MAX_BYTES = 16L * 1024 * 1024

    /** A trailer is short already; this only caps one that goes on. */
    private const val TRAILER_MS = 90_000L

    /** How long the wallpaper must be left alone before a trailer starts (owner, 2026-12-12). */
    const val TRAILER_QUIET_MS = 20_000L

    private const val CONNECT_MS = 4_000
    private const val READ_MS = 10_000

    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** The picture shown now, and a small copy for its card, both replaced whole. */
    private val pictureFile by lazy { File(app.filesDir, "emby.jpg") }
    private val previewFile by lazy { File(app.filesDir, "emby-preview.jpg") }
    /** The current film's logo, shown on Home in place of the clock when that switch is on. */
    private val logoFile by lazy { File(app.filesDir, "emby-logo.png") }

    /**
     * The next film, dealt in advance so a turn only has to swap files. The picture is kept next
     * to its logo, preview and details; nothing is published until [promoteNext] moves them into
     * the current files. A restart drops it — the next boot deals again.
     */
    private val nextPictureFile by lazy { File(app.filesDir, "emby-next.jpg") }
    private val nextLogoFile by lazy { File(app.filesDir, "emby-next-logo.png") }
    private val nextInfoFile by lazy { File(app.filesDir, "emby-next-info.json") }

    private val IMAGE_KINDS = setOf("fanart", "thumb")

    /** Which image of a film the wallpaper shows: fanart (backdrop) or landscape thumb. */
    fun imageKind(): String = prefs.getString("imageKind", "fanart")
        .takeIf { it in IMAGE_KINDS } ?: "fanart"

    fun setImageKind(kind: String): Boolean {
        if (kind !in IMAGE_KINDS) return false
        prefs.edit { putString("imageKind", kind) }
        clearPicture()
        return true
    }

    /** What Home shows where the clock was: the film's logo, its name as text, or nothing. */
    fun nameMode(): String {
        val saved = prefs.getString("nameMode", null)
        if (saved != null) return saved
        // Migrate the old show-logo switch.
        return if (prefs.getBoolean("showLogo", false)) "logo" else "off"
    }

    fun setNameMode(mode: String) {
        prefs.edit { putString("nameMode", mode) }
    }

    /** Whether Home shows the current film's details under its logo. */
    fun showInfo(): Boolean = prefs.getBoolean("showInfo", false)

    fun setShowInfo(on: Boolean) {
        prefs.edit { putBoolean("showInfo", on) }
    }

    /** Whether the status-bar time moves from the pill to a line above the film's logo. */
    fun showStatusBarTime(): Boolean = prefs.getBoolean("showStatusBarTime", false)

    fun setShowStatusBarTime(on: Boolean) {
        prefs.edit { putBoolean("showStatusBarTime", on) }
    }

    /** Whether Home puts a black gradient behind the corner's time, logo and film details. */
    fun showDim(): Boolean = prefs.getBoolean("showDim", false)

    /**
     * Whether the wallpaper's picture fills the screen, rather than keeping the top right corner
     * with the rest of it taking the picture's colours as a blur. The old corner-only preference
     * is folded in once, so the picture on screen does not change on an update.
     */
    fun fullBackground(): Boolean {
        if (prefs.contains("posterCorner")) {
            val corner = prefs.getBoolean("posterCorner", true)
            prefs.edit { putBoolean("fullBackground", !corner).remove("posterCorner") }
        }
        return prefs.getBoolean("fullBackground", false)
    }

    fun setFullBackground(on: Boolean) {
        prefs.edit { putBoolean("fullBackground", on) }
    }

    fun setShowDim(on: Boolean) {
        prefs.edit { putBoolean("showDim", on) }
    }

    /**
     * Whether Home plays the current film's own trailer, silent, once the wallpaper has been left
     * alone for [TRAILER_QUIET_MS]. No trailer in the library means the still backdrop stays: a
     * wallpaper must not start playing the film itself. The old three-way preference is folded in
     * once — a trailer or a clip both become this one switch.
     */
    fun autoTrailer(): Boolean {
        if (prefs.contains("dynamic")) {
            val old = prefs.getString("dynamic", "off") != "off"
            prefs.edit { putBoolean("autoTrailer", old).remove("dynamic") }
        }
        return prefs.getBoolean("autoTrailer", false)
    }

    fun setAutoTrailer(on: Boolean) {
        prefs.edit { putBoolean("autoTrailer", on) }
    }

    /**
     * How the play capsule opens a film. `emby` (Emby直连) hands the film to an Emby app through
     * Emby's own link — to the package in [directPlayer] when one is chosen, otherwise to each app
     * in turn. `stream` (视频流) gives a plain video player the film's own file address. Older
     * settings that said `auto`, `direct`, `custom`, `atv` or `std` were all Emby links and fold
     * into `emby`.
     */
    fun player(): String =
        if (prefs.getString("player", "emby") == "stream") "stream" else "emby"

    fun setPlayer(value: String): Boolean {
        if (value != "emby" && value != "stream") return false
        prefs.edit { putString("player", value) }
        return true
    }

    /** The package an Emby link is forced to, or blank for Auto (every Emby app gets a turn). */
    fun directPlayer(): String =
        prefs.getString("directPlayer", "").orEmpty()
            .ifBlank { prefs.getString("customPlayer", "").orEmpty() }

    fun setDirectPlayer(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        prefs.edit {
            putString("directPlayer", pkg)
            putString("player", "emby")
        }
        return true
    }

    /** Back to Auto: no package forced, every Emby app gets a turn. */
    fun setAutoPlayer() {
        prefs.edit {
            putString("player", "emby")
            remove("directPlayer")
            remove("customPlayer")
        }
    }

    /** The package a stream is handed to in `stream` mode; blank means ask with a chooser. */
    fun streamPlayer(): String = prefs.getString("streamPlayer", "").orEmpty()

    fun setStreamPlayer(packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        prefs.edit {
            putString("streamPlayer", pkg)
            putString("player", "stream")
        }
        return true
    }

    /** An installed app that answers an Emby link; the label is what the TV shows on its chip. */
    data class PlayerApp(val packageName: String, val label: String)

    /** Emby clients that take a link, listed even when their filter is narrower than our probe. */
    private val KNOWN_PLAYERS = listOf("tv.emby.embyatv", "com.mb.android", "org.emby")

    /**
     * The installed apps that can actually play a film from an Emby link — the only ones the play
     * capsule can hand a film to, so the only ones the Emby row lists. Detection is by
     * declaration: Emby TV answers `embyatv://…/play|direct|displayitem|startapp`, the standard app
     * answers `emby://items/{serverId}/{itemId}`. A player that only signs in to an Emby server
     * inside itself, and declares no link at all, cannot be sent a film and is not listed.
     * QUERY_ALL_PACKAGES (the launcher already has it) makes every app visible on Android 11+.
     */
    fun installedPlayers(): List<PlayerApp> {
        val pm = app.packageManager

        fun labelOf(pkg: String): String {
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            return info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                ?.takeIf { it.isNotBlank() } ?: pkg
        }

        val found = LinkedHashMap<String, PlayerApp>()
        for (pkg in KNOWN_PLAYERS) {
            if (pkg == app.packageName) continue
            if (runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() != null) {
                found[pkg] = PlayerApp(pkg, labelOf(pkg))
            }
        }
        val probes = listOf(
            "emby://items/0/0",
            "embyatv://tv.emby.embyatv/play/0",
            "embyatv://tv.emby.embyatv/direct/0",
            "embyatv://tv.emby.embyatv/displayitem/0",
            "embyatv://tv.emby.embyatv/startapp",
        )
        for (link in probes) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
            val list = runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
            for (ri in list) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == app.packageName || pkg in found) continue
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: pkg
                found[pkg] = PlayerApp(pkg, label)
            }
        }
        return found.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    /**
     * Video players known to open a plain film address, listed in `stream` mode. Only these are
     * offered: the TV's built-in player answers a video link but cannot decode most Emby films, so
     * a list built from intent filters alone would be full of apps that fail at the first frame.
     */
    private val STREAM_PLAYERS = listOf(
        "org.videolan.vlc",
        "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro",
        "org.xbmc.kodi",
        "com.brouken.player",
        "is.xyz.mpv",
    )

    /**
     * The installed whitelisted players that can take a video address. Each is also checked for a
     * video or http VIEW filter, so a package that is installed but cannot be handed a link is
     * never offered.
     */
    fun installedStreamPlayers(): List<PlayerApp> {
        val pm = app.packageManager
        val probes = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse("http://127.0.0.1/a.mp4"), "video/*")
            },
            Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1/a.mp4")),
        )
        val handles = HashSet<String>()
        for (probe in probes) {
            runCatching { pm.queryIntentActivities(probe, 0) }.getOrDefault(emptyList())
                .forEach { ri -> ri.activityInfo?.packageName?.let { handles += it } }
        }
        val found = LinkedHashMap<String, PlayerApp>()
        for (pkg in STREAM_PLAYERS) {
            if (pkg !in handles) continue
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: pkg
            found[pkg] = PlayerApp(pkg, label)
        }
        return found.values.sortedBy { it.label.lowercase(Locale.getDefault()) }
    }

    /** The metadata Home draws under the logo; one film's worth, kept beside the picture. */
    data class FilmInfo(
        val name: String = "",
        val rating: String = "",
        val year: String = "",
        val country: String = "",
        val minutes: Int = 0,
        val genres: String = "",
        val overview: String = "",
    )

    /** The current film's details, or null before any have been fetched. */
    @Synchronized
    fun info(): FilmInfo? {
        val text = prefs.getString("filmInfo", null)?.takeIf { it.isNotBlank() } ?: return null
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        return FilmInfo(
            name = o.optString("name"),
            rating = o.optString("rating"),
            year = o.optString("year"),
            country = o.optString("country"),
            minutes = o.optInt("minutes"),
            genres = o.optString("genres"),
            overview = o.optString("overview"),
        )
    }

    private fun saveInfo(i: FilmInfo) {
        prefs.edit {
            putString("filmInfo", JSONObject()
                .put("name", i.name)
                .put("rating", i.rating)
                .put("year", i.year)
                .put("country", i.country)
                .put("minutes", i.minutes)
                .put("genres", i.genres)
                .put("overview", i.overview)
                .toString())
        }
    }

    /**
     * The chosen film's details, from the one-item endpoint rather than the library list: the
     * list is fetched with Limit=2000 and adding overviews to all of it would bloat every deal.
     * A missing field is simply blank; a failed request keeps the previous film's details only
     * until a new picture arrives, and is never fatal.
     */
    private fun infoFrom(o: JSONObject): FilmInfo {
        val rating = o.optDouble("CommunityRating", 0.0)
        val year = o.optInt("ProductionYear", 0)
        val minutes = (o.optLong("RunTimeTicks", 0L) / 10_000_000L / 60L).toInt()
        val countries = jsonStrings(o.optJSONArray("ProductionLocations"))
        val genres = jsonStrings(o.optJSONArray("Genres"))
        return FilmInfo(
            name = o.optString("Name"),
            rating = if (rating > 0.0) String.format(java.util.Locale.US, "%.1f", rating) else "",
            year = if (year > 0) year.toString() else "",
            country = countries.take(2).joinToString("、"),
            minutes = minutes,
            genres = genres.take(3).joinToString(" / "),
            overview = o.optString("Overview").trim(),
        )
    }

    private fun jsonStrings(arr: JSONArray?): List<String> =
        if (arr == null) emptyList()
        else (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }

    /** The film shown last, so the next look deals a different one where the library has another. */
    private var lastId: String? = null

    /** Signed-in tokens, one per connection; cached in memory and prefs across a TV restart. */
    private val tokens = HashMap<String, String>()
    private val userIds = HashMap<String, String>()

    /** Why the last [test], [libraries] or [fetch] failed, in words the phone page can show. */
    @Volatile
    var lastError: String? = null
        private set

    /** One "server + account" connection, as shown and edited on the phone page. */
    data class Conn(
        val id: String,
        val name: String,
        val base: String,
        val user: String,
        val password: String,
        val libs: Set<String> = emptySet()
    ) {
        fun usable(): Boolean = base.isNotBlank() && user.isNotBlank() && password.isNotBlank()
    }

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        migrate()
        all().forEach { c ->
            prefs.getString("token_${c.id}", null)?.takeIf { it.isNotBlank() }?.let { tokens[c.id] = it }
            prefs.getString("userId_${c.id}", null)?.takeIf { it.isNotBlank() }?.let { userIds[c.id] = it }
        }
    }

    /**
     * One-time move from the old single-configuration layout. The account, password and library
     * picks are kept as the first connection; the API key, its mode flag and its token are dropped.
     * The cached picture is untouched, so the wallpaper does not go blank on the upgrade.
     */
    private fun migrate() {
        if (prefs.contains("conns")) return
        val oldUrl = prefs.getString("url", null).orEmpty()
        val oldUser = prefs.getString("user", null).orEmpty()
        val oldPw = prefs.getString("password", null).orEmpty()
        val picked = prefs.getStringSet("libs", null).orEmpty()
        val out = JSONArray()
        if (oldUrl.isNotBlank() && oldUser.isNotBlank() && oldPw.isNotBlank()) {
            out.put(JSONObject()
                .put("id", "migrated")
                .put("name", "")
                .put("base", oldUrl)
                .put("user", oldUser)
                .put("password", oldPw)
                .put("libs", JSONArray(picked.toList())))
        }
        prefs.edit {
            putString("conns", out.toString())
            putString("active", if (out.length() > 0) "migrated" else "")
            remove("url"); remove("mode"); remove("key"); remove("user")
            remove("password"); remove("libs"); remove("token"); remove("userId")
        }
        DiagLog.i("emby: migrated ${out.length()} connection(s), API key data removed")
    }

    /** All saved connections, in the order they were added. */
    fun all(): List<Conn> {
        val text = prefs.getString("conns", null).orEmpty()
        if (text.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val base = o.optString("base").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val picked = o.optJSONArray("libs")?.let { a ->
                (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }
            }.orEmpty().toSet()
            val user = o.optString("user")
            val storedName = o.optString("name")
            // A name equal to the user name was auto-filled by an earlier build, meaning "not
            // typed". Keep it blank so the phone page falls back to the address (owner, 2026-12-11).
            val name = storedName.takeIf { it.isNotBlank() && it != user }.orEmpty()
            Conn(id, name, base, user, o.optString("password"), picked)
        }
    }

    /**
     * Connections whose films may be dealt, as a set: the owner wants Hemby and HEMBY2 ticked at
     * the same time. A phone built before this change has one id in "active"; that is carried into
     * the new "actives" set on first read. An explicit empty set means none are enabled.
     */
    @Synchronized
    fun activeIds(): Set<String> {
        val text = prefs.getString("actives", null)
        if (text == null) {
            val old = prefs.getString("active", null).orEmpty()
            val ids = if (old.isNotBlank()) setOf(old)
                      else all().firstOrNull()?.let { setOf(it.id) }.orEmpty()
            prefs.edit { putString("actives", JSONArray(ids.toList()).toString()) }
            return ids
        }
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptySet()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.toSet()
    }

    /** Every enabled, usable connection; the wallpaper pool is their films together. */
    fun actives(): List<Conn> = all().filter { it.id in activeIds() && it.usable() }

    fun activeId(): String = actives().firstOrNull()?.id.orEmpty()

    /** Kept for callers that only need one source. */
    fun active(): Conn? = actives().firstOrNull()

    fun configured(): Boolean = actives().isNotEmpty()

    /** Library picks across the enabled connections; empty means every library. */
    fun pickedLibs(): Set<String> = actives().flatMap { it.libs }.toSet()

    /** Ticks one connection on or off; other ticks stay as they are. */
    @Synchronized
    fun setActive(id: String, on: Boolean): Boolean {
        if (all().none { it.id == id }) return false
        val ids = activeIds().toMutableSet()
        if (on) ids += id else ids -= id
        prefs.edit { putString("actives", JSONArray(ids.toList()).toString()) }
        clearPicture()
        return true
    }

    /** Builds a connection from the phone page; an empty password keeps the saved one. */
    fun typed(
        rawId: String,
        rawName: String,
        rawUrl: String,
        rawUser: String,
        rawPassword: String,
        libs: Set<String>
    ): Conn? {
        val base = normalize(rawUrl) ?: return null
        val user = rawUser.trim()
        val id = rawId.trim().ifBlank { "c${System.currentTimeMillis()}" }
        val previous = all().firstOrNull { it.id == id }
        return Conn(
            id,
            rawName.trim(),
            base,
            user,
            rawPassword.ifBlank { previous?.password.orEmpty() },
            libs
        )
    }

    /** A library offered by the server: its ID for ParentId, its name and film count for the phone. */
    class Lib(val id: String, val name: String, val count: Int = 0)

    /**
     * One blacklist rule, built from a film picked in the phone's search: its title, its Emby Item
     * ID and its TMDB ID. Any one of the three naming a film hides it, across every connection and
     * library. A blank field never matches, so a rule with only a TMDB ID stays precise. Rules typed
     * by hand in web128 (kind/value) are still read and turn into a one-field rule.
     */
    data class Ban(val name: String, val id: String, val tmdb: String) {
        fun key(): String = listOf(name, id, tmdb).joinToString("\u0000") { it.trim().lowercase() }
        fun label(): String = name.ifBlank { id.ifBlank { tmdb } }
        fun filled(): Boolean = name.isNotBlank() || id.isNotBlank() || tmdb.isNotBlank()
    }

    /** A film found by the phone's search, in one of the saved connections' picked libraries. */
    class SearchHit(
        val name: String, val id: String, val tmdb: String,
        val libId: String, val conn: String
    )

    /** All blacklist rules, in the order they were added. */
    @Synchronized
    fun bans(): List<Ban> {
        val text = prefs.getString("bans", null).orEmpty()
        if (text.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val b = if (o.has("kind")) {
                val value = o.optString("value").trim()
                when (o.optString("kind")) {
                    "name" -> Ban(value, "", "")
                    "id" -> Ban("", value, "")
                    "tmdb" -> Ban("", "", value)
                    else -> null
                }
            } else {
                Ban(o.optString("name"), o.optString("id"), o.optString("tmdb"))
            }
            b?.takeIf { it.filled() }
        }
    }

    private fun saveBans(list: List<Ban>) {
        prefs.edit {
            putString("bans", JSONArray().apply {
                list.forEach {
                    put(JSONObject().put("name", it.name).put("id", it.id).put("tmdb", it.tmdb))
                }
            }.toString())
        }
        invalidateCounts()
    }

    /** The tick on the blacklist row: when off, the saved rules are kept but do not filter. */
    fun banEnabled(): Boolean = prefs.getBoolean("banEnabled", true)

    fun setBanEnabled(on: Boolean) {
        prefs.edit { putBoolean("banEnabled", on) }
        invalidateCounts()
        clearPicture()
    }

    @Synchronized
    fun clearBans() {
        saveBans(emptyList())
        clearPicture()
    }

    /**
     * Films on this connection that can actually be dealt. Counted from the same catalogue the
     * wallpaper uses, with the blacklist applied only while its tick is on — a raw library total
     * minus every rule was wrong when rules belonged to other libraries. Cached for a short while,
     * and explicitly dropped whenever rules, the tick or the library picks change.
     */
    fun available(c: Conn): Int {
        if (!c.usable()) return 0
        val now = System.currentTimeMillis()
        val stamp = prefs.getLong("totalAt_${c.id}", 0L)
        val saved = prefs.getInt("libtotal_${c.id}", 0)
        if (stamp > 0 && now - stamp < 10 * 60_000) return saved
        if (now - stamp < 60_000) return saved   // do not retry every phone tap while offline
        val count = runCatching { films(c, c.libs, ignoreBans = !banEnabled()).size }.getOrDefault(saved)
        prefs.edit {
            putInt("libtotal_${c.id}", count)
            putLong("totalAt_${c.id}", now)
        }
        return count
    }

    /** The phone's number must move at once when rules, their tick or library picks change. */
    @Synchronized
    private fun invalidateCounts() {
        val editor = prefs.edit()
        all().forEach { editor.remove("totalAt_${it.id}") }
        editor.apply()
    }

    /**
     * Adds one film from the search or the Home ban button; a repeat is a no-op. A new rule goes to
     * the front so the most recently banned film is the first one listed on the phone. Clears the
     * picture so it goes away.
     */
    @Synchronized
    fun addBan(name: String, id: String, tmdb: String): Boolean {
        val b = Ban(name.trim(), id.trim(), tmdb.trim())
        if (!b.filled()) return false
        val list = bans().toMutableList()
        if (list.any { it.key() == b.key() }) return true
        list.add(0, b)
        saveBans(list)
        // Rebuild the deal pool so a fresh five cannot draw the film just banned from the
        // sixty-second cache. Without this, Home's dots shrank to one after a ban (2026-12-13).
        pickPoolAt = 0L
        pickPool = emptyList()
        clearPicture()
        DiagLog.i("emby: banned ${b.label()}")
        return true
    }

    @Synchronized
    fun removeBan(name: String, id: String, tmdb: String): Boolean {
        val key = Ban(name, id, tmdb).key()
        val before = bans()
        val after = before.filterNot { it.key() == key }
        if (after.size == before.size) return false
        saveBans(after)
        return true
    }

    /** True when any of the rule's three identifiers names the film; blank ones never match. */
    private fun matches(b: Ban, name: String, id: String, tmdb: String): Boolean =
        (b.name.isNotBlank() && name.trim().equals(b.name.trim(), ignoreCase = true)) ||
            (b.id.isNotBlank() && id.equals(b.id.trim(), ignoreCase = true)) ||
            (b.tmdb.isNotBlank() && tmdb.equals(b.tmdb.trim(), ignoreCase = true))

    private fun isBanned(f: Film, rules: List<Ban>): Boolean =
        rules.any { matches(it, f.name, f.id, f.tmdb) }

    /**
     * Films to ban, found by title, Emby Item ID or TMDB ID in the libraries of every saved
     * connection. A connection with no picks means all its libraries. Capped so a one-digit query
     * cannot drag a whole catalogue to the phone.
     */
    fun search(q: String): List<SearchHit> {
        val needle = q.trim().lowercase()
        if (needle.isBlank()) return emptyList()
        val rules = bans()
        val found = LinkedHashMap<String, SearchHit>()
        for (c in all()) {
            if (!c.usable()) continue
            val scope: List<String?> = if (c.libs.isEmpty()) listOf(null) else c.libs.toList()
            for (parent in scope) {
                val parentParam = if (parent == null) "" else "&ParentId=${enc(parent)}"
                val address = "${api(c.base)}/Items?Recursive=true&IncludeItemTypes=Movie,Series" +
                    parentParam + "&Fields=ProviderIds&Limit=2000"
                val arr = runCatching { JSONObject(get(c, address)).optJSONArray("Items") }
                    .getOrNull() ?: continue
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val id = o.optString("Id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val name = o.optString("Name")
                    val tmdb = o.optJSONObject("ProviderIds")?.optString("Tmdb").orEmpty()
                    val libId = o.optString("ParentId").ifBlank { parent.orEmpty() }
                    val match = name.lowercase().contains(needle) ||
                        id.lowercase().contains(needle) ||
                        (tmdb.isNotBlank() && tmdb.lowercase().contains(needle))
                    if (!match || rules.any { matches(it, name, id, tmdb) }) return@mapNotNull null
                    SearchHit(name, id, tmdb, libId, c.id)
                }.forEach { found.putIfAbsent(it.id, it) }
            }
        }
        return found.values.take(80)
    }

    fun pictureFile(): File = pictureFile

    fun previewFile(): File = previewFile

    /** Adds or edits one connection, ticking it on as a source when it is new. */
    @Synchronized
    fun upsert(c: Conn, makeActive: Boolean = true): Boolean {
        if (!c.usable()) return false
        val list = all().filter { it.id != c.id } + c
        val ids = activeIds().toMutableSet()
        if (makeActive || ids.isEmpty()) ids += c.id
        prefs.edit {
            putString("conns", encode(list))
            putString("actives", JSONArray(ids.toList()).toString())
        }
        invalidateCounts()
        return true
    }

    /** Removes a connection and everything cached for it. */
    @Synchronized
    fun remove(id: String) {
        val wasActive = id in activeIds()
        val list = all().filter { it.id != id }
        val ids = activeIds() - id
        prefs.edit {
            putString("conns", encode(list))
            putString("actives", JSONArray(ids.toList()).toString())
            remove("token_$id"); remove("userId_$id")
        }
        tokens.remove(id)
        userIds.remove(id)
        invalidateCounts()
        if (wasActive) clearPicture()
    }

    private fun encode(list: List<Conn>): String = JSONArray().apply {
        list.forEach {
            put(JSONObject()
                .put("id", it.id)
                .put("name", it.name)
                .put("base", it.base)
                .put("user", it.user)
                .put("password", it.password)
                .put("libs", JSONArray(it.libs.toList())))
        }
    }.toString()

    fun clearPicture() {
        lastId = null
        pictureFile.delete()
        previewFile.delete()
        logoFile.delete()
        dropNext()
        prefs.edit {
            remove("filmInfo")
            remove("currentItem")
            remove("currentConn")
        }
    }

    /**
     * Hands the film behind the current wallpaper to an Emby app; the app must already be signed
     * in. Emby for Android TV (`tv.emby.embyatv`) answers
     * `embyatv://tv.emby.embyatv/play/{itemId}`, the standard app (`com.mb.android`, `org.emby`)
     * answers `emby://items/{serverId}/{itemId}`. `direct` sends the link straight to the chosen
     * package; `auto` tries each in turn and finishes with a chooser, so a player the app does not
     * know by package still gets a chance.
     */
    fun play(context: Context): Boolean {
        val item = prefs.getString("currentItem", null)?.takeIf { it.isNotBlank() } ?: return false
        val connId = prefs.getString("currentConn", null)?.takeIf { it.isNotBlank() } ?: return false
        return play(context, item, connId)
    }

    /**
     * Hands [item] (of connection [connId]) to an Emby app: the screensaver keeps the film it shows
     * beside its own frame and plays that one, whatever the shared current item has become.
     */
    fun play(context: Context, item: String, connId: String): Boolean {
        if (item.isBlank() || connId.isBlank()) return false
        val sid = prefs.getString("serverId_$connId", null).orEmpty()
        val pm = context.packageManager

        fun view(link: String, pkg: String? = null): Intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (pkg != null) setPackage(pkg)
            }
        fun starts(intent: Intent) =
            runCatching { pm.resolveActivity(intent, 0) }.getOrNull() != null &&
                runCatching { context.startActivity(intent) }.isSuccess

        val atv = "embyatv://tv.emby.embyatv/play/$item"
        val std = "emby://items/$sid/$item"

        // 视频流: skip Emby entirely and give a plain player the film's own address.
        if (player() == "stream") {
            val url = streamUrl(item, connId)
            if (url == null) {
                DiagLog.i("emby play: no stream url for $item")
                return false
            }
            fun open(typed: Boolean): Intent = if (typed) {
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(url), "video/*")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                view(url)
            }
            val pkg = streamPlayer()
            val forced = if (pkg.isBlank()) emptyList()
                else listOf(open(true).setPackage(pkg), open(false).setPackage(pkg))
            if ((forced + listOf(open(true), open(false))).any { starts(it) }) return true
            val chooser = Intent.createChooser(
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.parse(url), "video/*")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                context.getString(R.string.emby_play),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(chooser) }.isSuccess) return true
            DiagLog.i("emby play: no player took the stream for $item")
            return false
        }

        // Emby直连: an explicit package is sent through the intent:// form so Android does not put
        // its own chooser in front. Both Emby links are tried in the same package; a player that
        // only knows one of them still works. No package means Auto: every app gets a turn.
        val pkg = directPlayer()
        if (pkg.isNotBlank()) {
            val links = buildList {
                add("intent://tv.emby.embyatv/play/$item#Intent;scheme=embyatv;package=$pkg;end")
                if (sid.isNotBlank()) {
                    add("intent://items/$sid/$item#Intent;scheme=emby;package=$pkg;end")
                }
            }
            val targets = links.mapNotNull { text ->
                runCatching { Intent.parseUri(text, Intent.URI_INTENT_SCHEME) }.getOrNull()
                    ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            }
            if (targets.any { starts(it) }) return true
            DiagLog.i("emby play: direct $pkg did not answer")
        }

        val candidates = listOf(
            view(atv, "tv.emby.embyatv"), view(std, "com.mb.android"), view(std, "org.emby"),
            view(atv), view(std),
        )
        if (candidates.any { starts(it) }) return true

        // Nothing matched a known package: let the system list whatever can open the ATV link.
        val chooser = Intent.createChooser(view(atv), context.getString(R.string.emby_play))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(chooser) }.isSuccess
    }

    /**
     * The current film as its own file over HTTP, with the login token in the query so a player
     * can fetch it without Emby's headers. `static=true` asks Emby not to transcode: the player
     * gets the original file and decodes it itself, which is the point of handing it to VLC, Kodi
     * or MX Player.
     */
    private fun streamUrl(item: String, connId: String): String? {
        val c = all().firstOrNull { it.id == connId } ?: return null
        val t = runCatching { token(c) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return stream(c, item, t)
    }

    /** The item Home's backdrop belongs to, or blank before the first one has been dealt. */
    fun currentItem(): String = prefs.getString("currentItem", "").orEmpty()

    /**
     * The film on the wallpaper as one of the five dot picks, for the moment a turn publishes a
     * film the current five do not hold. The row can then light its dot at once, before the fresh
     * five has been read from the library (which may go to the server). Null when the details
     * have not been kept, which is exactly when Home is not showing the dots.
     */
    fun currentPick(): Pick? {
        val id = currentItem().takeIf { it.isNotBlank() } ?: return null
        val details = info() ?: return null
        val conn = prefs.getString("currentConn", "").orEmpty()
        // The logo flag follows the logo actually on disk: a hard-coded false here made the
        // head dot of a rebuilt row drop the current film's logo as soon as it was stepped to
        // (stage() trusted the flag and deleted the file — the owner, 2026-12-15).
        return Pick(id, details.name, conn, imageKind(), hasLogo(), details)
    }

    /**
     * The current film's own trailer for the wallpaper player, when the library has one and the
     * owner asked for it. No trailer means no film either: the wallpaper keeps its still picture.
     * The file is streamed (`static=true`, so the NAS does not transcode) with the login token in
     * the query — ExoPlayer needs no headers. Blocking: call off the main thread.
     */
    data class Play(
        val uri: String,
        val startMs: Long,
        val clipMs: Long,
        val runTimeMs: Long,
        val trailer: Boolean,
    )

    fun playback(): Play? {
        if (!autoTrailer()) return null
        val item = currentItem().takeIf { it.isNotBlank() } ?: return null
        val connId = prefs.getString("currentConn", "").orEmpty().takeIf { it.isNotBlank() } ?: return null
        val c = all().firstOrNull { it.id == connId } ?: return null
        val t = runCatching { token(c) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val uid = prefs.getString("userId_$connId", "").orEmpty().takeIf { it.isNotBlank() } ?: return null
        val details = JSONObject(
            get(c, "${api(c.base)}/Users/${enc(uid)}/Items/${enc(item)}" +
                "?Fields=LocalTrailers,RunTimeTicks,Type")
        )
        val trailers = details.optJSONArray("LocalTrailers")
        val trailerId = (0 until (trailers?.length() ?: 0)).mapNotNull { i ->
            trailers?.optJSONObject(i)?.optString("Id")?.takeIf { it.isNotBlank() }
        }.firstOrNull() ?: return null
        return Play(stream(c, trailerId, t), 0L, TRAILER_MS, TRAILER_MS, trailer = true)
    }

    /** The film's own file over HTTP, ready for a player that takes none of Emby's headers. */
    private fun stream(c: Conn, id: String, token: String): String =
        "${api(c.base)}/Videos/${enc(id)}/stream?static=true&MediaSourceId=${enc(id)}" +
            "&api_key=${enc(token)}&DeviceId=aerial-tv-wallpaper"

    /** RunTimeTicks are 100 ns each. */
    private fun ticksToMillis(o: JSONObject): Long = o.optLong("RunTimeTicks", 0L) / 10_000L

    /** The current film's logo decoded upright and no larger than [w]×[h], or null if none. */
    fun logo(w: Int, h: Int): Bitmap? {
        val f = logoFile
        if (!f.exists()) { DiagLog.i("emby: logo missing"); return null }
        val b = Images.decodeUpright(f, w, h)
        if (b == null) DiagLog.i("emby: logo decode failed (${f.length()} bytes)")
        return b
    }

    /**
     * The libraries this login can see, for the phone page's pick list. The user's own views are
     * tried first — this is what the Emby apps use, and it respects that user's library rights —
     * then the older folder endpoints for servers that answer those but not Views.
     */
    fun libraries(c: Conn): List<Lib> {
        val attempts = mutableListOf<String>()
        runCatching { token(c) }.getOrNull()?.let { userIds[c.id] }?.let { uid ->
            attempts += "${api(c.base)}/Users/$uid/Views"
        }
        attempts += "${api(c.base)}/Library/SelectableMediaFolders"
        attempts += "${api(c.base)}/Library/VirtualFolders"
        attempts += "${api(c.base)}/Items?Recursive=false&IncludeItemTypes=CollectionFolder&Limit=100"
        for (address in attempts) {
            val found: List<Lib> = runCatching {
                val text = get(c, address)
                val node = runCatching { JSONObject(text) }.getOrNull()
                val arr = node?.optJSONArray("Items")
                    ?: runCatching { JSONArray(text) }.getOrNull()
                    ?: return@runCatching emptyList<Lib>()
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val id = (o.optString("Id").takeIf { it.isNotBlank() }
                        ?: o.optString("ItemId").takeIf { it.isNotBlank() })
                        ?: return@mapNotNull null
                    Lib(id, o.optString("Name").ifBlank { id }, countOf(c, id))
                }
            }.getOrElse { e ->
                DiagLog.i("emby libs: ${e.message} @ ${address.substringBefore('?')}")
                emptyList()
            }
            DiagLog.i("emby libs: ${found.size} from ${address.substringBefore('?')}")
            if (found.isNotEmpty()) {
                lastError = null
                return found
            }
        }
        lastError = "没有读取到媒体库"
        return emptyList()
    }

    /**
     * How many titles a library holds, for the phone's pick list. Same scope as [films] — movies
     * and whole series, not every episode — and Limit=0 asks Emby for just TotalRecordCount, so
     * this costs one tiny response per library rather than transferring the whole catalogue.
     */
    private fun countOf(c: Conn, libId: String): Int = runCatching {
        val address = "${api(c.base)}/Items?ParentId=${enc(libId)}&Recursive=true" +
            "&IncludeItemTypes=Movie,Series&Limit=0"
        JSONObject(get(c, address)).optInt("TotalRecordCount", 0)
    }.getOrDefault(0)

    /** A connection's login: how many films it offers, or why it cannot. */
    class Test(val ok: Boolean, val count: Int, val error: String?)

    /** Asks for the films without changing what is on screen, with the values typed on the phone. */
    fun test(c: Conn, libs: Set<String>): Test {
        if (!c.usable()) return Test(false, 0, "请填地址和登录信息")
        return try {
            // Count before the blacklist, so the phone can show "total minus blocked" itself.
            val films = films(c, libs, ignoreBans = true)
            if (films.isEmpty()) Test(false, 0, "选中的媒体库里没有影片") else Test(true, films.size, null)
        } catch (e: Exception) {
            Log.w(TAG, "library test failed", e)
            Test(false, 0, messageOf(e))
        }
    }

    /**
     * Deals one film: picks one different from last time where there is one, downloads its picture
     * (and, as asked, its logo and details) into [picture]/[logo]/[info]. True when a picture is on
     * disk. Called off the main thread; one at a time. [avoid] keeps the film already dealt for the
     * next turn out of the pool, so the two turns of the carousel are never the same title.
     */
    @Synchronized
    private fun deal(
        picture: File,
        logo: File,
        infoFile: File,
        preview: File,
        filmFile: File,
        itemKey: String,
        connKey: String,
        avoid: Set<String>,
        withLogo: Boolean,
        withInfo: Boolean,
    ): Boolean {
        val sources = actives()
        if (sources.isEmpty()) return false
        return try {
            // One pool for every ticked connection; a film remembers which server it came from.
            val films = sources.flatMap { films(it, it.libs) }
            if (films.isEmpty()) {
                lastError = "媒体库里没有影片"
                return false
            }
            // The chosen carousel type comes first; a film without that image falls through to
            // the next one, so a title is never dropped just for a missing thumb or backdrop.
            val wanted = imageKind()
            val order = if (wanted == "thumb") listOf("thumb", "backdrop", "primary")
            else listOf("backdrop", "primary", "thumb")
            fun has(f: Film, k: String) = when (k) {
                "primary" -> f.primary
                "thumb" -> f.thumb
                else -> f.backdrop
            }
            var chosen = order.first()
            var choices: List<Film> = emptyList()
            for (k in order) {
                val pool = films.filter { has(it, k) }
                if (pool.isNotEmpty()) { chosen = k; choices = pool; break }
            }
            if (choices.isEmpty()) {
                lastError = "媒体库里没有可用的图片"
                return false
            }
            // With the logo mode on, favour a film that has one so the spot is never blank.
            if (nameMode() == "logo") {
                val withLogos = choices.filter { it.logo }
                if (withLogos.isNotEmpty()) choices = withLogos
            }
            val pool = if (choices.size > 1) choices.filter { it.key() !in avoid }.ifEmpty { choices } else choices
            val film = pool.random()
            val c = sources.firstOrNull { it.id == film.conn } ?: return false
            val imageType = when (chosen) {
                "primary" -> "Primary"
                "thumb" -> "Thumb"
                else -> "Backdrop"
            }
            val width = if (chosen == "primary") 1080 else 1920
            val address = "${api(c.base)}/Items/${film.id}/Images/$imageType/0?maxWidth=$width&quality=90"
            val part = File(picture.path + ".part")
            part.delete()
            if (!download(c, address, part)) {
                part.delete()
                return false
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(part.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                part.delete()
                lastError = "剧照无法解码"
                return false
            }
            if (!part.renameTo(picture)) {
                part.delete()
                lastError = "剧照无法写入"
                return false
            }
            // The logo, if any and if Home is showing it: one small PNG beside the picture.
            // A failure here is not fatal — no logo means Home keeps its clock.
            if (withLogo && nameMode() == "logo" && film.logo) {
                val logoAddress = "${api(c.base)}/Items/${film.id}/Images/Logo/0?maxWidth=640&quality=90"
                val lp = File(logo.path + ".part")
                lp.delete()
                if (download(c, logoAddress, lp) && lp.length() > 0) {
                    lp.renameTo(logo)
                } else {
                    lp.delete()
                    logo.delete()
                }
            } else {
                logo.delete()
            }
            // The film's details came with its library record above (one request, no failure
            // window). Save them for Home; log a short line so a blank panel can be diagnosed.
            if (withInfo && (showInfo() || nameMode() == "text")) {
                infoFile.writeText(infoJson(film.info))
                DiagLog.i("emby: info ${film.info.rating}/${film.info.year}/${film.info.country}/" +
                    "${film.info.minutes}/${film.info.genres} overview=${film.info.overview.length}")
            } else infoFile.delete()
            // The play capsule and the trailer need to know which item this backdrop is; for a
            // dealt-in-advance film that id waits in its own key until the turn is promoted.
            prefs.edit {
                putString(itemKey, film.id)
                putString(connKey, film.conn)
            }
            filmFile.writeText(film.name.ifBlank { film.id })
            if (picture == pictureFile) lastId = film.key()
            runCatching {
                val bmp = BitmapFactory.decodeFile(picture.path) ?: return@runCatching
                val small = if (wanted == "fanart") Images.cover(bmp, 384, 216)
                            else Images.fitWhole(bmp, 384, 216)
                val p = File(preview.path + ".part")
                p.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                p.renameTo(preview)
                bmp.recycle()
                if (small !== bmp) small.recycle()
            }
            DiagLog.i("emby: dealt ${film.name.ifBlank { film.id }}")
            lastError = null
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not deal a backdrop", e)
            lastError = messageOf(e)
            false
        }
    }

    /** The JSON kept beside a dealt film so no extra library request is needed at the turn. */
    private fun infoJson(i: FilmInfo): String = JSONObject()
        .put("name", i.name).put("rating", i.rating).put("year", i.year)
        .put("country", i.country).put("minutes", i.minutes)
        .put("genres", i.genres).put("overview", i.overview).toString()

    /** Downloads the film for the wallpaper now, in place. The normal one-at-a-time path. */
    fun fetch(): Boolean {
        val ok = deal(
            pictureFile, logoFile, File(app.filesDir, "emby-info.json"),
            previewFile, File(app.filesDir, "emby-film.txt"), "currentItem", "currentConn",
            avoid = setOfNotNull(lastId), withLogo = true, withInfo = true,
        )
        if (ok) applyInfoFile(File(app.filesDir, "emby-info.json"))
        return ok
    }

    /**
     * Deals the film for the *next* turn into the next files, without publishing it: the picture
     * on screen, the logo, the info panel and [currentItem] all stay as they are. Called off the
     * main thread. The current film is kept out of the pool so the two turns differ.
     */
    @Synchronized
    fun prepareNext(): Boolean {
        if (preparingNext || nextPictureFile.exists()) return hasNext()
        preparingNext = true
        try {
            return deal(
                nextPictureFile, nextLogoFile, nextInfoFile,
                File(app.filesDir, "emby-next-preview.jpg"), File(app.filesDir, "emby-next-film.txt"),
                "nextItem", "nextConn",
                avoid = setOfNotNull(lastId), withLogo = true, withInfo = true,
            )
        } finally {
            preparingNext = false
        }
    }

    /** Whether a film was dealt for the next turn and is ready to publish. */
    fun hasNext(): Boolean = nextPictureFile.exists()

    /** Set while a turn is being dealt, so two callers never fetch the same film twice. */
    @Volatile
    private var preparingNext = false

    fun preparingNext(): Boolean = preparingNext

    /**
     * Publishes the film dealt for the next turn: the pre-downloaded picture and its logo, info
     * and item id become the current ones without another network request. A failure leaves the
     * current wallpaper alone and drops the half-dealt turn.
     */
    @Synchronized
    fun promoteNext(): Boolean {
        if (!nextPictureFile.exists()) return false
        return try {
            val item = prefs.getString("nextItem", "").orEmpty()
            val conn = prefs.getString("nextConn", "").orEmpty()
            File(pictureFile.path + ".part").delete()
            pictureFile.delete()
            check(nextPictureFile.renameTo(pictureFile)) { "剧照无法写入" }
            val pl = File(logoFile.path + ".part"); pl.delete(); logoFile.delete()
            if (nextLogoFile.exists()) nextLogoFile.renameTo(logoFile)
            val pv = File(previewFile.path + ".part"); pv.delete(); previewFile.delete()
            File(app.filesDir, "emby-next-preview.jpg").renameTo(previewFile)
            applyInfoFile(nextInfoFile)
            prefs.edit {
                putString("currentItem", item)
                putString("currentConn", conn)
                remove("nextItem"); remove("nextConn")
            }
            // Remember what is now on screen so the next deal does not pick it again.
            if (item.isNotBlank()) lastId = "$conn\u0000$item"
            runCatching {
                val f = File(app.filesDir, "emby-next-film.txt")
                if (f.exists()) { DiagLog.i("emby: turned to ${f.readText()}"); f.delete() }
            }
            lastError = null
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not promote the next backdrop", e)
            lastError = messageOf(e)
            dropNext()
            false
        }
    }

    /** Publishes the info kept beside a dealt picture. */
    private fun applyInfoFile(from: File) {
        val text = from.takeIf { it.exists() }?.readText()
        if (text.isNullOrBlank()) prefs.edit { remove("filmInfo") }
        else prefs.edit { putString("filmInfo", text) }
    }

    /** Drops the film dealt for the next turn; used on a settings change and after a turn. */
    @Synchronized
    fun dropNext() {
        nextPictureFile.delete()
        nextLogoFile.delete()
        nextInfoFile.delete()
        File(app.filesDir, "emby-next-preview.jpg").delete()
        File(app.filesDir, "emby-next-film.txt").delete()
        prefs.edit { remove("nextItem"); remove("nextConn") }
    }

    /** One of the five films offered by the little dots at the bottom of Home. */
    data class Pick(
        val id: String, val name: String, val conn: String,
        val image: String, val logo: Boolean, val info: FilmInfo,
    ) {
        fun key(): String = "$conn\u0000$id"
    }

    @Volatile private var pickPool: List<Pick> = emptyList()
    @Volatile private var pickPoolAt = 0L
    @Volatile private var pickList: List<Pick> = emptyList()
    /** True when the last pool build could not reach the server, so the row is worth drawing again. */
    @Volatile private var pickPoolOffline = false

    /** The server could not be read on the last draw: a retry later may fill the row. */
    fun picksOffline(): Boolean = pickPoolOffline

    /** The five films behind Home's bottom dots; empty until they have been drawn. */
    fun picks(): List<Pick> = pickList

    /**
     * Draws a fresh five for this visit to Home, off the main thread. The pool of titles is kept
     * for a minute so coming back does not ask the server for the whole library every time; the
     * five are drawn anew each visit. The film already on screen leads the row, so one dot always
     * matches the picture behind it.
     */
    @Synchronized
    fun drawPicks(count: Int = 5): List<Pick> {
        if (!configured()) {
            pickList = emptyList()
            return emptyList()
        }
        if (pickPool.isEmpty() || SystemClock.elapsedRealtime() - pickPoolAt > 60_000L) {
            val wanted = imageKind()
            val order = if (wanted == "thumb") listOf("thumb", "backdrop", "primary")
                        else listOf("backdrop", "primary", "thumb")
            // The server may not be reachable yet at boot (Wi-Fi still coming up, NAS asleep): an
            // uncaught ConnectException here killed the whole launcher and started it again — the
            // wallpaper/black double flash after a reboot (owner, 2026-12-15). Keep the row we
            // already have (the restored current film) and try again on a later draw.
            val pool = runCatching {
                actives().flatMap { c ->
                    films(c, c.libs).map { f ->
                        val image = order.first { k ->
                            when (k) {
                                "primary" -> f.primary
                                "thumb" -> f.thumb
                                else -> f.backdrop
                            }
                        }
                        Pick(f.id, f.name, f.conn, image, f.logo, f.info)
                    }
                }
            }.onFailure { Log.w(TAG, "library list failed", it) }.getOrNull()
            if (pool == null) {
                pickPoolOffline = true
                if (pickPool.isEmpty()) return pickList
            } else {
                pickPoolOffline = false
                pickPool = pool
                pickPoolAt = SystemClock.elapsedRealtime()
            }
        }
        val distinct = pickPool.distinctBy { it.key() }
        if (distinct.isEmpty()) {
            pickList = emptyList()
            return emptyList()
        }
        val current = currentItem()
        val head = distinct.filter { it.id == current }.take(1)
        val others = distinct.filter { it.id != current }
        // In logo mode favour films that have a logo, as deal() does: one drawn without one
        // would leave Home's logo spot blank until the next turn (the owner, 2026-12-15).
        val withLogos = if (nameMode() == "logo") others.filter { it.logo } else emptyList()
        val rest = (withLogos.ifEmpty { others }).shuffled().take((count - head.size).coerceAtLeast(0))
        pickList = (head + rest).take(count)
        return pickList
    }

    /**
     * Puts one of the drawn films on screen now: its picture, logo and details replace the
     * current film's, so the play capsule follows the dot that has the focus. Called off the main
     * thread, one deal at a time like [promoteNext].
     */
    @Synchronized
    fun stage(pick: Pick): Boolean {
        val c = actives().firstOrNull { it.id == pick.conn } ?: return false
        return try {
            val type = when (pick.image) {
                "primary" -> "Primary"
                "thumb" -> "Thumb"
                else -> "Backdrop"
            }
            val width = if (pick.image == "primary") 1080 else 1920
            val address = "${api(c.base)}/Items/${pick.id}/Images/$type/0?maxWidth=$width&quality=90"
            val part = File(pictureFile.path + ".part")
            part.delete()
            if (!download(c, address, part)) {
                part.delete()
                return false
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(part.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                part.delete()
                lastError = "剧照无法解码"
                return false
            }
            if (!part.renameTo(pictureFile)) {
                part.delete()
                lastError = "剧照无法写入"
                return false
            }
            // In logo mode the logo is fetched for every film, not only for picks whose library
            // flag says so: a pick rebuilt from the current film could carry a stale flag, and
            // trusting it deleted the logo on screen instead of downloading it again (the owner,
            // 2026-12-15). One extra attempt only where a logo is expected.
            if (nameMode() == "logo") {
                val lp = File(logoFile.path + ".part")
                val logoAddress = "${api(c.base)}/Items/${pick.id}/Images/Logo/0?maxWidth=640&quality=90"
                var ok = false
                for (attempt in 0 until if (pick.logo) 2 else 1) {
                    lp.delete()
                    if (download(c, logoAddress, lp) && lp.length() > 0) { ok = true; break }
                }
                if (ok && lp.renameTo(logoFile)) {
                    DiagLog.i("emby: logo ${pick.id} saved")
                } else {
                    DiagLog.i("emby: logo failed ${pick.id} err=${lastError ?: "-"} flag=${pick.logo}")
                    lp.delete()
                    logoFile.delete()
                }
            } else {
                DiagLog.i("emby: no logo mode=${nameMode()} ${pick.id}")
                logoFile.delete()
            }
            File(app.filesDir, "emby-info.json").writeText(infoJson(pick.info))
            // The panel reads the details kept in prefs, not the file: without this a film put on
            // screen by a dot or the thirty-second turn changed the picture and the name but left
            // the previous film's rating, year and overview behind (the owner, 2026-12-13).
            applyInfoFile(File(app.filesDir, "emby-info.json"))
            File(app.filesDir, "emby-film.txt").writeText(pick.name.ifBlank { pick.id })
            prefs.edit {
                putString("currentItem", pick.id)
                putString("currentConn", pick.conn)
            }
            lastId = pick.key()
            runCatching {
                val bmp = BitmapFactory.decodeFile(pictureFile.path) ?: return@runCatching
                val small = if (imageKind() == "fanart") Images.cover(bmp, 384, 216)
                            else Images.fitWhole(bmp, 384, 216)
                val p = File(previewFile.path + ".part")
                p.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                p.renameTo(previewFile)
                bmp.recycle()
                if (small !== bmp) small.recycle()
            }
            DiagLog.i("emby: picked ${pick.name.ifBlank { pick.id }}")
            lastError = null
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not put a picked film on screen", e)
            lastError = messageOf(e)
            false
        }
    }

    fun hasPicture(): Boolean = pictureFile.exists()

    /** Whether a logo of the current film is on disk (for the "logo" name mode). */
    fun hasLogo(): Boolean = logoFile.exists()

    /**
     * The picture at [w]×[h], or null before one has arrived. A thumbnail is shown whole over its
     * own frosted copy rather than cutting a thin landscape strip out of its middle.
     */
    fun picture(w: Int, h: Int): Bitmap? {
        val file = pictureFile.takeIf { it.exists() } ?: return null
        return if (imageKind() == "fanart") Images.decodeCover(file, w, h) else Images.decodeWhole(file, w, h)
    }

    /** The card's picture: the small copy, else the picture itself. */
    fun preview(w: Int, h: Int): Bitmap? =
        previewFile.takeIf { it.exists() }?.let { Images.decodeCover(it, w, h) } ?: picture(w, h)

    private data class Film(
        val id: String, val name: String, val backdrop: Boolean, val primary: Boolean,
        val thumb: Boolean = false, val logo: Boolean = false,
        val tmdb: String = "", val conn: String = "",
        val info: FilmInfo = FilmInfo()
    ) {
        fun key(): String = "$conn\u0000$id"
    }

    /**
     * Films in the picked libraries. Movies and whole Series, not Episodes: asking for Episode
     * counted every single episode as a separate film (2780 where the owner has ~570 titles,
     * 2026-12-11). A series is dealt as one title and uses its own backdrop. No ImageTypes filter
     * and a high Limit, so a title without a backdrop falls back to its poster without being lost.
     */
    private fun films(c: Conn, libs: Set<String>, ignoreBans: Boolean = false): List<Film> {
        val scope: List<String?> = if (libs.isEmpty()) listOf(null) else libs.toList()
        val rules = if (!ignoreBans && banEnabled()) bans() else emptyList()
        val seen = LinkedHashSet<Film>()
        for (parent in scope) {
            val parentParam = if (parent == null) "" else "&ParentId=${enc(parent)}"
            val address = "${api(c.base)}/Items?Recursive=true&IncludeItemTypes=Movie,Series" +
                parentParam + "&Fields=BackdropImageTags,ImageTags,ProviderIds," +
                "CommunityRating,ProductionYear,ProductionLocations,RunTimeTicks,Genres,Overview" +
                "&Limit=2000" + langParam()
            val arr = JSONObject(get(c, address)).optJSONArray("Items") ?: continue
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("Id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val tags = o.optJSONArray("BackdropImageTags")
                val backdrop = tags != null && tags.length() > 0
                val imageTags = o.optJSONObject("ImageTags")
                val primary = imageTags?.optString("Primary").orEmpty().isNotBlank()
                val thumb = imageTags?.optString("Thumb").orEmpty().isNotBlank()
                val logo = imageTags?.optString("Logo").orEmpty().isNotBlank()
                if (!backdrop && !primary && !thumb) return@mapNotNull null
                val film = Film(
                    id,
                    o.optString("Name"),
                    backdrop,
                    primary,
                    thumb,
                    logo,
                    o.optJSONObject("ProviderIds")?.optString("Tmdb").orEmpty(),
                    c.id,
                    infoFrom(o)
                )
                if (isBanned(film, rules)) return@mapNotNull null
                film
            }.forEach { seen.add(it) }
        }
        return seen.toList()
    }

    /** `http://host:8096/emby`, whether the `/emby` part was typed or not. */
    private fun api(base: String): String = if (base.endsWith("/emby")) base else "$base/emby"

    /** Emby returns the localized title when asked for the device's language. */
    private fun langParam(): String {
        val tag = Locale.getDefault().toLanguageTag()
        return "&Language=${enc(tag)}"
    }

    /** Exchanges one connection's name and password for a token, cached until the login changes. */
    @Synchronized
    private fun token(c: Conn, force: Boolean = false): String {
        val cached = tokens[c.id]
        if (!force && !cached.isNullOrBlank()) return cached
        val address = "${api(c.base)}/Users/AuthenticateByName"
        val body = JSONObject().put("Username", c.user).put("Pw", c.password).toString()
        val o = JSONObject(post(address, body))
        val t = o.optString("AccessToken").takeIf { it.isNotBlank() } ?: error("登录失败")
        val uid = o.optJSONObject("User")?.optString("Id")?.takeIf { it.isNotBlank() }
        tokens[c.id] = t
        if (uid != null) userIds[c.id] = uid
        // The Emby app's item deep link needs this server id; it comes with the sign-in reply.
        val sid = o.optString("ServerId").takeIf { it.isNotBlank() }
            ?: o.optJSONObject("User")?.optString("ServerId")?.takeIf { it.isNotBlank() }
        prefs.edit {
            putString("token_${c.id}", t)
            putString("userId_${c.id}", uid)
            if (sid != null) putString("serverId_${c.id}", sid)
        }
        DiagLog.i("emby: signed in as ${c.user}")
        return t
    }

    private fun post(address: String, body: String): String {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = CONNECT_MS
        c.readTimeout = READ_MS
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty(
            "X-Emby-Authorization",
            "Emby Client=\"AerialTV\", Device=\"TV\", DeviceId=\"aerial-tv-wallpaper\", Version=\"1.0\""
        )
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code == 401) error("账号或密码错误")
            if (code !in 200..299) error("HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** A JSON GET signed for [c]; one retry with a fresh token if a session has expired. */
    private fun get(c: Conn, address: String, retry: Boolean = true): String {
        val conn = URL(address).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_MS
        conn.readTimeout = READ_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("X-Emby-Token", token(c))
        try {
            val code = conn.responseCode
            if (code == 401 && retry) {
                token(c, force = true)
                return get(c, address, retry = false)
            }
            if (code !in 200..299) error("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun download(c: Conn, address: String, to: File, retry: Boolean = true): Boolean {
        val conn = URL(address).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_MS
        conn.readTimeout = READ_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("X-Emby-Token", token(c))
        try {
            val code = conn.responseCode
            if (code == 401 && retry) {
                token(c, force = true)
                return download(c, address, to, retry = false)
            }
            if (code !in 200..299) {
                lastError = "HTTP $code"
                return false
            }
            if (conn.contentLength > MAX_BYTES) {
                lastError = "剧照太大"
                return false
            }
            var total = 0L
            conn.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) {
                            lastError = "剧照太大"
                            return false
                        }
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (total == 0L) {
                lastError = "剧照为空"
                return false
            }
            return true
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** "192.168.2.7:8096" or "http://host/emby" as an address; null when it cannot be one. */
    private fun normalize(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        s = s.trimEnd('/')
        return runCatching {
            val u = URL(s)
            if (u.host.isNullOrBlank()) null else s
        }.getOrNull()
    }

    /** A failure in words for the phone page: timeouts and refused connections read plainly. */
    private fun messageOf(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "连接超时"
        is java.net.ConnectException -> "连不上服务器"
        is java.net.UnknownHostException -> "找不到服务器"
        else -> e.message ?: e.javaClass.simpleName
    }
}
