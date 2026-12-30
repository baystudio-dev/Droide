package com.baystudio.droide.core

import com.baystudio.droide.core.AgentQuestionField.Draft
import com.baystudio.droide.core.AgentQuestionField.Type
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AgentQuestionsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun content(fields: List<AgentQuestionField>, drafts: List<Draft>) =
        buildJsonObject { fields.forEachIndexed { index, field -> field.write(drafts[index], this) } }

    @Test fun toolAcceptsSeveralQuestionsWithExplainedChoices() {
        val fields = AgentQuestionTool.fields(json("""{"questions":[
            {"question":"Where should the data live?","detail":"This decides the folder layout.","options":[
              {"label":"SQLite","description":"One file."},{"label":"PostgreSQL"},"JSON file"]},
            {"question":"Which sign-in methods?","multiple":true,"options":[{"label":"Email"},{"label":"Google"}]},
            {"question":"Anything to avoid?"}]}"""))
        assertEquals(listOf("SQLite", "PostgreSQL", "JSON file"), fields[0].options.map { it.label })
        assertEquals("One file.", fields[0].options[0].description)
        assertEquals("This decides the folder layout.", fields[0].description)
        assertTrue(fields[1].multiple); assertFalse(fields[0].multiple)
        assertEquals(Type.TEXT, fields[2].type); assertNull(fields[2].ownKey)
        val answer = content(fields, listOf(Draft(picks = listOf("SQLite")), Draft(listOf("Email", "Google"), "Phone", own = true), Draft()))
        assertEquals("User answered:\n1. Where should the data live?\n   SQLite\n2. Which sign-in methods?\n   Email, Google, Phone\n" +
            "3. Anything to avoid?\n   (skipped by the user, no answer)", AgentQuestionTool.result(fields, answer))
    }

    @Test fun limitsWithoutAFiniteValueAreIgnored() {
        val form = AcpElicitation.parse(json("""{"mode":"form","message":"m","requestedSchema":{"type":"object","properties":{
            "a":{"type":"number","minimum":1e309,"maximum":-1e400},"b":{"type":"integer","minimum":"NaN","maximum":"Infinity"},
            "c":{"type":"number","minimum":-2.5,"maximum":1e3}}}}"""))
        assertEquals(listOf(null, null, -2.5), form.fields.map { it.minimum })
        assertEquals(listOf(null, null, 1e3), form.fields.map { it.maximum })
    }

    @Test fun olderFlatCallsKeepWorking() {
        val flat = AgentQuestionTool.fields(json("""{"header":"H","question":"Go on?","options":["Now","Later"]}""")).single()
        assertEquals(listOf("Now", "Later"), flat.options.map { it.value })
        assertEquals("User answered: Later", AgentQuestionTool.result(listOf(flat), content(listOf(flat), listOf(Draft(listOf("Later"))))))
        assertEquals(listOf("Yes", "No"), AgentQuestionTool.fields(json("""{"question":"Go on?"}""")).single().options.map { it.value })
        assertTrue(runCatching { AgentQuestionTool.fields(json("""{"header":"H"}""")) }.isFailure)
        val long = "x".repeat(3_000)
        assertEquals("The whole question must reach the screen", long, AgentQuestionTool.fields(json("""{"question":"$long"}""")).single().title)
    }

    @Test fun skippingIsReportedPlainlyInsteadOfAsAnAnswer() {
        val fields = AgentQuestionTool.fields(json("""{"question":"Delete it?","options":["Yes","No"]}"""))
        val result = AgentQuestionTool.result(fields, JsonObject(emptyMap()))
        assertTrue(result, result.startsWith("The user skipped this question") && "not an approval" in result)
        assertFalse("User answered" in result)
    }

    @Test fun ownWordsReplaceOneChoiceAndJoinSeveral() {
        val one = AgentQuestionField("a", "Q", type = Type.CHOICE, options = listOf("x", "y").map(::AgentQuestionOption), ownKey = "a.own")
        var draft = one.pick(Draft(), "x")
        draft = one.toggleOwn(draft).copy(text = "mine")
        assertTrue(draft.picks.isEmpty())
        assertEquals("mine", content(listOf(one), listOf(draft))["a.own"]!!.jsonPrimitive.content)
        draft = one.pick(draft, "y")
        assertFalse(draft.own)
        assertEquals("An unused own answer stays out of the reply", setOf("a"), content(listOf(one), listOf(draft)).keys)
        assertEquals("mine", draft.text)
        val many = one.copy(multiple = true)
        draft = many.toggleOwn(many.pick(many.pick(Draft(text = "mine"), "y"), "x"))
        assertEquals(listOf("x", "y"), draft.picks)
        assertEquals(setOf("a", "a.own"), content(listOf(many), listOf(draft)).keys)
    }

    @Test fun limitsAreCheckedAndEmptyOptionalFieldsAreLeftOut() {
        val port = AgentQuestionField("p", "Port", type = Type.INTEGER, minimum = 1024.0, maximum = 65535.0, initial = JsonPrimitive(8090))
        assertEquals("8090", port.draft().text)
        for ((text, valid) in listOf("8090" to true, " 1024 " to true, "80" to false, "70000" to false, "8.5" to false, "x" to false, "" to true))
            assertEquals(text, valid, port.valid(Draft(text = text)))
        assertFalse(port.copy(required = true).valid(Draft()))
        assertEquals("""{"p":8090}""", content(listOf(port), listOf(port.draft())).toString())
        val ratio = AgentQuestionField("r", "Ratio", type = Type.NUMBER, maximum = 1.0)
        assertTrue(ratio.valid(Draft(text = "0,5"))); assertFalse(ratio.valid(Draft(text = "NaN"))); assertFalse(ratio.valid(Draft(text = "1.5")))
        assertEquals(0.5, content(listOf(ratio), listOf(Draft(text = "0,5")))["r"]!!.jsonPrimitive.double, 0.0)
        val picks = AgentQuestionField("m", "", type = Type.CHOICE, options = listOf("a", "b", "c").map(::AgentQuestionOption), multiple = true, minSize = 1, maxSize = 2)
        assertTrue(picks.valid(Draft())); assertTrue(picks.valid(Draft(listOf("a", "b")))); assertFalse(picks.valid(Draft(listOf("a", "b", "c"))))
        for ((format, good, bad) in listOf(Triple("email", "a@b.id", "a b"), Triple("uri", "https://a.id", "a.id"),
            Triple("date", "2026-12-28", "2026-13-01"), Triple("date-time", "2026-12-28T10:00:00Z", "2026-12-28"))) {
            val field = AgentQuestionField("f", "", format = format)
            assertTrue(format, field.valid(Draft(text = good))); assertFalse(format, field.valid(Draft(text = bad)))
        }
        val flag = AgentQuestionField("s", "", type = Type.SWITCH)
        assertTrue(content(listOf(flag), listOf(flag.draft())).isEmpty())
        assertEquals("false", content(listOf(flag), listOf(flag.copy(required = true).draft()))["s"].toString())
    }

    /** The shape the Claude adapter sends for its AskUserQuestion tool. */
    @Test fun choiceFollowedByItsOwnAnswerFieldBecomesOneQuestion() {
        val form = AcpElicitation.parse(json("""{"mode":"form","sessionId":"s","toolCallId":"t","message":"Please answer the following questions.",
          "requestedSchema":{"type":"object","properties":{
            "question_0":{"type":"string","title":"Storage","description":"Where should the data live?","oneOf":[
              {"const":"SQLite","title":"SQLite","description":"One file.","_meta":{"_claude/askUserQuestionOption":{"preview":"x"}}},{"const":"Postgres","title":"Postgres"}]},
            "question_0_custom":{"type":"string","title":"Other","description":"Type your own answer"},
            "question_1":{"type":"array","title":"Sign-in","description":"Which methods?","items":{"anyOf":[{"const":"Email","title":"Email"},{"const":"Google","title":"Google"}]}},
            "question_1_custom":{"type":"string","title":"Other"}}}}"""))
        assertEquals(listOf("question_0", "question_1"), form.fields.map { it.key })
        assertEquals("question_0_custom", form.fields[0].ownKey)
        assertEquals("One file.", form.fields[0].options[0].description)
        assertTrue(form.fields[1].multiple)
        val reply = content(form.fields, listOf(form.fields[0].toggleOwn(Draft()).copy(text = "MariaDB"), Draft(listOf("Google"))))
        assertEquals("""{"question_0_custom":"MariaDB","question_1":["Google"]}""", reply.toString())
        assertEquals("""{"action":"accept","content":{"question_0_custom":"MariaDB","question_1":["Google"]}}""",
            AcpElicitation.response(ExternalAgentQuestions.Reply.Accept(reply)).toString())
    }

    /** The shape the Codex adapter sends for request_user_input: the choice stays required beside a note. */
    @Test fun requiredChoiceKeepsItsPickWhenANoteIsAdded() {
        val form = AcpElicitation.parse(json("""{"mode":"form","sessionId":"s","message":"Codex needs your input to continue.",
          "requestedSchema":{"type":"object","required":["q","token"],"properties":{
            "q":{"type":"string","title":"Which database?","oneOf":[{"const":"SQLite","title":"SQLite"},{"const":"None of the above","title":"None of the above"}]},
            "q_note":{"type":"string","title":"Additional answer or note","_meta":{"codex":{"role":"user_note"}}},
            "token":{"type":"string","title":"Name","_meta":{"codex":{"isSecret":true}}}}}}"""))
        val (choice, secret) = form.fields
        assertEquals("q_note", choice.ownKey); assertTrue(secret.secret); assertFalse(choice.secret)
        assertFalse(choice.valid(choice.toggleOwn(Draft()).copy(text = "note")))
        val draft = choice.toggleOwn(choice.pick(Draft(), "None of the above")).copy(text = "Use a file")
        assertEquals("""{"q":"None of the above","q_note":"Use a file"}""", content(listOf(choice), listOf(draft)).toString())
        assertEquals("Tapping a required pick again keeps it", listOf("SQLite"), choice.pick(Draft(listOf("SQLite")), "SQLite").picks)
    }

    @Test fun plainSchemasFromMcpServersAreReadWithTheirDefaults() {
        val form = AcpElicitation.parse(json("""{"mode":"form","message":"Set up","requestedSchema":{"type":"object","required":["name"],"properties":{
            "name":{"type":"string","minLength":2,"maxLength":10},
            "level":{"type":"string","enum":["l","h"],"enumNames":["Low","High"],"default":"h"},
            "tags":{"type":"array","items":{"type":"string","enum":["a","b"]},"minItems":1,"default":["b","zz"]},
            "log":{"type":"boolean","default":true},
            "later":{"type":"object"}}}}"""))
        assertEquals(listOf("name", "level", "tags", "log"), form.fields.map { it.key })
        assertTrue(form.fields[0].required); assertEquals(2, form.fields[0].minSize)
        assertEquals("High", form.fields[1].options[1].label)
        assertEquals("""{"level":"h","tags":["b"],"log":true}""", content(form.fields, form.fields.map { it.draft() }).toString())
    }

    @Test fun formsThatCannotBeAnsweredHonestlyAreRefused() {
        fun refused(text: String) = runCatching { AcpElicitation.parse(json(text)) }.exceptionOrNull() is AcpInvalidParamsException
        assertTrue(refused("""{"mode":"url","message":"m","url":"https://a.id","elicitationId":"1"}"""))
        assertTrue(refused("""{"message":"m","requestedSchema":{"type":"object"}}"""))
        assertTrue(refused("""{"mode":"form","requestedSchema":{"type":"object"}}"""))
        assertTrue(refused("""{"mode":"form","message":"m"}"""))
        assertTrue(refused("""{"mode":"form","message":"m","requestedSchema":{"properties":{"a":{"type":"object"}},"required":["a"]}}"""))
        assertTrue(AcpElicitation.parse(json("""{"mode":"form","message":"Go on?","requestedSchema":{"type":"object"}}""")).fields.isEmpty())
    }

    @Test fun managerDeliversEveryAnswerToTheRunThatAsked() = runBlocking {
        val manager = QuestionManager()
        val fields = AgentQuestionTool.fields(json("""{"questions":[{"question":"A?","options":["x"]},{"question":"B?"}]}"""))
        val reply = async(start = CoroutineStart.UNDISPATCHED) { manager.askAll("", fields) }
        val pending = requireNotNull(manager.pending.value)
        assertSame(fields, pending.fields)
        val answer = buildJsonObject { put("1", "x") }
        assertTrue(manager.reply(pending.id, answer)); assertFalse(manager.reply(pending.id, answer))
        assertEquals(answer, reply.await())
        assertNull(manager.pending.value)
    }

    @Test fun externalQuestionsStayWithTheirAgentAndEndOnce() = runBlocking {
        val questions = ExternalAgentQuestions()
        val fields = listOf(AgentQuestionField("a", "A"))
        val first = async(start = CoroutineStart.UNDISPATCHED) { questions.ask("claude", "one", fields) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { questions.ask("codex", "two", fields) }
        assertEquals(listOf("claude", "codex"), questions.pending.value.map { it.agentId })
        val (one, two) = questions.pending.value.map { it.id }
        assertTrue(questions.reply(two, ExternalAgentQuestions.Reply.Decline)); assertFalse(questions.reply(two, ExternalAgentQuestions.Reply.Cancel))
        assertEquals(ExternalAgentQuestions.Reply.Decline, second.await())
        first.cancel(); first.join()
        assertTrue(questions.pending.value.isEmpty())
        assertFalse(questions.reply(one, ExternalAgentQuestions.Reply.Decline))
    }
}
