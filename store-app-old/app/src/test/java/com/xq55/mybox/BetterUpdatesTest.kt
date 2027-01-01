package com.xq55.mybox

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

/** Updates that leave people alone, and failures that say what to do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class BetterUpdatesTest {
    private val ctx: Application = RuntimeEnvironment.getApplication()

    @Test fun wifiOnlyFromTheStartAndTheChoiceIsKept() {
        assertEquals(true, Settings.wifiOnly(ctx))
        Settings.setWifiOnly(ctx, false)
        assertEquals(false, Settings.wifiOnly(ctx))
    }

    @Test fun roomIsNeededForTheDownloadAndItsInstall() {
        Installer.checkSpace(size = 100, have = 0, free = 200)
        Installer.checkSpace(size = 100, have = 60, free = 140) // part of it is here already
        Installer.checkSpace(size = 0, have = 0, free = 0) // no size in the index: nothing to go by
        assertThrows(NoSpaceException::class.java) { Installer.checkSpace(size = 100, have = 0, free = 199) }
        assertThrows(NoSpaceException::class.java) { Installer.checkSpace(size = 100, have = 100, free = 99) }
    }

    @Test fun aFailureSaysWhy() {
        fun why(status: Int, message: String? = null) = Installer.failureText(status, message)
        assertEquals(null, why(PackageInstaller.STATUS_FAILURE_ABORTED, "User rejected permissions"))
        assertEquals(null, why(PackageInstaller.STATUS_FAILURE_TIMEOUT))
        assertEquals(R.string.install_blocked, why(PackageInstaller.STATUS_FAILURE_ABORTED, "INSTALL_FAILED_VERIFICATION_FAILURE"))
        assertEquals(R.string.no_space, why(PackageInstaller.STATUS_FAILURE_STORAGE))
        assertEquals(R.string.install_conflict, why(PackageInstaller.STATUS_FAILURE_CONFLICT))
        assertEquals(R.string.install_failed, why(PackageInstaller.STATUS_FAILURE))
        Settings.setLanguage(ctx, "en") // another test may have left Arabic
        Installer.onResult(ctx, "com.xq55.a", null, PackageInstaller.STATUS_FAILURE, "INSTALL_FAILED_X")
        assertEquals(TaskState.Failed("Install failed, code 1"), Installer.tasks.value["com.xq55.a"])
    }

    @Test fun anAppInUseKeepsItsDownloadedUpdate() {
        val apk = File(ctx.cacheDir, "a.apk").apply { writeText("apk") }
        InstallReceiver().onReceive(ctx, Intent().putExtra(InstallReceiver.EXTRA_PKG, "com.xq55.b")
            .putExtra(InstallReceiver.EXTRA_APK, apk.absolutePath).putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_TIMEOUT))
        Thread.sleep(500) // files are deleted in the background
        assertTrue(apk.exists())
        assertEquals(null, Installer.tasks.value["com.xq55.b"])
    }

    @Test fun theReleaseDayIsWrittenInTheChosenLanguage() {
        fun app(at: String) = StoreApp("com.xq55.a", "A", 1, "1.0", "", null, "", 1, at, 29)
        val zone = ZoneId.of("Asia/Riyadh")
        assertEquals("31 December 2026", app("2026-12-30T21:30:00Z").releaseDay("en", zone))
        assertEquals("30 ديسمبر 2026", app("2026-12-30T18:37:45Z").releaseDay("ar", zone))
        assertEquals(null, app("").releaseDay("en", zone))
    }
}
