package rs.mediacore.tv

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** Signature of a message between the phone and the television. The key itself is never sent over the network. */
fun sign(key: String, vararg parts: String): String =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")); doFinal(parts.joinToString("\n").toByteArray()) }.joinToString("") { "%02x".format(it) }

/** A short public name of a key, so a phone can find its television again after the address changes. */
fun nameOf(key: String) = sign(key, "name").take(8)

/**
 * A small web server for phones on the home network. It gives out one page to everybody and accepts commands only with
 * a signature made with the key from the QR code. A recorded command cannot be sent again: every phone has a number
 * that must grow, and the session changes with every start.
 */
class Link(private val key: () -> String, private val name: () -> String, private val page: () -> ByteArray, private val answer: (JSONObject) -> JSONObject) {
    val session = java.util.UUID.randomUUID().toString()
    private val last = object : LinkedHashMap<String, Long>() { override fun removeEldestEntry(e: Map.Entry<String, Long>) = size > 200 }
    private var server: ServerSocket? = null
    private var workers: ThreadPoolExecutor? = null
    val port get() = server?.localPort ?: 0

    fun open(wanted: Int = PORT) {
        if (server != null) return
        val s = ServerSocket()
        s.reuseAddress = true
        // Another program can hold the usual port.
        try { s.bind(InetSocketAddress(wanted), 20) } catch (_: java.io.IOException) { s.close(); return open(0) }
        val pool = ThreadPoolExecutor(1, 6, 20, TimeUnit.SECONDS, LinkedBlockingQueue(20), ThreadPoolExecutor.DiscardPolicy()).apply { corePoolSize = 6; allowCoreThreadTimeOut(true) }
        server = s
        workers = pool
        thread(isDaemon = true, name = "link") {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: java.io.IOException) { break }
                if (!home(c.inetAddress)) { runCatching { c.close() }; continue }
                pool.execute { c.use { runCatching { it.soTimeout = 8000; serve(it) } } }
            }
        }
    }
    fun close() { runCatching { server?.close() }; server = null; workers?.shutdown(); workers = null }

    private fun serve(c: Socket) {
        val input = BufferedInputStream(c.getInputStream())
        val end = System.nanoTime() + 15_000_000_000
        val head = head(input, end) ?: return reply(c, 400, "")
        val lines = head.split("\r\n")
        val (method, path) = lines[0].split(' ').takeIf { it.size == 3 } ?: return reply(c, 400, "")
        val fields = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        // A web page from the internet could reach this server under a name of its own.
        if (!Regex("[0-9.]+(:\\d+)?").matches(fields["host"].orEmpty())) return reply(c, 403, "")
        when {
            method == "GET" && path == "/" -> reply(c, 200, page(), "text/html; charset=utf-8")
            method == "GET" && path == "/hello" -> reply(c, 200, JSONObject().put("session", session).put("name", name()).put("id", nameOf(key())).toString())
            method == "POST" && path == "/api" -> {
                val size = fields["content-length"]?.toIntOrNull() ?: return reply(c, 411, "")
                if (size !in 0..LIMIT) return reply(c, 413, "")
                val body = ByteArray(size)
                var n = 0
                while (n < size) { val r = input.read(body, n, size - n); if (r < 0 || System.nanoTime() > end) return; n += r }
                val text = String(body)
                val client = fields["x-client"].orEmpty().take(64)
                val count = fields["x-count"].orEmpty()
                if (!same(sign(key(), session, client, count, text), fields["x-sign"].orEmpty())) return reply(c, 401, "")
                val number = count.toLongOrNull() ?: return reply(c, 400, "")
                synchronized(last) { if (number <= (last[client] ?: 0)) return reply(c, 409, ""); last.remove(client); last[client] = number }
                val out = (try { answer(JSONObject(text)) } catch (_: Exception) { JSONObject().put("error", "Komanda nije uspela.") }).toString()
                reply(c, 200, out.toByteArray(), "application/json", "X-Sign: ${sign(key(), "answer", session, client, count, out)}\r\n")
            }
            else -> reply(c, 404, "")
        }
    }
    private fun head(input: InputStream, end: Long): String? {
        val b = StringBuilder()
        while (!b.endsWith("\r\n\r\n")) { val i = input.read(); if (i < 0 || b.length > 8192 || System.nanoTime() > end) return null; b.append(i.toChar()) }
        return b.toString().trim()
    }
    private fun reply(c: Socket, code: Int, text: String) = reply(c, code, text.toByteArray(), "application/json")
    private fun reply(c: Socket, code: Int, body: ByteArray, type: String, more: String = "") {
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; img-src https: data:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n$more\r\n"
        c.getOutputStream().run { write(head.toByteArray()); write(body); flush() }
    }
    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val PORT = 8765
        /** Enough for a library with several thousand items. */
        const val LIMIT = 4_000_000
        /** Only devices on the same network. */
        fun home(a: InetAddress) = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.address.let { it.size == 16 && it[0].toInt() and 0xfe == 0xfc }
    }
}
