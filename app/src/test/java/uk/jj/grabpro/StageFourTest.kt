package uk.jj.grabpro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grab Pro stage 4: what the downloads widget says. */
class StageFourTest {
    private fun t(id: String, status: Status, progress: Float = -1f, speed: Long = 0, title: String = "Video $id") =
        Task(id = id, url = "https://x/$id", title = title, status = status, progress = progress, speed = speed)

    @Test fun widgetSaysWhatIsHappening() {
        assertEquals("Nothing downloading", QuickWays.status(emptyList(), null).first)
        assertEquals(-2, QuickWays.status(emptyList(), null).third)
        val one = QuickWays.status(listOf(t("1", Status.RUNNING, 42f, 2 * 1_048_576L, "Holiday"), t("2", Status.QUEUED)), null)
        assertEquals("Holiday", one.first)
        assertEquals("42% · 2 MB/s · 1 waiting", one.second)
        assertEquals(42, one.third)
        val two = QuickWays.status(listOf(t("1", Status.RUNNING, 20f), t("2", Status.RUNNING, 60f)), null)
        assertEquals("2 downloading", two.first)
        assertTrue(two.second.startsWith("40% overall"))
        val waiting = QuickWays.status(listOf(t("1", Status.QUEUED)), "Waiting for Wi-Fi")
        assertEquals("1 waiting", waiting.first); assertEquals("Waiting for Wi-Fi", waiting.second)
        val done = QuickWays.status(listOf(t("1", Status.DONE), t("2", Status.DONE)), null)
        assertEquals("2 finished · tap to see them", done.second)
    }
}
