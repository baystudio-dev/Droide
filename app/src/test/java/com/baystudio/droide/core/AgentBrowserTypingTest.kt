package com.baystudio.droide.core

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Rect
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Keys, text and touch as the page receives them. Page scripts run in tools/verify_browser_actions.py. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AgentBrowserTypingTest {
    private data class Touch(val action: Int, val x: Float, val y: Float, val at: Long)
    private class InputView(context: Context) : WebView(context) {
        val touches = mutableListOf<Touch>()
        val keys = mutableListOf<KeyEvent>()
        override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?) = true
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            touches += Touch(event.actionMasked, event.x, event.y, System.nanoTime() / 1_000_000); return true
        }
        override fun dispatchKeyEvent(event: KeyEvent): Boolean { keys += event; return true }
        fun pressed() = keys.filter { it.action == KeyEvent.ACTION_DOWN }.map { it.keyCode to it.isShiftPressed }
    }

    private class Page(val view: InputView, private val answers: Map<String, String>) {
        val asked = mutableListOf<JsonObject>()
        var leaveAfter = Int.MAX_VALUE
        private var sent = 0
        val actions = AgentBrowserActions(view, evaluate = { script ->
            val call = Regex("const a=(\\{.*?\\}), fail=").find(script)?.let { Json.parseToJsonElement(it.groupValues[1]).jsonObject }
            if (call == null) "{\"ok\":true}" else { asked += call; answers.getValue(call.getValue("operation").jsonPrimitive.content) }
        }, dispatch = { if (sent++ >= leaveAfter) throw BrowserSurfaceChangedException("left"); it() }, cancel = { it() })
        fun operations() = asked.map { it.getValue("operation").jsonPrimitive.content }
    }

    private fun page(vararg answers: Pair<String, String>): Page {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = InputView(activity).apply {
            activity.setContentView(this)
            measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            layout(0, 0, 400, 800); left = 0; top = 0; right = 400; bottom = 800
        }
        return Page(view, mapOf(*answers))
    }
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private val typing = "key" to """{"ok":true,"prepared":true,"editing":true,"focused":true,"target":"d1"}"""
    private val pane = """{"ok":true,"target":"d1","prepared":true,"point":{"x":0.5,"y":0.5},"bounds":{"left":0,"top":0,"right":1,"bottom":1},"viewport":{"width":400,"height":800}}"""

    @Test fun aKeyRepeatsAndReportsTheTextItLeft() = runBlocking {
        val page = page(typing, "field_state" to """{"ok":true,"changed":true,"field":{"length":2,"caret":2,"before":"he","after":""}}""")
        val result = page.actions.execute("key", "#name", null, false, BrowserActionOptions(keyStroke = "Backspace", repeat = 3, at = "end"))
        assertEquals(List(3) { KeyEvent.KEYCODE_DEL to false }, page.view.pressed())
        assertEquals(6, page.view.keys.size)
        assertEquals("end", page.asked.first().text("at"))
        assertEquals("he", result.getValue("field").jsonObject.text("before"))
        assertEquals("true", result.text("ok"))
        assertNull(result["editing"])
    }

    @Test fun onlyAForwardDeleteAsksTheEditorToCommit() = runBlocking {
        for ((stroke, told) in listOf("Delete" to "Delete", "Backspace" to "Backspace", null to "")) {
            val page = page(typing, "click" to pane, "verify_point" to pane, "field_state" to """{"ok":true}""")
            page.actions.execute(if (stroke == null) "click" else "key", "#name", null, false, BrowserActionOptions(keyStroke = stroke))
            assertEquals(told, page.asked.last { it.text("operation") == "field_state" }.text("text"))
        }
        val script = AgentBrowserInteraction.script("field_state", "", "Delete", false)
        assertTrue(script.contains("new Event('selectionchange')"))
    }

    @Test fun typingWithoutATargetUsesTheKeyboardOnce() = runBlocking {
        val page = page(typing, "field_state" to """{"ok":true,"changed":true}""")
        val result = page.actions.execute("type", "", "Ab 7", false, BrowserActionOptions())
        assertEquals(listOf(KeyEvent.KEYCODE_A to true, KeyEvent.KEYCODE_B to false, KeyEvent.KEYCODE_SPACE to false, KeyEvent.KEYCODE_7 to false),
            page.view.pressed())
        assertEquals("keyboard", result.text("method"))
        assertEquals(listOf("key", "field_state"), page.operations())
    }

    @Test fun ignoredKeysAreReportedInsteadOfClaimingSuccess() = runBlocking {
        val ignored = page(typing, "field_state" to """{"ok":true,"changed":false}""")
        assertEquals("text_not_accepted", ignored.actions.execute("type", "", "x", false, BrowserActionOptions()).text("code"))
        assertEquals(1, ignored.view.pressed().size)
        val nowhere = page("key" to """{"ok":true,"prepared":true,"editing":false,"focused":false,"target":"d1"}""")
        assertEquals("no_focused_field", nowhere.actions.execute("type", "", "x", false, BrowserActionOptions()).text("code"))
        assertTrue(nowhere.view.keys.isEmpty())
    }

    @Test fun aRichEditorSelectsThenEntersThenConfirms() = runBlocking {
        val page = page("type" to """{"ok":true,"target":"d1","staged":true}""", "type_insert" to """{"ok":true,"inserted":true}""",
            "type_result" to """{"ok":true,"target":"d1","accepted":true,"exact":true}""")
        val result = page.actions.execute("type", "#editor", "the", false, BrowserActionOptions(select = "teh"))
        assertEquals(listOf("type", "type_insert", "type_result"), page.operations())
        assertEquals("teh", page.asked.first().text("select"))
        assertEquals("true", result.text("exact"))
        assertTrue(page.view.keys.isEmpty())

        val refused = page("type" to """{"ok":true,"target":"d1","staged":true}""", "type_insert" to """{"ok":true,"inserted":true}""",
            "type_result" to """{"ok":false,"dispatched":true,"code":"text_not_accepted"}""")
        assertEquals("text_not_accepted", refused.actions.execute("type", "#editor", "the", true, BrowserActionOptions()).text("code"))
        assertEquals(1, refused.operations().count { it == "type_insert" })
        assertTrue("Enter must not follow refused text", refused.view.keys.isEmpty())
    }

    @Test fun keysAreNotSentAgainWhenThePageLeavesPartWay() = runBlocking {
        val page = page(typing).apply { leaveAfter = 2 }
        val result = page.actions.execute("key", "", null, false, BrowserActionOptions(keyStroke = "Delete", repeat = 5))
        assertEquals("document_changed", result.text("code"))
        assertTrue(result.text("message")!!.contains("2 of 5"))
        assertEquals(2, page.view.pressed().size)
    }

    @Test fun singleCharactersMapToPhysicalKeys() {
        for ((name, code, shift) in listOf(Triple("a", KeyEvent.KEYCODE_A, false), Triple("Q", KeyEvent.KEYCODE_Q, true), Triple("7", KeyEvent.KEYCODE_7, false))) {
            val stroke = AgentBrowserNativeInput.key(name)
            assertEquals(name, code, stroke.code)
            assertEquals(name, shift, stroke.modifiers and KeyEvent.META_SHIFT_ON != 0)
        }
        assertEquals(KeyEvent.KEYCODE_B to KeyEvent.META_CTRL_ON, AgentBrowserNativeInput.key("Ctrl+B").let { it.code to it.modifiers })
        for (text in listOf("", "caf\u00e9", "two\nlines", "x".repeat(201))) assertNull(AgentBrowserNativeInput.strokes(text))
    }

    @Test fun anExactSwipeMovesTheRequestedDistanceAndRestsBeforeLifting() = runBlocking {
        val page = page("swipe" to pane.dropLast(1) + ",\"position\":{\"surface\":\"d1\",\"x\":0,\"y\":100,\"item\":null}}",
            "swipe_position" to """{"ok":true,"position":{"surface":"d1","x":0,"y":325,"item":null}}""")
        val result = page.actions.execute("swipe", "", null, false, BrowserActionOptions(deltaY = -240f, durationMs = 100))
        assertEquals("true", result.text("ok"))
        val first = page.view.touches.first(); val last = page.view.touches.last()
        assertEquals(-240f, last.y - first.y, .5f)
        assertEquals(first.x, last.x, .01f)
        assertTrue(last.at - page.view.touches[page.view.touches.lastIndex - 1].at >= 80)
        assertEquals("up", page.asked.first().text("text"))
        assertEquals("225", result.getValue("scrolled").jsonObject.text("y"))

        val tiny = page("swipe" to pane)
        assertEquals("gesture_too_small", tiny.actions.execute("swipe", "", null, false, BrowserActionOptions(deltaX = 3f)).text("code"))
        assertTrue(tiny.view.touches.isEmpty())
    }

    @Test fun aPointIsUsedExactlyAndAHeldDragWaitsBeforeMoving() = runBlocking {
        val point = pane.replace("\"x\":0.5,\"y\":0.5", "\"x\":0.1,\"y\":0.2")
        val click = page("click" to point, "field_state" to """{"ok":true,"field":{"length":0}}""")
        val clicked = click.actions.execute("click", "", null, false, BrowserActionOptions(x = 40f, y = 160f))
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), click.view.touches.map { it.action })
        assertEquals(40f, click.view.touches.first().x, .01f); assertEquals(160f, click.view.touches.first().y, .01f)
        assertEquals("40.0", click.asked.first().text("x"))
        assertEquals("A point without a target stays that way", setOf(""), click.asked.filter { it.text("operation") == "click" }.map { it.text("target") }.toSet())
        assertNotNull(clicked["field"])

        val drag = page("drag" to point)
        drag.actions.execute("drag", "", null, false, BrowserActionOptions(x = 40f, y = 160f, deltaY = 80f, holdMs = 300, durationMs = 100))
        val (down, move) = drag.view.touches
        assertEquals(MotionEvent.ACTION_DOWN, down.action); assertEquals(MotionEvent.ACTION_MOVE, move.action)
        assertTrue(move.at - down.at >= 300)
        assertEquals(240f, drag.view.touches.last().y, .5f)
    }

    @Test fun aPointOffItsNamedTargetSendsNoInput() = runBlocking {
        val page = page("click" to "{\"ok\":false,\"code\":\"point_outside_target\"}")
        val result = page.actions.execute("click", "#safe", null, false, BrowserActionOptions(x = 40f, y = 160f))
        assertEquals("point_outside_target", result.text("code"))
        assertEquals("#safe", page.asked.single().text("target")); assertEquals("40.0", page.asked.single().text("x"))
        assertTrue(page.view.touches.isEmpty())
    }

    @Test fun aDragFromAPointStillEndsOnItsElement() = runBlocking {
        val page = page("drag" to pane, "verify_point" to pane)
        page.actions.execute("drag", "", null, false, BrowserActionOptions(x = 200f, y = 400f, endTarget = "#drop", touchDrag = true, durationMs = 100))
        val end = page.asked.filter { it.text("operation") == "drag" && it.text("target") in setOf("#drop", "d1") && it["x"] == null }
        assertEquals("#drop", end.first().text("target"))
        assertEquals("200.0", page.asked.first().text("x"))
        assertEquals("200.0", page.asked.single { it.text("operation") == "verify_point" }.text("x"))
    }

    @Test fun optionsRejectValuesThePageCannotUse() {
        for (make in listOf<() -> BrowserActionOptions>({ BrowserActionOptions(at = "middle") }, { BrowserActionOptions(repeat = 0) },
            { BrowserActionOptions(repeat = 101) }, { BrowserActionOptions(x = 4f) }, { BrowserActionOptions(x = 4f, y = Float.NaN) },
            { BrowserActionOptions(select = "") }, { BrowserActionOptions(holdMs = 10_001) }))
            assertTrue(runCatching(make).isFailure)
        assertEquals("left", BrowserActionOptions(deltaX = -30f, deltaY = 10f).offsetDirection)
    }

    @Test fun cliAgentsReceiveTheSameEditingControls() {
        val native = AgentToolCatalog.definitions.map { it.jsonObject.getValue("function").jsonObject }
            .first { it.text("name") == "browser" }.getValue("parameters").jsonObject.getValue("properties").jsonObject
        assertTrue(native.keys.containsAll(listOf("select", "at", "repeat", "x", "y", "hold_ms")))
        val external = AcpBrowserTool({ true }, {}) { _, _, _ -> "{}" }.provider(object : ExternalIdeToolRegistry.Provider {
            override val definitions = JsonArray(emptyList())
            override suspend fun call(name: String, arguments: JsonObject) = ""
        }, AcpBrowserSession(kotlinx.coroutines.Job()))
            .definitions.map { it.jsonObject }.single { it.text("name") == AcpBrowserTool.NAME }.getValue("inputSchema").jsonObject
            .getValue("properties").jsonObject
        assertTrue(external.keys.containsAll(listOf("select", "at", "repeat", "x", "y", "hold_ms")))
    }
}
