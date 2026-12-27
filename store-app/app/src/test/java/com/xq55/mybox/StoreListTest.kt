package com.xq55.mybox

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

/** What the list shows at its top when something arrives after the saved list is on screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w400dp-h500dp-notnight")
class StoreListTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun entry(n: Int) = JSONObject().put("packageName", "com.xq55.app$n").put("name", "App $n").put("versionCode", 3)
        .put("versionName", "1.$n").put("apkUrl", "https://github.com/a.apk")

    private fun index(numbers: Iterable<Int>) = JSONObject().put("apps", JSONArray(numbers.map(::entry))).toString()

    private fun start(fetch: suspend () -> List<StoreApp>) {
        Settings.setLanguage(rule.activity, "en")
        StoreRepository.saveIndex(rule.activity, index(3..12))
        rule.setContent { AppLanguage { StoreTheme { StoreScreen(onInstall = {}, fetch = { fetch() }) } } }
        waitFor("App 3")
    }

    private fun waitFor(text: String) =
        rule.waitUntil(10_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aLateFailureIsSaidInSight() {
        val answer = CompletableDeferred<List<StoreApp>>()
        start { answer.await() }
        answer.completeExceptionally(IOException("no internet"))
        waitFor("last saved one")
        rule.onNodeWithText("last saved one", substring = true).assertIsDisplayed()
        rule.onNodeWithText("App 3").assertIsDisplayed()
    }

    @Test fun anAppThatIsNotReadyHasNoButton() {
        val soon = StoreRepository.parse(JSONObject().put("apps", JSONArray().put(entry(1).put("available", false)).put(entry(2))).toString())
        val answer = CompletableDeferred<List<StoreApp>>()
        start { answer.await() }
        answer.complete(soon)
        waitFor("Soon")
        rule.onNodeWithText("Soon", useUnmergedTree = true).assertIsDisplayed().assertHasNoClickAction()
        rule.onAllNodesWithText("Install").assertCountEquals(1) // App 2's
    }

    @Test fun appsAddedAboveAreInSight() {
        val answer = CompletableDeferred<List<StoreApp>>()
        start { answer.await() }
        answer.complete(StoreRepository.parse(index(1..12)))
        waitFor("App 1")
        rule.onNodeWithText("App 1").assertIsDisplayed()
    }
}
