package com.baystudio.droide.core.storage

import com.baystudio.droide.core.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExternalStorageToolsTest {
    @get:Rule val admission: org.junit.rules.TestRule = ApplicationWorkAdmissionFixture()
    private val root = Files.createTempDirectory("external-storage-tools").toFile()
    private val project = File(root, "project").apply { mkdir() }
    private val device = File(root, "device").apply { mkdir() }
    private val snapshot = StorageAccessSnapshot(true, true, true, listOf(SharedStorageVolume(device.path, "Device", true, true)), 3)
    private val source = object : StorageAccessSource {
        override fun refresh() = snapshot
        override fun requireCurrent(snapshot: StorageAccessSnapshot) { check(snapshot == this@ExternalStorageToolsTest.snapshot) }
    }
    private val files = FileRepository(project)
    private val lsp = object : LspManager {
        override val diagnostics = MutableStateFlow<Map<String, List<LspDiagnostic>>>(emptyMap())
        override suspend fun diagnose(relPath: String) = "unused"
        override suspend fun lsp(op: String, path: String, line: Int, col: Int) = "unused"
    }
    private val bridge = ExternalIdeTools(files, null, lsp,
        PermissionEngine(listOf(PermRule("*", "*", PermEffect.ALLOW))), ApprovalManager(), {},
        storage = StorageOperationService(source, files))
    @After fun cleanup() { bridge.close(); PathSecurity.deleteTreeNoFollow(root) }

    @Test fun bridgeUsesSharedStorageServiceWithoutRelaxingLegacyWorkspacePaths() = runBlocking {
        val output = File(device, "result.txt")
        val result = bridge.call("droide_storage", buildJsonObject {
            put("operation", "write"); put("path", output.path); put("content", "from CLI")
        })
        assertEquals("from CLI", output.readText())
        assertTrue(result.contains("DROIDE_STORAGE_RESULT direct_shared_storage"))
        assertFalse(result.contains("source=editor_workspace"))
        assertTrue(runCatching { bridge.call("droide_read_file", buildJsonObject { put("path", output.path) }) }.isFailure)
        assertFalse(File(project, "result.txt").exists())
    }

    @Test fun catalogStatesMutationAndEnforcesBridgeRequestLimits() = runBlocking {
        val tool = bridge.definitions.map { it.jsonObject }.single { it["name"] == JsonPrimitive("droide_storage") }
        assertFalse(tool.getValue("annotations").jsonObject.getValue("readOnlyHint").jsonPrimitive.boolean)
        val fields = tool.getValue("inputSchema").jsonObject.getValue("properties").jsonObject
        assertEquals(255, fields.getValue("cursor").jsonObject.getValue("maxLength").jsonPrimitive.int)
        assertEquals(150, fields.getValue("limit").jsonObject.getValue("maximum").jsonPrimitive.int)
        assertTrue(runCatching { bridge.call("droide_storage", buildJsonObject {
            put("operation", "write"); put("path", File(device, "large").path); put("content", "x".repeat(1501))
        }) }.isFailure)
        assertTrue(device.listFiles()!!.isEmpty())
    }

    @Test fun closingBridgePreventsFurtherStorageOperations() = runBlocking {
        bridge.close()
        assertTrue(runCatching { bridge.call("droide_storage", buildJsonObject { put("operation", "status") }) }.isFailure)
    }

    @Test fun importIdentifiesCanonicalProjectAndBecomesVisibleAtTheNextMirrorRefresh() = runBlocking {
        val mirrorRoot = File(root, "cli-copy")
        val mirror = LocalAgentWorkspaceMirror(project, mirrorRoot)
        mirror.refresh()
        val source = File(device, "asset.txt").apply { writeText("shared asset") }
        val result = bridge.call("droide_storage", buildJsonObject {
            put("operation", "import"); put("path", source.path); put("destination", "asset.txt")
        })
        assertTrue(result.contains("source=editor_workspace"))
        assertTrue(result.contains("CLI working copy may differ"))
        assertEquals("shared asset", File(project, "asset.txt").readText())
        assertFalse(File(mirrorRoot, "asset.txt").exists())
        mirror.refresh()
        assertEquals("shared asset", File(mirrorRoot, "asset.txt").readText())
    }

    @Test fun acpStorageUsesTheCurrentTurnEvenWithoutABrowser() = runBlocking {
        val session = AcpBrowserSession(coroutineContext.job)
        val binding = ExternalIdeToolRegistry.bind("storage-acp-test", project, bridge)
        val connection = ExternalIdeToolRegistry.forAcp(binding, session)
        try {
            assertNotEquals(binding.token, connection.token)
            val file = File(device, "shared.txt")
            val write = buildJsonObject { put("operation", "write"); put("path", file.path); put("content", "from ACP") }
            val read = buildJsonObject { put("operation", "read"); put("path", file.path) }
            suspend fun invoke(args: JsonObject) = ExternalIdeToolRegistry.call(binding.workspaceId, connection.token, "droide_storage", args)
            assertTrue(runCatching { invoke(write) }.isFailure)
            session.begin("first", WorkspaceAgentMode.PLAN)
            assertTrue(runCatching { invoke(write) }.isFailure); assertFalse(file.exists())
            session.begin("first", WorkspaceAgentMode.EDIT)
            assertTrue(invoke(write).contains("created"))
            session.begin("second", WorkspaceAgentMode.PLAN)
            assertTrue(invoke(read).contains("from ACP"))
            val next = File(device, "another")
            assertTrue(runCatching { invoke(JsonObject(write + ("path" to JsonPrimitive(next.path)))) }.isFailure)
            assertFalse(next.exists())
            session.end()
            assertTrue(runCatching { invoke(read) }.isFailure)
            assertTrue(bridge.call("droide_storage", read).contains("from ACP"))
        } finally { session.close(); ExternalIdeToolRegistry.unbind(binding) }
    }

    @Test fun acpApprovalExpiresWhenSessionOrModeChangesAndStopCancelsAPendingRequest() = runBlocking {
        withTimeout(8000) {
            val approvals = ApprovalManager()
            val provider = ExternalIdeTools(files, null, lsp, PermissionEngine(listOf(PermRule("read", "*", PermEffect.ASK))),
                approvals, {}, storage = StorageOperationService(source, files))
            val session = AcpBrowserSession(coroutineContext.job)
            val binding = ExternalIdeToolRegistry.bind("storage-approval-test", project, provider)
            val connection = ExternalIdeToolRegistry.forAcp(binding, session)
            val status = buildJsonObject { put("operation", "status") }
            suspend fun read() = ExternalIdeToolRegistry.call(binding.workspaceId, connection.token, "droide_storage", status)
            suspend fun approveFirstRead() = coroutineScope {
                val call = async { read() }
                val prompt = approvals.pending.filterNotNull().first()
                approvals.resolve(prompt.id, ApprovalResolution.ALLOW_SESSION)
                assertTrue(call.await().contains("granted"))
            }
            try {
                session.begin("one", WorkspaceAgentMode.EDIT)
                approveFirstRead()
                session.end()
                session.begin("one", WorkspaceAgentMode.EDIT)
                assertTrue(read().contains("granted"))
                session.begin("two", WorkspaceAgentMode.EDIT)
                approveFirstRead()
                session.begin("two", WorkspaceAgentMode.PLAN)
                val waiting = async { runCatching { read() } }
                approvals.pending.filterNotNull().first()
                session.end()
                assertTrue(waiting.await().isFailure)
                assertNull(approvals.pending.value)
                session.begin("two", WorkspaceAgentMode.PLAN)
                approveFirstRead()
            } finally { session.close(); ExternalIdeToolRegistry.unbind(binding) }
        }
    }
}
