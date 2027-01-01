package com.xq55.mybox

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The phone allows an app 50 open install sessions, each holding a copy of its APK: none may be left behind. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val installer = context.packageManager.packageInstaller
    private val pkg = "com.xq55.docs"
    private val apk = File(context.cacheDir, "docs.apk").apply { writeText("apk") }

    private fun open() = installer.mySessions.map { it.sessionId }

    private fun answer(status: Int, byUser: Boolean) = InstallReceiver().onReceive(
        context, Intent().putExtra(InstallReceiver.EXTRA_PKG, pkg).putExtra(InstallReceiver.EXTRA_APK, apk.absolutePath)
            .putExtra(InstallReceiver.EXTRA_BY_USER, byUser).putExtra(PackageInstaller.EXTRA_STATUS, status)
            .putExtra(Intent.EXTRA_INTENT, Intent("confirm")),
    )

    @After fun close() = open().forEach(installer::abandonSession)

    @Test fun anAutomaticUpdateThatNeedsAConfirmationLeavesNoSession() = runBlocking {
        Installer.install(context, apk, pkg, byUser = false)
        assertEquals(1, open().size)
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, byUser = false)
        assertEquals(emptyList<Int>(), open())
    }

    @Test fun itsFileStaysForWhenThePersonTapsUpdate() = runBlocking {
        Installer.install(context, apk, pkg, byUser = false)
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, byUser = false)
        Thread.sleep(500) // files are deleted in the background
        assertTrue(apk.exists())
    }

    @Test fun aConfirmationThatIsShowingKeepsItsSession() = runBlocking {
        Installer.install(context, apk, pkg, byUser = true)
        answer(PackageInstaller.STATUS_PENDING_USER_ACTION, byUser = true)
        assertEquals(1, open().size)
        answer(PackageInstaller.STATUS_FAILURE_ABORTED, byUser = true)
    }

    @Test fun sessionsLeftByAnEarlierVersionAreClosed() = runBlocking {
        repeat(3) { installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)) }
        Installer.install(context, apk, pkg, byUser = true)
        assertEquals(1, open().size)
        answer(PackageInstaller.STATUS_FAILURE_ABORTED, byUser = true)
    }
}
