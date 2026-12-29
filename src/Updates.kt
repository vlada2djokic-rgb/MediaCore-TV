package rs.mediacore.tv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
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

/**
 * New versions from GitHub. With the automatic choice they are downloaded in advance. From Android 12 an app that installed
 * itself once may replace itself without a question, which happens when the person leaves. Otherwise Android asks each time.
 */
object Updates {
    private const val ADDRESS = "https://api.github.com/repos/vlada2djokic-rgb/MediaCore-TV/releases/latest"
    private const val DONE = "rs.mediacore.tv.INSTALLED"
    private val prefs by lazy { App.app.getSharedPreferences("app", 0) }
    /** A test build has its own package and key, so a signed release cannot replace it. */
    val possible get() = App.app.packageName == "rs.mediacore.tv"
    private val choice by lazy { mutableStateOf(prefs.getBoolean("autoUpdate", true)) }
    val auto get() = choice.value
    fun choose(next: Boolean) { choice.value = next; prefs.edit().putBoolean("autoUpdate", next).apply(); if (next) check(true) }

    var found by mutableStateOf<Release?>(null); private set
    /** Shown over the page. */
    var offered by mutableStateOf<Release?>(null); private set
    var message by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    /** The checked file of the found version. */
    var file by mutableStateOf<File?>(null); private set

    fun offer() { message = ""; offered = found }
    /** The same version is not offered again. It stays in the settings. */
    fun later() { found?.let { prefs.edit().putString("declined", it.version).apply() }; offered = null; message = ""; Nav.closeMenu() }

    /** Asks GitHub once a day, or when the person [asked]. The last answer is kept, because the app is closed often. */
    fun check(asked: Boolean) {
        if (!possible || busy || !asked && found != null && (file != null || !auto)) return
        val fresh = System.currentTimeMillis() - prefs.getLong("checked", 0) in 0..86_400_000
        if (asked) message = "Proveravam…"
        busy = true
        App.scope.launch {
            try {
                if (asked || !fresh) {
                    val answer = withContext(Dispatchers.IO) { runCatching { String(Source.download(ADDRESS)).also { JSONObject(it).getString("tag_name") } }.getOrNull() }
                    if (answer != null) prefs.edit().putString("release", answer).putLong("checked", System.currentTimeMillis()).apply()
                    else if (asked) { message = "Provera nije uspela."; return@launch }
                }
                val release = newer(prefs.getString("release", "")!!, version())
                found = release
                message = if (asked && release == null) "Imaš najnoviju verziju." else ""
                if (release == null) { withContext(Dispatchers.IO) { folder().deleteRecursively() }; return@launch }
                if (auto) { file = fetch(release).getOrNull(); message = "" }
                if (asked || release.version != prefs.getString("declined", "") && !silent) offered = release
            } finally { busy = false }
        }
    }
    fun version() = App.app.packageManager.getPackageInfo(App.app.packageName, 0).versionName.orEmpty()
    private fun folder() = File(App.app.cacheDir, "updates")

    /** Downloads and checks the version, or finds it from the last time. */
    private suspend fun fetch(release: Release): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val target = File(folder().apply { mkdirs() }, "new.apk")
            if (target.exists() && runCatching { check(target, release) }.isSuccess) return@runCatching target
            val part = File(folder(), "part")
            var shown = -1
            part.outputStream().use { out -> grab(release.file, out) { p -> if (p != shown) { shown = p; App.scope.launch { if (busy) message = "Preuzimam… $p%" } } } }
            check(part, release)
            target.delete()
            if (!part.renameTo(target)) throw IOException("File")
            target
        }.onFailure { Log.w("MediaCoreTV", "Update failed", it) }
    }
    /** The file must be the offered newer version of this app, signed with the same key. */
    private fun check(apk: File, release: Release) {
        val m = App.app.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val now = m.getPackageInfo(App.app.packageName, flags)
        val next = m.getPackageArchiveInfo(apk.path, flags) ?: error("APK")
        require(next.packageName == now.packageName && next.longVersionCode > now.longVersionCode && next.versionName == release.version) { "Version" }
        val mine = now.signingInfo!!.apkContentsSigners.toSet()
        // Android 9 does not report the certificate of a file. Its installer still refuses a different one.
        val signer = next.signingInfo?.apkContentsSigners?.toSet()
        require(mine.isNotEmpty() && (signer == mine || signer == null && Build.VERSION.SDK_INT < 29)) { "Signature" }
    }

    fun install() {
        val release = found ?: return
        if (busy) return
        busy = true
        message = "Preuzimam…"
        App.scope.launch {
            val apk = file?.takeIf { it.exists() } ?: fetch(release).getOrNull()
            file = apk
            message = if (apk == null) "Preuzimanje ili provera potpisa nije uspela." else "Instaliram…"
            if (apk != null) { listen(); if (withContext(Dispatchers.IO) { runCatching { commit(apk) } }.onFailure { Log.w("MediaCoreTV", "Installer", it) }.isFailure) open(apk) }
            busy = false
        }
    }

    /** Android replaces the app without a question. It allows that only to the app that installed the current version. */
    private val silent: Boolean get() {
        if (!auto || Build.VERSION.SDK_INT < 31 || prefs.getString("tried", "") == found?.version) return false
        val m = App.app.packageManager
        return m.canRequestPackageInstalls() && runCatching { m.getInstallSourceInfo(App.app.packageName).installingPackageName == App.app.packageName }.getOrDefault(false)
    }
    /** What the person can expect after leaving, for the settings. */
    val waiting get() = file != null && silent

    /** Call from a background thread while the app closes. */
    fun atExit() {
        val apk = file?.takeIf { it.exists() && silent } ?: return
        // When it does not work this once, the version is offered with a question the next time.
        prefs.edit().putString("tried", found?.version).commit()
        runCatching { commit(apk) }.onFailure { Log.w("MediaCoreTV", "Installer", it) }
    }

    private fun commit(apk: File) {
        val installer = App.app.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val about = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        about.setAppPackageName(App.app.packageName)
        about.setSize(apk.length())
        if (Build.VERSION.SDK_INT >= 31) about.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(about)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            // Android adds the result to the intent, so it has to be mutable. It is sent only to this app.
            val answer = PendingIntent.getBroadcast(App.app, id, Intent(DONE).setPackage(App.app.packageName), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(answer.intentSender)
        }
    }

    private var listening = false
    /** After a success this process is already gone. */
    private fun listen() {
        if (listening) return
        listening = true
        ContextCompat.registerReceiver(App.app, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)?.let { ask ->
                        message = ""
                        runCatching { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { file?.let(::open) }
                    }
                    PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> message = ""
                    else -> { Log.w("MediaCoreTV", "Not installed: $status ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}"); message = "Instalacija nije uspela." }
                }
            }
        }, IntentFilter(DONE), ContextCompat.RECEIVER_NOT_EXPORTED)
    }
    /** The older way, for devices whose installer does not take sessions. */
    private fun open(apk: File) {
        val uri = FileProvider.getUriForFile(App.app, "${App.app.packageName}.updates", apk)
        runCatching { App.app.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onSuccess { message = "" }.onFailure { message = "Ovaj uređaj ne dozvoljava instalaciju." }
    }
}

@Composable fun UpdatePanel(r: Release) = SidePanel("Nova verzija ${r.version}") {
    Line("u|yes", if (Updates.busy) Updates.message else if (Updates.file != null) "Instaliraj" else "Preuzmi i instaliraj", Icons.Download, first = true) { Updates.install() }
    Line("u|no", "Kasnije", Icons.Close) { Updates.later() }
    if (!Updates.busy && Updates.message.isNotEmpty()) Text(Updates.message, Modifier.padding(14.dp), color = love)
    Text("Aplikacija se zatvara tokom instalacije. Posle je ponovo otvori.", Modifier.padding(14.dp), color = muted)
    if (r.about.isNotEmpty()) Text(r.about, Modifier.padding(horizontal = 14.dp), color = muted)
}

@Composable fun UpdateSettings() {
    if (!Updates.possible) { Text("Ovo je probna verzija i ima drugi potpis, pa ne može sama da se ažurira. Instaliraj jednom izdanje sa GitHub-a, a sledeće verzije dobijaš ovde.", color = muted, style = MaterialTheme.typography.bodySmall); return }
    Text("Nove verzije stižu sa GitHub-a. " + if (Updates.auto) "Preuzimaju se same, a Android može da traži potvrdu pre instalacije." else "Aplikacija ti javlja kad postoji nova.", color = muted, style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Knob("auto", if (Updates.auto) Icons.Check else null, "Ažuriraj automatski", on = Updates.auto) { Updates.choose(!Updates.auto) }
        val release = Updates.found
        if (release != null && !Updates.busy) Knob("update", Icons.Download, "Instaliraj verziju ${release.version}") { Updates.offer() }
        else Knob("update", Icons.Retry, "Proveri sada") { Updates.check(true) }
        Text(if (Updates.message.isEmpty() && Updates.waiting) "Instalira se kad izađeš iz aplikacije." else Updates.message, color = muted)
    }
}
