package com.xq55.mybox

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import androidx.compose.material3.*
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
        StoreApp("com.xq55.docs", "XQ55 Docs", 31, "4.0", "", null, "4.0: menus follow the language", 230_000, "2026-12-30T12:00:00Z", 26,
            mapOf("ar" to "كل مستنداتك في مكان واحد", "en" to "All your documents in one place"), beta = true,
            page = StoreRepository.parse(File("../../repo/apps.json").readText()).first { it.packageName == "com.xq55.docs" }.page
                .copy(pictures = listOf("ar", "en").associateWith { l -> (1..2).map { File("../../repo/pictures/com.xq55.docs-$l-$it.webp").toURI().toString() } })),
    )

    private fun shot(name: String, appLanguage: String? = null, menu: Boolean = false, open: List<String> = emptyList(), xq55: Boolean = false, phone: ColorScheme? = null, icons: Boolean = false) {
        Settings.setColorIcons(rule.activity, icons)
        Settings.setXq55Colors(rule.activity, xq55)
        Settings.setLanguage(rule.activity, appLanguage ?: rule.activity.resources.configuration.locales[0].language)
        // Pictures come from the repository's files, read at once.
        Coil.setImageLoader(ImageLoader.Builder(rule.activity).dispatcher(Dispatchers.Main.immediate).allowHardware(false).build())
        rule.setContent {
            AppLanguage {
                StoreTheme(phone) {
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

    // XQ55's own colours: the store's from the start, and always before Android 12.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun startLight() = shot("start-ar-light", open = listOf("XQ55 Docs"), xq55 = true, icons = true)
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun startDark() = shot("start-en-dark", open = listOf("XQ55 Docs"), xq55 = true, icons = true)
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun xq55Light() = shot("xq55-ar-light", xq55 = true)
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun xq55Dark() = shot("xq55-en-dark", xq55 = true)
    @Test @Config(sdk = [29], qualifiers = "ar-w400dp-h700dp-notnight") fun xq55BeforeAndroid12() = shot("xq55-android10")

    // A grey wallpaper: a colour and its container are then close, so each needs its own pair.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun greyLight() = shot("grey-ar-light", phone = greyScheme(false))
    @Test @Config(qualifiers = "ar-w400dp-h700dp-night") fun greyDark() = shot("grey-ar-dark", phone = greyScheme(true))
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun greyMenuLight() = shot("grey-menu-light", menu = true, phone = greyScheme(false))
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun greyMenuDark() = shot("grey-menu-dark", menu = true, phone = greyScheme(true))
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun greyPageDark() = shot("grey-page-dark", open = listOf("XQ55 Docs"), phone = greyScheme(true))

    /** Each colour the store draws, on what it draws it on: text 4.5:1, marks and lines 3:1. */
    private fun colourPairs(dark: Boolean) {
        val schemes = mutableMapOf("grey" to greyScheme(dark))
        rule.setContent {
            Settings.setXq55Colors(rule.activity, false)
            StoreTheme { schemes["phone"] = MaterialTheme.colorScheme }
        }
        rule.waitForIdle()
        rule.runOnUiThread { Settings.setXq55Colors(rule.activity, true) }
        rule.waitForIdle()
        schemes["xq55"] = checkNotNull(schemes["phone"])
        val bad = schemes.flatMap { (name, s) ->
            fun ratio(a: Color, b: Color): Float {
                val (x, y) = listOf(a.luminance(), b.luminance()).sortedDescending()
                return (x + 0.05f) / (y + 0.05f)
            }
            val card = s.surfaceContainerHighest
            val text = listOf(s.onSurface to card, s.onSurfaceVariant to card, s.error to card, s.onSurface to s.surface, s.onSurfaceVariant to s.surface,
                s.onPrimary to s.primary, s.onSecondaryContainer to s.secondaryContainer, s.onPrimaryContainer to s.primaryContainer,
                s.onSurface to s.surfaceContainerLow, s.onSurfaceVariant to s.surfaceContainerLow, s.onSurface to s.surfaceContainerHigh)
            text.mapIndexedNotNull { i, (a, b) -> "$name text $i ${ratio(a, b)}".takeIf { ratio(a, b) < 4.5f } } +
                (listOf(s.primary to card, s.primary to s.surface) + IconHues.all.flatMap { listOf(it to s.surface, it to s.surfaceContainerLow, Color.White to it) }).mapIndexedNotNull { i, (a, b) -> "$name mark $i ${ratio(a, b)}".takeIf { ratio(a, b) < 3f } }
        }
        assertEquals(emptyList<String>(), bad)
    }
    @Test @Config(qualifiers = "notnight") fun colourPairsLight() = colourPairs(false)
    @Test @Config(qualifiers = "night") fun colourPairsDark() = colourPairs(true)

    private fun greyScheme(dark: Boolean): ColorScheme {
        fun g(tone: Int) = Color(androidx.core.graphics.ColorUtils.LABToColor(tone.toDouble(), 0.0, 0.0))
        return if (!dark) lightColorScheme(
            primary = g(40), onPrimary = g(100), primaryContainer = g(90), onPrimaryContainer = g(10),
            secondary = g(40), onSecondary = g(100), secondaryContainer = g(90), onSecondaryContainer = g(10),
            tertiary = g(40), onTertiary = g(100), tertiaryContainer = g(90), onTertiaryContainer = g(10),
            background = g(98), onBackground = g(10), surface = g(98), onSurface = g(10), surfaceVariant = g(90), onSurfaceVariant = g(30),
            outline = g(50), outlineVariant = g(80), surfaceContainerLowest = g(100), surfaceContainerLow = g(96), surfaceContainer = g(94),
            surfaceContainerHigh = g(92), surfaceContainerHighest = g(90),
        ) else darkColorScheme(
            primary = g(80), onPrimary = g(20), primaryContainer = g(30), onPrimaryContainer = g(90),
            secondary = g(80), onSecondary = g(20), secondaryContainer = g(30), onSecondaryContainer = g(90),
            tertiary = g(80), onTertiary = g(20), tertiaryContainer = g(30), onTertiaryContainer = g(90),
            background = g(6), onBackground = g(90), surface = g(6), onSurface = g(90), surfaceVariant = g(30), onSurfaceVariant = g(80),
            outline = g(60), outlineVariant = g(30), surfaceContainerLowest = g(4), surfaceContainerLow = g(10), surfaceContainer = g(12),
            surfaceContainerHigh = g(17), surfaceContainerHighest = g(22),
        )
    }

    // Large text.
    @Test @Config(fontScale = 2f, qualifiers = "en-w320dp-h700dp-night") fun englishLargeTextSmallPhone() = shot("en-font200")
    @Test @Config(fontScale = 2f, qualifiers = "ar-w400dp-h700dp-notnight") fun pageLargeText() = shot("page-font200", open = listOf("XQ55 Docs"))
    @Test @Config(fontScale = 2f, qualifiers = "ar-w400dp-h700dp-notnight") fun arabicLargeText() = shot("ar-font200")

    // Language chosen in the app, against the phone's language.
    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun arabicChosenOnEnglishPhone() = shot("app-ar-on-en-phone", "ar")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-night") fun englishChosenOnArabicPhone() = shot("app-en-on-ar-phone", "en")

    // A tapped card opens the app's page.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun pageArabic() = shot("page-ar", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun pageEnglish() = shot("page-en", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "ar-w320dp-h1500dp-night") fun pageArabicSmallDark() = shot("page-ar-small", open = listOf("XQ55 Docs"))
    @Test @Config(qualifiers = "en-w400dp-h1500dp-notnight") fun pageEnglishWhole() = shot("page-en-whole", open = listOf("XQ55 Docs"))
    private fun pageOfAnUpdate(name: String, language: String) {
        Settings.setLanguage(rule.activity, language)
        rule.setContent { AppLanguage { StoreTheme { AppPage(StoreEntry(apps[2], 30, AppStatus.UPDATE_AVAILABLE, "3.9"), null, {}, {}) } } }
        rule.waitForIdle()
        save(name)
    }
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun pageUpdateArabic() = pageOfAnUpdate("page-update-ar", "ar")
    @Test @Config(fontScale = 2f, qualifiers = "en-w320dp-h700dp-night") fun pageUpdateLargeText() = pageOfAnUpdate("page-update-font200", "en")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun pageSoon() = shot("page-soon", open = listOf("XQ55 Keyboard"))

    // Tablets and unfolded phones: the words stay in the middle, no wider than is easy to read.
    @Test @Config(qualifiers = "ar-w840dp-h1000dp-notnight") fun listTablet() = shot("wide-840-ar")
    @Test @Config(qualifiers = "en-w1280dp-h800dp-night") fun listWide() = shot("wide-1280-en")
    @Test @Config(qualifiers = "ar-w1280dp-h800dp-notnight") fun pageWide() {
        shot("wide-1280-page-ar", open = listOf("XQ55 Docs"))
        val b = rule.onNodeWithText("ملاحظة سريعة").getUnclippedBoundsInRoot()
        assertEquals(840 - 32, (b.right - b.left).value.toInt())
        assertEquals(b.left.value, 1280 - b.right.value, 1f)
    }

    // A download under way, one being installed and one that failed.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun tasks() {
        rule.mainClock.autoAdvance = false // the waves never stop moving
        Settings.setLanguage(rule.activity, "ar")
        val states = listOf(TaskState.Downloading(0.6f), TaskState.Installing, TaskState.Failed("تعذر التنزيل"))
        rule.setContent {
            AppLanguage {
                StoreTheme {
                    Column { apps.zip(states).forEach { (app, task) -> AppCard(StoreEntry(app, null, AppStatus.NOT_INSTALLED), task, {}, {}, 0, 1) } }
                }
            }
        }
        rule.mainClock.advanceTimeBy(900)
        save("tasks-ar")
    }

    // The ⋮ menu.
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun menuArabic() = shot("menu-ar", menu = true)
    @Test @Config(qualifiers = "en-w400dp-h700dp-night") fun menuEnglish() = shot("menu-en", menu = true)
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun menuXq55() = shot("menu-xq55", menu = true, xq55 = true)

    // Coloured icons, chosen in the menu: every kind of background, and large text.
    @Test @Config(qualifiers = "ar-w400dp-h800dp-notnight") fun iconsMenuLight() = shot("icons-menu-light", menu = true, icons = true)
    @Test @Config(qualifiers = "ar-w400dp-h800dp-night") fun iconsMenuDark() = shot("icons-menu-dark", menu = true, icons = true)
    @Test @Config(qualifiers = "ar-w400dp-h800dp-notnight") fun iconsMenuXq55Light() = shot("icons-menu-xq55-light", menu = true, xq55 = true, icons = true)
    @Test @Config(qualifiers = "ar-w400dp-h800dp-night") fun iconsMenuXq55Dark() = shot("icons-menu-xq55-dark", menu = true, xq55 = true, icons = true)
    @Test @Config(qualifiers = "en-w400dp-h800dp-night") fun iconsMenuGreyDark() = shot("icons-menu-grey-en-dark", menu = true, icons = true, phone = greyScheme(true))
    @Test @Config(fontScale = 2f, qualifiers = "ar-w400dp-h1500dp-notnight") fun iconsMenuLargeText() = shot("icons-menu-font200", menu = true, icons = true)
    @Test @Config(qualifiers = "ar-w400dp-h1500dp-notnight") fun iconsPageLight() = shot("icons-page-light", open = listOf("XQ55 Docs"), icons = true)
    @Test @Config(qualifiers = "ar-w400dp-h1500dp-night") fun iconsPageDark() = shot("icons-page-dark", open = listOf("XQ55 Docs"), icons = true)
}
