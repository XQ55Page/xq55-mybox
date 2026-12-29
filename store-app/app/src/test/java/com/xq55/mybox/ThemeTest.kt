package com.xq55.mybox

import android.content.Context
import android.content.res.Configuration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The store follows the phone's light or dark until one is chosen in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34])
class ThemeTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    /** Attach only: the look must be right before the first frame. */
    private fun night() = Robolectric.buildActivity(MainActivity::class.java).get()
        .resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private fun old(dark: Boolean) =
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("dark_theme", dark).commit()

    @After fun reset() = Settings.setLook(app, Look.PHONE)

    @Test @Config(qualifiers = "night") fun darkOnADarkPhone() = assertEquals(true, night())
    @Test @Config(qualifiers = "notnight") fun lightOnALightPhone() = assertEquals(false, night())

    @Test @Config(qualifiers = "notnight") fun darkWhenChosenOnALightPhone() {
        Settings.setLook(app, Look.DARK)
        assertEquals(true, night())
    }

    @Test @Config(qualifiers = "night") fun lightWhenChosenOnADarkPhone() {
        Settings.setLook(app, Look.LIGHT)
        assertEquals(false, night())
    }

    @Test fun nothingChosenFollowsThePhone() = assertEquals(Look.PHONE, Settings.savedLook(app))
    @Test fun oldDarkChoiceIsKept() { old(true); assertEquals(Look.DARK, Settings.savedLook(app)) }
    @Test fun oldLightChoiceIsKept() { old(false); assertEquals(Look.LIGHT, Settings.savedLook(app)) }
}
