package com.xq55.mybox

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One app as published in repo/apps.json. */
data class StoreApp(
    val packageName: String,
    val name: String,
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val iconUrl: String?,
    val changelog: String,
    val size: Long,
    val updatedAt: String,
    val minSdk: Int,
    /** Half-line description by language: "ar" and "en". */
    val about: Map<String, String> = emptyMap(),
    /** False for an app that is listed but not ready to download yet. */
    val available: Boolean = true,
    /** True for an app that can be installed but is still being finished: shown with a Beta badge. */
    val beta: Boolean = false,
    /** SHA-256 of the APK in lowercase hex, when the index gives one. */
    val sha256: String? = null,
    /** What changed, in Arabic; empty when the release came without it. */
    val changelogAr: String = "",
    /** What the app's own page shows besides the card. */
    val page: AppPageInfo = AppPageInfo(),
) {
    /** The day this version came out, e.g. "30 December 2026", in [language] and [zone]; null when the index does not say. */
    fun releaseDay(language: String, zone: ZoneId = ZoneId.systemDefault()): String? = try {
        DateTimeFormatter.ofPattern("d MMMM uuuu", Locale(language)).format(Instant.parse(updatedAt).atZone(zone))
    } catch (_: DateTimeException) {
        null
    }

    /**
     * What changed, in [language] ("ar" or "en"), without the "XQ55 Docs 5.3:" in front: the card
     * already says both. Arabic falls back to English when a release has no Arabic text.
     */
    fun whatsNew(language: String): String =
        (if (language == "ar") changelogAr.ifBlank { changelog } else changelog).trim().replaceFirst(
            Regex("^(?:${Regex.escape(name)}\\s+)?v?${Regex.escape(versionName)}\\s*[:：-]\\s*"), ""
        ).replaceFirstChar { it.uppercaseChar() }
}

/** The app's own page, from repo/details.json and repo/pictures. Texts and pictures are by language: "ar" and "en". */
data class AppPageInfo(
    val features: List<Map<String, String>> = emptyList(),
    /** Permissions with their reason: empty when the app asks for none, null when the index does not say. */
    val access: List<Map<String, String>>? = null,
    val pictures: Map<String, List<String>> = emptyMap(),
    val article: String? = null,
)

enum class AppStatus { NOT_INSTALLED, UPDATE_AVAILABLE, UP_TO_DATE, INCOMPATIBLE, COMING_SOON }

/** [installedName]: the installed version as people know it, e.g. "6.5". */
data class StoreEntry(val app: StoreApp, val installedVersion: Long?, val status: AppStatus, val installedName: String? = null)

object StoreRepository {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val HTTP_OK = 200
    /** The most one address may take, whatever it is waiting for. */
    private const val LOAD_DEADLINE_MS = 12_000L
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * [block], or an [IOException] after [ms]. A phone joined to a network without internet
     * tries every address of a server in turn, which can take minutes and cannot be
     * interrupted: it is left to end by itself while the person gets an answer.
     */
    internal suspend fun <T : Any> withDeadline(ms: Long, block: () -> T): T {
        val work = background.async { block() }
        return withTimeoutOrNull(ms) { work.await() } ?: throw IOException("no answer in $ms ms")
    }
    private const val HTTPS = "https"

    /** A package name as Android allows it: also keeps it safe to use in a file name. */
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

    /** True for an absolute https:// address; the store never downloads over plain http. */
    fun isHttps(address: String): Boolean = try {
        URL(address).protocol == HTTPS
    } catch (e: java.net.MalformedURLException) {
        false
    }

    /**
     * Reads the store index from GitHub Pages, or from the fallback address when Pages fails,
     * and keeps it on the phone for [savedIndex].
     * Throws [IOException] for network or HTTP errors, [JSONException] for a damaged index.
     */
    suspend fun fetchIndex(context: Context): List<StoreApp> = withContext(Dispatchers.IO) {
        try {
            load(context, BuildConfig.INDEX_URL)
        } catch (e: IOException) {
            load(context, BuildConfig.FALLBACK_INDEX_URL)
        } catch (e: JSONException) {
            load(context, BuildConfig.FALLBACK_INDEX_URL)
        }
    }

    /** What the store lists for [app] now, when its file is no longer the one [app] names; null when nothing newer is found. */
    suspend fun relisted(context: Context, app: StoreApp): StoreApp? = withContext(Dispatchers.IO) {
        for (address in listOf(BuildConfig.INDEX_URL, BuildConfig.FALLBACK_INDEX_URL)) {
            try {
                inPlaceOf(app, load(context, address))?.let { return@withContext it }
            } catch (e: IOException) {
                XLog.w("index: not reachable while looking for a newer ${app.packageName}", e)
            } catch (e: JSONException) {
                XLog.w("index: damaged while looking for a newer ${app.packageName}", e)
            }
        }
        null
    }

    /** The entry of [now] to install in place of [app], whose file is gone. Never an older version. */
    internal fun inPlaceOf(app: StoreApp, now: List<StoreApp>): StoreApp? = now.find {
        it.packageName == app.packageName && it.available && it.apkUrl != app.apkUrl &&
            it.versionCode >= app.versionCode && Build.VERSION.SDK_INT >= it.minSdk
    }

    private suspend fun load(context: Context, address: String): List<StoreApp> {
        val json = withDeadline(LOAD_DEADLINE_MS) { download(address) }
        return parse(json).also { if (it.isNotEmpty()) saveIndex(context, json) }
    }

    private fun savedFile(context: Context) = AtomicFile(File(context.noBackupFilesDir, "apps.json"))

    /** Keeps [json] for the next start without internet. Failing to keep it never fails the load. */
    internal fun saveIndex(context: Context, json: String) {
        val file = savedFile(context)
        try {
            val out = file.startWrite()
            try {
                out.write(json.toByteArray())
                file.finishWrite(out)
            } catch (e: IOException) {
                file.failWrite(out)
                throw e
            }
        } catch (e: IOException) {
            XLog.w("index: not saved on the phone", e)
        }
    }

    /** The last list that loaded, or an empty one when there is none or it is damaged. */
    suspend fun savedIndex(context: Context): List<StoreApp> = withContext(Dispatchers.IO) {
        try {
            parse(savedFile(context).readFully().decodeToString())
        } catch (_: IOException) {
            emptyList() // nothing saved yet
        } catch (e: JSONException) {
            XLog.w("index: the saved list is damaged", e)
            emptyList()
        }
    }

    /** [apps] with those that have an update first; the rest keep their order. */
    suspend fun updatesFirst(context: Context, apps: List<StoreApp>): List<StoreApp> =
        withStatusInBackground(context, apps)
            .sortedByDescending { it.status == AppStatus.UPDATE_AVAILABLE } // stable
            .map { it.app }

    /** Downloads the text at [address]. The server's short cache is kept so many visitors stay cheap. */
    private fun download(address: String): String {
        if (!isHttps(address)) throw IOException("index address is not https")
        val conn = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
        try {
            if (conn.responseCode != HTTP_OK) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Parses the index. An entry that is damaged or unsafe is left out; the rest still show. */
    fun parse(json: String): List<StoreApp> {
        val arr = JSONObject(json).optJSONArray("apps") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            try {
                parseApp(arr.getJSONObject(i))
            } catch (e: JSONException) {
                XLog.w("index: entry $i skipped, missing or wrong field", e)
                null
            }
        }
    }

    private fun parseApp(o: JSONObject): StoreApp? {
        val pkg = o.getString("packageName")
        val apkUrl = o.getString("apkUrl")
        if (!PACKAGE_NAME.matches(pkg)) {
            XLog.w("index: entry skipped, invalid package name")
            return null
        }
        if (!isHttps(apkUrl)) {
            XLog.w("index: $pkg skipped, download address is not https")
            return null
        }
        // A checksum that is given but damaged must not turn the check off: leave the app out.
        val sha256 = if (o.isNull("sha256")) null else o.optString("sha256").trim().lowercase().takeIf { it.isNotEmpty() }
        if (sha256 != null && !SHA256_HEX.matches(sha256)) {
            XLog.w("index: $pkg skipped, invalid SHA-256")
            return null
        }
        return StoreApp(
            packageName = pkg,
            name = o.optString("name", pkg),
            versionCode = o.getLong("versionCode"),
            versionName = o.optString("versionName", ""),
            apkUrl = apkUrl,
            iconUrl = o.optString("iconUrl").takeIf { it.isNotBlank() && isHttps(it) },
            changelog = o.optString("changelog", ""),
            size = o.optLong("size", 0),
            updatedAt = o.optString("updatedAt", ""),
            minSdk = o.optInt("minSdk", 1),
            about = o.optJSONObject("about")?.let { a -> mapOf("ar" to a.optString("ar"), "en" to a.optString("en")) } ?: emptyMap(),
            available = o.optBoolean("available", true),
            beta = o.optBoolean("beta", false),
            sha256 = sha256,
            changelogAr = o.optString("changelogAr", ""),
            page = parsePage(o.optJSONObject("page")),
        )
    }

    /** The page's parts that are there and safe; anything missing or damaged only leaves its part out. */
    private fun parsePage(o: JSONObject?): AppPageInfo {
        if (o == null) return AppPageInfo()
        fun texts(name: String) = o.optJSONArray(name)?.let { a ->
            (0 until a.length()).mapNotNull(a::optJSONObject).map { mapOf("ar" to it.optString("ar"), "en" to it.optString("en")) }
        }
        fun pictures(language: String) = o.optJSONObject("pictures")?.optJSONArray(language)
            ?.let { a -> (0 until a.length()).map(a::optString).filter(::isHttps) }.orEmpty()
        return AppPageInfo(
            features = texts("features").orEmpty(),
            access = texts("access"),
            pictures = mapOf("ar" to pictures("ar"), "en" to pictures("en")),
            article = o.optString("article").takeIf(::isHttps),
        )
    }

    fun installedVersion(context: Context, pkg: String): Long? = installed(context, pkg)?.longVersionCode

    private fun installed(context: Context, pkg: String): PackageInfo? = try {
        context.packageManager.getPackageInfo(pkg, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** [withStatus] off the main thread: it asks the package manager about every app. */
    suspend fun withStatusInBackground(context: Context, apps: List<StoreApp>): List<StoreEntry> =
        withContext(Dispatchers.Default) { withStatus(context, apps) }

    fun withStatus(context: Context, apps: List<StoreApp>): List<StoreEntry> = apps.map { app ->
        val info = installed(context, app.packageName)
        val installed = info?.longVersionCode
        val status = when {
            Build.VERSION.SDK_INT < app.minSdk -> AppStatus.INCOMPATIBLE
            !app.available -> if (installed == null) AppStatus.COMING_SOON else AppStatus.UP_TO_DATE
            installed == null -> AppStatus.NOT_INSTALLED
            installed < app.versionCode -> AppStatus.UPDATE_AVAILABLE
            else -> AppStatus.UP_TO_DATE
        }
        StoreEntry(app, installed, status, info?.versionName)
    }
}
