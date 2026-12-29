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

    @Test fun childNeedsThePin() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            Pin.set("1234")
            assertTrue(Pin.exists); assertFalse(Pin.check("1111")); assertTrue(Pin.check("1234"))
            val adult = Profiles.current
            Profiles.enter(adult)
            val child = Profiles.add(true)
            Profiles.approve(child, Entry("Kanal", "https://www.youtube.com/channel/UC1", Kind.CHANNEL, "", ""))
            assertFalse("another adult is watching", Profiles.locked(adult))
            Profiles.enter(child)
            assertTrue(Profiles.locked(adult)); assertEquals(listOf("Početna", "Moj program"), Nav.tabs.map { it.name }); assertEquals(1, Program.feeds().size)
            Profiles.watched(60 * 60_000L); assertTrue("an hour a day", Profiles.out); Profiles.extend(); assertFalse(Profiles.out)
            repeat(5) { assertFalse(Pin.check("0000")) }
            assertFalse("has to wait", Pin.check("1234"))
            Profiles.enter(adult); Profiles.remove(child)
            assertEquals(listOf(adult), Profiles.all)
        }
        c.getSharedPreferences("app", 0).edit().clear().commit()
    }
    @Test fun guestLeavesNothing() {
        val files = java.io.File(c.applicationInfo.dataDir, "shared_prefs")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val adult = Profiles.all.first()
            Profiles.enter(adult); Store.clearHistory(); Store.seen(seen("mine", 1)); Store.chooseQuality(720)
            Profiles.enter(Profiles.visitor)
            assertTrue(Profiles.guest); assertFalse(Profiles.visitor in Profiles.all)
            assertEquals("a guest does not see the others", 0, Store.history.size); assertEquals(0, Store.quality)
            Store.seen(seen("secret", 2)); Store.searched("secret"); Store.save(seen("secret", 2).item); Store.chooseQuality(480)
            assertEquals(0, Store.history.size + Store.recent.size); assertEquals("until the guest leaves", 1, Store.saved.size)
            Profiles.enter(Profiles.visitor)
            assertEquals("the next guest", 0, Store.saved.size)
            Profiles.leave()
            assertTrue("asked again", Profiles.asking); assertFalse(Profiles.closable); assertFalse(Profiles.guest)
            Profiles.enter(adult)
            assertEquals("mine", Store.history.single().item.url.substringAfterLast('/')); assertEquals(720, Store.quality); assertTrue(Store.saved.isEmpty())
            Store.chooseQuality(0); Store.clearHistory()
        }
        c.getSharedPreferences("app", 0).edit().commit(); c.getSharedPreferences("tv", 0).edit().commit()
        assertFalse(files.listFiles().orEmpty().any { "guest" in it.name || "secret" in it.readText() })
    }
    @Test fun codeForThePhoneIsDrawn() = qr("http://192.168.1.20:8765/#k=abcdefghijklmnopqrstuvwxyz").let { assertTrue(it.width > 20); assertEquals(it.width, it.height) }

    @Test fun startedVideosAppearOnTheHomeScreen() {
        assumeTrue("no television provider", runCatching { HomeRow.known(c) }.isSuccess)
        HomeRow.write(c, emptyList())
        HomeRow.write(c, listOf(seen("1", 1000), seen("2", 2000)))
        assertEquals(setOf("|https://a.b/1", "|https://a.b/2"), HomeRow.known(c).keys)
        HomeRow.write(c, listOf(seen("1", 3000)))
        assertEquals("|https://a.b/1" to 3000L, HomeRow.known(c).entries.single().let { it.key to it.value.time })
        // The person removes the item on the home screen. Most televisions allow only the home screen itself to do that.
        val removed = runCatching { c.contentResolver.update(ContentUris.withAppendedId(Row.CONTENT_URI, HomeRow.known(c).values.single().row), ContentValues().apply { put(Row.COLUMN_BROWSABLE, 0) }, null, null) }.isSuccess
        if (removed && !HomeRow.known(c).values.single().visible) {
            HomeRow.write(c, listOf(seen("1", 3000)))
            assertFalse("stays removed", HomeRow.known(c).values.single().visible)
            HomeRow.write(c, listOf(seen("1", 4000)))
            assertTrue("played again", HomeRow.known(c).values.single().visible)
        }
        HomeRow.write(c, listOf(seen("3", 1)), "ana", listOf("", "ana"))
        assertEquals("other profiles stay", setOf("|https://a.b/1", "ana|https://a.b/3"), HomeRow.known(c).keys)
        HomeRow.write(c, emptyList(), "", listOf(""))
        assertTrue(HomeRow.known(c).isEmpty())
    }
}
