package com.xq55.mybox

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Bundle
import android.os.Looper
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import androidx.work.Configuration
import androidx.work.WorkManager

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/** One tap on Update is enough: nothing in the store may lose it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OneTapTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val installer = context.packageManager.packageInstaller
    private val real = Installer.fetchApk
    private var download = CompletableDeferred<Unit>()
    private val pkg = "com.xq55.onetap"
    private val app = StoreApp(pkg, "One", 2, "2.0", "", null, "", 3, "", 29)

    private fun session() = installer.mySessions.firstOrNull { it.appPackageName == pkg }?.sessionId

    private fun waitFor(what: String, test: () -> Boolean) {
        repeat(100) { if (test()) return; Thread.sleep(50) }
        throw AssertionError("$what; tasks: ${Installer.tasks.value}")
    }

    private fun result(status: Int, session: Int? = null, byUser: Boolean = true) = InstallReceiver().onReceive(
        context, Intent().putExtra(InstallReceiver.EXTRA_PKG, pkg).putExtra(InstallReceiver.EXTRA_BY_USER, byUser)
            .putExtra(PackageInstaller.EXTRA_STATUS, status).apply { session?.let { putExtra(PackageInstaller.EXTRA_SESSION_ID, it) } },
    )

    @Before fun fakeDownload() {
        // The screen plans the update check. WorkManager is one for all the tests.
        if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
        Installer.fetchApk = { _, app ->
            Installer.set(app.packageName, TaskState.Downloading(0f))
            download.await()
            File(context.cacheDir, "$pkg.apk").apply { writeText("apk") }
        }
    }

    @After fun end() {
        download.complete(Unit)
        waitFor("installing") { session() != null || pkg !in Installer.tasks.value }
        result(PackageInstaller.STATUS_SUCCESS)
        waitFor("over") { pkg !in Installer.tasks.value }
        Installer.fetchApk = real
    }

    @Test fun theSecondTapOfADoubleTapDoesNotCancel() {
        Installer.start(context, app)
        waitFor("downloading") { Installer.tasks.value[pkg] is TaskState.Downloading }
        Installer.cancel(pkg)
        assertEquals(TaskState.Downloading(0f), Installer.tasks.value[pkg])
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        Installer.cancel(pkg)
        assertEquals(null, Installer.tasks.value[pkg])
    }

    @Test fun aTapOnAnAppThatIsUpdatingByItselfMayShowItsConfirmation() {
        CoroutineScope(Dispatchers.Default).launch { Installer.downloadAndInstall(context, app, byUser = false) }
        waitFor("downloading") { Installer.tasks.value[pkg] is TaskState.Downloading }
        Installer.start(context, app)
        Thread.sleep(300)
        download.complete(Unit)
        waitFor("installing") { session() != null }
        waitFor("sent") { sent() != null }
        assertEquals(true, sent()?.getBooleanExtra(InstallReceiver.EXTRA_BY_USER, false))
    }

    /** What the system sends back to the store about the session, as install() prepared it. */
    private fun sent(): Intent? = PendingIntent.getBroadcast(
        context, session()!!, Intent(context, InstallReceiver::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
    )?.let { shadowOf(it).savedIntent }

    @Test fun anUpdateThatNeedsAConfirmationIsNotTriedByItselfAgain() {
        val pm = shadowOf(context.packageManager)
        pm.installPackage(android.content.pm.PackageInfo().apply { packageName = pkg })
        assertEquals(false, Installer.updatesAlone(context, app)) // installed from elsewhere
        pm.setInstallSourceInfo(pkg, context.packageName, context.packageName)
        assertEquals(true, Installer.updatesAlone(context, app))
        pm.setInstallSourceInfo(pkg, null, null) // the test phone cannot wait until an app is unused
        download.complete(Unit)
        CoroutineScope(Dispatchers.Default).launch { Installer.downloadAndInstall(context, app, byUser = false) }
        waitFor("installing") { session() != null }
        waitFor("sent") { sent() != null }
        result(PackageInstaller.STATUS_PENDING_USER_ACTION, byUser = false)
        pm.setInstallSourceInfo(pkg, context.packageName, context.packageName)
        assertEquals(false, Installer.updatesAlone(context, app))
        assertEquals(true, Installer.updatesAlone(context, app.copy(versionCode = 3)))
    }

    @Test fun theEndOfAnEarlierSessionDoesNotEndTheNewOne() {
        download.complete(Unit)
        Installer.start(context, app)
        waitFor("installing") { session() != null }
        val now = session()!!
        result(PackageInstaller.STATUS_FAILURE_ABORTED, session = now + 1000)
        assertEquals(TaskState.Installing, Installer.tasks.value[pkg])
        assertEquals(now, session())
        result(PackageInstaller.STATUS_FAILURE_ABORTED, session = now)
        assertEquals(null, Installer.tasks.value[pkg])
    }

    @Test fun theEndOfAnEarlierSessionDoesNotStopANewDownload() {
        Installer.start(context, app)
        waitFor("downloading") { Installer.tasks.value[pkg] is TaskState.Downloading }
        result(PackageInstaller.STATUS_FAILURE_ABORTED, session = 12345)
        assertEquals(TaskState.Downloading(0f), Installer.tasks.value[pkg])
    }

    /** Android 11 closes the store when the permission changes: its screen comes back anew. */
    @Test fun allowingInstallsGoesOnEvenWhenTheStoreWasClosed() {
        StoreRepository.saveIndex(
            context, """{"apps":[{"packageName":"$pkg","name":"One","versionCode":2,"versionName":"2.0","apkUrl":"https://example.com/a.apk","size":3,"minSdk":29}]}""",
        )
        val pm = shadowOf(context.packageManager)
        pm.setCanRequestPackageInstalls(false)
        val before = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        before.get().install(listOf(app))
        val asked = generateSequence { shadowOf(before.get()).nextStartedActivityForResult }
            .first { it.intent.action == ACTION_MANAGE_UNKNOWN_APP_SOURCES }
        val state = Bundle()
        before.pause().saveInstanceState(state).stop().destroy()
        pm.setCanRequestPackageInstalls(true)
        val after = Robolectric.buildActivity(MainActivity::class.java).create(state).start()
        after.get().activityResultRegistry.dispatchResult(asked.requestCode, 0, null)
        after.resume()
        waitFor("downloading") { shadowOf(Looper.getMainLooper()).idle(); Installer.tasks.value[pkg] is TaskState.Downloading }
    }

    @Test fun allowingInstallsGoesOnWithWhatWasTapped() {
        val pm = shadowOf(context.packageManager)
        pm.setCanRequestPackageInstalls(false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = controller.get()
        activity.install(listOf(app))
        val asked = generateSequence { shadowOf(activity).nextStartedActivityForResult }
            .first { it.intent.action == ACTION_MANAGE_UNKNOWN_APP_SOURCES }
        assertEquals(null, Installer.tasks.value[pkg])
        controller.start().resume()
        pm.setCanRequestPackageInstalls(true)
        shadowOf(activity).receiveResult(asked.intent, 0, null)
        waitFor("downloading") { Installer.tasks.value[pkg] is TaskState.Downloading }
    }
}
