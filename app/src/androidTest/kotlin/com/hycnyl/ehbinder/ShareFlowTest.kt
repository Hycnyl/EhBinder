package com.hycnyl.ehbinder

import android.content.Intent
import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import java.util.Locale
import com.hycnyl.ehbinder.site.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import android.net.Uri
import android.graphics.Bitmap
import java.io.File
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

    private fun capture(name: String) {
        compose.waitForIdle()
        val test = InstrumentationRegistry.getInstrumentation()
        val shot = checkNotNull(test.uiAutomation.takeScreenshot())
        File(test.targetContext.cacheDir,"$name.png").outputStream().use {
            check(shot.compress(Bitmap.CompressFormat.PNG,100,it))
        }
        shot.recycle()
    }

    @Test fun chineseDarkSheetAndLargeTextPreservePricesAndSelection() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ScenarioApp
        val initial = runBlocking { app.settings.flow.first() }
        val submitted = app.submissions.get()
        val ref = GalleryRef(Site.E,23002,"9876543210")
        val (options,funds) = runBlocking { app.site.quotes(ref) }
        val scale = mutableFloatStateOf(1f)
        try {
            runBlocking { app.settings.change { copy(theme="dark",dynamic=false) } }
            ActivityScenario.launch<MainActivity>(Intent(app,MainActivity::class.java)).use { activity ->
                activity.onActivity { a ->
                    val model = ViewModelProvider(a)[BinderModel::class.java]
                    val zh = Configuration(a.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
                    a.setContent {
                        val density = Density(LocalDensity.current.density,scale.floatValue)
                        CompositionLocalProvider(LocalConfiguration provides zh, LocalDensity provides density) {
                            MainScreen(model)
                        }
                    }
                }
                awaitText("图片配额").assertExists()
                awaitText("746").assertExists()
                capture("account-zh")
                activity.onActivity { a ->
                    val model = ViewModelProvider(a)[BinderModel::class.java]
                    model.edit = ref.url
                    model.preview = Preview(ref,app.site.account(),options,
                        buildJsonObject { put("title","画廊示例") }, funds)
                }
                awaitText("确认下载").assertTextContains("1,200 GP",substring=true)
                val remote = compose.onNodeWithTag("option-hath-1280")
                val other = compose.onNodeWithTag("option-hath-org")
                assertEquals(remote.fetchSemanticsNode().positionInRoot.y,other.fetchSemanticsNode().positionInRoot.y,1f)
                capture("archive-options-zh")
                compose.runOnIdle { scale.floatValue = 1.75f }
                val original = compose.onNodeWithTag("option-org").assertIsSelected()
                val resampled = compose.onNodeWithTag("option-res")
                assertTrue(resampled.fetchSemanticsNode().positionInRoot.y > original.fetchSemanticsNode().positionInRoot.y)
                original.performScrollTo().assertTextContains("1,200 GP",substring=true)
                capture("large-text")
                resampled.performScrollTo().performClick()
                awaitText("确认下载").assertTextContains("免费",substring=true)
                assertEquals(submitted,app.submissions.get())
            }
        } finally {
            runBlocking { app.settings.change { initial } }
        }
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
            awaitText("Confirm download")
            val original = compose.onNodeWithTag("option-org").assertIsSelected()
            val resampled = compose.onNodeWithTag("option-res").assertIsNotSelected()
            val left = original.fetchSemanticsNode().positionInRoot
            val right = resampled.fetchSemanticsNode().positionInRoot
            assertEquals(left.y,right.y,1f)
            assertTrue(right.x > left.x)
            capture("archive-options")
            resampled.performScrollTo().performClick()
            awaitText("Confirm download").assertTextContains("Free",substring = true)
            compose.onNodeWithTag("option-hath-1280").performScrollTo().performClick()
            awaitText("Confirm H@H dispatch").assertExists()
            original.performScrollTo().performClick()
            val button = awaitText("Confirm download")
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
            awaitText("Image quota").assertExists()
            awaitText("10,500").assertExists()
            awaitText("89").assertExists()
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Added to the queue").fetchSemanticsNodes().isEmpty()
            }
            capture("account")
            activity.onActivity { it.startActivity(share()) }
            awaitText("View existing edition").performScrollTo().performClick()
            awaitText("Open CBZ").assertExists()
            assertEquals(1,runBlocking { app.store.dao.all().size })
            assertEquals(1,app.submissions.get())
            assertEquals(1,app.downloads.get())
        }
    }
}
