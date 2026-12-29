package rs.mediacore.tv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import rs.mediacore.alpha.Pipes
import rs.mediacore.alpha.Pipes.Entry
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.security.SecureRandom

private val youtube = Regex("(www\\.|m\\.|music\\.)?youtube\\.com|youtu\\.be")
/** What a phone sends as an item. Only YouTube addresses are opened, never files on the television or other servers. */
fun JSONObject.sent(): Entry = entry().let { e ->
    require(e.url.length < 500 && URI(e.url).let { it.scheme == "https" && it.userInfo == null && it.port == -1 && youtube.matches(it.host.orEmpty()) })
    require(e.kind in listOf(Kind.VIDEO, Kind.CHANNEL, Kind.LIST))
    Entry(e.title.take(300), e.url, e.kind, e.author.take(200), e.image.takeIf { it.startsWith("https://") }.orEmpty(), e.seconds, e.channel.takeIf { it.startsWith("https://") }.orEmpty())
}

/** Phones on the home network. The connection is open only while the app is on the screen. */
object Phones : Application.ActivityLifecycleCallbacks {
    private val prefs by lazy { App.app.getSharedPreferences("app", 0) }
    private var top: Activity? = null
    private var link: Link? = null
    private var closing: Job? = null
    private var announced: NsdManager.RegistrationListener? = null
    var on by mutableStateOf(true); private set
    var address by mutableStateOf(""); private set
    var key by mutableStateOf(""); private set

    fun start(app: App) {
        on = prefs.getBoolean("phones", true)
        key = prefs.getString("key", null) ?: fresh()
        app.registerActivityLifecycleCallbacks(this)
    }
    private fun fresh(): String {
        val b = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP).also { prefs.edit().putString("key", it).apply() }
    }
    fun choose(next: Boolean) { on = next; prefs.edit().putBoolean("phones", next).apply(); if (next) open() else close() }
    /** Every phone has to scan the new code. */
    fun forget() { close(); key = fresh(); open() }

    private fun open() {
        if (!on || top == null) return
        closing?.cancel()
        val l = link ?: Link({ key }, { name() }, { App.app.assets.open("phone.html").use { it.readBytes() } }, { answer(it) }).also { link = it }
        runCatching { l.open() }.onFailure { Log.w("MediaCoreTV", "Phone link failed", it); return }
        locate()
        if (announced == null) announce(l.port)
    }
    /** The network can appear after the app, or change. */
    fun locate() { val port = link?.port ?: 0; address = if (port == 0) "" else local()?.let { "http://$it:$port" }.orEmpty() }
    private fun close() {
        link?.close()
        link = null
        address = ""
        announced?.let { runCatching { App.app.getSystemService(NsdManager::class.java).unregisterService(it) } }
        announced = null
    }
    private fun name() = (runCatching { Settings.Global.getString(App.app.contentResolver, "device_name") }.getOrNull() ?: Build.MODEL).ifBlank { "MediaCore TV" }

    private fun announce(port: Int) {
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { Log.i("MediaCoreTV", "Not announced: $code") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        runCatching {
            App.app.getSystemService(NsdManager::class.java).registerService(NsdServiceInfo().apply { serviceName = "MediaCore-${nameOf(key)}"; serviceType = "_mediacore._tcp"; this.port = port }, NsdManager.PROTOCOL_DNS_SD, listener)
            announced = listener
        }
    }
    private fun local(): String? {
        val m = App.app.getSystemService(ConnectivityManager::class.java)
        val now = m.getLinkProperties(m.activeNetwork)?.linkAddresses.orEmpty().map { it.address }
        val all = runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { it.inetAddresses.toList() } }.getOrDefault(emptyList())
        return (now + all).firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }

    // ---- Commands ----

    /** Called on a thread of the server. */
    private fun answer(o: JSONObject): JSONObject = runBlocking { withTimeout(6000) { withContext(Dispatchers.Main) { run(o) } } }
    private fun no(why: String) = JSONObject().put("error", why)

    private fun run(o: JSONObject): JSONObject {
        val now = top ?: return no("Otvori MediaCore na TV-u.")
        val engine = PlayerActivity.open
        engine?.touched = android.os.SystemClock.elapsedRealtime()
        // The phone can be in the hands of the child, so it works only as a remote there.
        if (o.getString("do") in listOf("play", "link", "search", "library")) {
            if (Profiles.asking) return no("Prvo izaberi profil na TV-u.")
            if (Profiles.child) return no("Na TV-u je uključen dečji profil.")
        }
        when (o.getString("do")) {
            "state" -> {}
            "toggle" -> engine?.toggle()
            "next" -> engine?.next()
            "previous" -> engine?.previous()
            "seek" -> engine?.seek(o.getLong("to"))
            "skip" -> engine?.let { it.seek(it.position + o.getLong("by")) }
            "stop" -> (now as? PlayerActivity)?.finish()
            "key" -> press(now, o.getString("key"))
            "play" -> {
                val items = o.getJSONArray("items").read { it.sent() }.filter { it.kind == Kind.VIDEO }.take(200)
                if (items.isEmpty()) return no("Ovo ne može da se pusti na TV-u.")
                play(now, items, o.optInt("index").coerceIn(items.indices), o.optLong("at", -1))
            }
            "link" -> {
                val url = o.getString("url")
                val e = JSONObject().put("url", url).put("title", "").put("kind", runCatching { Pipes.kind(url) }.getOrDefault(Kind.VIDEO)).sent()
                if (e.kind == Kind.VIDEO) play(now, listOf(e), 0, -1) else { (now as? PlayerActivity)?.finish(); Nav.open(e) }
            }
            "search" -> {
                (now as? PlayerActivity)?.finish()
                Nav.search(o.getString("text").take(200))
            }
            "library" -> {
                if (Profiles.guest) return no("Na TV-u gleda gost, a njegova biblioteka se ne čuva. Izaberi svoj profil.")
                val n = Store.receive(o.optJSONArray("saved").items(), o.optJSONArray("follows").items(), o.optJSONArray("lists")?.read { it.getString("name").take(100) to it.optJSONArray("items").items() }.orEmpty())
                return JSONObject().put("added", n)
            }
            else -> return no("Ova verzija na TV-u ne poznaje tu komandu.")
        }
        val e = PlayerActivity.open
        val item = e?.item
        return JSONObject().put("name", name()).put("playing", e?.playing == true).put("title", item?.let { it.title.ifBlank { e.media?.title.orEmpty() } }.orEmpty()).put("author", item?.author.orEmpty())
            .put("url", item?.url.orEmpty()).put("position", e?.position ?: 0).put("length", e?.length ?: 0)
    }
    private fun org.json.JSONArray?.items() = this?.read { it.sent() }.orEmpty()

    private fun play(now: Activity, items: List<Entry>, index: Int, at: Long) {
        val engine = PlayerActivity.open
        if (engine != null) return engine.jump(items, index, at)
        Queue.set(items, index, at)
        now.startActivity(Intent(now, PlayerActivity::class.java))
    }
    private val keys = mapOf("up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT, "right" to KeyEvent.KEYCODE_DPAD_RIGHT, "ok" to KeyEvent.KEYCODE_DPAD_CENTER, "back" to KeyEvent.KEYCODE_BACK)
    private fun press(now: Activity, name: String) {
        if (name == "home") { (now as? PlayerActivity)?.finish(); Nav.go(Nav.HOME); return }
        val code = keys[name] ?: return
        val time = android.os.SystemClock.uptimeMillis()
        now.dispatchKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0))
        now.dispatchKeyEvent(KeyEvent(time, time + 20, KeyEvent.ACTION_UP, code, 0))
    }

    // ---- The app on the screen ----

    override fun onActivityStarted(a: Activity) { top = a; open() }
    override fun onActivityResumed(a: Activity) { top = a }
    override fun onActivityStopped(a: Activity) {
        if (top !== a) return
        top = null
        // The player and the pages replace each other for a moment.
        closing?.cancel()
        closing = App.scope.launch { delay(3000); if (top == null) close() }
    }
    override fun onActivityCreated(a: Activity, state: Bundle?) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, state: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {}
}

/** The code with one pixel for each square. */
fun qr(text: String): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    return Bitmap.createBitmap(IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) 0xff000000.toInt() else -1 }, m.width, m.height, Bitmap.Config.ARGB_8888)
}

@Composable fun PhoneSettings() {
    LaunchedEffect(Unit) { while (true) { Phones.locate(); delay(3000) } }
    val address = Phones.address
    if (Phones.on) Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        if (address.isNotEmpty()) {
            val code = remember(address, Phones.key) { qr("$address/#k=${Phones.key}").asImageBitmap() }
            Image(code, "QR kod za telefon", Modifier.size(190.dp).clip(RoundedCornerShape(12.dp)).background(Color.White), filterQuality = FilterQuality.None)
        }
        Column(Modifier.widthIn(max = 460.dp), Arrangement.spacedBy(8.dp)) {
            if (address.isEmpty()) Text("TV nije povezan na kućnu mrežu.")
            else {
                Text("1.  Telefon poveži na isti Wi-Fi kao TV.")
                Text("2.  Skeniraj kod kamerom i otvori stranicu.")
                Text("3.  Telefon je sada tastatura i daljinski. Dugme „Poveži aplikaciju MediaCore” dodaje i „Pusti na TV-u”.")
                Text("Veza radi samo na kućnoj mreži i dok je MediaCore TV otvoren.", color = muted, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Knob("phones", Icons.Phone, if (Phones.on) "Uključeno" else "Isključeno", on = Phones.on) { Phones.choose(!Phones.on) }
        if (Phones.on) Knob("forget", Icons.Delete, "Raskini sve telefone") { Phones.forget() }
    }
}
