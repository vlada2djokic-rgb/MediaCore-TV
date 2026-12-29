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

    private fun ask(port: Int, method: String, path: String, body: String = "", vararg fields: Pair<String, String>): Pair<Int, String> {
        val c = java.net.URL("http://127.0.0.1:$port$path").openConnection() as java.net.HttpURLConnection
        c.requestMethod = method
        fields.forEach { c.setRequestProperty(it.first, it.second) }
        if (method == "POST") { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        return code to ((if (code == 200) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty())
    }
    @Test fun phoneNeedsTheKey() {
        val got = mutableListOf<String>()
        val link = Link({ "tajni-kljuc" }, { "TV" }, { "stranica".toByteArray() }) { got += it.getString("do"); JSONObject().put("ok", true) }
        link.open(0)
        try {
            assertEquals(200 to "stranica", ask(link.port, "GET", "/"))
            val hello = JSONObject(ask(link.port, "GET", "/hello").second)
            assertEquals(nameOf("tajni-kljuc"), hello.getString("id")); assertFalse("key stays secret", hello.toString().contains("tajni-kljuc"))
            val s = hello.getString("session")
            val body = """{"do":"toggle","tekst":"čćžšđ"}"""
            fun call(key: String, count: String, text: String = body) = ask(link.port, "POST", "/api", text, "X-Client" to "a", "X-Count" to count, "X-Sign" to sign(key, s, "a", count, body)).first
            assertEquals(401, call("drugi", "1")); assertEquals("changed on the way", 401, call("tajni-kljuc", "1", """{"do":"stop"}"""))
            assertEquals(200, call("tajni-kljuc", "5")); assertEquals("sent again", 409, call("tajni-kljuc", "5")); assertEquals(409, call("tajni-kljuc", "4")); assertEquals(200, call("tajni-kljuc", "6"))
            assertEquals(listOf("toggle", "toggle"), got)
            assertEquals(404, ask(link.port, "GET", "/../secret").first)
        } finally { link.close() }
    }
    @Test fun signatureMatchesThePhone() = assertEquals("68eb97c8f1ea58d68a8aae99db525f62fd04de34ffedcc921e4ad3942f94ae4c", sign("abcdefghijklmnopqrstuvwx", "answer", "s", "5", "čć"))
    @Test fun onlyHomeNetworkIsAccepted() {
        fun home(a: String) = Link.home(java.net.InetAddress.getByName(a))
        assertTrue(listOf("192.168.1.5", "10.0.0.2", "172.16.0.9", "127.0.0.1", "fe80::1", "fd00::1").all(::home)); assertFalse(listOf("8.8.8.8", "172.32.0.1", "2001:db8::1").any(::home))
    }
    @Test fun phoneCanSendOnlyWebAddresses() {
        fun ok(url: String, kind: String = Kind.VIDEO) = runCatching { JSONObject().put("url", url).put("kind", kind).put("title", "a").put("image", "http://a.b/i").sent() }
        assertEquals("", ok("https://www.youtube.com/watch?v=1").getOrThrow().image)
        for (bad in listOf("file:///data/x", "http://a.b/1", "content://a/b", "https:///x", "javascript:1", "https://a.b/1", "https://youtube.com.a.b/1", "https://youtube.com@a.b/", "https://www.youtube.com:81/")) assertTrue(bad, ok(bad).isFailure)
        assertTrue(ok("https://youtu.be/1", Kind.RADIO).isFailure)
    }

    @Test fun profilesSurviveSaving() {
        val p = Profile("ab12", "Čarna", true, 90)
        assertEquals(p, JSONObject(p.json().toString()).profile())
    }
    @Test fun watchingTimeStartsAgainEveryDay() {
        val d = Day("2026-12-29", used = 50 * 60_000L)
        assertEquals(10 * 60_000L, d.left(60)); assertEquals(0L, d.left(30)); assertNull("no limit", d.left(0))
        assertEquals(40 * 60_000L, d.copy(extra = 30 * 60_000L).left(60))
        assertEquals(60 * 60_000L, d.on("2026-12-30").left(60)); assertSame(d, d.on("2026-12-29"))
    }
    @Test fun pinIsNotReadable() {
        val a = Pin.hash("1234", "so")
        assertEquals(64, a.length); assertEquals(a, Pin.hash("1234", "so")); assertNotEquals(a, Pin.hash("1235", "so")); assertNotEquals(a, Pin.hash("1234", "druga"))
    }
    @Test fun programTakesFromEverySourceWithoutRepeating() {
        val a = (1..6).map { entry("a$it") }
        val b = (1..3).map { entry("b$it") } + a[0]
        val given = mutableSetOf(a[1].url)
        val out = blend(listOf(a, b), given, kotlin.random.Random(1))
        assertEquals(8, out.size); assertEquals(8, out.map { it.url }.toSet().size); assertFalse("already watched", a[1].url in out.map { it.url })
        assertTrue("mixed", out.take(4).map { it.url.substringAfterLast('/')[0] }.toSet().size == 2)
        assertTrue(blend(listOf(a, b), given, kotlin.random.Random(2)).isEmpty())
    }
    @Test fun programRespectsTheLength() {
        assertTrue(fits(entry("1", seconds = 300), 1)); assertFalse(fits(entry("1", seconds = 3000), 1)); assertFalse("live", fits(entry("1", seconds = -1), 1))
        assertTrue(fits(entry("1", seconds = 3000), 2)); assertFalse(fits(entry("1", seconds = 300), 2)); assertTrue(fits(entry("1", seconds = -1), 0))
    }

    @Test fun heldArrowMovesFaster() = assertEquals(listOf(10_000L, 30_000L, 60_000L), listOf(0, 6, 16).map(::step))
    @Test fun smallTelevisionKeepsLessInMemory() = assertEquals(listOf(16, 16, 38, 48), listOf(budget(256, true), budget(64, false), budget(192, false), budget(512, false)).map { it / 1024 / 1024 })
    @Test fun time() = assertEquals(listOf("0:00", "1:05", "1:01:01"), listOf(0L, 65_000L, 3_661_000L).map(::clock))
    @Test fun largePictureHasAKnownAddress() {
        assertEquals("https://i.ytimg.com/vi/aqz-KE-bpKQ/maxresdefault.jpg", Images.larger("https://i.ytimg.com/vi/aqz-KE-bpKQ/hq720.jpg?sqp=x", 1280))
        assertNull(Images.larger("https://i.ytimg.com/vi/aqz-KE-bpKQ/hq720.jpg", 320))
        assertEquals("https://lh3.g/x=w720-h720-l90", Images.larger("https://lh3.g/x=w120-h120-l90", 720))
    }
}
