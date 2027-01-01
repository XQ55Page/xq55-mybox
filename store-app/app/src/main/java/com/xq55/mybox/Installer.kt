package com.xq55.mybox

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** The downloaded file is not the app the index promised: it is deleted and never installed. */
class VerificationException(reason: String) : Exception(reason)

/** The phone has no room for the download and its install. */
class NoSpaceException : Exception("not enough free space")

/** The file is no longer at its address: the store has released a newer one since its list was read. */
class GoneException(code: Int) : IOException("HTTP $code")

/** Download progress (0..1) or installing state, keyed by package name. */
sealed interface TaskState {
    data class Downloading(val progress: Float) : TaskState
    /** Downloaded; waits for the install in front of it to finish. */
    data object Waiting : TaskState
    data object Installing : TaskState
    data class Failed(val message: String) : TaskState
}

object Installer {
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val MAX_REDIRECTS = 5
    private const val MAX_CAUSES = 10
    /** How Android words a full phone when it gives no error number. */
    private val FULL_WORDS = listOf("ENOSPC", "No space left", "Failed to allocate", "not enough space")
    private const val HTTP_OK = 200
    private val HTTP_REDIRECT = 300..399
    private const val BUFFER_BYTES = 64 * 1024
    private const val PROGRESS_STEP_BYTES = 128 * 1024
    private val RETRY_WAITS_MS = longArrayOf(2_000, 4_000, 8_000)
    private const val CONFIRM_TIMEOUT_MS = 5 * 60_000L
    private const val OTHERS_CHECK_MS = 500L
    private const val DOUBLE_TAP_MS = 700L
    private const val RESUME_SETTLE_MS = 10_000L
    /** How long an automatic update waits for its app to be left, before the next check tries again. */
    private const val UNUSED_TIMEOUT_MS = 60_000L
    /** An automatic update that is not waiting for its app is over by then. */
    private const val INSTALL_GRACE_MS = 3_000L

    /**
     * SHA-256 of the store's signing certificate. Every app in the store is re-signed with
     * this key (see sync_apps.py), so a download signed by anything else is refused.
     * A public fingerprint, not a secret.
     */
    private const val STORE_CERT_SHA256 = "bcdc5b9fa9a10b821aa480b9fb9d62656975875b08846733cc189be0519c7503"

    /** Small file clean-up that must not run on the main thread. */
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Installs the person starts: they keep going when the screen is rebuilt, as on turning the phone. */
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Starts [downloadAndInstall] for an app the person tapped, independent of the screen's life. */
    fun start(context: Context, app: StoreApp) = start(context, listOf(app))

    /** The same for [apps] tapped together. All are noted before the first begins, so the store sees whom to wait for. */
    fun start(context: Context, apps: List<StoreApp>) {
        val requests = apps.map { app -> Any().also { requested[it] = app.packageName } }
        apps.zip(requests).forEach { (app, request) ->
            work.launch {
                try {
                    downloadAndInstall(context.applicationContext, app, byUser = true)
                } finally {
                    requested.remove(request)
                }
            }
        }
    }

    /** [byUser] turns true when the person asks for an app that is already on its way by itself. */
    private class Task(val job: Job, @Volatile var byUser: Boolean) {
        val since = SystemClock.elapsedRealtime()
        @Volatile var connection: HttpURLConnection? = null
    }

    /** What the person tapped and is not finished, by request. */
    private val requested = ConcurrentHashMap<Any, String>()

    /** What is under way, by package: at most one task for each app. */
    private val running = ConcurrentHashMap<String, Task>()

    /**
     * Stops the download of [pkg], or its wait for its turn, and gives its button back at once.
     * What was downloaded stays, so the next try continues from there. An install that
     * already started is left to the system's own confirmation.
     */
    fun cancel(pkg: String) {
        val state = _tasks.value[pkg]
        if (state !is TaskState.Downloading && state != TaskState.Waiting) return
        val task = running[pkg] ?: return
        // Cancel takes the place of Update: the second tap of a double tap is not meant for it.
        if (SystemClock.elapsedRealtime() - task.since < DOUBLE_TAP_MS) return
        task.job.cancel()
        set(pkg, null)
        io.launch { task.connection?.disconnect() } // ends a read that is waiting for the network
    }

    private val _tasks = MutableStateFlow<Map<String, TaskState>>(emptyMap())
    val tasks = _tasks.asStateFlow()

    /** Fires whenever an install finishes, so the UI can refresh installed versions. */
    val installEvents = MutableStateFlow(0)

    /** [download], replaced in tests, which have no signed APK. */
    internal var fetchApk: suspend (Context, StoreApp) -> File = ::download

    /** What the store lists for an app now, when that is another file. Replaced in tests. */
    internal var relist: suspend (Context, StoreApp) -> StoreApp? = StoreRepository::relisted

    internal fun set(pkg: String, state: TaskState?) = _tasks.update {
        if (state == null) it - pkg else it + (pkg to state)
    }

    // One install at a time: the phone shows one confirmation at a time, and a
    // confirmation started while another is showing is lost.
    private val installLock = Mutex()
    private val finished = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val sessions = ConcurrentHashMap<String, Int>()
    private val targets = ConcurrentHashMap<String, Long>()
    private val awaitingUser = ConcurrentHashMap.newKeySet<String>()
    /** The system's confirmation for each app waiting on the person, to show it again if it went behind. */
    private val confirmations = ConcurrentHashMap<String, Intent>()
    /** Apps whose confirmation was already shown again once. */
    private val reshown = ConcurrentHashMap.newKeySet<String>()

    /** [byUser]: the person tapped Install or Update, so a confirmation may be shown. */
    suspend fun downloadAndInstall(context: Context, app: StoreApp, byUser: Boolean = false) {
        try {
            coroutineScope {
                val task = Task(launch(start = CoroutineStart.LAZY) { run(context, app) }, byUser)
                while (true) {
                    val other = running.putIfAbsent(app.packageName, task) ?: break
                    if (other.job.isActive) { // already on its way
                        if (byUser) other.byUser = true // then it may show its confirmation
                        task.job.cancel()
                        return@coroutineScope
                    }
                    other.job.join() // cancelled a moment ago: let it leave the file first
                    running.remove(app.packageName, other)
                }
                try {
                    task.job.join()
                } finally {
                    task.job.cancelAndJoin()
                    running.remove(app.packageName, task)
                }
            }
        } finally {
            // A cancelled task may have reported progress once more after its button came back.
            if (!running.containsKey(app.packageName) && _tasks.value[app.packageName] is TaskState.Downloading) {
                set(app.packageName, null)
            }
        }
    }

    private suspend fun run(context: Context, listed: StoreApp) {
        val pkg = listed.packageName
        var app = listed
        try {
            val apk = try {
                fetchApk(context, app)
            } catch (e: GoneException) {
                // The list on the screen is older than the last releases: take the file of now.
                app = relist(context, app) ?: throw e
                XLog.i("$pkg: ${listed.versionName} is gone, ${app.versionName} instead")
                fetchApk(context, app)
            }
            set(pkg, TaskState.Waiting)
            if (pkg == context.packageName) waitForOthers(pkg)
            installLock.withLock {
                currentCoroutineContext().ensureActive()
                if (pkg == context.packageName && storeVisible && !isWanted(pkg)) {
                    XLog.i("$pkg is in front, updated later")
                    set(pkg, null) // its file stays for the next check, or for the Update button
                    return
                }
                set(pkg, TaskState.Installing)
                targets[pkg] = app.versionCode
                val done = CompletableDeferred<Unit>().also { finished[pkg] = it }
                val byUser = isWanted(pkg)
                install(context, apk, pkg, byUser)
                if (!byUser && personWaitsFor(pkg, done)) {
                    if (isWanted(pkg)) install(context, apk, pkg, byUser = true) // in place of the one that waits
                    else release(context, pkg) // its file stays for the next check
                }
                // A confirmation can close without ever reporting back; don't hold the queue for it.
                if (withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { done.await() } == null) release(context, pkg)
                finished.remove(pkg)
            }
        } catch (e: CancellationException) {
            // Cancelled by the person or the system: give the app its button back.
            set(pkg, null)
            finished.remove(pkg)?.complete(Unit)
            throw e
        } catch (e: VerificationException) {
            XLog.w("install: $pkg refused, ${e.message}")
            fail(context, pkg, R.string.verify_failed)
        } catch (e: NoSpaceException) {
            XLog.w("install: $pkg not started, ${e.message}")
            fail(context, pkg, R.string.no_space)
        } catch (e: IOException) {
            XLog.w("install: $pkg download failed", e)
            fail(context, pkg, if (isFull(e)) R.string.no_space else R.string.download_failed)
        } catch (e: SecurityException) {
            XLog.w("install: $pkg session refused by the system", e)
            fail(context, pkg, R.string.install_error)
        } catch (e: RuntimeException) {
            // Top-level boundary of one install: any other failure ends this install only.
            XLog.w("install: $pkg failed (${e.javaClass.simpleName})", e)
            fail(context, pkg, R.string.install_error)
        }
    }

    /**
     * True when the automatic update of [pkg] still waits for its app to be left, and the person
     * has tapped Update, on it or on another app. People do not wait for what runs by itself.
     */
    private suspend fun personWaitsFor(pkg: String, done: CompletableDeferred<Unit>): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false // nothing waits there, see commitOnceUnused
        if (withTimeoutOrNull(INSTALL_GRACE_MS) { done.await() } != null) return false
        val end = SystemClock.elapsedRealtime() + UNUSED_TIMEOUT_MS
        while (pkg !in awaitingUser && SystemClock.elapsedRealtime() < end) {
            if (isWanted(pkg) || requested.values.any { it != pkg && _tasks.value[it] == TaskState.Waiting }) return true
            if (withTimeoutOrNull(OTHERS_CHECK_MS) { done.await() } != null) return false
        }
        return false
    }

    /** Updating the store closes it, and with it every other download and install: its own turn is the last. */
    private suspend fun waitForOthers(own: String) {
        while (requested.values.any { it != own } || running.keys.any { it != own }) delay(OTHERS_CHECK_MS)
    }

    private fun fail(context: Context, pkg: String, message: Int) {
        sessions.remove(pkg)?.let { abandon(context.packageManager.packageInstaller, it) }
        set(pkg, TaskState.Failed(Settings.localized(context).getString(message)))
        finished.remove(pkg)?.complete(Unit)
    }

    /**
     * The store is in front again. An app that is now installed is done even if no result
     * came. A confirmation still waiting is shown again once, since it may only have gone
     * behind the store; left unanswered a second time, the app gets its Install button back.
     * Dropping it at once would also leave its screen open, and the next confirmation would
     * open in that stale screen and be lost.
     */
    suspend fun onStoreResumed(context: Context) {
        val visit = ++visits
        settleInstalled(context)
        // Only confirmations that were open when the store came back can have closed unanswered.
        val closed = awaitingUser.toList()
        if (closed.isEmpty()) return
        delay(RESUME_SETTLE_MS)
        settleInstalled(context)
        if (visit != visits) return // the store went to the back since: a confirmation is showing
        for (pkg in closed) {
            if (_tasks.value[pkg] != TaskState.Installing) continue
            if (isAccepted(context, pkg)) continue // confirmed, and the phone is still installing it
            val confirm = confirmations[pkg]
            if (confirm != null && reshown.add(pkg) && showConfirmation(context, confirm, pkg)) continue
            release(context, pkg)
        }
    }

    /**
     * True when the person confirmed and the system is at work, which a phone with its own scan
     * can take long over: the system moves a session's progress only after the confirmation.
     */
    private fun isAccepted(context: Context, pkg: String): Boolean {
        val before = askedAt[pkg] ?: return false
        val now = progress(context, pkg) ?: return false
        XLog.i("$pkg: session progress $before when asked, $now now")
        return now > before
    }

    private fun progress(context: Context, pkg: String): Float? =
        sessions[pkg]?.let { context.packageManager.packageInstaller.getSessionInfo(it)?.progress }

    /** Session progress when the confirmation was shown, by package. */
    private val askedAt = ConcurrentHashMap<String, Float>()

    /** True when the person asked for [pkg], even if its update had begun by itself. */
    internal fun isWanted(pkg: String): Boolean = running[pkg]?.byUser == true

    /** The store is on the screen. Its own update closes it, so one that runs by itself waits for another time. */
    @Volatile internal var storeVisible = false

    /** The store went to the back, usually because a confirmation opened over it. */
    fun onStorePaused() { visits++ }

    @Volatile private var visits = 0

    private suspend fun settleInstalled(context: Context) {
        for ((pkg, code) in targets) {
            val have = withContext(Dispatchers.IO) { StoreRepository.installedVersion(context, pkg) } ?: continue
            if (have >= code && _tasks.value[pkg] == TaskState.Installing) {
                onResult(context, pkg, null, PackageInstaller.STATUS_SUCCESS, null)
            }
        }
    }

    /** Stop waiting for [pkg]: drop its session and show its Install or Update button again. */
    private fun release(context: Context, pkg: String) {
        sessions.remove(pkg)?.let { abandon(context.packageManager.packageInstaller, it) }
        forget(pkg)
        set(pkg, null)
        finished[pkg]?.complete(Unit)
    }

    /** Abandons [sessionId]; it may already be gone, which is fine: nothing is left to clean. */
    private fun abandon(installer: PackageInstaller, sessionId: Int) {
        try {
            installer.abandonSession(sessionId)
        } catch (e: SecurityException) {
            XLog.d("install: session already closed (${e.javaClass.simpleName})")
        }
    }

    /**
     * Downloads and verifies the APK. A download that is cut short keeps what it has, and
     * continues from there: by itself after a moment, and later when the person tries again.
     * The file is deleted if any check fails.
     */
    private suspend fun download(context: Context, app: StoreApp): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "apks").apply { mkdirs() }
        val out = File(dir, "${app.packageName}-${app.versionCode}.apk")
        // Other versions of this app that were never installed, e.g. a confirmation left unanswered.
        dir.listFiles { f -> f.name.startsWith("${app.packageName}-") && f != out }?.forEach { it.delete() }
        set(app.packageName, TaskState.Downloading(fraction(out.length(), app.size)))
        checkSpace(app.size, out.length(), dir.usableSpace)
        val continued = out.length() > 0
        try {
            verify(context, app, out, fetchPatiently(app, out))
        } catch (e: VerificationException) {
            out.delete()
            if (!continued) throw e
            // The part from an earlier try may be what was wrong: once more from the start.
            XLog.w("install: ${app.packageName} continued download refused, ${e.message}; starting over")
            try {
                verify(context, app, out, fetchPatiently(app, out))
            } catch (again: VerificationException) {
                out.delete()
                throw again
            }
        }
        out
    }

    /** Room for what is left of the download, and for the copy the system makes to install it. */
    internal fun checkSpace(size: Long, have: Long, free: Long) {
        if (size > 0 && free < 2 * size - have.coerceAtMost(size)) throw NoSpaceException()
    }

    /** True when [e] says that the phone is full: while writing the download, or the system's copy of it. */
    internal fun isFull(e: IOException): Boolean = generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).any {
        (it is ErrnoException && it.errno == OsConstants.ENOSPC) ||
            FULL_WORDS.any { words -> it.message?.contains(words, ignoreCase = true) == true }
    }

    /** [fetch], tried again after each of [RETRY_WAITS_MS] when the connection is cut on the way. */
    private suspend fun fetchPatiently(app: StoreApp, out: File): String {
        for (wait in RETRY_WAITS_MS) {
            try {
                return fetch(app, out)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive() // cancelled, not cut
                if (out.length() == 0L) throw e // nothing came at all: no connection
                if (e is GoneException || isFull(e)) throw e // waiting does not help
                XLog.w("install: ${app.packageName} download cut at ${out.length()}, continuing", e)
                delay(wait)
            }
        }
        return fetch(app, out)
    }

    private fun fraction(done: Long, total: Long): Float =
        if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f

    /** Opens [address], following redirects (GitHub release downloads go to another host), https only.
     * With [from] it asks for the rest of the file after that many bytes. */
    private fun connect(address: String, from: Long): HttpURLConnection {
        var url = URL(address)
        var hops = 0
        while (true) {
            if (url.protocol != "https") throw VerificationException("download address is not https")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                if (from > 0) {
                    setRequestProperty("Range", "bytes=$from-")
                    setRequestProperty("Accept-Encoding", "identity")
                }
            }
            val code = conn.responseCode
            if (code in HTTP_REDIRECT && hops++ < MAX_REDIRECTS) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location == null) throw IOException("redirect without a location")
                url = URL(url, location)
                continue
            }
            if (code != HTTP_OK && !(from > 0 && code == HttpURLConnection.HTTP_PARTIAL)) {
                conn.disconnect()
                if (code == HttpURLConnection.HTTP_NOT_FOUND || code == HttpURLConnection.HTTP_GONE) throw GoneException(code)
                throw IOException("HTTP $code")
            }
            return conn
        }
    }

    /**
     * Writes the APK to [out], after what is already in it, and returns the SHA-256 of the
     * whole file in lowercase hex. When it is cut short, [out] keeps what came.
     */
    internal suspend fun fetch(
        app: StoreApp, out: File, open: (String, Long) -> HttpURLConnection = ::connect,
    ): String {
        val context = currentCoroutineContext()
        // Without a size in the index there is no telling whether a part is really a part.
        if (app.size <= 0 || out.length() > app.size) out.delete()
        var done = out.length()
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        if (done > 0) out.inputStream().use { have ->
            while (true) {
                val n = have.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        if (done > 0 && done == app.size) return digest.digest().toHex() // it is all here
        val conn = open(app.apkUrl, done)
        val task = running[app.packageName]
        task?.connection = conn
        try {
            context.ensureActive()
            if (done > 0 && !continuesAt(conn, done)) {
                // The server sent the whole file again.
                done = 0
                digest.reset()
            }
            if (done > 0) XLog.i("${app.packageName}: download continues from $done of ${app.size}")
            val total = if (app.size > 0) app.size else conn.contentLengthLong
            conn.inputStream.use { input ->
                FileOutputStream(out, done > 0).use { output ->
                    var lastReport = done
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        context.ensureActive()
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (app.size in 1 until done) throw VerificationException("larger than the index says")
                        if (total > 0 && done - lastReport > PROGRESS_STEP_BYTES) {
                            lastReport = done
                            set(app.packageName, TaskState.Downloading(fraction(done, total)))
                        }
                    }
                }
            }
        } finally {
            task?.connection = null
            conn.disconnect()
        }
        if (done < app.size) throw IOException("the download ended early")
        return digest.digest().toHex()
    }

    /** True when the answer is the rest of the file from byte [from] on. */
    private fun continuesAt(conn: HttpURLConnection, from: Long): Boolean =
        conn.responseCode == HttpURLConnection.HTTP_PARTIAL &&
            conn.getHeaderField("Content-Range")?.trim()?.startsWith("bytes $from-") == true

    /** Size and SHA-256 as the index gives them, the package name, and the store's signing key. */
    private fun verify(context: Context, app: StoreApp, apk: File, sha256: String) {
        checkFile(app, apk.length(), sha256)
        checkArchive(app, archiveInfo(context.packageManager, apk))
    }

    /** The downloaded file's size and SHA-256 against the index. */
    internal fun checkFile(app: StoreApp, length: Long, sha256: String) {
        if (app.size > 0 && length != app.size) throw VerificationException("size differs from the index")
        if (app.sha256 != null && app.sha256 != sha256) throw VerificationException("SHA-256 differs from the index")
    }

    /** What the APK says about itself: the package name of the index, signed with the store key. */
    internal fun checkArchive(app: StoreApp, info: PackageInfo?) {
        if (info == null) throw VerificationException("not a readable APK")
        if (info.packageName != app.packageName) throw VerificationException("package name differs from the index")
        val certs = signingCertificates(info)
        if (certs.isEmpty() || certs.any { it != STORE_CERT_SHA256 }) {
            throw VerificationException("not signed with the store key")
        }
    }

    private fun archiveInfo(pm: PackageManager, apk: File): PackageInfo? =
        pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)

    /** SHA-256 of each certificate that signed the APK, lowercase hex. */
    private fun signingCertificates(info: PackageInfo): List<String> {
        val signing = info.signingInfo ?: return emptyList()
        val signatures = (if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory)
            ?: return emptyList()
        return signatures.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHex() }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    internal suspend fun install(context: Context, apk: File, pkg: String, byUser: Boolean) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            if (Build.VERSION.SDK_INT >= 31) {
                // Updates to apps this store installed go through without a prompt (Android 12+).
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        sessions.remove(pkg)?.let { abandon(installer, it) }
        // Those of an earlier run: the phone allows an app 50, and each holds a copy of its APK.
        installer.mySessions.map { it.sessionId }.filter { it !in sessions.values }.forEach { abandon(installer, it) }
        val sessionId = installer.createSession(params)
        sessions[pkg] = sessionId
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallReceiver::class.java)
                .putExtra(InstallReceiver.EXTRA_PKG, pkg)
                .putExtra(InstallReceiver.EXTRA_APK, apk.absolutePath)
                .putExtra(InstallReceiver.EXTRA_BY_USER, byUser)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val result = PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender
            if (byUser || !commitOnceUnused(context, installer, sessionId, pkg, result)) session.commit(result)
        }
    }

    /**
     * False when an automatic update of [app] would only end at a confirmation: the phone asks for
     * one unless this store installed the app, and some phones always ask. Trying at every check
     * would take the app's Update button away for a moment, just when the person may tap it.
     */
    internal fun updatesAlone(context: Context, app: StoreApp): Boolean {
        if (Build.VERSION.SDK_INT < 31 || Settings.needsTap(context, app.packageName, app.versionCode)) return false
        if (app.packageName == context.packageName) return true // an app may always update itself
        return try {
            context.packageManager.getInstallSourceInfo(app.packageName).installingPackageName == context.packageName
        } catch (e: PackageManager.NameNotFoundException) {
            XLog.d("install: ${app.packageName} is gone (${e.javaClass.simpleName})")
            false
        }
    }

    /** The phone wants a confirmation for the version of [pkg] that was updating by itself. */
    internal fun onNeedsTap(context: Context, pkg: String) {
        targets[pkg]?.let { Settings.setNeedsTap(context, pkg, it) }
    }

    /**
     * Installing closes the app. An automatic update is therefore handed to the system to
     * install only while the person is not using the app (Android 14+). False when this phone
     * cannot do that, or the app came from elsewhere: only its own installer may ask.
     */
    private fun commitOnceUnused(
        context: Context, installer: PackageInstaller, sessionId: Int, pkg: String, result: IntentSender,
    ): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        return try {
            if (context.packageManager.getInstallSourceInfo(pkg).installingPackageName != context.packageName) return false
            installer.commitSessionAfterInstallConstraintsAreMet(
                sessionId, result, PackageInstaller.InstallConstraints.GENTLE_UPDATE, UNUSED_TIMEOUT_MS,
            )
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false // not installed: nothing to disturb
        } catch (e: SecurityException) {
            XLog.w("install: $pkg cannot wait until it is unused", e)
            false
        }
    }

    /** Shows the system's install confirmation; false if the phone would not show it. */
    internal fun showConfirmation(context: Context, confirm: Intent, pkg: String): Boolean = try {
        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        XLog.w("$pkg: confirmation not shown, no screen for it", e)
        false
    } catch (e: SecurityException) {
        XLog.w("$pkg: confirmation not shown, blocked by the system", e)
        false
    }

    /**
     * True when a result is not about the session under way for [pkg]. Closing an old session
     * is answered with "aborted", which would otherwise end the new one.
     */
    internal fun isStale(pkg: String, sessionId: Int): Boolean {
        if (sessionId == -1) return false
        // None yet while a new download runs; none at all after the store was closed and opened again.
        val now = sessions[pkg] ?: return running.containsKey(pkg)
        return sessionId != now
    }

    /** The confirmation for [pkg] is showing. */
    internal fun onConfirmationShown(context: Context, pkg: String, confirm: Intent) {
        confirmations[pkg] = confirm
        progress(context, pkg)?.let { askedAt[pkg] = it }
        reshown.remove(pkg)
    }

    private fun forget(pkg: String) {
        awaitingUser.remove(pkg)
        confirmations.remove(pkg)
        askedAt.remove(pkg)
        reshown.remove(pkg)
    }

    /** Why an install failed, in the person's language; null when they cancelled it or it only has to wait. */
    @StringRes
    internal fun failureText(status: Int, message: String?): Int? = when (status) {
        // The system reports a block by its own scan, as Play Protect's, like a cancelled install.
        PackageInstaller.STATUS_FAILURE_ABORTED -> if (message?.contains("VERIFICATION_FAILURE") == true) R.string.install_blocked else null
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> null
        PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.install_blocked
        PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.no_space
        PackageInstaller.STATUS_FAILURE_CONFLICT -> R.string.install_conflict
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.install_incompatible
        else -> R.string.install_failed
    }

    internal fun onResult(context: Context, pkg: String, apkPath: String?, status: Int, message: String?) {
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            awaitingUser += pkg // the confirmation is showing
            return
        }
        forget(pkg)
        val session = sessions.remove(pkg)
        // One that ended without installing may still be open, as when a confirmation was not shown.
        if (session != null && status != PackageInstaller.STATUS_SUCCESS) abandon(context.packageManager.packageInstaller, session)
        targets.remove(pkg)
        apkPath?.let { path -> io.launch { File(path).delete() } }
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                set(pkg, null)
                installEvents.update { it + 1 }
            }
            else -> {
                val reason = failureText(status, message)
                set(pkg, reason?.let { TaskState.Failed(Settings.localized(context).getString(it, status)) })
            }
        }
        finished[pkg]?.complete(Unit)
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        if (Installer.isStale(pkg, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))) {
            XLog.i("$pkg: status $status of an earlier session, left out")
            return
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            val byUser = intent.getBooleanExtra(EXTRA_BY_USER, false) || Installer.isWanted(pkg)
            XLog.i("$pkg needs confirmation, byUser=$byUser")
            if (confirm == null || !byUser) {
                // An automatic update can't show a confirmation: leave the app with its
                // Update button and the update notification instead. Its file stays, so neither
                // that button nor the next check downloads it again.
                Installer.onNeedsTap(context, pkg)
                Installer.onResult(context, pkg, null, PackageInstaller.STATUS_FAILURE_ABORTED, null)
                return
            }
            if (!Installer.showConfirmation(context, confirm, pkg)) {
                Installer.onResult(context, pkg, intent.getStringExtra(EXTRA_APK),
                    PackageInstaller.STATUS_FAILURE_ABORTED, null)
                return
            }
            Installer.onConfirmationShown(context, pkg, confirm)
        } else {
            if (status == PackageInstaller.STATUS_FAILURE_TIMEOUT) {
                // In use all along: its file stays for the next check, or for the Update button.
                XLog.i("$pkg is in use, updated later")
                Installer.onResult(context, pkg, null, status, null)
                return
            }
            XLog.i("$pkg: install status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
        Installer.onResult(
            context, pkg, intent.getStringExtra(EXTRA_APK), status,
            intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
        )
    }

    companion object {
        const val EXTRA_PKG = "pkg"
        const val EXTRA_APK = "apk"
        const val EXTRA_BY_USER = "byUser"
    }
}
