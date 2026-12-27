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
import coil.Coil
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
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
            mapOf("ar" to "كل مستنداتك في مكان واحد", "en" to "All your documents in one place"), beta = true,
            page = StoreRepository.parse(File("../../repo/apps.json").readText()).first { it.packageName == "com.xq55.docs" }.page
                .copy(pictures = listOf("ar", "en").associateWith { l -> (1..2).map { File("../../repo/pictures/com.xq55.docs-$l-$it.webp").toURI().toString() } })),
    )

    private fun shot(name: String, appLanguage: String? = null, menu: Boolean = false, open: List<String> = emptyList(), xq55: Boolean = false) {
        Settings.setXq55Colors(rule.activity, xq55)
        Settings.setLanguage(rule.activity, appLanguage ?: rule.activity.resources.configuration.locales[0].language)
        // Pictures come from the repository's files, read at once.
        Coil.setImageLoader(ImageLoader.Builder(rule.activity).dispatcher(Dispatchers.Main.immediate).allowHardware(false).build())
        rule.setContent {
            AppLanguage {
                StoreTheme {
                    if (menu) Surface(Modifier.width(240.dp)) { Column { SettingsMenuItems() } }
                    else StoreScreen(onInstall = {}, preview = apps)
                }
            }
        }
        open.forEach { rule.onNodeWithText(it, substring = true).performClick() }
        rule.waitForIdle()
        save(name)
    }

    private fun save(name: String) {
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

    // XQ55's own colours, chosen in the menu, and always before Android 12.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun xq55Light() = shot("xq55-ar-light", xq55 = true)
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun xq55Dark() = shot("xq55-en-dark", xq55 = true)
    @Test @Config(sdk = [28], qualifiers = "ar-w400dp-h700dp-notnight") fun xq55BeforeAndroid12() = shot("xq55-android9")

    // Large text.
    @Test @Config(fontScale = 2f, qualifiers = "ar-w400dp-h700dp-notnight") fun arabicLargeText() = shot("ar-font200")

    // Language chosen in the app, against the phone's language.
    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun arabicChosenOnEnglishPhone() = shot("app-ar-on-en-phone", "ar")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-night") fun englishChosenOnArabicPhone() = shot("app-en-on-ar-phone", "en")

    // A tapped card opens the app's page.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun pageArabic() = shot("page-ar", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun pageEnglish() = shot("page-en", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "ar-w320dp-h1500dp-night") fun pageArabicSmallDark() = shot("page-ar-small", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "en-w400dp-h1500dp-notnight") fun pageEnglishWhole() = shot("page-en-whole", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun pageSoon() = shot("page-soon", open = listOf("XQ55 Keyboard"))

    // A download under way, one being installed and one that failed.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun tasks() {
        rule.mainClock.autoAdvance = false // the waves never stop moving
        Settings.setLanguage(rule.activity, "ar")
        val states = listOf(TaskState.Downloading(0.6f), TaskState.Installing, TaskState.Failed("تعذر التنزيل"))
        rule.setContent {
            AppLanguage {
                StoreTheme {
                    Column { apps.zip(states).forEach { (app, task) -> AppCard(StoreEntry(app, null, AppStatus.NOT_INSTALLED), task, {}, {}) } }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
        save("tasks-ar")
    }

    // The ⋮ menu.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun menuArabic() = shot("menu-ar", menu = true)
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun menuEnglish() = shot("menu-en", menu = true)
}
