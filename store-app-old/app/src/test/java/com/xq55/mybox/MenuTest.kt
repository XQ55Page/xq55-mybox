package com.xq55.mybox

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The ⋮ menu as it really opens, in a window of its own: in the language chosen in the app
 * whatever the phone's is, every row starting at the right in Arabic and at the left in English.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class MenuTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun open(lang: String, button: String) {
        Settings.setLanguage(rule.activity, lang)
        Settings.setColorIcons(rule.activity, false) // another test may have left them on
        rule.setContent { AppLanguage { StoreTheme { StoreScreen(onInstall = {}, preview = emptyList()) } } }
        rule.onNodeWithContentDescription(button).performClick()
        rule.waitForIdle()
    }

    private fun bounds(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun shot(name: String) {
        val views = Class.forName("android.view.WindowManagerGlobal").let { c ->
            val global = c.getMethod("getInstance").invoke(null)
            @Suppress("UNCHECKED_CAST")
            (c.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<android.view.View>)
        }
        val menu = views.last()
        val dir = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }
        val bmp = Bitmap.createBitmap(menu.width, menu.height, Bitmap.Config.ARGB_8888)
        menu.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun arabic(name: String) {
        open("ar", "خيارات أخرى")
        shot(name)
        val rows = listOf("التحديث التلقائي", "عبر Wi-Fi فقط", "التحديث بصمت", "المظهر", "مثل الجهاز", "فاتح", "داكن", "ألوان XQ55", "أيقونات ملونة", "اللغة", "العربية", "English")
        assertEquals(rows.associateWith { bounds(rows[0]).right.value.toInt() }, rows.associateWith { bounds(it).right.value.toInt() })
    }

    private fun english(name: String) {
        open("en", "More options")
        shot(name)
        val rows = listOf("Auto-update", "Over Wi-Fi only", "Update silently", "Appearance", "Same as device", "Light", "Dark", "XQ55 colours", "Coloured icons", "Language", "العربية", "English")
        assertEquals(rows.associateWith { bounds(rows[0]).left.value.toInt() }, rows.associateWith { bounds(it).left.value.toInt() })
    }

    /** Silent updates are offered only while apps update by themselves, and the choice is kept. */
    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun silentUpdates() {
        open("en", "More options")
        rule.onNodeWithText("Update silently").performClick()
        assertEquals(true, Settings.silentUpdate(rule.activity))
        rule.onNodeWithText("Auto-update").performClick()
        rule.onNodeWithText("Update silently").assertDoesNotExist()
        rule.onNodeWithText("Auto-update").performClick()
        rule.onNodeWithText("Update silently").assertIsOn()
    }

    /** Turned off and on: every row moves by the same step, its text after its icon. */
    @Test @Config(qualifiers = "ar-w400dp-h800dp-notnight") fun colouredIcons() {
        open("ar", "خيارات أخرى")
        val rows = listOf("التحديث التلقائي", "عبر Wi-Fi فقط", "التحديث بصمت", "مثل الجهاز", "فاتح", "داكن", "ألوان XQ55", "أيقونات ملونة", "العربية", "English")
        fun step() = (bounds("المظهر").right - bounds(rows[0]).right).value.toInt() // the titles stay at the edge
        assertEquals(0, step())
        rule.onNodeWithText("أيقونات ملونة").performClick()
        rule.waitForIdle()
        shot("popup-ar-icons")
        assertEquals(true, Settings.colorIcons(rule.activity).value)
        assertEquals(rows.associateWith { bounds(rows[0]).right.value.toInt() }, rows.associateWith { bounds(it).right.value.toInt() })
        assertEquals(40, step())
        rule.onNodeWithText("أيقونات ملونة").performClick()
        rule.waitForIdle()
        assertEquals(0, step())
    }

    /** The phone's colours from the start; XQ55's are one tap away, and the coloured icons stay as they are. */
    @Test @Config(qualifiers = "ar-w400dp-h800dp-notnight") fun xq55Colours() {
        Settings.setXq55Colors(rule.activity, false) // another test may have left them on
        open("ar", "خيارات أخرى")
        rule.onNodeWithText("ألوان XQ55").assertIsOff().performClick()
        assertEquals(true, Settings.xq55Colors(rule.activity).value)
        assertEquals(false, Settings.colorIcons(rule.activity).value)
        rule.onNodeWithText("ألوان XQ55").assertIsOn().performClick()
        assertEquals(false, Settings.xq55Colors(rule.activity).value)
    }

    @Test @Config(sdk = [30], qualifiers = "en-w400dp-h700dp-notnight") fun noSilentUpdatesBeforeAndroid12() {
        open("en", "More options")
        rule.onNodeWithText("Auto-update").assertExists()
        rule.onNodeWithText("Update silently").assertDoesNotExist()
        rule.onNodeWithText("Over Wi-Fi only").assertDoesNotExist()
        rule.onNodeWithText("XQ55 colours").assertDoesNotExist() // they are the only ones there
    }

    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun arabicOnAnEnglishPhone() = arabic("popup-ar-on-en")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun arabicOnAnArabicPhone() = arabic("popup-ar")
    @Test @Config(qualifiers = "ar-w400dp-h700dp-notnight") fun englishOnAnArabicPhone() = english("popup-en-on-ar")
    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun englishOnAnEnglishPhone() = english("popup-en")
}
