package com.hycnyl.ehbinder

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hycnyl.ehbinder.archive.SafLibrary
import com.hycnyl.ehbinder.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShareFlowTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun awaitText(text: String): SemanticsNodeInteraction {
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText(text,substring=true).fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithText(text,substring=true)
    }

    @Test fun runningShareRequiresOneConfirmationThenArchivesThroughService() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ScenarioApp
        val tree = runBlocking { app.settings.flow.first().tree }
        check(Uri.parse(tree).lastPathSegment == "primary:AaBinderTest")
        val share = {
            Intent(app,MainActivity::class.java).apply {
                action=Intent.ACTION_SEND
                type="text/plain"
                putExtra(Intent.EXTRA_TEXT,"Shared fixture\nhttps://e-hentai.org/g/23001/9876543210/")
            }
        }
        ActivityScenario.launch<MainActivity>(share()).use { activity ->
            awaitText("Confirm download").assertExists()
            activity.recreate()
            val button=awaitText("Confirm download")
            assertEquals(0,app.submissions.get())
            assertEquals(0,app.downloads.get())
            assertTrue(runBlocking { app.store.dao.all().isEmpty() })
            button.performScrollTo().assertTextContains("1,200 GP",substring=true).performClick()
            val row = runBlocking {
                withTimeout(45000) {
                    app.store.dao.observe().first { tasks -> tasks.any { it.work == Work.DONE || it.needsAttention } }.single()
                }
            }
            assertEquals("Failure: ${row.problem}", Work.DONE,row.work)
            assertEquals(Transfer.REMOVED,row.transfer)
            assertEquals(1,app.submissions.get())
            assertEquals(1,app.downloads.get())
            assertFalse(app.coordinator.source(row.id).exists())
            assertTrue(SafLibrary(app.contentResolver,tree).read(checkNotNull(row.output)).use { it.read() == 0x50 })
            awaitText("Open CBZ").assertExists()
            activity.onActivity { it.startActivity(share()) }
            awaitText("View existing edition").performScrollTo().performClick()
            awaitText("Open CBZ").assertExists()
            assertEquals(1,runBlocking { app.store.dao.all().size })
            assertEquals(1,app.submissions.get())
            assertEquals(1,app.downloads.get())
        }
    }
}
