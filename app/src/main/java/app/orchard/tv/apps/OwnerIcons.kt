package app.orchard.tv.apps

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The owner's own tile pictures, kept in his GitHub repo and named after the package
 * (`docs/tile-icons/<package>.png`, e.g. `tv.emby.embyatv.png`). Only the installed apps' pictures
 * are fetched, into files/owner-icons; a package with no file on the site is simply absent here and
 * the upstream [IconLibrary] is used instead. A picture uploaded in the phone page (CustomIcons)
 * still wins, and so does a choice the owner made there explicitly.
 *
 * An input (HDMI, tuner, USB) has no package and no file-safe id, so it is fetched under a plain
 * name made from its kind ([SourceIcons]: `source-hdmi1`, `source-atv`...).
 *
 * No index: the file name *is* the package, so adding a picture to the repo is all it takes. The
 * site is checked at most every [RETRY_MS] and fully (re-downloading pictures already here, so an
 * edit reaches the TV) every [FULL_CHECK_MS] or after an update. raw.githubusercontent.com times out
 * on this TV (verified 2026-12-03), so jsDelivr serves the same repo through its China nodes.
 */
object OwnerIcons {
    private const val TAG = "AerialOwnerIcons"
    // raw.githubusercontent.com is throttled on this TV (SocketTimeout, verified 2026-12-03);
    // jsDelivr serves the same repo through its China nodes and answers immediately here.
    private const val BASE = "https://cdn.jsdelivr.net/gh/le5inioo/Aerial-MiTV@main/docs/tile-icons/"
    private const val RETRY_MS = 10 * 60 * 1000L
    private const val FULL_CHECK_MS = 12 * 60 * 60 * 1000L

    /** Bumped when pictures arrive, so Home redraws its tiles. */
    var version by mutableIntStateOf(0); private set

    private lateinit var dir: File
    private lateinit var prefs: SharedPreferences
    private val refreshing = Mutex()
    private var lastAttempt = 0L

    fun init(context: Context) {
        if (::dir.isInitialized) return
        dir = File(context.filesDir, "owner-icons").apply { mkdirs() }
        prefs = context.applicationContext.getSharedPreferences("owner_icons", Context.MODE_PRIVATE)
    }

    private fun fileFor(pkg: String): File? =
        if (::dir.isInitialized && isValidName(pkg)) File(dir, "$pkg.png").takeIf { it.exists() } else null

    /**
     * A package name, or an input's plain name such as `source-hdmi1` ([SourceIcons]): letters,
     * digits, dots, underscores and dashes. No slash (a path) and no ".." (out of the folder).
     */
    fun isValidName(name: String): Boolean =
        name.length in 1..64 && NAME.matches(name) && !name.contains("..") && !name.startsWith("-")

    private val NAME = Regex("^[A-Za-z0-9_.-]+$")

    /** The owner's picture of [pkg] is on this TV. */
    fun has(pkg: String): Boolean = fileFor(pkg) != null

    /** The owner's picture of [pkg] as decoded for a tile, or null. Off the main thread. */
    fun load(pkg: String): Bitmap? = fileFor(pkg)?.let { BitmapFactory.decodeFile(it.path) }

    /** When [pkg]'s picture changed, so the tile cache redraws; 0 without one. */
    fun stamp(pkg: String): Long = fileFor(pkg)?.let { it.lastModified() + it.name.hashCode().toLong() } ?: 0L

    /** Called on the main thread when pictures arrived. */
    fun changed() { version++ }

    /** For the diagnostics report: initialized, how many pictures are here, and the last check. */
    fun describe(): String = if (!::dir.isInitialized) "not initialized" else
        "initialized pictures=${dir.listFiles()?.count { it.name.endsWith(".png") } ?: 0}" +
            " checked_at=${prefs.getLong("checked_at", 0)} checked_by=${prefs.getInt("checked_by", 0)}"

    /**
     * Fetches the pictures of the installed apps that are not here yet (all of them on a full
     * check, so an edited picture reaches the TV). True when a tile's picture may have changed.
     * Off the main thread; a network failure is only logged and retried on a later load.
     */
    suspend fun refresh(installed: Set<String>): Boolean = withContext(Dispatchers.IO) {
        if (!::dir.isInitialized || !refreshing.tryLock()) return@withContext false
        try {
            val now = System.currentTimeMillis()
            val fullCheck = now - prefs.getLong("checked_at", 0) > FULL_CHECK_MS ||
                prefs.getInt("checked_by", 0) != app.orchard.tv.BuildConfig.VERSION_CODE
            if (now - lastAttempt < RETRY_MS && !fullCheck) return@withContext false
            lastAttempt = now

            var changed = false
            for (pkg in installed) {
                if (!isValidName(pkg)) continue
                val file = File(dir, "$pkg.png")
                if (file.exists() && !fullCheck) continue
                if (download(BASE + pkg + ".png", file)) changed = true
            }
            if (fullCheck) prefs.edit {
                putLong("checked_at", now)
                putInt("checked_by", app.orchard.tv.BuildConfig.VERSION_CODE)
            }
            if (changed) Log.i(TAG, "owner icons refreshed")
            changed
        } finally {
            refreshing.unlock()
        }
    }

    private fun connect(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
        }

    /** Downloads one picture atomically; false for a 404 (no picture here) or a broken file. */
    private fun download(url: String, to: File): Boolean {
        val c = connect(url)
        try {
            if (c.responseCode != HttpURLConnection.HTTP_OK) return false
            val tmp = File(dir, to.name + ".part")
            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            val ok = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                .also { BitmapFactory.decodeFile(tmp.path, it) }.outWidth > 0
            if (!ok || !tmp.renameTo(to)) { tmp.delete(); return false }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "could not fetch $url", e)
            return false
        } finally {
            c.disconnect()
        }
    }
}
