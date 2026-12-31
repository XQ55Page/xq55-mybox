package com.xq55.mybox

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On an app's page an Arabic line that begins with a Latin word still starts at the right. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ar-w400dp-h2000dp-notnight")
class ReadingDirectionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun direction(text: String): ResolvedTextDirection {
        val found = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(found)
        return found.single().getParagraphDirection(0)
    }

    @Test fun arabicWithALatinFirstWord() {
        val arabic = "NFC: لمعرفة هل هو مشغل"
        val english = "Camera: to scan"
        val page = AppPageInfo(access = listOf(mapOf("ar" to arabic), mapOf("ar" to english)))
        val app = StoreApp("com.xq55.x", "X", 2, "2.0", "", null, "", 3, "", 29, page = page)
        rule.setContent { AppLanguage { StoreTheme { AppPage(StoreEntry(app, 2L, AppStatus.UP_TO_DATE), null, {}, {}) } } }
        assertEquals(ResolvedTextDirection.Rtl, direction(arabic))
        assertEquals(ResolvedTextDirection.Ltr, direction(english))
    }
}
