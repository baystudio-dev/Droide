package com.baystudio.droide.ui

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.baystudio.droide.core.DroideProject
import com.baystudio.droide.core.ProjectManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Projects sheet: open project on top, recent projects as tiles, groups on demand, actions at the bottom. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProjectDrawerLayoutTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()
    private val manager by lazy { ProjectManager(temp.newFolder("projects-owner")) }
    private val switched = mutableListOf<String>()
    private var picks = 0

    private fun mount(): Pair<DroideProject, DroideProject> {
        val projects = runBlocking {
            manager.init()
            val alpha = manager.add("Alpha")
            val beta = manager.add("Beta")
            manager.restoreToRecent(alpha.id)
            alpha to beta
        }
        compose.setContent {
            DroideTheme { ProjectDrawer(manager, onPickSaf = { picks++ }, onSwitch = { switched += it }) }
        }
        return projects
    }

    @Test fun openProjectLeadsAndRecentTilesSwitchProjects() {
        val (alpha, _) = mount()
        compose.onNodeWithText("Open now").assertIsDisplayed()
        compose.onNodeWithText("Default").assertIsDisplayed()
        compose.onNodeWithText("Recent projects").assertIsDisplayed()
        // Projects made in Droide name their storage instead of an internal app path.
        assertTrue(compose.onAllNodesWithText("Droide storage").fetchSemanticsNodes().size >= 2)
        compose.onNodeWithText("Alpha").assertIsDisplayed().performClick()
        assertEquals(listOf(alpha.id), switched)
    }

    @Test fun otherProjectsStayFoldedUntilAsked() {
        val (_, beta) = mount()
        compose.onNodeWithText("Beta").assertDoesNotExist()
        compose.onNodeWithText("Other projects").performClick()
        compose.onNodeWithText("Beta").assertIsDisplayed().performClick()
        assertEquals(listOf(beta.id), switched)
    }

    @Test fun bottomBarKeepsCreateCloneAndOpenFolderReachable() {
        mount()
        compose.onNodeWithText("New Project").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Clone Git").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("Open folder").assertIsDisplayed().performClick()
        assertEquals(1, picks)
    }

    @Test fun deviceFolderLabelsReadThePickedFolderNotTheAppCopy() {
        assertEquals("Documents/web",
            deviceFolderLabel("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2Fweb"))
        assertEquals("1234-ABCD/Music",
            deviceFolderLabel("content://com.android.externalstorage.documents/tree/1234-ABCD%3AMusic"))
        assertEquals("/", deviceFolderLabel("content://com.android.externalstorage.documents/tree/primary%3A"))
        assertEquals("Download/site",
            deviceFolderLabel("content://com.android.providers.downloads.documents/tree/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2Fsite"))
        assertEquals("My Projects/a+b",
            deviceFolderLabel("content://com.android.externalstorage.documents/tree/primary%3AMy%20Projects%2Fa%2Bb"))
        assertNull(deviceFolderLabel("content://com.android.providers.downloads.documents/tree/downloads"))
        assertNull(deviceFolderLabel("content://com.android.externalstorage.documents/document/primary%3Ax"))
    }
}
