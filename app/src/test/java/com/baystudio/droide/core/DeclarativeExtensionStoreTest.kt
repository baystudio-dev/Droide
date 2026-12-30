package com.baystudio.droide.core

import android.app.Application
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeclarativeExtensionStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val store get() = DeclarativeExtensionStore(RuntimeEnvironment.getApplication())
    private val snippet = "{\"Print\":{\"prefix\":\"p\",\"body\":\"print($1)\"}}".toByteArray()

    @Test fun aNormalResourceIsUnpackedCompletely() {
        // Larger than one copy step, so the loop has to continue.
        val large = snippet + ByteArray(200_000) { ' '.code.toByte() }
        val record = store.install(vsix(large))
        assertTrue(large.contentEquals(File(store.installRoot(record), "snippets/a.json").readBytes()))
    }

    @Test fun aResourceLargerThanItDeclaresStopsBeforeItFillsTheStorage() {
        val file = vsix(ByteArray(8 * 1024 * 1024))
        declareSize(file, 1_000)
        val failure = runCatching { store.install(file) }.exceptionOrNull()
        assertEquals("VSIX resource is larger than it declares: snippets/a.json", failure?.message)
        val left = File(RuntimeEnvironment.getApplication().filesDir, "declarative-extensions").walkTopDown().filter(File::isFile).toList()
        assertTrue("Nothing may stay behind: $left", left.isEmpty())
    }

    private fun vsix(resource: ByteArray): File = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("extension/package.json"))
            zip.write("""{"name":"demo","publisher":"test","version":"1.0.0","contributes":{"snippets":[{"language":"kotlin","path":"./snippets/a.json"}]}}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("extension/snippets/a.json")); zip.write(resource); zip.closeEntry()
        }
    }

    /** Changes the uncompressed size of the last entry in the central directory. */
    private fun declareSize(file: File, size: Int) {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val header = (bytes.size - 46 downTo 0).first { buffer.getInt(it) == 0x02014b50 }
        buffer.putInt(header + 24, size)
        file.writeBytes(bytes)
    }
}
