package rs.mediacore.tv

import android.net.Uri
import org.json.JSONArray
import java.io.FileNotFoundException
import java.security.MessageDigest

/** A part of a video, in milliseconds. */
data class Skip(val from: Long, val to: Long, val kind: String)

/** The part that contains [position] and was not brought back by the person. Its last half second is not worth a jump. */
fun List<Skip>.at(position: Long, kept: Set<Skip> = emptySet()) = firstOrNull { position >= it.from && position < it.to - 500 && it !in kept }

/** Parts of YouTube videos that viewers marked as advertising. Data: SponsorBlock, CC BY-NC-SA 4.0. */
object Skips {
    val names = mapOf("sponsor" to "reklama", "selfpromo" to "samoreklama", "interaction" to "poziv na pretplatu", "music_offtopic" to "deo bez muzike", "intro" to "uvod", "outro" to "odjava")
    private fun kinds(level: Int) = names.keys.filter { level > 1 || it != "intro" && it != "outro" }

    fun id(url: String) = Regex("(?:[?&]v=|youtu\\.be/|/shorts/|/live/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])").find(url)?.groupValues?.get(1)

    /** Only the first characters of a hash are sent, so the service does not learn which video is played. */
    fun ask(url: String, length: Long, level: Int): List<Skip> {
        val id = id(url) ?: return emptyList()
        val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)
        val wanted = Uri.encode(JSONArray(kinds(level)).toString())
        // The service answers 404 when it knows no such part.
        return try { read(String(Source.download("https://sponsor.ajay.app/api/skipSegments/$hash?categories=$wanted")), id, length) } catch (_: FileNotFoundException) { emptyList() }
    }

    fun read(json: String, id: String, length: Long): List<Skip> {
        val mine = JSONArray(json).read { it }.firstOrNull { it.optString("videoID") == id }?.optJSONArray("segments") ?: return emptyList()
        val found = mine.read { s ->
            val place = s.getJSONArray("segment")
            // Marks made for another cut of the video would skip the wrong part.
            val fits = s.optDouble("videoDuration", 0.0).let { it == 0.0 || kotlin.math.abs(it * 1000 - length) < 2500 }
            Skip((place.getDouble(0) * 1000).toLong(), minOf(length, (place.getDouble(1) * 1000).toLong()), s.optString("category")).takeIf { fits && s.optString("actionType", "skip") == "skip" && s.optInt("votes") >= 0 }
        }.filterNotNull().filter { it.to - it.from >= 1000 }.sortedBy { it.from }
        val joined = mutableListOf<Skip>()
        found.forEach { s -> val l = joined.lastOrNull(); if (l != null && s.from <= l.to + 500) joined[joined.size - 1] = l.copy(to = maxOf(l.to, s.to)) else joined += s }
        return joined
    }
}
