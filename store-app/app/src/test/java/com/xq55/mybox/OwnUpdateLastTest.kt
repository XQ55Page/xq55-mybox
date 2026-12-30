package com.xq55.mybox

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Updating the store closes it, so with several updates its own comes after all the others. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwnUpdateLastTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val installer = context.packageManager.packageInstaller
    private val own = context.packageName
    private val real = Installer.fetchApk
    private val downloads = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private fun app(pkg: String) = StoreApp(pkg, pkg, 2, "2.0", "", null, "", 3, "", 29)
    private fun open() = installer.mySessions.map { it.appPackageName }

    private fun waitFor(what: String, test: () -> Boolean) {
        repeat(100) { if (test()) return; Thread.sleep(50) }
        throw AssertionError("$what; open: ${open()}, tasks: ${Installer.tasks.value}")
    }

    private fun installed(pkg: String) = InstallReceiver().onReceive(
        context, Intent().putExtra(InstallReceiver.EXTRA_PKG, pkg).putExtra(InstallReceiver.EXTRA_BY_USER, true)
            .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS),
    )

    @Before fun fakeDownloads() {
        Installer.fetchApk = { _, app ->
            downloads.getOrPut(app.packageName) { CompletableDeferred() }.await()
            File(context.cacheDir, "${app.packageName}.apk").apply { writeText("apk") }
        }
    }

    @After fun restore() { Installer.fetchApk = real }

    private fun finishDownload(pkg: String) { downloads.getOrPut(pkg) { CompletableDeferred() }.complete(Unit) }

    @Test fun theStoreWaitsForEveryOtherUpdate() {
        finishDownload(own) // the small store is ready before all others
        listOf(own, "com.xq55.docs", "com.xq55.click").forEach { Installer.start(context, app(it)) }
        waitFor("the store is ready") { Installer.tasks.value[own] == TaskState.Waiting || own in open() }
        Thread.sleep(1500)
        assertEquals(emptyList<String>(), open())
        for (pkg in listOf("com.xq55.click", "com.xq55.docs")) {
            finishDownload(pkg)
            waitFor("$pkg is installing") { pkg in open() }
            Thread.sleep(700)
            assertEquals(TaskState.Waiting, Installer.tasks.value[own])
            installed(pkg)
        }
        waitFor("the store's turn") { own in open() }
        installed(own)
        waitFor("all done") { own !in Installer.tasks.value }
    }

    @Test fun aloneItDoesNotWait() {
        finishDownload(own)
        Installer.start(context, app(own))
        waitFor("the store is installing") { own in open() }
        installed(own)
    }
}
