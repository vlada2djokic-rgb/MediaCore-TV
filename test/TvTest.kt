package rs.mediacore.tv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import rs.mediacore.alpha.Pipes
import rs.mediacore.alpha.Pipes.Entry

class TvTest {
    private fun entry(id: String, kind: String = Kind.VIDEO, seconds: Long = 300) = Entry("Naslov $id", "https://a.b/$id", kind, "Autor", "https://a.b/$id.jpg", seconds, "https://a.b/kanal")

    @Test fun itemsSurviveSaving() {
        val e = entry("1")
        val back = JSONObject(e.json().toString()).entry()
        assertEquals(listOf(e.title, e.url, e.kind, e.author, e.image, e.seconds, e.channel), listOf(back.title, back.url, back.kind, back.author, back.image, back.seconds, back.channel))
    }
    @Test fun damagedItemsAreSkipped() {
        val a = JSONArray("""[{"title":"bez adrese"},{"url":"https://a.b/1","kind":"Snimak"},5]""")
        assertEquals(listOf("https://a.b/1"), a.read { it.entry() }.map { it.url })
    }

    @Test fun onlyStartedItemsAreOfferedToContinue() {
        val e = entry("1")
        assertTrue(Seen(e, 60_000, 600_000).unfinished)
        assertFalse("too short", Seen(e, 5_000, 600_000).unfinished)
        assertFalse("credits", Seen(e, 580_000, 600_000).unfinished)
        assertFalse("unknown length", Seen(e, 60_000, 0).unfinished)
    }

    @Test fun shortClipsAndChannelsStayOutOfRows() {
        val items = listOf(entry("clip", seconds = 45), entry("film"), entry("live", seconds = -1), entry("c", Kind.CHANNEL), entry("song", Kind.SONG, 40))
        assertEquals(listOf("film", "live", "song"), items.forScreen().map { it.url.substringAfterLast('/') })
    }
    @Test fun newestItemsOfAllChannelsComeFirst() = assertEquals(listOf("a1", "b1", "c1", "a2", "c2", "c3"), mix(listOf(listOf("a1", "a2"), listOf("b1"), listOf("c1", "c2", "c3"))))

    @Test fun stationsNeedASecureAddress() {
        val a = JSONArray("""[{"name":" Radio A ","url_resolved":"https://a.b/s","country":"Serbia","tags":"pop,rock","favicon":"http://a.b/i.png"},{"name":"B","url_resolved":"http://a.b/t"},{"name":"C","url_resolved":"https://a.b/s"}]""")
        val s = a.stations().single()
        assertEquals("Radio A", s.title); assertEquals("Serbia • pop", s.author); assertEquals("", s.image); assertEquals(Kind.RADIO, s.kind)
    }

    private val aac = Pipes.Choice("128", "https://s/aac", "m4a", false, false, 128, null)
    private val opus = Pipes.Choice("140", "https://s/opus", "opus", false, false, 140, null)
    private val files = listOf(Pipes.Choice("2160", "https://v/2160", "webm", true, false, 2160, opus), Pipes.Choice("1440", "https://v/1440", "webm", true, false, 1440, opus),
        Pipes.Choice("1080", "https://v/1080", "mp4", true, false, 1080, aac), Pipes.Choice("720", "https://v/720", "mp4", true, false, 720, aac), aac)
    private val hls = Pipes.Choice("Adaptivni", "https://v/hls", "m3u8", true, true, 0, null)

    @Test fun adaptiveStreamIsPreferredUpTo1080() {
        for (q in listOf(0, 1080, 720, 480)) assertEquals("$q", Plan("https://v/hls", true), choose(listOf(hls, aac), files, Kind.VIDEO, q))
    }
    @Test fun higherPictureComesWithItsOwnSound() {
        assertEquals(Plan("https://v/2160", false, "https://s/opus"), choose(listOf(hls, aac), files, Kind.VIDEO, 2160))
        assertEquals(Plan("https://v/1440", false, "https://s/opus"), choose(listOf(hls, aac), files, Kind.VIDEO, 1440))
        assertEquals("not available in 4K", Plan("https://v/hls", true), choose(listOf(hls, aac), files.filter { it.quality <= 1080 }, Kind.VIDEO, 2160))
    }
    @Test fun filesReplaceABrokenOrMissingAdaptiveStream() {
        assertEquals(Plan("https://v/1080", false, "https://s/aac"), choose(listOf(hls, aac), files, Kind.VIDEO, 0, true))
        assertEquals(Plan("https://v/720", false, "https://s/aac"), choose(listOf(aac), files, Kind.VIDEO, 720))
        assertEquals("live has no files", Plan("https://v/hls", true), choose(listOf(hls), emptyList(), Kind.VIDEO, 0, true))
        assertNull(choose(emptyList(), emptyList(), Kind.VIDEO, 0))
    }
    @Test fun songUsesOnlySound() = assertEquals(Plan("https://s/aac", false), choose(listOf(hls, opus, aac), files, Kind.SONG, 2160))

    private fun segment(from: Int, to: Int, kind: String = "sponsor", length: Int = 0, votes: Int = 0, action: String = "skip") = """{"segment":[$from,$to],"category":"$kind","videoDuration":$length,"votes":$votes,"actionType":"$action"}"""
    @Test fun onlyReliablePartsAreSkipped() {
        val json = """[{"videoID":"other","segments":[${segment(0, 90)}]},{"videoID":"mine","segments":[${segment(50, 60)},${segment(10, 20)},${segment(20, 30, "selfpromo")},${segment(100, 110, length = 400)},${segment(120, 130, votes = -2)},${segment(140, 150, action = "mute")},${segment(290, 320, "outro", 300)}]}]"""
        val parts = Skips.read(json, "mine", 300_000)
        assertEquals(listOf(10_000L to 30_000L, 50_000L to 60_000L, 290_000L to 300_000L), parts.map { it.from to it.to })
        assertEquals(parts[0], parts.at(15_000)); assertNull(parts.at(29_800)); assertNull(parts.at(40_000))
        assertNull("brought back by the person", parts.at(15_000, setOf(parts[0])))
        assertEquals(emptyList<Skip>(), Skips.read(json, "unknown", 300_000))
    }
    @Test fun videoIsRecognizedInItsAddress() {
        for (a in listOf("https://www.youtube.com/watch?v=aqz-KE-bpKQ", "https://youtu.be/aqz-KE-bpKQ?t=3", "https://m.youtube.com/watch?a=1&v=aqz-KE-bpKQ&b=2", "https://www.youtube.com/live/aqz-KE-bpKQ")) assertEquals(a, "aqz-KE-bpKQ", Skips.id(a))
        assertNull(Skips.id("https://www.youtube.com/@kanal"))
    }
    private fun release(tag: String, vararg files: String) = JSONObject().put("tag_name", tag).put("body", "## Novo\n\n- **Prvo** sa `kodom`\n- Drugo\nTekst").put("assets", JSONArray(files.map { JSONObject().put("browser_download_url", it) })).toString()
    @Test fun onlyNewerSignedReleaseIsOffered() {
        val apk = "https://github.com/a/b/releases/download/v0.10.0/MediaCore-TV-0.10.0.apk"
        assertEquals(apk, newer(release("v0.10.0", "$apk.sha256", apk), "0.9.3")!!.file)
        assertEquals("•  Prvo sa kodom\n•  Drugo", newer(release("v0.10.0", apk), "0.9.3")!!.about)
        assertNull(newer(release("v0.10.0", apk), "0.10.0")); assertNull(newer(release("v0.9.0", apk), "0.10.0"))
        assertNull("test build", newer(release("v1.0", "https://github.com/a/b/x-test.apk"), "0.9")); assertNull("other address", newer(release("v1.0", "https://a.b/x.apk"), "0.9")); assertNull(newer("nije json", "0.9"))
    }

    @Test fun heldArrowMovesFaster() = assertEquals(listOf(10_000L, 30_000L, 60_000L), listOf(0, 6, 16).map(::step))
    @Test fun time() = assertEquals(listOf("0:00", "1:05", "1:01:01"), listOf(0L, 65_000L, 3_661_000L).map(::clock))
    @Test fun largePictureHasAKnownAddress() {
        assertEquals("https://i.ytimg.com/vi/aqz-KE-bpKQ/maxresdefault.jpg", Images.larger("https://i.ytimg.com/vi/aqz-KE-bpKQ/hq720.jpg?sqp=x", 1280))
        assertNull(Images.larger("https://i.ytimg.com/vi/aqz-KE-bpKQ/hq720.jpg", 320))
        assertEquals("https://lh3.g/x=w720-h720-l90", Images.larger("https://lh3.g/x=w120-h120-l90", 720))
    }
}
