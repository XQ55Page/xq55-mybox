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
    // XQ55's colours and coloured icons: a new install, an update of someone who never chose, and of someone who did.
    private fun saved(vararg values: Pair<String, Boolean>) =
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().apply { values.forEach { (k, v) -> putBoolean(k, v) } }.commit()

    private fun colours() = Settings.savedXq55Colors(app) to Settings.savedColorIcons(app)

    @Test fun newInstallHasPhoneColours() = assertEquals(false to true, colours())
    @Test fun updateWithoutAChoiceHasPhoneColours() { saved("auto_update" to false, "silent_update" to true); assertEquals(false to true, colours()) }
    @Test fun phoneColoursChosenBeforeAreKept() { saved("xq55_colors" to false); assertEquals(false to true, colours()) }
    @Test fun xq55ColoursChosenBeforeAreKept() { saved("xq55_colors" to true); assertEquals(true to true, colours()) }
    @Test fun plainRowsChosenBeforeAreKept() { saved("color_icons" to false); assertEquals(false to false, colours()) }

    private fun background(style: Int): Int {
        val a = android.view.ContextThemeWrapper(app, style).obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        try { return a.getColor(0, 0) } finally { a.recycle() }
    }

    private val xq55 get() = app.getColor(R.color.bg_surface)
    private val phone get() = if (hasPhoneColors) app.getColor(android.R.color.system_neutral1_10) else xq55

    /** The window has the chosen colours before the store is drawn. */
    @Test fun openingWindow() {
        try {
            Settings.setXq55Colors(app, true)
            assertEquals(R.style.Theme_XQ55Apps_Brand, openingTheme(app))
            assertEquals(xq55, background(openingTheme(app)))
            Settings.setXq55Colors(app, false)
            assertEquals(R.style.Theme_XQ55Apps_Phone, openingTheme(app))
            assertEquals(phone, background(openingTheme(app)))
            // The manifest's, for a new install, and what the phone kept from 1.0.52 for whoever had not chosen.
            assertEquals(phone, background(R.style.Theme_XQ55Apps))
        } finally {
            Settings.setXq55Colors(app, false)
        }
    }

    @Test fun oldDarkChoiceIsKept() { old(true); assertEquals(Look.DARK, Settings.savedLook(app)) }
    @Test fun oldLightChoiceIsKept() { old(false); assertEquals(Look.LIGHT, Settings.savedLook(app)) }
}
