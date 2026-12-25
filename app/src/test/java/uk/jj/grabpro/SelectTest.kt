package uk.jj.grabpro

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Long press to choose several downloads or files, Select all, and Delete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class SelectTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext<Application>()
    private var shown: ActivityScenario<ComponentActivity>? = null
    private val said = mutableListOf<String>()

    @Before fun setUp() {
        Prefs.init(ctx); AppLock.init(ctx); DownloadStore.init(ctx); Downloads.init(ctx); Shelves.init(ctx)
        Prefs.vpnWarn.value = false
        Prefs.tipsSeen = setOf(Tips.HOME, Tips.SHEET, Tips.DOWNLOADS, Tips.FILES)
        DownloadStore.remove(DownloadStore.tasks.value.map { it.id }.toSet())
        Library.privateDir(ctx).listFiles()?.forEach { it.delete() }
    }

    @After fun tidy() { shown?.close(); Shelves.replaceAll(emptyList()) }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        val s = ActivityScenario.launch(ComponentActivity::class.java); shown = s
        s.onActivity { it.setContentView(androidx.compose.ui.platform.ComposeView(it).apply { setContent { GrabProTheme { content() } } }) }
        ui.waitForIdle()
    }

    private fun private(name: String) = File(Library.privateDir(ctx), name).apply { writeText("x".repeat(2000)) }
    private fun done(id: String, uri: String?, status: Status = Status.DONE) =
        Task(id, "https://a.test/$id", "Title $id", status = status, outputUri = uri, outputName = "$id.mp4", created = 1000L + id.hashCode())

    private fun downloads() = show { DownloadsScreen(PaddingValues(), { }, { }, { said += it }) }
    private fun privateFiles() = show { FilesScreen(PaddingValues(), { said += it }, 6) }
    private fun hold(text: String) { ui.onNodeWithText(text).performTouchInput { longClick() }; ui.waitForIdle() }
    private fun tap(text: String) { ui.onNodeWithText(text).performClick(); ui.waitForIdle() }

    /** Lets work off the main thread finish. */
    private fun until(what: () -> Boolean) = ui.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); what() }

    @Test fun `nothing out of sight is ever chosen`() {
        val s = Selection()
        s.show(mapOf("a" to 1L, "b" to 2L, "c" to 4L))
        assertFalse(s.on)
        s.toggle("a"); s.all()
        assertEquals(setOf("a", "b", "c"), s.keys); assertEquals(7L, s.bytes); assertTrue(s.everything)
        s.asking = true
        s.show(mapOf("b" to 2L, "d" to 8L))
        assertEquals(setOf("b"), s.keys); assertFalse(s.everything); assertTrue(s.asking)
        s.show(mapOf("d" to 8L))
        assertFalse(s.on); assertFalse("the question goes with the ticks", s.asking)
        s.toggle("d"); s.all()
        assertFalse("all ticked already: the button clears", s.on)
    }

    @Test fun `long press, tap and Select all clear the download list`() {
        DownloadStore.add(listOf(done("a", "file:///gone/a.mp4"), done("b", "file:///gone/b.mp4"), done("c", "file:///gone/c.mp4")))
        downloads()
        until { ui.onAllNodesWithText("Deleted from this phone", substring = true).fetchSemanticsNodes().size == 3 }
        ui.onAllNodesWithContentDescription("Remove from list").assertCountEquals(3)
        hold("Title a")
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        // The row's own buttons are out of the way, so a tap can only tick.
        ui.onAllNodesWithContentDescription("Remove from list").assertCountEquals(0)
        tap("Title b"); ui.onNodeWithText("2 selected").assertIsDisplayed()
        tap("Title b"); ui.onNodeWithText("1 selected").assertIsDisplayed()
        tap("Select all"); ui.onNodeWithText("3 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Delete selected").performClick()
        ui.onNodeWithText("Delete 3 downloads?").assertIsDisplayed()
        // Their files have gone already, so there is nothing to offer.
        ui.onAllNodesWithText("Also delete", substring = true).assertCountEquals(0)
        tap("Delete")
        until { DownloadStore.tasks.value.isEmpty() }
        ui.onNodeWithText("Nothing downloading yet").assertIsDisplayed()
        until { said.isNotEmpty() }
        assertEquals(listOf("3 downloads deleted"), said)
    }

    @Test fun `saved files stay unless the box is ticked`() {
        val a = private("a.mp4"); val b = private("b.mp4")
        DownloadStore.add(listOf(done("a", Uri.fromFile(a).toString()), done("b", Uri.fromFile(b).toString())))
        downloads()
        hold("Title a")
        ui.onNodeWithContentDescription("Delete selected").performClick()
        ui.onNodeWithText("Also delete the saved file from this phone").assertIsDisplayed()
        tap("Delete")
        until { DownloadStore.get("a") == null }
        assertTrue(a.exists())
        hold("Title b")
        ui.onNodeWithContentDescription("Delete selected").performClick()
        tap("Also delete the saved file from this phone"); tap("Delete")
        until { !b.exists() }
        assertNull(DownloadStore.get("b")); assertTrue(a.exists())
    }

    @Test fun `only what the filter shows is chosen, and Back lets go`() {
        DownloadStore.add(listOf(done("a", null), done("b", null, Status.FAILED), done("c", null, Status.PAUSED)))
        downloads()
        hold("Title a"); tap("Select all")
        ui.onNodeWithText("3 selected").assertIsDisplayed()
        tap("Failed 1")
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        shown!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        ui.onAllNodesWithText("selected", substring = true).assertCountEquals(0)
        assertEquals(3, DownloadStore.tasks.value.size)
    }

    @Test fun `the vault's own files are never deleted from the download list`() {
        val a = private("a.mp4")
        DownloadStore.add(listOf(done("a", Uri.fromFile(a).toString()), done("v", "vault:123"), done("r", null, Status.QUEUED)))
        val kept = File(ctx.filesDir, "vault").apply { mkdirs() }.resolve("123.data").apply { writeText("sealed") }
        assertEquals(0, Downloads.discard(ctx, setOf("a", "v", "r"), files = true))
        assertTrue(DownloadStore.tasks.value.isEmpty()); assertFalse(a.exists()); assertTrue(kept.exists())
    }

    @Test fun `one, several or all files are deleted, and collections forget them`() {
        val f = (1..4).map { private("clip$it.mp4") }
        val c = Shelves.create("Trip", Uri.fromFile(f[0]).toString())
        privateFiles()
        until { ui.onAllNodesWithText("clip", substring = true).fetchSemanticsNodes().size == 4 }
        hold("clip1.mp4"); tap("clip2.mp4")
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Delete selected").performClick()
        ui.onNodeWithText("Delete 2 files?").assertIsDisplayed()
        tap("Delete")
        until { !f[0].exists() && !f[1].exists() && ui.onAllNodesWithText("clip", substring = true).fetchSemanticsNodes().size == 2 }
        assertTrue(f[2].exists() && f[3].exists())
        assertTrue(Shelves.collections.value.first { it.id == c.id }.items.isEmpty())
        hold("clip3.mp4"); tap("Select all")
        ui.onNodeWithContentDescription("Delete selected").performClick(); tap("Delete")
        until { ui.onAllNodesWithText("No private files").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(f[2].exists() || f[3].exists())
    }

    @Test fun `the three dots keep the same options, choosing or not`() {
        val a = private("clip1.mp4"); private("clip2.mp4")
        privateFiles()
        until { ui.onAllNodesWithText("clip", substring = true).fetchSemanticsNodes().size == 2 }
        val options = listOf("Edit", "Add to a collection", "Move to Gallery", "Rename", "Delete")
        for (choosing in listOf(false, true)) {
            if (choosing) hold("clip2.mp4")
            ui.onAllNodesWithContentDescription("More").assertCountEquals(2)
            ui.onAllNodesWithContentDescription("More").onFirst().performClick(); ui.waitForIdle()
            options.forEach { ui.onNode(hasText(it) and hasClickAction()).assertIsDisplayed() }
            // It acts on that one file, whatever else is ticked.
            ui.onNode(hasText("Delete") and hasClickAction()).performClick(); ui.waitForIdle()
            ui.onNodeWithText("Delete this file?").assertIsDisplayed()
            tap("Cancel")
        }
        assertTrue(a.exists())
    }
}
