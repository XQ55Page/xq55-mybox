package com.xq55.mybox

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the background check tells the person, with silent updates off and on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class UpdateNewsTest {
    private val ctx: Application = RuntimeEnvironment.getApplication()
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    private fun app(name: String, version: Long = 2) =
        StoreApp("com.xq55.$name", name, version, "$version.0", "", null, "", 1000, "", 26, emptyMap())

    /** The notification after telling, as "title: names"; null when there is none. */
    private fun told(updated: List<StoreApp> = emptyList(), waiting: List<StoreApp> = emptyList()): String? {
        UpdateWorker.tell(ctx, updated, waiting)
        return shown()
    }

    private fun shown() = shadowOf(nm).allNotifications.singleOrNull()?.extras
        ?.let { "${it.getCharSequence(Notification.EXTRA_TITLE)}: ${it.getCharSequence(Notification.EXTRA_TEXT)}" }

    @Before fun allow() = shadowOf(ctx).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

    @Test fun offTellsEverythingEveryTime() {
        assertEquals(false, Settings.silentUpdate(ctx)) // nothing changes for anyone who did not choose it
        assertEquals("Updated 2 apps: Docs, Click", told(updated = listOf(app("Docs"), app("Click"))))
        repeat(2) {
            nm.cancelAll()
            assertEquals("Updates available: 1: Docs", told(waiting = listOf(app("Docs"))))
        }
    }

    @Test fun whatWaitsForWifiIsToldOnce() {
        UpdateWorker.tell(ctx, emptyList(), listOf(app("Docs")), once = true)
        assertEquals("Updates available: 1: Docs", shown())
        nm.cancelAll()
        UpdateWorker.tell(ctx, emptyList(), listOf(app("Docs")), once = true)
        assertEquals(null, shown())
    }

    @Test fun silentSaysNothingAboutWhatWasUpdated() {
        Settings.setSilentUpdate(ctx, true)
        assertEquals(null, told(updated = listOf(app("Docs"), app("Click"))))
    }

    @Test fun silentTellsOnceAboutAnUpdateThatWaits() {
        Settings.setSilentUpdate(ctx, true)
        assertEquals("Updates available: 1: Docs", told(updated = listOf(app("Click")), waiting = listOf(app("Docs"))))
        nm.cancelAll()
        assertEquals(null, told(waiting = listOf(app("Docs")))) // the next check: already told
        assertEquals("Updates available: 1: Docs", told(waiting = listOf(app("Docs", 3)))) // a newer version
        nm.cancelAll()
        assertEquals("Updates available: 2: Docs, Click", told(waiting = listOf(app("Docs", 3), app("Click"))))
    }

    @Test fun silentCountsOnlyWithAutoUpdate() {
        Settings.setSilentUpdate(ctx, true)
        Settings.setAutoUpdate(ctx, false)
        repeat(2) {
            nm.cancelAll()
            assertEquals("Updates available: 1: Docs", told(waiting = listOf(app("Docs"))))
        }
    }

    @Test fun silentTakesTheNotificationAwayOnceNothingWaits() {
        Settings.setSilentUpdate(ctx, true)
        told(waiting = listOf(app("Docs")))
        assertEquals(null, told(updated = listOf(app("Docs"))))
    }
}
