package com.baystudio.droide.ui

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.FileRepository
import com.baystudio.droide.core.PathSecurity
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DeletedFoldersDialogTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var root: File
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    @Before fun setUp() { root = Files.createTempDirectory("dfd").toFile() }
    @After fun tearDown() { scope.cancel(); PathSecurity.deleteTreeNoFollow(root) }

    private fun kept() = root.resolve(".droide").walkTopDown().filter { it.isFile }.sumOf { it.length() }
    private fun await(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun storageIsFreedOnlyAfterASecondConfirmation() {
        val files = FileRepository(root)
        for ((name, size) in listOf("node_modules" to 3, "build" to 2)) {
            root.resolve(name).apply { mkdirs(); resolve("big.bin").writeBytes(ByteArray(size * 1_048_576)) }
            runBlocking { files.delete(name) }
        }
        compose.setContent { DroideTheme { DeletedFoldersDialog(files.deletedFolders, scope) {} } }
        await("Folders: 2, using 5 MiB.")

        compose.onNodeWithText("Delete all").performClick()
        compose.onNodeWithText("Delete permanently?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(kept() > 5_000_000)

        compose.onAllNodesWithText("Delete")[0].performClick()
        compose.onNodeWithText("Delete permanently").performClick()
        await("Permanently deleted folders (1) totaled 2 MiB.")
        await("Folders: 1, using 3 MiB.")
        assertTrue(kept() in 3_000_000..3_300_000)
    }

    @Test fun anUnverifiedFolderNeedsItsOwnWarningAndDoesNotBlockTheOthers() {
        val files = FileRepository(root)
        for (name in listOf("a", "b", "c")) {
            root.resolve(name).apply { mkdirs(); resolve("big.bin").writeBytes(ByteArray(1_048_576)) }
            runBlocking { files.delete(name) }
        }
        val damaged = runBlocking { files.deletedFolders.list() }.first { it.source == "b" }
        root.resolve(damaged.path + "/prepared.json").writeText("{")
        compose.setContent { DroideTheme { DeletedFoldersDialog(files.deletedFolders, scope) {} } }
        await("Folders: 3, using 3 MiB.")

        compose.onNodeWithText("Delete all").performClick()
        compose.onNodeWithText("2 verified folders").assertExists()
        compose.onNodeWithText("Delete permanently").performClick()
        await("Permanently deleted folders (2) totaled 2 MiB.")
        await("Folders: 1, using 1 MiB.")

        compose.onNodeWithText("Unverified folder").assertExists()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Droide cannot confirm where this folder came from.", substring = true).assertExists()
        compose.onNodeWithText("Delete permanently").performClick()
        await("Permanently deleted folders (1) totaled 1 MiB.")
        assertTrue(kept() < 100_000)
    }
}
