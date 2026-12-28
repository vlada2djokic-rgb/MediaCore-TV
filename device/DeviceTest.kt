package rs.mediacore.tv

import android.content.ContentUris
import android.content.ContentValues
import android.media.tv.TvContract.WatchNextPrograms as Row
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.mediacore.alpha.Pipes.Entry

/** Runs on an Android TV emulator: parts that need the television itself. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private fun seen(id: String, time: Long) = Seen(Entry("Naslov $id", "https://a.b/$id", Kind.VIDEO, "Autor", "", 600, ""), 60_000, 600_000, time)

    @Test fun startedVideosAppearOnTheHomeScreen() {
        assumeTrue("no television provider", runCatching { HomeRow.known(c) }.isSuccess)
        HomeRow.write(c, emptyList())
        HomeRow.write(c, listOf(seen("1", 1000), seen("2", 2000)))
        assertEquals(setOf("https://a.b/1", "https://a.b/2"), HomeRow.known(c).keys)
        HomeRow.write(c, listOf(seen("1", 3000)))
        assertEquals("https://a.b/1" to 3000L, HomeRow.known(c).entries.single().let { it.key to it.value.time })
        // The person removes the item on the home screen.
        c.contentResolver.update(ContentUris.withAppendedId(Row.CONTENT_URI, HomeRow.known(c).values.single().row), ContentValues().apply { put(Row.COLUMN_BROWSABLE, 0) }, null, null)
        if (!HomeRow.known(c).values.single().visible) {
            HomeRow.write(c, listOf(seen("1", 3000)))
            assertFalse("stays removed", HomeRow.known(c).values.single().visible)
            HomeRow.write(c, listOf(seen("1", 4000)))
            assertTrue("played again", HomeRow.known(c).values.single().visible)
        }
        HomeRow.write(c, emptyList())
        assertTrue(HomeRow.known(c).isEmpty())
    }
}
