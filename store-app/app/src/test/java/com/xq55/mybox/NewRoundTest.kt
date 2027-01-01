package com.xq55.mybox

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** A list older than the releases, a phone that fills up, and a tap behind an update that runs by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class NewRoundTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val installer = context.packageManager.packageInstaller
    private val realFetch = Installer.fetchApk
    private val realRelist = Installer.relist
    private val asked = mutableListOf<String>()

    private fun app(pkg: String, code: Long = 2, url: String = "https://example.com/$code.apk") =
        StoreApp(pkg, pkg, code, "$code.0", url, null, "", 3, "", 29)

    private fun sessions(pkg: String) = installer.mySessions.filter { it.appPackageName == pkg }.map { it.sessionId }

    private fun waitFor(what: String, seconds: Int = 10, test: () -> Boolean) {
        repeat(seconds * 20) { if (test()) return; Thread.sleep(50) }
        throw AssertionError("$what; tasks: ${Installer.tasks.value}, open: ${installer.mySessions.map { it.appPackageName }}")
    }

    private fun installed(pkg: String) = InstallReceiver().onReceive(
        context, Intent().putExtra(InstallReceiver.EXTRA_PKG, pkg).putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS),
    )

    private fun file(pkg: String) = File(context.cacheDir, "$pkg.apk").apply { writeText("apk") }

    @Before fun fake() {
        Settings.setLanguage(context, "en")
        Installer.fetchApk = { _, app -> synchronized(asked) { asked += app.apkUrl }; file(app.packageName) }
    }

    @After fun restore() {
        Installer.fetchApk = realFetch
        Installer.relist = realRelist
    }

    @Test fun aReleaseThatIsGoneIsReplacedByTheOneOfNow() {
        val pkg = "com.xq55.gone"
        val now = app(pkg, code = 4)
        Installer.fetchApk = { _, app -> if (app.versionCode == 2L) throw GoneException(404) else { asked += app.apkUrl; file(pkg) } }
        Installer.relist = { _, _ -> now }
        Installer.start(context, app(pkg))
        waitFor("installing") { sessions(pkg).isNotEmpty() }
        assertEquals(listOf(now.apkUrl), asked)
        installed(pkg)
        waitFor("over") { pkg !in Installer.tasks.value }
    }

    @Test fun aReleaseThatIsGoneWithNothingNewerSaysSo() {
        val pkg = "com.xq55.nothing.newer"
        Installer.fetchApk = { _, _ -> throw GoneException(404) }
        Installer.relist = { _, _ -> null }
        Installer.start(context, app(pkg))
        waitFor("failed") { Installer.tasks.value[pkg] is TaskState.Failed }
        assertEquals(TaskState.Failed(context.getString(R.string.download_failed)), Installer.tasks.value[pkg])
    }

    @Test fun onlyAReadyAndNotOlderFileTakesItsPlace() {
        val old = app("com.xq55.a", code = 5)
        fun pick(vararg now: StoreApp) = StoreRepository.inPlaceOf(old, now.toList())?.versionCode
        assertEquals(6L, pick(app("com.xq55.b", 9), app("com.xq55.a", 6)))
        assertEquals(null, pick(old)) // the same file: the list has nothing new
        assertEquals(null, pick(app("com.xq55.a", 4)))
        assertEquals(null, pick(app("com.xq55.a", 6).copy(available = false)))
        assertEquals(null, pick(app("com.xq55.a", 6).copy(minSdk = 99)))
    }

    @Test fun aPhoneThatFillsUpSaysSo() {
        val full = IOException("write failed", ErrnoException("write", OsConstants.ENOSPC))
        for ((i, e) in listOf(full, IOException("Failed to allocate 900 because only 100 allocatable")).withIndex()) {
            val pkg = "com.xq55.full$i"
            Installer.fetchApk = { _, _ -> throw e }
            Installer.start(context, app(pkg))
            waitFor("failed") { Installer.tasks.value[pkg] is TaskState.Failed }
            assertEquals(TaskState.Failed(context.getString(R.string.no_space)), Installer.tasks.value[pkg])
        }
        assertFalse(Installer.isFull(IOException("unexpected end of stream")))
    }

    private fun automatic(pkg: String) {
        CoroutineScope(Dispatchers.Default).launch { Installer.downloadAndInstall(context, app(pkg), byUser = false) }
        waitFor("$pkg waits for its app to be left") { sessions(pkg).isNotEmpty() && Installer.tasks.value[pkg] == TaskState.Installing }
    }

    @Test fun aTapOnAnotherAppDoesNotWaitForAnAppInUse() {
        val inUse = "com.xq55.in.use"; val tapped = "com.xq55.tapped"
        automatic(inUse)
        Installer.start(context, app(tapped))
        waitFor("the tapped app is installing") { sessions(tapped).isNotEmpty() }
        assertEquals(emptyList<Int>(), sessions(inUse))
        assertEquals(null, Installer.tasks.value[inUse]) // its Update button is back
        assertTrue(File(context.cacheDir, "$inUse.apk").exists()) // and nothing is downloaded again
        installed(tapped)
        waitFor("over") { tapped !in Installer.tasks.value }
    }

    @Test fun aTapOnTheAppInUseItselfInstallsItNow() {
        val pkg = "com.xq55.in.use.itself"
        automatic(pkg)
        val waiting = sessions(pkg)
        Installer.start(context, app(pkg))
        waitFor("a new install, by the person") { sessions(pkg).let { it.isNotEmpty() && it != waiting } }
        assertEquals(1, sessions(pkg).size)
        installed(pkg)
        waitFor("over") { pkg !in Installer.tasks.value }
    }

    /** Installing the store closes it: not while the person is looking at it, unless they ask. */
    @Test fun theStoreDoesNotCloseItselfInFront() {
        val own = context.packageName
        Installer.storeVisible = true
        try {
            runBlocking { withTimeout(8_000) { Installer.downloadAndInstall(context, app(own), byUser = false) } }
            assertEquals(emptyList<Int>(), sessions(own))
            assertEquals(null, Installer.tasks.value[own])
            assertTrue(File(context.cacheDir, "$own.apk").exists())
            Installer.start(context, app(own))
            waitFor("installing when asked") { sessions(own).isNotEmpty() }
            installed(own)
            waitFor("over") { own !in Installer.tasks.value }
        } finally {
            Installer.storeVisible = false
        }
        automatic(own)
        installed(own)
        waitFor("over") { own !in Installer.tasks.value }
    }

    @Test fun anAutomaticUpdateIsLeftAloneWhenNobodyWaits() {
        val pkg = "com.xq55.alone"
        automatic(pkg)
        val before = sessions(pkg)
        Thread.sleep(4500)
        assertEquals(before, sessions(pkg))
        installed(pkg)
        waitFor("over") { pkg !in Installer.tasks.value }
    }
}
