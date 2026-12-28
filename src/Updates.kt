package rs.mediacore.tv

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** @param about release notes, without formatting */
class Release(val version: String, val file: String, val about: String)

/** Reads a GitHub release and returns it when it is newer than [mine] and has a signed APK. */
fun newer(json: String, mine: String): Release? {
    fun parts(s: String) = s.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val version = o.optString("tag_name").removePrefix("v")
    val a = parts(version)
    val b = parts(mine)
    val differs = (0 until maxOf(a.size, b.size)).firstOrNull { a.getOrElse(it) { 0 } != b.getOrElse(it) { 0 } } ?: return null
    if (a.getOrElse(differs) { 0 } < b.getOrElse(differs) { 0 }) return null
    val file = (o.optJSONArray("assets") ?: JSONArray()).read { it.optString("browser_download_url") }
        .firstOrNull { it.startsWith("https://github.com/") && it.endsWith(".apk") && !it.endsWith("-test.apk") } ?: return null
    val about = o.optString("body").lines().map { it.trim().replace("**", "").replace("`", "") }.filter { it.startsWith("- ") }.take(7).joinToString("\n") { "•  " + it.drop(2) }
    return Release(version, file, about)
}

/** Saves a release file. GitHub forwards to its storage, so only its own addresses are followed. */
fun grab(address: String, out: OutputStream, progress: (Int) -> Unit) {
    var next = address
    repeat(5) {
        val url = URL(next)
        if (url.protocol != "https" || url.host != "github.com" && !url.host.endsWith(".githubusercontent.com")) throw IOException("Address")
        val c = url.openConnection() as HttpsURLConnection
        try {
            c.connectTimeout = 12_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "MediaCore TV")
            if (c.responseCode in 300..399) { next = URL(url, c.getHeaderField("Location") ?: throw IOException("Address")).toString(); return@repeat }
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val size = c.contentLength
            c.inputStream.use { input ->
                val b = ByteArray(65536)
                var total = 0
                while (true) { val n = input.read(b); if (n < 0) break; total += n; if (total > 150_000_000) throw IOException("Size"); out.write(b, 0, n); if (size > 0) progress((total * 100L / size).toInt()) }
                if (size > 0 && total != size) throw IOException("Incomplete")
            }
            return
        } finally { c.disconnect() }
    }
    throw IOException("Address")
}

/** New versions from GitHub. Android asks the person before each installation. */
object Updates {
    private const val ADDRESS = "https://api.github.com/repos/vlada2djokic-rgb/MediaCore-TV/releases/latest"
    private val prefs by lazy { App.app.getSharedPreferences("app", 0) }
    /** A test build has its own package and key, so a signed release cannot replace it. */
    val possible get() = App.app.packageName == "rs.mediacore.tv"
    var found by mutableStateOf<Release?>(null); private set
    /** Shown over the page. */
    var offered by mutableStateOf<Release?>(null); private set
    var message by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    private var file: File? = null

    fun offer() { message = ""; offered = found }
    /** The same version is not offered again. It stays in the settings. */
    fun later() { found?.let { prefs.edit().putString("declined", it.version).apply() }; offered = null; message = ""; Nav.closeMenu() }

    /** Asks once a day, or when the person [asked]. */
    fun check(asked: Boolean) {
        if (!possible || busy || !asked && System.currentTimeMillis() - prefs.getLong("checked", 0) in 0..86_400_000) return
        if (asked) message = "Proveravam…"
        App.scope.launch {
            val answer = withContext(Dispatchers.IO) { runCatching { String(Source.download(ADDRESS)).also { JSONObject(it).getString("tag_name") } }.getOrNull() }
            if (answer != null) { found = newer(answer, version()); prefs.edit().putLong("checked", System.currentTimeMillis()).apply() }
            message = if (!asked) "" else if (answer == null) "Provera nije uspela." else if (found == null) "Imaš najnoviju verziju." else ""
            if (asked || found?.version != prefs.getString("declined", "")) offered = found
        }
    }
    fun version() = App.app.packageManager.getPackageInfo(App.app.packageName, 0).versionName.orEmpty()

    fun install(from: Activity) {
        val release = found ?: return
        file?.takeIf { it.exists() }?.let { return open(from, it) }
        if (busy) return
        busy = true
        message = "Preuzimam…"
        App.scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val target = File(File(App.app.cacheDir, "updates").apply { mkdirs() }, "new.apk")
                    var shown = 0
                    target.outputStream().use { out -> grab(release.file, out) { p -> if (p != shown) { shown = p; launch(Dispatchers.Main) { if (busy) message = "Preuzimam… $p%" } } } }
                    check(target)
                    target
                }
            }
            busy = false
            message = ""
            result.onSuccess { file = it; open(from, it) }.onFailure { Log.w("MediaCoreTV", "Update failed", it); message = "Preuzimanje ili provera potpisa nije uspela." }
        }
    }
    /** The file must be a newer version of this app, signed with the same key. */
    private fun check(apk: File) {
        val m = App.app.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val now = m.getPackageInfo(App.app.packageName, flags)
        val next = m.getPackageArchiveInfo(apk.path, flags) ?: error("APK")
        require(next.packageName == now.packageName && next.longVersionCode > now.longVersionCode) { "Version" }
        val mine = now.signingInfo!!.apkContentsSigners.toSet()
        // Android 9 does not report the certificate of a file. Its installer still refuses a different one.
        val signer = next.signingInfo?.apkContentsSigners?.toSet()
        require(mine.isNotEmpty() && (signer == mine || signer == null && Build.VERSION.SDK_INT < 29)) { "Signature" }
    }
    private fun open(from: Activity, apk: File) {
        val uri = FileProvider.getUriForFile(from, "${from.packageName}.updates", apk)
        runCatching { from.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { message = "Ovaj uređaj ne dozvoljava instalaciju." }
    }
}

@Composable fun Main.UpdatePanel(r: Release) = SidePanel("Nova verzija ${r.version}") {
    Line("u|yes", if (Updates.busy) Updates.message else "Preuzmi i instaliraj", Icons.Download, first = true) { Updates.install(this@UpdatePanel) }
    Line("u|no", "Kasnije", Icons.Close) { Updates.later() }
    if (!Updates.busy && Updates.message.isNotEmpty()) Text(Updates.message, Modifier.padding(14.dp), color = love)
    if (r.about.isNotEmpty()) Text(r.about, Modifier.padding(14.dp), color = muted)
}
