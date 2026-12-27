package com.mzgszm.apkofframp

import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mzgszm.apkofframp.core.FileApp
import com.mzgszm.apkofframp.core.FileDestination
import com.mzgszm.apkofframp.core.SettingsFile
import com.mzgszm.apkofframp.data.DestinationEntity
import com.mzgszm.apkofframp.data.ThemeMode
import com.mzgszm.apkofframp.ui.ImportPreview
import com.mzgszm.apkofframp.ui.SettingsScreen
import com.mzgszm.apkofframp.ui.theme.OfframpTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What the user is told before passwords leave the phone, and before a file changes anything. */
@RunWith(AndroidJUnit4::class)
class TransferScreensTest {
    @get:Rule val rule = createComposeRule()
    private val g = ApplicationProvider.getApplicationContext<Context>().graph
    private val warning = "The passwords are not encrypted."

    @After fun tearDown() = runBlocking { for (d in g.dao.destinations()) g.repo.deleteDestination(d.id) }

    @Test fun passwordsAreOffByDefaultAndComeWithAWarning() {
        runBlocking { g.repo.saveDestination(DestinationEntity(name = "Home", baseUrl = "https://127.0.0.1:9/apks/"), "hunter") }
        rule.setContent { OfframpTheme(ThemeMode.LIGHT, false) { SettingsScreen(PaddingValues(), onEditDestination = {}, onImport = {}) } }
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("Home", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        fun open() {
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Export settings"))
            rule.onNodeWithText("Export settings").performClick()
        }
        open()
        rule.onNode(isToggleable() and hasText("Include passwords")).assertIsOff()
        rule.onNodeWithText(warning, substring = true).assertDoesNotExist()
        rule.onNodeWithText("Include passwords").performClick()
        rule.onNodeWithText(warning, substring = true).assertIsDisplayed()
        // The next export starts without them again.
        rule.onNodeWithText("Cancel").performClick()
        open()
        rule.onNode(isToggleable() and hasText("Include passwords")).assertIsOff()
    }

    @Test fun thePreviewShowsEveryAddress() {
        val file = SettingsFile(
            destinations = listOf(
                FileDestination(1, "Home", "https://files.example.com/apks/", isDefault = true, needsPassword = true),
                FileDestination(2, "Other", "https://somebody-else.example/"),
            ),
            apps = listOf(FileApp("com.example.one", "One", destination = 2, folder = "games")),
        )
        val plan = runBlocking { g.transfer.plan(file) }
        rule.setContent { OfframpTheme(ThemeMode.LIGHT, false) { ImportPreview(plan, mapOf(1 to TextFieldState())) } }
        val list = rule.onNode(hasScrollToNodeAction())
        for (text in listOf("https://files.example.com/apks/", "Password for Home", "https://somebody-else.example/", "To Other, folder games")) {
            list.performScrollToNode(hasText(text, substring = true))
            rule.onNode(hasText(text, substring = true)).assertIsDisplayed()
        }
    }
}
