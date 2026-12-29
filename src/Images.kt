package rs.mediacore.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.security.MessageDigest

/** Pictures in memory and on disk. */
object Images {
    private val memory = object : LruCache<String, Bitmap>(48 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024 }

    fun cached(address: String, size: Int): Bitmap? = memory.get("$size $address")

    fun clear() = memory.evictAll()

    /** Call from a background thread. */
    fun load(address: String, size: Int): Bitmap? {
        cached(address, size)?.let { return it }
        val data = larger(address, size)?.let { runCatching { bytes(it) }.getOrNull() } ?: runCatching { bytes(address) }.getOrNull() ?: return null
        return decode(data, size)?.also { memory.put("$size $address", it) }
    }

    /** Search results come with small pictures. The same video has a larger one at a known address. */
    fun larger(address: String, size: Int): String? = when {
        size <= 480 -> null
        address.contains("=w") -> address.replace(Regex("=w\\d+-h\\d+"), "=w720-h720").takeIf { it != address }
        else -> Regex("https://i\\d*\\.ytimg\\.com/vi(?:_webp)?/([A-Za-z0-9_-]{11})/").find(address)?.let { "https://i.ytimg.com/vi/${it.groupValues[1]}/maxresdefault.jpg" }
    }

    private fun decode(data: ByteArray, size: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        o.inSampleSize = (maxOf(o.outWidth, o.outHeight) / size).coerceAtLeast(1).takeHighestOneBit()
        o.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(data, 0, data.size, o)
    }

    private fun bytes(address: String): ByteArray {
        val folder = File(App.app.cacheDir, "images").apply { mkdirs() }
        val name = MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(folder, name)
        if (file.length() > 0) return file.readBytes()
        val data = Source.download(address, 4_000_000)
        // Pictures would show what a guest was looking at.
        if (Profiles.guest) return data
        val temp = File.createTempFile("img", null, folder)
        temp.writeBytes(data)
        temp.renameTo(file)
        return data
    }

    /** Keeps the newest pictures. Televisions often have very little space. */
    fun trim(limit: Long = 60_000_000) {
        var total = 0L
        File(App.app.cacheDir, "images").listFiles()?.sortedByDescending { it.lastModified() }?.forEach { total += it.length(); if (total > limit) it.delete() }
    }
}
