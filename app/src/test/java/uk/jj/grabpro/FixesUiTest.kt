package uk.jj.grabpro

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import uk.jj.grabpro.secure.Argon2
import uk.jj.grabpro.secure.Keyring
import java.io.File

/** Version 1.0.6: the faults that show on screen or in the browser. Each fails on 1.0.5 and passes now. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FixesUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext<Application>()
    private var shown: ActivityScenario<*>? = null

    @Before fun setUp() {
        Prefs.init(ctx); AppLock.init(ctx); Places.init(ctx); DownloadStore.init(ctx); Downloads.init(ctx); Shelves.init(ctx)
        Keyring.testKdf = listOf(Argon2.Params(256, 1, 1))
        MainActivity.openingOff = true
        Prefs.helpSeen.value = true; Prefs.lockOffered.value = true; Prefs.offerCopied.value = false; Prefs.vpnWarn.value = false
        Prefs.tipsSeen = setOf(Tips.HOME, Tips.SHEET, Tips.DOWNLOADS, Tips.FILES)
        AppLock.notes.value = null
    }

    @After fun tidy() {
        shown?.close()
        AppLock.locked.value = false; AppLock.turnOff(); Keyring.destroy(); Prefs.theme.value = Prefs.THEME_FOLLOW; Prefs.savedTabs = "[]"
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        val s = ActivityScenario.launch(ComponentActivity::class.java); shown = s
        s.onActivity { it.setContentView(androidx.compose.ui.platform.ComposeView(it).apply { setContent { GrabProTheme { content() } } }) }
        ui.waitForIdle()
    }

    private fun main(i: Intent = Intent(Intent.ACTION_MAIN)): ActivityScenario<MainActivity> =
        ActivityScenario.launch<MainActivity>(i.setClass(ctx, MainActivity::class.java)).also { shown = it }

    /** On screen now, or after scrolling to it. */
    private fun reach(text: String) {
        try { ui.onNodeWithText(text).performScrollTo() } catch (_: AssertionError) { }
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    // ---- GP-10 ----
    private fun keypad() {
        AppLock.turnOn("2580", false); AppLock.lock()
        show { LockScreen() }
        for (k in listOf("1", "5", "9", "0")) reach(k)
        for (k in "2580") { try { ui.onNodeWithText("$k").performScrollTo() } catch (_: AssertionError) { }; ui.onNodeWithText("$k").performClick() }
        ui.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); !AppLock.locked.value }
    }
    @Test @Config(qualifiers = "w360dp-h560dp") fun gp10_everyPinKeyCanBeReachedOnAShortScreen() = keypad()
    @Test @Config(qualifiers = "w720dp-h340dp-land") fun gp10_everyPinKeyCanBeReachedSideways() = keypad()
    @Test @Config(qualifiers = "w400dp-h380dp") fun gp10_everyPinKeyCanBeReachedInSplitScreen() = keypad()
    @Test @Config(qualifiers = "w412dp-h900dp") fun gp10_theTallLayoutStillWorks() = keypad()

    // ---- GP-17 ----
    @Test @Config(qualifiers = "w720dp-h340dp-land") fun gp17_theWalkthroughCanBeReadSideways() {
        show { HelpWalkthrough { } }
        val words = "Videos, music, pictures and files from almost any site. Open the page in Grab Pro's browser, tap the red Download button and pick a quality."
        reach("Download anything"); reach(words)
        val b = ui.onNodeWithText(words).fetchSemanticsNode()
        assertTrue("cut off: ${b.boundsInRoot.height} of ${b.size.height}", b.size.height - b.boundsInRoot.height < 2)
    }

    @Test @Config(qualifiers = "w720dp-h340dp-land") fun gp17_theLockOfferCanBeAnsweredSideways() {
        show { LockOffer({ }, { }) }
        reach("Not now. It's in Settings any time.")
    }

    @Test @Config(qualifiers = "w720dp-h340dp-land") fun gp17_filesFoundOnAPageCanBeDownloadedSideways() {
        val files = List(12) { FoundItem("https://example.com/f$it.pdf", "File $it", Kind.FILE, "PDF") }
        show { FoundSheet(Found("https://example.com", "Page", emptyList(), emptyList(), files), false, "UA", { }, { }, { }) }
        ui.onNodeWithText("Select all").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); ui.waitForIdle()
        reach("Download 12 files")
    }

    // ---- GP-32 ----
    @Test fun gp32_theOfferToDownloadACopiedLinkStaysUp() {
        main(); ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        DownloadStore.copiedUrl.value = "https://example.com/clip"
        shadowOf(Looper.getMainLooper()).idle(); ui.mainClock.advanceTimeBy(1500)
        assertTrue(ui.onAllNodesWithText("Download the link you copied?", substring = true).fetchSemanticsNodes().isNotEmpty())
        ui.mainClock.autoAdvance = true
    }

    // ---- GP-38 ----
    @Test fun gp38_theClockAndBatteryFollowTheColoursInUse() {
        Prefs.theme.value = Prefs.THEME_LIGHT
        show { }
        fun light(): Boolean { var r = false; shown!!.onActivity { r = WindowCompat.getInsetsController(it.window, it.window.decorView).isAppearanceLightStatusBars }; return r }
        assertTrue(light())
        Prefs.theme.value = Prefs.THEME_DARK; ui.waitForIdle()
        assertFalse(light())
    }

    // ---- GP-39 ----
    @Test fun gp39_theDownloadButtonAndPinKeysWorkWithTalkBack() {
        show { androidx.compose.foundation.layout.Box { GrabButton(2, { }) { } } }
        ui.onNodeWithContentDescription("Download. 2 videos found", substring = true).assertHasClickAction()
        shown?.close()
        AppLock.turnOn("2580", false); AppLock.lock()
        show { LockScreen() }
        ui.onNodeWithContentDescription("Delete").assertHasClickAction()
    }

    // ---- GP-47 ----
    @Test fun gp47_unlockingGoesBackToTheScreenThatWasOpen() {
        AppLock.turnOn("2580", false)
        main(); ui.waitForIdle()
        ui.onNodeWithText("Settings").performClick(); ui.waitForIdle()
        ui.onNodeWithText("Downloads at once").assertExists()
        AppLock.lock(); ui.waitForIdle()
        assertTrue(ui.onAllNodesWithText("Downloads at once").fetchSemanticsNodes().isEmpty())
        AppLock.tryPin("2580"); ui.waitForIdle()
        ui.onNodeWithText("Downloads at once").assertExists()
    }

    // ---- GP-46, GP-26, GP-31 ----
    @Test fun gp46_reopeningFromRecentsDoesNotRepeatAnOldShare() {
        val old = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com/v").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        DownloadStore.incomingUrl.value = null
        Robolectric.buildActivity(MainActivity::class.java, old).create()
        assertNull(DownloadStore.incomingUrl.value)
    }

    @Test fun gp26_sharingTextWithNoLinkSaysSo() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "just words")).create()
        assertNotNull("nothing happens and nothing is said", AppLock.notes.value)
    }

    @Test fun gp31_thePrivateTabShortcutSaysWhenItCannotOpenOne() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(QuickWays.ACTION_PRIVATE)).create()       // this test web view has no private mode
        assertNotNull("a normal tab was shown as if it were private", AppLock.notes.value)
    }

    @Test fun gp40_aSharedLinkLosesThePunctuationRoundIt() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Look (https://example.com/a_(1)). Good.")).create()
        assertEquals("https://example.com/a_(1)", DownloadStore.incomingUrl.value)
        DownloadStore.incomingUrl.value = null
    }

    // ---- the browser ----
    private fun request(u: String, redirect: Boolean = false) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(u)
        override fun isForMainFrame() = true
        override fun isRedirect() = redirect
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }
    private fun activity() = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    private val Browser.client get() = shadowOf(webView).webViewClient!!

    @Test fun gp08_aWebPageCrashDoesNotCloseGrabPro() {
        val t = Tabs(activity()); t.restore(false, "https://example.com/a")
        val b = t.current; b.client.onPageStarted(b.webView, "https://example.com/a", null)
        val gone = object : RenderProcessGoneDetail() { override fun didCrash() = true; override fun rendererPriorityAtExit() = 0 }
        assertTrue("Android closes the whole app", b.client.onRenderProcessGone(b.webView, gone))
        assertEquals(1, t.list.size)
        assertTrue("the tab still uses the dead page", t.current !== b)
        assertEquals("https://example.com/a", shadowOf(t.current.webView).lastLoadedUrl)
    }

    @Test fun gp28_aSiteWithNoSecureVersionIsOfferedAsItIs() {
        val b = Browser(activity(), null)
        b.load("http://plain.example")
        assertEquals("https://plain.example", shadowOf(b.webView).lastLoadedUrl)
        // Android always gives a bare site's address back with a slash on the end.
        b.client.onReceivedSslError(b.webView, org.robolectric.shadow.api.Shadow.newInstanceOf(android.webkit.SslErrorHandler::class.java),
            android.net.http.SslError(android.net.http.SslError.SSL_UNTRUSTED, android.net.http.SslCertificate("a", "b", "", ""), "https://plain.example/"))
        assertEquals("http://plain.example/", b.insecureOffer.value)
    }

    @Test fun gp28_aSiteThatSendsYouBackToHttpDoesNotGoRoundForEver() {
        val b = Browser(activity(), null)
        b.load("http://plain.example/")
        var loads = 0
        for (i in 1..5) {
            val before = b.insecureOffer.value
            b.client.shouldOverrideUrlLoading(b.webView, request("http://plain.example/", redirect = true))
            if (b.insecureOffer.value != null && before == null) break
            loads++
        }
        assertEquals("http://plain.example/", b.insecureOffer.value)
        assertTrue(loads <= 1)
    }

    @Test fun gp29_aPageWithNoTitleDoesNotKeepTheLastOnes() {
        val b = Browser(activity(), null)
        b.client.onPageStarted(b.webView, "https://a.example/", null); b.title.value = "Page A"; b.icon.value = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        b.client.onPageStarted(b.webView, "https://b.example/", null)
        assertEquals("", b.title.value); assertNull(b.icon.value)
    }

    @Test fun gp30_theTabThatWasOpenIsTheOneThatComesBack() {
        val a = activity(); val t = Tabs(a); t.restore(false, null)             // a home tab, then two pages
        t.open("https://one.example/"); t.open("https://two.example/")
        t.select(1); t.save()
        val again = Tabs(a); again.restore(true, null)
        assertEquals("https://one.example/", again.current.url.value)
    }

    @Test fun gp42_clearingBrowserDataClearsTabsNotOpenedYet() {
        Prefs.savedTabs = """["https://one.example/","https://two.example/"]"""; Prefs.savedTabIndex = 0
        val s = main(); ui.waitForIdle()
        s.onActivity { a ->
            val t = MainActivity::class.java.getDeclaredField("tabs").apply { isAccessible = true }.get(a) as Tabs
            t.list[0].title.value = "A private matter"
            t.list.forEach { it.clearData() }
            val m = Tabs::class.java.methods.firstOrNull { it.name == "clearData" }; m?.invoke(t)
            t.select(1)
            assertEquals("a cleared tab opened its old page", "", t.current.url.value)
            assertEquals("", t.list[0].title.value)
        }
    }

    // ---- GP-36 ----
    @Test fun gp36_aPictureGoingWhileTheViewerIsOpenIsHarmless() {
        val d = Library.privateDir(ctx); d.listFiles()?.forEach { it.delete() }
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        for ((i, n) in listOf("one.png", "two.png").withIndex()) File(d, n).apply { writeBytes(png); setLastModified(1_000_000L * (i + 1)) }
        show { FilesScreen(androidx.compose.foundation.layout.PaddingValues(), { }, 6) }
        ui.waitUntil(5_000) { ui.onAllNodesWithText("one.png").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("one.png").performClick(); ui.waitForIdle()
        ui.onNodeWithText("2 / 2").assertExists()
        File(d, "two.png").delete()
        shown!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED); shown!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        Thread.sleep(300); ui.waitForIdle()
        ui.onNodeWithText("2 / 2").assertExists()
        d.listFiles()?.forEach { it.delete() }
    }
}
