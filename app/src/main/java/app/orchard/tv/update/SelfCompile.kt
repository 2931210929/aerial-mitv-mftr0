package app.orchard.tv.update

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.orchard.tv.MainActivity
import app.orchard.tv.system.DiagLog
import java.io.File
import kotlin.system.exitProcess

/**
 * Compiles an uncompiled Aerial by installing the running APK over itself together with the dex
 * metadata it already carries (assets/aerial-dm/28.dm for Android 9-11, 31.dm for 12+), the same
 * way an update from Control Center does. The .dm travels *inside* the APK: it has to be on the
 * device for the device's package manager to use it (docs/PERF-2026-10-30.md). The same version
 * again is an ordinary replace: settings, wallpaper, photos and granted permissions stay.
 *
 * Nothing is compiled in the background. After every install the row "Make Aerial Smoother" stays
 * in Control Center, beside Personalize, until the owner chooses to run it: a compile is tens of
 * seconds of CPU, and on Android 9-11 it also asks the owner to confirm the reinstall. Doing it
 * behind someone's back was why an update felt stuck for a moment (2026-12-03).
 *
 * Android 7 and 8 take no dex metadata at install; there the package manager can still be asked
 * to compile in place ([askSystemNow]), but only from a debug broadcast, never automatically.
 *
 * A successful in-place compile restarts Home ([restartHome]): the new oat is loaded only by a
 * fresh process, so without that the owner would feel no change until the next boot (2026-12-04).
 */
object SelfCompile {
    private const val TAG = "AerialUpdates"
    private const val PREFS = "self_compile"
    private const val KEY_SYSTEM_RESULT = "system_result"

    /** Below this the oat file holds no compiled code (only verified: tens of KB). */
    private const val COMPILED_BYTES = 1L shl 20

    /** Shown beside Personalize while this install is uncompiled; the owner decides when to run it. */
    var offered by mutableStateOf(false); private set

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var checkedThisRun = false
    /** The package manager would not compile in place: the next press uses the .dm reinstall. */
    private var preferReinstall = false

    /** The compiled code beside the APK, in bytes, or null where none is found. Only opened by name: the folder cannot be listed. */
    fun odexBytes(context: Context): Long? = runCatching {
        val dir = File(File(context.applicationInfo.sourceDir).parentFile, "oat")
        listOf("arm", "arm64", "x86", "x86_64").map { File(dir, "$it/base.odex") }
            .firstOrNull { it.exists() }?.length()
    }.getOrNull()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun uncompiled(context: Context) = odexBytes(context)?.let { it < COMPILED_BYTES } == true

    /**
     * Whether the row helps: the official package, uncompiled. Android 9+ needs the metadata this
     * APK carries; Android 7-8 have no metadata, so there the row asks the package manager instead.
     */
    private fun worthIt(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 24 || !Updates.canInstall(context)) return false
        val odex = odexBytes(context) ?: return false
        return odex < COMPILED_BYTES && (Build.VERSION.SDK_INT < 28 || Updates.ownDexMetadata(context) != null)
    }

    /** Once per process, off the main thread (it reads the APK). */
    fun init(context: Context) {
        if (checkedThisRun) return
        checkedThisRun = true
        val worth = worthIt(context)
        if (worth) DiagLog.i("self compile: uncompiled (odex ${odexBytes(context)?.div(1024)} KB); offering")
        offered = worth
    }

    /** Someone else compiled it (ADB, an in-app update with metadata): the row goes. */
    fun recheck(context: Context) {
        if (!offered) return
        val odex = odexBytes(context) ?: return
        if (odex < COMPILED_BYTES) return
        offered = false
        DiagLog.i("self compile: compiled since (odex ${odex / 1024} KB); no longer offered")
    }

    /** A reinstall the owner asked for was refused or cancelled: let them try again. */
    fun reoffer(context: Context) {
        offered = worthIt(context)
    }

    fun diagnostics(context: Context): String =
        "offered=$offered" +
            (prefs(context).getString(KEY_SYSTEM_RESULT, null)?.let { ", package manager: $it" } ?: "")

    fun onHomeStarted(context: Context) {
        recheck(context)
    }

    // Deliberately no background compile: the owner runs the row when it suits them.
    fun onHomeStopped() = Unit
    fun onScreensaver(still: () -> Boolean) = Unit

    /**
     * Android 7 to 11: ask the package manager to compile Aerial in place, as
     * `adb shell cmd package compile` does. Only from a debug broadcast; no automatic caller.
     */
    private fun askSystem(context: Context) {
        val app = context.applicationContext
        val before = odexBytes(app)
        val started = android.os.SystemClock.elapsedRealtime()
        var said = runCatching { PackageCompile.compile(app, "speed-profile") }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
        if (said.contains("Success") && uncompiled(app)) {
            said = runCatching { PackageCompile.compile(app, "speed") }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }
        }
        val after = odexBytes(app)
        val done = after != null && after >= COMPILED_BYTES
        val took = android.os.SystemClock.elapsedRealtime() - started
        val result = if (done) "compiled, odex ${after!! / 1024} KB in ${took / 1000} s" else "not compiled (${said.take(120)}), odex ${after?.div(1024)} KB"
        prefs(app).edit { putString(KEY_SYSTEM_RESULT, result) }
        Log.i(TAG, "self compile: package manager asked, odex $before -> $after bytes in $took ms: $said")
        DiagLog.i("self compile: package manager: $result")
        if (!done) {
            preferReinstall = true
            main.post { reoffer(app) }
        } else {
            restartHome(app)
        }
    }

    /**
     * An oat file is loaded only by a new process, so a successful compile is not felt until Home
     * restarts. Arm a system alarm first (it lives past this process), then kill ours: the system
     * brings its default launcher straight back, and the alarm is the fallback for firmwares that
     * leave Home down while a screensaver or another app is in front. MainActivity is singleTask,
     * so the alarm's second arrival only brings an already-running Home to the front (2026-12-04).
     */
    internal fun restartHome(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = runCatching {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            PendingIntent.getActivity(app, 9071, intent, flags)
        }.getOrNull()
        if (pending != null) runCatching {
            val alarm = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val at = SystemClock.elapsedRealtime() + 2000L
            if (Build.VERSION.SDK_INT >= 23)
                alarm.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending)
            else
                alarm.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pending)
        }.onFailure { Log.w(TAG, "self compile: could not arm restart alarm", it) }
        Log.i(TAG, "self compile: compiled; restarting Home to load the machine code")
        DiagLog.i("self compile: compiled; restarting Home to load the machine code")
        // A beat for the log and the removed row to settle, then kill ours.
        main.postDelayed({ exitProcess(0) }, 600L)
    }

    /** ConfigReceiver's system_compile: debug only, ask the package manager now. */
    fun askSystemNow(context: Context) {
        Thread({ askSystem(context) }, "self-compile").start()
    }

    /**
     * From Control Center's row. Android 7-11: first ask the package manager to compile in place —
     * no reinstall, no confirmation, settings and wallpaper untouched, the compiled code from the
     * next start. Only where the firmware refuses that (Xiaomi MiTV-MTEQ0/MFTP0, Skyworth 8R134_A7D)
     * does the next press reinstall with this APK's own .dm, which needs the owner's confirmation.
     * Android 12+: only a reinstall carries metadata the system still accepts.
     */
    fun run(context: Context, auto: Boolean) {
        val app = context.applicationContext
        offered = false
        if (Build.VERSION.SDK_INT in 24..30 && !preferReinstall) {
            Log.i(TAG, "self compile: asking the package manager")
            DiagLog.i("self compile: asking the package manager for an in-place compile")
            Thread({ askSystem(app) }, "self-compile").start()
            return
        }
        Log.i(TAG, "self compile: reinstalling (${if (auto) "auto" else "asked"}), odex ${odexBytes(app)} bytes")
        DiagLog.i("self compile: reinstalling with this APK's dex metadata (${if (auto) "auto" else "asked"})")
        if (Build.VERSION.SDK_INT >= 28) Updates.reinstallSelf(app, auto)
    }

    /** ConfigReceiver's self_compile: debug only, now, even if the row was not offered. */
    fun runNow(context: Context) {
        run(context, auto = false)
    }
}
