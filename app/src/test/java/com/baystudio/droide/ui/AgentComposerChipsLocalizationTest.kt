package com.baystudio.droide.ui

import android.app.Application
import android.content.res.Configuration
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.baystudio.droide.R
import com.baystudio.droide.core.AgentPromptDelivery
import java.net.UnknownHostException
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Composer chips stay labelled and reachable; every moved UI string has an Indonesian counterpart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentComposerChipsLocalizationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun resources(language: String): Resources {
        val config = Configuration(app.resources.configuration).apply { setLocale(Locale(language)) }
        return app.createConfigurationContext(config).resources
    }

    @Test fun chipsExposeLabelledTouchTargetsAndKeepTheDeliveryMenu() {
        var opened = 0
        var selected: AgentPromptDelivery? = null
        compose.setContent {
            DroideTheme { Surface(color = MaterialTheme.colorScheme.background) {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    AgentModelControl("openai", "gpt-test", 32.dp, 16.dp, compact = true) { opened++ }
                    AgentControlButton("High", Icons.Default.Psychology, 32.dp, compact = true,
                        description = "Reasoning: High") { opened++ }
                    AgentDeliveryControl(AgentPromptDelivery.STEER, 32.dp, compact = true, canSubmit = false, onSubmit = {},
                        onSelect = { selected = it })
                }
            } }
        }
        val minimum = 48f * app.resources.displayMetrics.density
        for (description in listOf("Model: gpt-test", "Reasoning: High", "Instruction delivery")) {
            // The visible pill is 32dp; Surface(onClick) reserves the 48dp interactive area around it.
            val node = compose.onNodeWithContentDescription(description).assertHasClickAction().fetchSemanticsNode()
            assertTrue("$description needs a 48dp touch target: ${node.layoutInfo.height}px", node.layoutInfo.height >= minimum - 1f)
        }
        compose.onNodeWithContentDescription("Model: gpt-test").performClick()
        compose.onNodeWithContentDescription("Reasoning: High").performClick()
        assertEquals(2, opened)
        compose.onNodeWithContentDescription("Instruction delivery").performClick()
        compose.onNodeWithText("Queue next turn").performClick()
        assertEquals(AgentPromptDelivery.QUEUE, selected)
    }

    @Test fun englishComposerTextIsUnchangedAndIndonesianIsProvided() {
        val en = resources("en")
        val id = resources("in")
        assertEquals("Ask Droide…", en.getString(R.string.agent_composer_placeholder_droide))
        assertEquals("Tanya Droide…", id.getString(R.string.agent_composer_placeholder_droide))
        assertEquals("Stop active agent run", en.getString(R.string.agent_composer_stop_run))
        assertEquals("Send", en.getString(R.string.agent_composer_send))
        assertEquals("Kirim", id.getString(R.string.agent_composer_send))
        assertEquals("Ask Claude Code…", en.getString(R.string.agent_composer_placeholder_external, "Claude Code"))
        assertEquals(" tokens", en.getString(R.string.ui_tokens))
    }

    @Test fun everyMovedUiStringHasAMatchingIndonesianTranslation() {
        val en = resources("en")
        val id = resources("in")
        val placeholders = Regex("%(\\d+)\\\$[sd]")
        val fields = R.string::class.java.fields.filter { it.name.startsWith("ui_") || it.name.startsWith("agent_composer_") || it.name.startsWith("agent_delivery_") }
        assertTrue("Expected the moved UI strings to be present", fields.size > 1_000)
        for (field in fields) {
            val resId = field.getInt(null)
            val english = en.getString(resId)
            val indonesian = id.getString(resId)
            assertTrue("${field.name} is empty in Indonesian", indonesian.isNotBlank())
            assertEquals("${field.name} placeholders differ", placeholders.findAll(english).map { it.value }.toSet(),
                placeholders.findAll(indonesian).map { it.value }.toSet())
        }
    }

    @Test fun commonFailuresReadAsPlainLanguage() {
        assertEquals("Cannot reach api.example.com. Check your internet connection and try again.",
            UnknownHostException("api.example.com").userMessage())
        assertEquals("boom", IllegalStateException("boom").userMessage())
        assertEquals("Unexpected error (IllegalStateException). Please try again.", IllegalStateException().userMessage())
        assertEquals("disk full", RuntimeException(null, java.io.IOException("disk full")).userMessage())
    }
}
