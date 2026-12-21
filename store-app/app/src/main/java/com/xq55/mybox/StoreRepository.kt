package com.xq55.mybox

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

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
)

enum class AppStatus { NOT_INSTALLED, UPDATE_AVAILABLE, UP_TO_DATE, INCOMPATIBLE, COMING_SOON }

data class StoreEntry(val app: StoreApp, val installedVersion: Long?, val status: AppStatus)

object StoreRepository {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val HTTP_OK = 200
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
     * Reads the store index from GitHub Pages, or from the fallback address when Pages fails.
     * Throws [IOException] for network or HTTP errors, [JSONException] for a damaged index.
     */
    suspend fun fetchIndex(): List<StoreApp> = withContext(Dispatchers.IO) {
        try {
            parse(download(BuildConfig.INDEX_URL))
        } catch (e: IOException) {
            parse(download(BuildConfig.FALLBACK_INDEX_URL))
        } catch (e: JSONException) {
            parse(download(BuildConfig.FALLBACK_INDEX_URL))
        }
    }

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
        )
    }

    fun installedVersion(context: Context, pkg: String): Long? = try {
        val info = context.packageManager.getPackageInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** [withStatus] off the main thread: it asks the package manager about every app. */
    suspend fun withStatusInBackground(context: Context, apps: List<StoreApp>): List<StoreEntry> =
        withContext(Dispatchers.Default) { withStatus(context, apps) }

    fun withStatus(context: Context, apps: List<StoreApp>): List<StoreEntry> = apps.map { app ->
        val installed = installedVersion(context, app.packageName)
        val status = when {
            Build.VERSION.SDK_INT < app.minSdk -> AppStatus.INCOMPATIBLE
            !app.available -> if (installed == null) AppStatus.COMING_SOON else AppStatus.UP_TO_DATE
            installed == null -> AppStatus.NOT_INSTALLED
            installed < app.versionCode -> AppStatus.UPDATE_AVAILABLE
            else -> AppStatus.UP_TO_DATE
        }
        StoreEntry(app, installed, status)
    }
}
