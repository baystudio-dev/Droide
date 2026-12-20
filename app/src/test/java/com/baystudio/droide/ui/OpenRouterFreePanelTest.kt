package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.R
import com.baystudio.droide.core.OpenRouterFree
import com.baystudio.droide.core.ProviderConnectionBackend
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class, qualifiers = "w320dp-h520dp")
class OpenRouterFreePanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun freePanelOffersBothLoginPathsWithoutAskingForAKeyAndCanGoBack() {
        val strings = RuntimeEnvironment.getApplication()
        var dismissed = false
        compose.setContent {
            val context = LocalContext.current
            val backend = remember { ProviderConnectionBackend(context) }
            DroideTheme {
                ConnectSheet(
                    connectionBackend = backend, initialProviderId = OpenRouterFree.ID,
                    onConnected = { _, _ -> error("Unexpected login") },
                    onDismiss = { dismissed = true },
                )
            }
        }
        val login = strings.getString(R.string.or_sign_in)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(login).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(login).performScrollTo().assertIsEnabled()
        compose.onNodeWithText(strings.getString(R.string.or_sign_in_code)).performScrollTo().assertIsEnabled()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithText(strings.getString(R.string.or_retry)).assertDoesNotExist()
        compose.onNodeWithContentDescription(strings.getString(R.string.ui_back)).performScrollTo().performClick()
        compose.onNodeWithText(login).assertDoesNotExist()
        compose.onNodeWithContentDescription(strings.getString(R.string.ui_close_connect_provider)).performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }
}
