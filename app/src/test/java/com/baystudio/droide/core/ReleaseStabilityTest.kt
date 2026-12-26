package com.baystudio.droide.core

import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Regression coverage for the 1.03.19 release. Only temporary projects are used. */
class ReleaseStabilityTest {
    private fun inProject(block: suspend (File) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("droide-audit-19-").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }

    @Test fun listingKeepsFilesThatDoNotBelongToAConfirmedOperation() = inProject { root ->
        val cleanup = FileRepository(root).deletedFolders
        val unowned = root.resolve(".droide/local-delete-leaving/manual-notes/keep.txt")
        unowned.parentFile!!.mkdirs()
        unowned.writeText("keep me")
        cleanup.list()
        assertTrue("Listing removed an unrelated file inside the staging directory", unowned.isFile)
    }

    @Test fun staleSelectionMustNotDeleteAReplacementInRecovery() = inProject { root ->
        val files = FileRepository(root)
        root.resolve("old").mkdirs()
        root.resolve("old/data").writeText("old bytes")
        files.delete("old")
        val selection = files.deletedFolders.list().single()
        val path = root.resolve(LocalDirectoryDeleteCustody.HOME + "/" + selection.id + "/original")
        Files.move(path.toPath(), root.resolve("restored").toPath())
        path.mkdir()
        path.resolve("replacement").writeText("new bytes")
        assertEquals(LocalDirectoryDeleteCustody.State.RECOVERY_REQUIRED,
            LocalDirectoryDeleteCustody(root).inspect(selection.id).state)
        assertEquals(1, files.deletedFolders.delete(listOf(selection)).kept)
        assertTrue("A stale ID removed a different directory", path.resolve("replacement").isFile)
    }

    @Test fun confirmedOrdinaryCleanupKeepsTheNewProjectDirectory() = inProject { root ->
        val files = FileRepository(root)
        root.resolve("old").mkdirs()
        root.resolve("old/x").writeText("first")
        files.delete("old")
        val item = files.deletedFolders.list().single()
        root.resolve("old").mkdirs()
        root.resolve("old/x").writeText("second")
        assertEquals(1, files.deletedFolders.delete(listOf(item)).folders)
        assertEquals("second", root.resolve("old/x").readText())
    }

    @Test fun unrelatedStagingCollisionPreservesBothTrees() = inProject { root ->
        val files = FileRepository(root)
        root.resolve("old").mkdirs()
        root.resolve("old/data").writeText("first")
        files.delete("old")
        val selected = files.deletedFolders.list().single()
        val foreign = root.resolve(LocalDirectoryDeleteCustody.LEAVING + "/" + selected.id + "/original")
        foreign.mkdirs()
        foreign.resolve("keep").writeText("second")
        assertTrue(files.deletedFolders.list().single { it.leaving }.token == null)
        assertEquals(1, files.deletedFolders.delete(listOf(selected)).kept)
        assertEquals("first", root.resolve(selected.path + "/original/data").readText())
        assertEquals("second", foreign.resolve("keep").readText())
    }

    @Test fun invalidReceiptAndExtraSlotsCannotBeDeleted() = inProject { root ->
        val files = FileRepository(root)
        root.resolve("old").mkdirs()
        files.delete("old")
        val selected = files.deletedFolders.list().single()
        val wrong = selected.copy(token = selected.token!!.copy(preparedSha256 = "0".repeat(64)))
        assertEquals(1, files.deletedFolders.delete(listOf(wrong)).kept)
        val other = root.resolve(selected.path + "/note.txt").apply { writeText("unrelated") }
        assertEquals(1, files.deletedFolders.delete(listOf(selected)).kept)
        assertEquals("unrelated", other.readText())
    }

    @Test fun shellWithSeparateOptionAndSpacesInPath() = inProject { root ->
        root.resolve("demo file.sh").writeText("#!/usr/bin/env -S bash -l -o pipefail\necho ok\n")
        val run = DroideCli.handle(listOf("run", "demo file.sh"), root) as DroideCli.Result.Run
        assertEquals(listOf("bash", "-l", "-o", "pipefail", "demo file.sh"), run.plan.steps.single())
    }

    @Test fun envShellOptionKeepsItsOperand() = inProject { root ->
        root.resolve("demo.sh").writeText("#!/usr/bin/env -S bash -euo pipefail\necho ok\n")
        val run = DroideCli.handle(listOf("run", "demo.sh"), root) as DroideCli.Result.Run
        assertEquals(listOf("bash", "-euo", "pipefail", "demo.sh"), run.plan.steps.single())
    }

    @Test fun simpleBashFlagStillWorks() = inProject { root ->
        root.resolve("a.sh").writeText("#!/bin/bash -eu\necho ok\n")
        val run = DroideCli.handle(listOf("run", "a.sh"), root) as DroideCli.Result.Run
        assertEquals(listOf("bash", "-eu", "a.sh"), run.plan.steps.single())
    }

    @Test fun alternatingWindowsAndModelLineBreaksMustNotMixOnEdit() {
        val source = "red\r\ngreen\r\n"
        val (search, replacement) = AgentTextMatches.withLineBreaksOf(source, "red\r\ngreen", "blue\nyellow")
        assertEquals("blue\r\nyellow\r\n", source.replaceFirst(search, replacement))
    }

    @Test fun lfSearchMatchesWhenTheReplacementIsAlreadyWindowsText() {
        val source = "red\r\ngreen\r\n"
        val (search, replacement) = AgentTextMatches.withLineBreaksOf(source, "red\ngreen", "blue\r\nyellow")
        assertEquals("blue\r\nyellow\r\n", source.replaceFirst(search, replacement))
    }

    @Test fun twoLFInputsAgainstWindowsTextRemainSupported() {
        val source = "red\r\ngreen\r\n"
        val (search, replacement) = AgentTextMatches.withLineBreaksOf(source, "red\ngreen", "blue\nyellow")
        assertEquals("blue\r\nyellow\r\n", source.replaceFirst(search, replacement))
    }

    @Test fun secondLinkInAdjacentTableCellsIsSelectable() {
        val text = "|https://a.example|https://b.example|"
        assertEquals("https://b.example", TerminalLinks.findAt(text, text.indexOf("b.example")))
    }

    private fun matches(pattern: String, path: String): Boolean {
        val limits = WorkspaceSearchLimits()
        return WorkspaceGlobMatcher(pattern).matches(path, WorkspaceSearchBudget(limits, EmptyCoroutineContext,
            WorkspaceRequestDeadline(limits.durationNanos, System::nanoTime)))
    }
    @Test fun literalNextRouteAndExtensionClassCanBeCombined() {
        assertTrue(matches("app/[slug]/*.[jt]s", "app/[slug]/demo.js"))
    }
    @Test fun braceExpansionWorks() {
        assertTrue(matches("./src/*.{ts,tsx}", "src/test.tsx"))
        assertFalse(matches("./src/*.{ts,tsx}", "src/test.js"))
    }

    @Test fun withoutAnAttachmentBridgeLongApplicationSourceRetainsTheTail() = inProject { root ->
        val file = root.resolve("large.php")
        file.writeText("a".repeat(16_000) + "END_OF_FILE")
        val ref = ChatMediaRef("m-123", file.name, file.name, "application/octet-stream", file.length(), 1, Long.MAX_VALUE)
        val blocks = AcpChatMedia.prompt("read", emptyList(), listOf(ref to file), root, AcpPromptCapabilities(true, true))
        assertTrue(blocks.any { block ->
            val resource = block.jsonObject["resource"]?.jsonObject ?: return@any false
            resource["text"]?.jsonPrimitive?.content?.contains("END_OF_FILE") == true ||
                resource["blob"]?.let { Base64.getDecoder().decode(it.jsonPrimitive.content).contentEquals(file.readBytes()) } == true
        })
    }

    private fun parseCalls(root: File, vararg events: String): Map<String, String> {
        val store = OwnedResponseContentStore(root.toPath(), OwnedResponseContentStore.HeadroomAdmission({1L shl 40}, 8192), 1024)
        fun session(id: String) = store.authorize(OwnedResponseContentStore.Owner("s", "r", id))
        val target = ProviderReplayTarget("p", "m", ProviderReplayTarget.Protocol.OPENAI_CHAT, "https://provider.invalid")
        return OwnedChatStreamAccumulator(session("response"), ::session, target).use { acc ->
            fun emit(calls: String) = acc.accept("""{"choices":[{"index":0,"delta":{"tool_calls":[$calls]}}]}""")
            events.forEach { emit(it) }
            acc.accept("""{"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}""")
            acc.accept("[DONE]")
            val result = acc.finishAtTransportEnd(OwnedChatStreamAccumulator.TransportEnd.DONE_MARKER)
            result.calls.associate { call ->
                call.id to session(call.id).openPages(call.arguments.handle).use { pages ->
                    buildString { while (true) append(pages.readPage() ?: break) }
                }
            }
        }
    }
    @Test fun damagedStringDoesNotStopAnotherValidCall() = inProject { root ->
        val result = parseCalls(root, """{"index":0,"id":"ok","function":{"name":"read_file","arguments":"{\"path\":\"a\"}"}},{"index":1,"id":"no","function":{"name":"read_file","arguments":"{\"path\":\"b\""}}""")
        assertEquals("""{"path":"a"}""", result["ok"])
        assertTrue("INVALID_JSON" in result.getValue("no"))
    }
    @Test fun invalidArgumentTypeMustNotAbortAnotherValidCall() = inProject { root ->
        val result = parseCalls(root, """{"index":0,"id":"ok","function":{"name":"read_file","arguments":"{\"path\":\"a\"}"}},{"index":1,"id":"no","function":{"name":"read_file","arguments":{"path":"b"}}}""")
        assertEquals("""{"path":"a"}""", result["ok"])
        assertTrue("INVALID_JSON" in result.getValue("no"))
    }
    @Test fun parallelDeltaWithAnIdUsesTheRightCall() = inProject { root ->
        val result = parseCalls(root, """{"id":"a","function":{"name":"read_file","arguments":""}},{"id":"b","function":{"name":"read_file","arguments":"{}"}}""",
            """{"id":"a","function":{"arguments":"{\"path\":\"first\"}"}}""")
        assertEquals("""{"path":"first"}""", result["a"])
        assertEquals("{}", result["b"])
    }
    @Test fun callsStreamedOneAfterAnotherKeepTheirUnlabelledFragments() = inProject { root ->
        for (blank in listOf("", "\"index\":null,\"id\":null,", "\"id\":\"\",")) {
            fun part(text: String) = "{" + blank + "\"function\":{\"arguments\":" + JsonPrimitive(text) + "}}"
            val result = parseCalls(root.resolve("case-" + blank.length).apply { mkdirs() },
                """{"id":"a","function":{"name":"list_files","arguments":""}}""",
                """{"id":"b","function":{"name":"read_file","arguments":""}}""", part("{\"path\":"), part("\"first\"}"),
                """{"id":"c","function":{"name":"read_file"}}""", part("{\"path\":\"second\"}"), part(""))
            assertEquals(mapOf("a" to "{}", "b" to """{"path":"first"}""", "c" to """{"path":"second"}"""), result)
        }
    }
    @Test fun anUnlabelledFragmentBelongsToTheOnlyCallThatStillWaits() = inProject { root ->
        val result = parseCalls(root, """{"id":"a","function":{"name":"read_file","arguments":"{\"path\":\"}\"}"}},{"id":"b","function":{"name":"read_file","arguments":"{\"path\":"}}""",
            """{"function":{"arguments":"\"second\"}"}}""", """{"function":{"arguments":""}}""")
        assertEquals("""{"path":"}"}""", result["a"])
        assertEquals("""{"path":"second"}""", result["b"])
    }
    @Test fun ambiguousParallelDeltaMustNotBecomeALastCallArgument() = inProject { root ->
        val result = runCatching {
            parseCalls(root, """{"id":"a","function":{"name":"read_file","arguments":""}},{"id":"b","function":{"name":"read_file","arguments":""}}""",
                """{"function":{"arguments":"{\"path\":\"unspecified\"}"}}""")
        }
        assertEquals("Ambiguous tool delta without an index or call ID", result.exceptionOrNull()?.message)
    }
}
