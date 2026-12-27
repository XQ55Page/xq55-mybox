package com.xq55.mybox

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** An app's own page: what it shows, going back, and the report. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w400dp-h700dp-notnight")
class AppPageTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun text(s: String) = JSONObject().put("ar", "$s ع").put("en", s)
    private fun app(page: JSONObject?) = StoreRepository.parse(JSONObject().put("apps", JSONArray().put(
        JSONObject().put("packageName", "com.xq55.docs").put("name", "XQ55 Docs").put("versionCode", 3).put("versionName", "6.5")
            .put("apkUrl", "https://github.com/a.apk").put("changelog", "closer zoom").put("page", page)
    )).toString()).single()

    private fun open(page: JSONObject?, language: String = "en") {
        Settings.setLanguage(rule.activity, language)
        rule.setContent { AppLanguage { StoreTheme { StoreScreen(onInstall = {}, preview = listOf(app(page))) } } }
        rule.onNodeWithText("XQ55 Docs").performClick()
    }

    @Test fun showsItsPartsAndGoesBack() {
        open(JSONObject().put("features", JSONArray().put(text("Signs files"))).put("access", JSONArray().put(text("All files: to find them"))))
        listOf("Signs files", "Closer zoom", "All files: to find them", "Report a problem").forEach { rule.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("More options").assertIsDisplayed()
        rule.onNodeWithText("XQ55 Docs").performClick()
        rule.waitForIdle()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithContentDescription("More options").assertIsDisplayed()
    }

    @Test fun anAppWithoutPermissionsSaysSo() {
        open(JSONObject().put("access", JSONArray()))
        rule.onNodeWithText("Asks for no permissions.").performScrollTo().assertIsDisplayed()
    }

    @Test fun missingOrUnsafePartsAreLeftOut() {
        assertEquals(AppPageInfo(), app(null).page)
        val page = app(JSONObject().put("article", "http://xq55.com/").put("pictures",
            JSONObject().put("ar", JSONArray().put("http://a/1.webp").put("https://a/2.webp")).put("en", "damaged"))).page
        assertNull(page.article)
        assertNull(page.access)
        assertEquals(mapOf("ar" to listOf("https://a/2.webp"), "en" to emptyList()), page.pictures)
    }

    @Test @Config(qualifiers = "en-w400dp-h700dp-notnight") fun reportIsShownThenCopied() {
        open(null, "ar")
        rule.onNodeWithText("أبلغ عن مشكلة").performScrollTo().performClick()
        rule.waitForIdle()
        val expected = reportText(Settings.localized(rule.activity, "ar"), app(null))
        assertTrue(expected, expected.startsWith("التطبيق: XQ55 Docs غير مثبت\nالجهاز: "))
        assertEquals(4, expected.lines().size)
        rule.onNodeWithText(expected).assertIsDisplayed()
        ShadowDialog.getLatestDialog().window!!.decorView.let { v ->
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            val dir = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }
            File(dir, "report-ar.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        rule.onNodeWithText("نسخ وفتح صفحة الاتصال").performClick()
        assertEquals(expected, rule.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text)
        val sent = shadowOf(rule.activity.application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, sent.action)
        assertEquals("https://xq55.com/contact/", sent.dataString)
    }
}
