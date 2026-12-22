package com.baystudio.droide.core

import android.app.Application
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** No screen takes part here: nothing a pane does can stop a transfer except its Cancel button. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BrowserTransfersTest {
    private val transfers = BrowserTransfers()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun oneTransferRunsAndItsResultWaitsUntilItIsShown() {
        val bytes = CompletableDeferred<Unit>()
        transfers.start("tool.zip") { bytes.await() }
        transfers.start("other.zip") { error("Only one at a time") }
        assertTrue(transfers.active.value)
        bytes.complete(Unit); idle()
        assertFalse(transfers.active.value)
        val outcome = checkNotNull(transfers.outcome.value)
        assertEquals("tool.zip", outcome.fileName)
        assertNull(outcome.failure)
        transfers.consume(outcome)
        assertNull(transfers.outcome.value)
        transfers.start("broken.zip") { throw java.io.IOException("Download returned HTTP 404") }; idle()
        assertEquals("Download returned HTTP 404", transfers.outcome.value?.failure?.message)
    }

    @Test fun cancelAndCloseEndQuietlyAndRefuseNewWork() {
        transfers.start("tool.zip") { awaitCancellation() }
        transfers.cancel(); idle()
        assertFalse(transfers.active.value)
        assertNull(transfers.outcome.value)
        transfers.start("tool.zip") { awaitCancellation() }
        assertTrue(transfers.active.value)
        transfers.close(); idle()
        runBlocking { transfers.closeAndJoin() }
        transfers.start("late.zip") { }; idle()
        assertFalse(transfers.active.value)
        assertNull(transfers.outcome.value)
    }
}
