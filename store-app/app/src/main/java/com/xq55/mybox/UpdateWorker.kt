package com.xq55.mybox

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Periodically checks the store for new versions of installed apps. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = Settings.localized(applicationContext)
        val entries = try {
            StoreRepository.withStatusInBackground(ctx, StoreRepository.fetchIndex(ctx))
        } catch (e: IOException) {
            XLog.w("update check: index not reachable, will retry", e)
            return Result.retry()
        } catch (e: JSONException) {
            XLog.w("update check: index damaged, will retry", e)
            return Result.retry()
        }
        val unseen = Settings.newApps(ctx, entries.map { it.app }).toSet()
        val new = entries.filter { it.status == AppStatus.NOT_INSTALLED && it.app in unseen }.map { it.app }
        if (new.isNotEmpty()) {
            post(ctx, NEW_APP_NOTIFICATION_ID, ctx.resources.getQuantityString(R.plurals.notif_new_app, new.size, new.size), new.map { it.name })
        }
        val updates = entries.filter { it.status == AppStatus.UPDATE_AVAILABLE }
        if (updates.isEmpty()) return Result.success()

        val autoInstall = Settings.autoUpdate(ctx) && Build.VERSION.SDK_INT >= 31 &&
            ctx.packageManager.canRequestPackageInstalls()
        // Mobile data is the person's money: there the updates are only told about, once.
        val held = autoInstall && Settings.wifiOnly(ctx) &&
            ctx.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        if (held) {
            XLog.i("update check: ${updates.size} waiting for Wi-Fi")
            tell(ctx, emptyList(), updates.map { it.app }, once = true)
            return Result.success()
        }
        val (own, others) = updates.partition { it.app.packageName == ctx.packageName }
        if (autoInstall) {
            for (e in others) if (Installer.updatesAlone(ctx, e.app)) Installer.downloadAndInstall(ctx, e.app)
        }
        // Tell what really happened: an update that needed a confirmation is still waiting.
        val updated = others.filter { e ->
            (StoreRepository.installedVersion(ctx, e.app.packageName) ?: 0) >= e.app.versionCode
        }
        val waiting = (others - updated.toSet()) + if (autoInstall) emptyList() else own
        tell(ctx, updated.map { it.app }, waiting.map { it.app })
        // The store's own update goes last: installing it restarts this process.
        if (autoInstall) own.filter { Installer.updatesAlone(ctx, it.app) }.forEach { Installer.downloadAndInstall(ctx, it.app) }
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "updates"
        private const val NOTIFICATION_ID = 1
        private const val NEW_APP_NOTIFICATION_ID = 2

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("update-check", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        /**
         * One notification: updates still waiting for the person first, else what was updated.
         * With silent updates only what waits is told, and once for each version, not at every check.
         * [once]: what waits is told once for each version whatever is chosen.
         */
        internal fun tell(ctx: Context, updated: List<StoreApp>, waiting: List<StoreApp>, once: Boolean = false) {
            val silent = Settings.autoUpdate(ctx) && Settings.silentUpdate(ctx)
            if (waiting.isEmpty()) {
                if (silent) NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID) // what waited is done
                if (silent || updated.isEmpty()) return
            }
            val untold = Settings.untold(ctx, waiting)
            if ((silent || once) && !untold) return
            val title = if (waiting.isNotEmpty()) {
                ctx.getString(R.string.notif_available, waiting.size)
            } else {
                ctx.resources.getQuantityString(R.plurals.notif_updated, updated.size, updated.size)
            }
            post(ctx, NOTIFICATION_ID, title, waiting.ifEmpty { updated }.map { it.name })
        }

        private fun post(ctx: Context, id: Int, title: String, names: List<String>) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT)
            )
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(ctx.getColor(R.color.brand_gold_dark))
                .setContentTitle(title)
                .setContentText(names.joinToString(ctx.getString(R.string.list_separator)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(ctx).notify(id, n)
        }
    }
}

object Settings {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun autoUpdate(ctx: Context) = prefs(ctx).getBoolean("auto_update", true)
    fun setAutoUpdate(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("auto_update", v).apply()

    /** Automatic updates leave mobile data alone. On from the start, as in the big stores. */
    fun wifiOnly(ctx: Context) = prefs(ctx).getBoolean("wifi_only", true)
    fun setWifiOnly(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("wifi_only", v).apply()

    /** Apps update without a notification. Off until chosen. */
    fun silentUpdate(ctx: Context) = prefs(ctx).getBoolean("silent_update", false)
    fun setSilentUpdate(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("silent_update", v).apply()

    /** Versions the phone would not install without a confirmation: they wait for the person's tap. */
    fun needsTap(ctx: Context, pkg: String, version: Long) = "$pkg:$version" in prefs(ctx).getStringSet("needs_tap", null).orEmpty()

    @Synchronized
    fun setNeedsTap(ctx: Context, pkg: String, version: Long) {
        val others = prefs(ctx).getStringSet("needs_tap", null).orEmpty().filterNot { it.startsWith("$pkg:") }
        prefs(ctx).edit().putStringSet("needs_tap", others.toSet() + "$pkg:$version").apply()
    }

    /** True when a version in [waiting] was not told about yet; remembers them all. */
    @Synchronized
    fun untold(ctx: Context, waiting: List<StoreApp>): Boolean {
        val now = waiting.map { "${it.packageName}:${it.versionCode}" }.toSet()
        val told = prefs(ctx).getStringSet("told_updates", null).orEmpty()
        if (now != told) prefs(ctx).edit().putStringSet("told_updates", now).apply()
        return !told.containsAll(now)
    }

    /**
     * The apps of [apps] that were never seen in the store before, and remembers them all.
     * The first time everything is new, so nothing is.
     */
    @Synchronized
    fun newApps(ctx: Context, apps: List<StoreApp>): List<StoreApp> {
        val ready = apps.filter { it.available }
        val known = prefs(ctx).getStringSet("known_apps", null)
        val names = ready.map { it.packageName }.toSet()
        if (known == null || !known.containsAll(names)) {
            prefs(ctx).edit().putStringSet("known_apps", known.orEmpty() + names).apply()
        }
        return if (known == null) emptyList() else ready.filter { it.packageName !in known }
    }

    /** Light, dark or the phone's own. Whoever chose light or dark before 1.0.42 keeps it. */
    private var look: MutableStateFlow<Look>? = null

    @Synchronized
    fun look(ctx: Context): StateFlow<Look> = look ?: MutableStateFlow(savedLook(ctx)).also { look = it }

    internal fun savedLook(ctx: Context): Look {
        val p = prefs(ctx)
        val saved = p.getString("look", null)
        return Look.entries.find { it.name == saved }
            ?: if (!p.contains("dark_theme")) Look.PHONE else if (p.getBoolean("dark_theme", false)) Look.DARK else Look.LIGHT
    }

    fun setLook(ctx: Context, v: Look) {
        prefs(ctx).edit().putString("look", v.name).apply()
        (look(ctx) as MutableStateFlow).value = v
    }

    /** XQ55's black and gold instead of the phone's colours. Off until chosen, as before 1.0.51; whoever chose keeps the choice. */
    private var xq55Colors: MutableStateFlow<Boolean>? = null

    @Synchronized
    fun xq55Colors(ctx: Context): StateFlow<Boolean> =
        xq55Colors ?: MutableStateFlow(savedXq55Colors(ctx)).also { xq55Colors = it }

    internal fun savedXq55Colors(ctx: Context) = prefs(ctx).getBoolean("xq55_colors", false)

    fun setXq55Colors(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("xq55_colors", v).apply()
        (xq55Colors(ctx) as MutableStateFlow).value = v
    }

    /** XQ55 Color Icons in the menu and on the apps' pages. On from the start since 1.0.51; whoever chose before it keeps the choice. */
    private var colorIcons: MutableStateFlow<Boolean>? = null

    @Synchronized
    fun colorIcons(ctx: Context): StateFlow<Boolean> =
        colorIcons ?: MutableStateFlow(savedColorIcons(ctx)).also { colorIcons = it }

    internal fun savedColorIcons(ctx: Context) = prefs(ctx).getBoolean("color_icons", true)

    fun setColorIcons(ctx: Context, v: Boolean) {
        prefs(ctx).edit().putBoolean("color_icons", v).apply()
        (colorIcons(ctx) as MutableStateFlow).value = v
    }

    /** App language: "ar" or "en". Starts as the phone's language when it is Arabic, else English. */
    private var language: MutableStateFlow<String>? = null

    private fun phoneLanguage() = if (Locale.getDefault().language == "ar") "ar" else "en"

    fun language(ctx: Context): StateFlow<String> =
        language ?: MutableStateFlow(
            prefs(ctx).getString("language", null)?.takeIf { it == "ar" || it == "en" } ?: phoneLanguage()
        ).also { language = it }

    fun setLanguage(ctx: Context, v: String) {
        if (v != "ar" && v != "en") return
        prefs(ctx).edit().putString("language", v).apply()
        (language(ctx) as MutableStateFlow).value = v
    }

    /** [ctx] with its resources in the chosen language (Activity features still work through it). */
    fun localized(ctx: Context, lang: String = language(ctx).value): Context {
        val locale = Locale.forLanguageTag("$lang-u-nu-latn") // numbers are 0-9 in Arabic too
        val conf = Configuration(ctx.resources.configuration).apply {
            setLocale(locale)
            setLayoutDirection(locale)
        }
        val res = ctx.createConfigurationContext(conf).resources
        return object : ContextWrapper(ctx) {
            override fun getResources(): Resources = res
        }
    }
}
