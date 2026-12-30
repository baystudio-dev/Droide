package com.baystudio.droide.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.baystudio.droide.core.ProviderConnectionBackend
import com.baystudio.droide.core.ProviderLoopbackServer
import com.baystudio.droide.core.ProviderModelCertificationRegistry
import com.baystudio.droide.core.ProviderRegistry
import com.baystudio.droide.core.UserProviderDefinition
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The button for the next step stays on a short screen while connecting to a local server; nothing leaves this device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w320dp-h569dp")
class ProviderConnectActionTest {
    // Closing the screen posts work to the main thread. Dropped with the test, it would leave Compose waiting in the next one.
    @get:Rule(order = 0) val leftovers = object : ExternalResource() { override fun after() = shadowOf(Looper.getMainLooper()).idle() }
    @OptIn(ExperimentalTestApi::class)
    @get:Rule(order = 1) val compose = createComposeRule(StandardTestDispatcher())
    private val app get() = RuntimeEnvironment.getApplication()
    private var chosen: Pair<String, String>? = null
    private var dismissed = false

    @After fun clear() {
        File(app.filesDir, "user-providers.json").delete()
        ProviderRegistry.installUserConfigured(emptyList())
        ProviderModelCertificationRegistry.revoke("user.fixture")
    }

    private fun withServer(status: Int, body: String, test: () -> Unit) {
        val server = ProviderLoopbackServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).also {
            it.createContext("/") { exchange ->
                val bytes = body.toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { output -> output.write(bytes) }; exchange.close()
            }
            it.start()
        }
        try {
            val backend = ProviderConnectionBackend(app)
            runBlocking {
                backend.saveCustomProvider(UserProviderDefinition("user.fixture", "Fixture", "http://127.0.0.1:${server.address.port}/v1",
                    requiresKey = false)).getOrThrow()
            }
            compose.setContent { DroideTheme { Box(Modifier.width(320.dp).height(HEIGHT.dp)) {
                ConnectSheet(backend, onConnected = { id, model -> chosen = id to model }, onDismiss = { dismissed = true })
            } } }
            compose.onNode(hasSetTextAction()).performTextInput("Fixture")
            val listed = hasText("Fixture") and hasClickAction() and !hasSetTextAction()
            compose.waitUntil(5_000) { compose.onAllNodes(listed).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(listed).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Connect & validate").fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(700)
            test()
        } finally { server.stop(0) }
    }

    private fun inView(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
        val bounds = node.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Must be on screen without scrolling: $bounds", bounds.top.value >= 0f && bounds.bottom.value <= HEIGHT + 1f)
        return node
    }

    @Test fun connectingLeadsToTheModelButtonWithoutScrolling() = withServer(200, """{"data":[{"id":"fixture-model"}]}""") {
        inView(compose.onNodeWithText("Connect & validate")).assertIsEnabled().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Use selected model").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Use selected model").assertCountEquals(1)
        compose.mainClock.advanceTimeBy(700)
        inView(compose.onNodeWithText("fixture-model"))
        inView(compose.onNodeWithText("Use selected model")).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("user.fixture" to "fixture-model", chosen); assertTrue(dismissed) }
    }

    @Test fun aLongListOfModelsIsVisibleAboveTheButtonThatUsesOne() {
        val models = (1..40).joinToString(",") { """{"id":"model-${it.toString().padStart(2, '0')}"}""" }
        withServer(200, """{"data":[$models]}""") {
            compose.onNodeWithText("Connect & validate").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Use selected model").fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(700)
            val first = inView(compose.onNodeWithText("model-01")).getUnclippedBoundsInRoot()
            assertTrue(first.bottom <= inView(compose.onNodeWithText("Use selected model")).getUnclippedBoundsInRoot().top)
        }
    }

    @Test fun aRefusedConnectionShowsItsReasonAndKeepsTheButton() = withServer(401, """{"error":{"message":"No access"}}""") {
        inView(compose.onNodeWithText("Connect & validate")).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Dismiss message").fetchSemanticsNodes().isNotEmpty() }
        inView(compose.onNodeWithContentDescription("Dismiss message"))
        inView(compose.onNodeWithText("Connect & validate")).assertIsEnabled()
        assertEquals(null, chosen)
    }

    private companion object { const val HEIGHT = 520 }
}
