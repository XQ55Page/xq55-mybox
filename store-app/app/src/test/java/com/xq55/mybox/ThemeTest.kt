package com.xq55.mybox

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The store's look is the one chosen in it, not the phone's, and light until then. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class ThemeTest {
    private fun surface(): Int = Robolectric.buildActivity(MainActivity::class.java).get().let { a ->
        // attach only: the colours must be right before the first frame
        assertEquals(Settings.darkTheme(a), a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        a.getColor(R.color.bg_surface)
    }

    private val light = 0xFFFFFFFF.toInt()
    private val dark = 0xFF121212.toInt()

    @Test @Config(qualifiers = "night") fun lightByDefaultOnADarkPhone() = assertEquals(light, surface())

    @Test @Config(qualifiers = "notnight") fun darkWhenChosenOnALightPhone() {
        Settings.setDarkTheme(RuntimeEnvironment.getApplication(), true)
        assertEquals(dark, surface())
        Settings.setDarkTheme(RuntimeEnvironment.getApplication(), false)
        assertEquals(light, surface())
    }
}
