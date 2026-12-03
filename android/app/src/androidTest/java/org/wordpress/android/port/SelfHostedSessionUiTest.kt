package org.wordpress.android.port

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelfHostedSessionUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun backAndRelaunchKeepConnectionUntilDisconnected() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val store = SelfHostedSessionStore(context)
        store.save(SelfHostedCredentials("https://127.0.0.1:1/wp-json/", "test-user", "test-app-password"))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertConnected()
                compose.onNodeWithText("Posts").performClick()
                waitFor("Refresh")
                device.pressBack()
                assertTrue("Back should leave the app", device.wait(Until.gone(By.pkg(context.packageName).depth(0)), 5_000))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                assertConnected()
                compose.onNodeWithText("Me").performClick()
                compose.onNodeWithText("Disconnect site").performClick()
                compose.onNodeWithText("Disconnect").performClick()
                waitFor("Connect your site")
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithText("Connect your site").assertIsDisplayed()
                compose.onNodeWithText("Disconnect").assertDoesNotExist()
            }
        } finally {
            store.clear()
        }
    }

    @Test
    fun restoringWithoutAViewModelReturnsToSiteSettingsForTheSavedConnection() {
        val store = SelfHostedSessionStore(InstrumentationRegistry.getInstrumentation().targetContext)
        store.save(SelfHostedCredentials("https://127.0.0.1:1/wp-json/", "test-user", "test-app-password"))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertConnected()
                compose.onNodeWithText("Site settings").performClick()
                waitFor("Try again")

                scenario.onActivity { it.viewModelStore.clear() }
                scenario.recreate()

                waitFor("Try again")
                compose.onNodeWithText("Site settings").assertIsDisplayed()
                compose.onNodeWithText("Back").performClick()
                assertConnected()
            }
        } finally {
            store.clear()
        }
    }

    private fun assertConnected() {
        waitFor("My Site")
        compose.onAllNodesWithText("127.0.0.1")[0].assertIsDisplayed()
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText("Connect your site").assertDoesNotExist()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
