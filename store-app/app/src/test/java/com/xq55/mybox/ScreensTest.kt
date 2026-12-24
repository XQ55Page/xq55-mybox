package com.xq55.mybox

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws the store screen; run with -Pshots to save PNGs in build/shots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val apps = listOf(
        StoreApp("com.xq55.browser", "XQ55 Browser", 12, "2.1", "", null, "XQ55 Browser 2.1: back, forward, home and clear are the first row of the top menu", 130_000, "", 26,
            mapOf("ar" to "متصفح للمشاهدة فقط، لا يجمع أي معلومات", "en" to "View-only browser that collects nothing"),
            changelogAr = "الرجوع والتقدم والرئيسية والمسح في أول صف من القائمة العلوية"),
        StoreApp("com.xq55.keyboard", "XQ55 Keyboard", 7, "0.3.2", "", null, "", 34_000_000, "", 26,
            mapOf("ar" to "لوحة مفاتيح عربية وإنجليزية", "en" to "Arabic and English keyboard"), available = false),
        StoreApp("com.xq55.docs", "XQ55 Docs", 31, "4.0", "", null, "4.0: menus follow the language", 230_000, "", 26,
            mapOf("ar" to "كل مستنداتك في مكان واحد", "en" to "All your documents in one place"), beta = true),
    )

    private fun shot(name: String, appLanguage: String? = null, menu: Boolean = false, open: List<String> = emptyList()) {
        Settings.setLanguage(rule.activity, appLanguage ?: rule.activity.resources.configuration.locales[0].language)
        rule.setContent {
            AppLanguage {
                XQ55Theme {
                    if (menu) Surface(Modifier.width(240.dp)) { Column { SettingsMenuItems() } }
                    else StoreScreen(onInstall = {}, preview = apps)
                }
            }
        }
        open.forEach { rule.onNodeWithText(it, substring = true).performClick() }
        rule.waitForIdle()
        val dir = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }
        val view = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun englishLight() = shot("en-light")
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun englishDark() = shot("en-dark")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun arabicLight() = shot("ar-light")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-night") fun arabicDark() = shot("ar-dark")

    // Language chosen in the app, against the phone's language.
    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun arabicChosenOnEnglishPhone() = shot("app-ar-on-en-phone", "ar")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-night") fun englishChosenOnArabicPhone() = shot("app-en-on-ar-phone", "en")

    // A tapped card shows what's new, each text in its own direction.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun newsArabic() = shot("news-ar", open = listOf("XQ55 Browser", "XQ55 Docs"))
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun newsEnglish() = shot("news-en", open = listOf("XQ55 Browser", "XQ55 Docs"))

    // The ⋮ menu.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun menuArabic() = shot("menu-ar", menu = true)
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun menuEnglish() = shot("menu-en", menu = true)
}
