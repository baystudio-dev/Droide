package com.baystudio.droide.core.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.baystudio.droide.core.AgentMode
import com.baystudio.droide.core.FileRepository
import com.baystudio.droide.core.PathSecurity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedStorageTransferDeviceTest {
    private val owned = mutableListOf<File>()
    private lateinit var download: File
    private lateinit var project: File
    private lateinit var service: StorageOperationService

    @Before fun openEnabledVolume() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val access = StorageAccessController.get(context)
        val primary = access.refresh().volumes.singleOrNull { it.primary && it.writable }
        assumeTrue("Enable shared storage and Android file access on the test device", primary != null)
        val downloads = File(requireNotNull(primary).path, "Download")
        assumeTrue("Downloads must be mounted", downloads.isDirectory)
        fun fixture(parent: File) = Files.createTempDirectory(parent.toPath(), "droide-storage-test-").toFile().also(owned::add)
        download = fixture(downloads)
        project = fixture(context.cacheDir)
        service = StorageOperationService(access, FileRepository(project))
    }

    @After fun cleanFixtures() { owned.forEach { PathSecurity.deleteTreeNoFollow(it) } }

    private fun call(operation: String, path: String, vararg fields: Pair<String, String>,
                     current: () -> Unit = {}): JsonObject = runBlocking {
        val args = buildJsonObject {
            put("operation", operation); put("path", path)
            fields.forEach { (key, value) -> put(key, value) }
        }
        Json.parseToJsonElement(service.execute(args, AgentMode.BUILD, current, { _, _, _ -> })).jsonObject
            .getValue("result").jsonObject
    }

    @Test fun publicDownloadsSupportsExactTransfersMoveAndRecoverableDelete() {
        val payload = ByteArray(200_003) { (it % 251).toByte() }
        File(project, "source.bin").writeBytes(payload)
        val target = File(download, "exported file.bin")
        call("export", "source.bin", "destination" to target.path)
        assertArrayEquals(payload, target.readBytes())
        assertTrue(runCatching { call("write", target.path, "content" to "collision") }.isFailure)
        assertArrayEquals(payload, target.readBytes())

        val version = call("stat", target.path).getValue("version").jsonPrimitive.content
        val moved = File(download, "moved.bin")
        assertTrue(call("move", target.path, "destination" to moved.path, "version" to version).getValue("moved").jsonPrimitive.boolean)
        assertFalse(target.exists())
        assertArrayEquals(payload, moved.readBytes())
        val removed = call("delete", moved.path, "version" to version)
        assertFalse(moved.exists())
        assertArrayEquals(payload, File(removed.getValue("retained_path").jsonPrimitive.content).readBytes())
    }

    @Test fun interruptedExportPreservesSourceAndProvidesRecovery() {
        val payload = ByteArray(200_003) { (it % 251).toByte() }
        val source = File(project, "source.bin").apply { writeBytes(payload) }
        val target = File(download, "unfinished.bin")
        val stopped = runCatching {
            call("export", "source.bin", "destination" to target.path) {
                if (target.length() >= 65_536 || download.listFiles().orEmpty().any {
                        it.name.startsWith(".droide-transfer-") && it.length() >= 65_536
                    }) throw CancellationException("Test interruption after the first chunk")
            }
        }
        assertTrue(stopped.exceptionOrNull() is CancellationException)
        assertArrayEquals(payload, source.readBytes())
        val recovery = download.listFiles().orEmpty().single { it.name.startsWith(".droide-transfer-") }
        if (target.exists()) {
            val receipt = Json.parseToJsonElement(recovery.readText()).jsonObject
            assertEquals(target.name, receipt.getValue("destination").jsonPrimitive.content)
            assertEquals(payload.size.toLong(), receipt.getValue("expected_bytes").jsonPrimitive.long)
            val partial = target.readBytes()
            assertArrayEquals(payload.copyOf(partial.size), partial)
            assertTrue(runCatching { call("export", "source.bin", "destination" to target.path) }.isFailure)
            assertArrayEquals(partial, target.readBytes())
        } else {
            val partial = recovery.readBytes()
            assertTrue(partial.size in 1 until payload.size)
            assertArrayEquals(payload.copyOf(partial.size), partial)
        }
    }
}
