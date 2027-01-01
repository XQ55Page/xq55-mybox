package com.xq55.mybox

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** An app's own page: what it shows, going back, and the quick note. */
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
        listOf("Signs files", "Closer zoom", "All files: to find them", "Quick note").forEach { rule.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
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

    @After fun noNote() { QuickNote.connect = { throw IOException("tests never reach the site") }; QuickNote.resetForTest() }

    private fun shot(name: String) = ShadowDialog.getLatestDialog().window!!.decorView.let { v ->
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val dir = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun answered(site: FakeSite, language: String, button: String) {
        QuickNote.resetForTest()
        QuickNote.connect = site::open
        open(null, language)
        rule.onNodeWithText(button).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun waitFor(state: NoteState) = rule.waitUntil(15_000) { ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); QuickNote.state.value == state }

    @Test fun noteIsSentWithWhatIsShown() {
        val site = FakeSite()
        answered(site, "ar", "ملاحظة سريعة")
        val details = reportText(Settings.localized(rule.activity, "ar"), app(null))
        assertTrue(details, details.startsWith("التطبيق: XQ55 Docs غير مثبت\nالجهاز: "))
        assertEquals(4, details.lines().size)
        rule.onNodeWithText(details).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("إرسال").performScrollTo().assertIsNotEnabled() // nothing written yet
        rule.onNodeWithText("ملاحظتك").performScrollTo().performTextInput("الخط صغير")
        rule.waitForIdle()
        shot("note-ar")
        assertEquals(0, site.sent.size) // nothing leaves before the tap
        rule.onNodeWithText("إرسال").performScrollTo().performClick()
        waitFor(NoteState.SENT)
        rule.onNodeWithText("أُرسلت ملاحظتك. شكرا لك.").assertIsDisplayed()
        shot("note-sent-ar")
        val sent = site.sent.single()
        assertEquals("ملاحظة على XQ55 Docs", sent.getString("topic"))
        assertEquals("الخط صغير\n\n$details\n\nلم يكتب بريدا للرد", sent.getString("msg"))
        assertEquals("no-reply@xq55.com", sent.getString("email"))
        assertEquals("sig", sent.getString("s"))
        assertEquals("", sent.getString("website"))
        rule.onNodeWithText("إغلاق").performClick()
        assertEquals(NoteState.WRITING, QuickNote.state.value)
    }

    @Test fun wrongAddressIsNotSentAndARightOneIs() {
        val site = FakeSite()
        answered(site, "en", "Quick note")
        rule.onNodeWithText("Your note").performTextInput("Small text")
        rule.onNodeWithText("Email for a reply, optional").performScrollTo().performTextInput("xq55")
        rule.onNodeWithText("Send").performScrollTo().performClick()
        rule.onNodeWithText("Check the address, or leave it empty").performScrollTo().assertIsDisplayed()
        assertEquals(NoteState.WRITING, QuickNote.state.value)
        rule.onNodeWithText("Email for a reply, optional").performScrollTo().performTextInput("@example.com")
        rule.onNodeWithText("Send").performScrollTo().performClick()
        waitFor(NoteState.SENT)
        assertEquals("xq55@example.com", site.sent.single().getString("email"))
        assertFalse("لم يكتب" in site.sent.single().getString("msg"))
    }

    @Test fun aFailedNoteStaysAndCanBeCopied() {
        val site = FakeSite(500, """{"code":"xq55x_send"}""")
        answered(site, "en", "Quick note")
        rule.onNodeWithText("Your note").performTextInput("Small text")
        rule.onNodeWithText("Send").performScrollTo().performClick()
        waitFor(NoteState.FAILED)
        rule.onNodeWithText("Small text").assertExists()
        shot("note-failed-en")
        rule.onNodeWithText("Copy and open contact page").performScrollTo().performClick()
        val copied = rule.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(copied, copied.startsWith("Small text\n\nApp: XQ55 Docs, not installed\n"))
        val opened = shadowOf(rule.activity.application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("https://xq55.com/contact/", opened.dataString)
        site.code = 200; site.answer = """{"ok":true}"""
        rule.onNodeWithText("Send").performScrollTo().performClick()
        waitFor(NoteState.SENT)
    }

    /** Sending takes seconds, and the dialog can be closed meanwhile: its answer is not for the next note. */
    @Test fun anAnswerAfterClosingIsNotForTheNextNote() {
        val site = FakeSite()
        answered(site, "en", "Quick note")
        rule.onNodeWithText("Your note").performTextInput("Small text")
        rule.onNodeWithText("Send").performScrollTo().performClick()
        rule.onNodeWithText("Close").performScrollTo().performClick()
        rule.waitUntil(15_000) { ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); site.sent.size == 1 && QuickNote.state.value != NoteState.SENDING }
        rule.onNodeWithText("Quick note").performScrollTo().performClick()
        rule.onNodeWithText("Your note").assertIsDisplayed()
        rule.onNodeWithText("Small text").assertDoesNotExist()
    }

    /** Back is pressed by mistake: to hide the keyboard, for one. Cancel is the way to drop a note. */
    @Test fun backKeepsWhatWasWrittenAndCancelDropsIt() {
        open(null)
        fun start() { rule.onNodeWithText("Quick note").performScrollTo().performClick(); rule.waitForIdle() }
        start()
        rule.onNodeWithText("Your note").performTextInput("Half a note 🙂")
        rule.runOnUiThread { @Suppress("DEPRECATION") ShadowDialog.getLatestDialog().onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Half a note 🙂").assertDoesNotExist()
        start()
        rule.onNodeWithText("Half a note 🙂").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        start()
        rule.onNodeWithText("Half a note 🙂").assertDoesNotExist()
    }

    @Test fun aNoteThatFailedAfterClosingIsStillThere() {
        val site = FakeSite(500, """{"code":"xq55x_send"}""")
        answered(site, "en", "Quick note")
        rule.onNodeWithText("Your note").performTextInput("Small text")
        rule.onNodeWithText("Send").performScrollTo().performClick()
        rule.onNodeWithText("Close").performScrollTo().performClick()
        rule.waitUntil(15_000) { ShadowSystemClock.advanceBy(Duration.ofSeconds(1)); site.sent.size == 1 && QuickNote.state.value != NoteState.SENDING }
        rule.onNodeWithText("Quick note").performScrollTo().performClick()
        rule.onNodeWithText("Small text").assertExists()
    }

    @Test fun otherAnswersAreNotTakenForSent() {
        for ((code, answer, state) in listOf(
            Triple(429, """{"code":"xq55x_limit"}""", NoteState.BUSY),
            Triple(200, "<html>blocked</html>", NoteState.FAILED),
            Triple(200, """{"ok":false}""", NoteState.FAILED),
            Triple(403, "", NoteState.FAILED),
        )) {
            QuickNote.resetForTest()
            QuickNote.connect = FakeSite(code, answer)::open
            QuickNote.send("XQ55 Docs", "a", "", "b")
            waitFor(state)
        }
    }
}

/** XQ55.com's contact form: gives a pass, then answers a note with [code] and [answer]. */
class FakeSite(var code: Int = 200, var answer: String = """{"ok":true}""") {
    val sent = CopyOnWriteArrayList<JSONObject>()

    fun open(url: URL): HttpURLConnection = object : HttpURLConnection(url) {
        val written = ByteArrayOutputStream()
        val token = url.path.endsWith("/contact-token")
        override fun getResponseCode(): Int {
            if (!token) sent += JSONObject(written.toString("UTF-8"))
            return if (token) 200 else code
        }
        override fun getOutputStream() = written
        override fun getInputStream() = (if (token) """{"t":5,"s":"sig"}""" else answer).byteInputStream()
        override fun getErrorStream() = answer.byteInputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }
}
