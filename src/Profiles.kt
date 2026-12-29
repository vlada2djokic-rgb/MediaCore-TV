package rs.mediacore.tv

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import rs.mediacore.alpha.Pipes.Entry
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalDate
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Everybody has their own pages, history and channels.
 * @param child sees only approved channels
 * @param minutes a day, or 0 without a limit
 */
data class Profile(val id: String, val name: String, val child: Boolean = false, val minutes: Int = 0)

fun Profile.json(): JSONObject = JSONObject().put("id", id).put("name", name).put("child", child).put("minutes", minutes)
fun JSONObject.profile() = Profile(getString("id"), getString("name"), optBoolean("child"), optInt("minutes"))

/** Watching time of one day. A new day starts from zero. */
data class Day(val date: String, val used: Long = 0, val extra: Long = 0) {
    fun on(today: String) = if (date == today) this else Day(today)
    /** Milliseconds that are left, or null without a limit. */
    fun left(minutes: Int): Long? = if (minutes <= 0) null else maxOf(0, minutes * 60_000L + extra - used)
}

object Profiles {
    private val prefs: SharedPreferences by lazy { App.app.getSharedPreferences("app", 0) }
    private val first = Profile("", "Moj profil")
    /** Watches without a trace: nothing is written, and everything is forgotten after another choice. It is not in the list, because it cannot be changed. */
    val visitor = Profile("guest", "Gost")
    var all by mutableStateOf(listOf(first)); private set
    var current by mutableStateOf(first); private set
    /** The question who is watching is open. */
    var asking by mutableStateOf(false); private set
    /** Somebody was chosen since the app started, so the question can be closed without an answer. */
    private var chosen = false
    private var away = 0L
    /** An item from the home screen of the television that waits for its profile. */
    private var next: (() -> Unit)? = null
    var day by mutableStateOf(Day("")); private set

    val child get() = current.child
    val guest get() = current.id == visitor.id
    val children get() = all.filter { it.child }
    val closable get() = chosen

    fun load() {
        all = runCatching { JSONArray(prefs.getString("profiles", "[]")).read { it.profile() } }.getOrDefault(emptyList()).distinctBy { it.id }.takeIf { l -> l.any { !it.child } } ?: listOf(first)
        open(all.find { it.id == prefs.getString("profile", "") } ?: all.first { !it.child })
        // Every start begins with the question. A child cannot answer for an adult, because that needs the PIN.
        asking = true
        chosen = false
    }
    /** The app closes. If it opens again before Android ends it, it has to look like a new start. */
    fun leave() { if (guest) open(all.first { !it.child }); chosen = false; asking = true; next = null; Nav.reset(); Finder.reset(); Images.clear() }
    /** Never for a guest. */
    private fun file(p: Profile) = App.app.getSharedPreferences(if (p.id.isEmpty()) "tv" else "tv-${p.id}", 0)
    private fun open(p: Profile) {
        current = p
        if (p.id == visitor.id) { Store.load(null); day = Day(""); return }
        Store.load(file(p))
        day = file(p).let { Day(it.getString("day", "")!!, it.getLong("used", 0), it.getLong("extra", 0)) }.on(today())
    }
    private fun store() = prefs.edit().putString("profiles", JSONArray(all.map { it.json() }).toString()).apply()

    fun ask() { asking = true }
    fun dismiss() { if (chosen) { asking = false; next = null; Nav.closeMenu() } }
    /** An adult has to prove it when there is a child in the house, unless another adult is already watching. */
    fun locked(p: Profile) = !p.child && Pin.exists && children.isNotEmpty() && !(chosen && !child)
    fun enter(p: Profile) {
        if (p.id != visitor.id) prefs.edit().putString("profile", p.id).apply()
        // Two guests in a row are two different people.
        if (p.id != current.id || guest) { HomeRow.refresh(); if (guest) Images.clear(); open(p); Nav.reset(); Finder.reset() }
        chosen = true
        asking = false
        Nav.closeMenu()
        next?.also { next = null }?.invoke()
    }
    /** Runs the action when the profile is open, after the question if it is needed. */
    fun with(id: String, action: () -> Unit) {
        val p = all.find { it.id == id } ?: return
        if (chosen && current.id == id) return action()
        next = { if (current.id == id) action() }
        if (locked(p)) asking = true else enter(p)
    }
    /** After a longer break somebody else could be at the television. */
    fun paused() { away = SystemClock.elapsedRealtime() }
    fun resumed() { if (away > 0 && SystemClock.elapsedRealtime() - away > 30 * 60_000) { chosen = false; asking = true }; away = 0 }

    fun add(child: Boolean): Profile {
        val names = all.map { it.name }
        val name = if (child) "Dete" else "Profil"
        val p = Profile(java.util.UUID.randomUUID().toString().take(8), generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name $it" }.first { it !in names }, child, if (child) 60 else 0)
        all = all + p
        store()
        return p
    }
    fun change(p: Profile) {
        all = all.map { if (it.id == p.id) p else it }
        if (current.id == p.id) current = p
        store()
    }
    fun remove(p: Profile) {
        if (p.id == current.id || !p.child && all.count { !it.child } < 2) return
        all = all - p
        store()
        file(p).edit().clear().apply()
        HomeRow.refresh()
    }

    // ---- Channels approved for a child. They are the channels which that profile follows. ----

    fun approved(p: Profile): List<Entry> = if (p.id == current.id) Store.follows else runCatching { JSONArray(file(p).getString("follows", "[]")).read { it.entry() } }.getOrDefault(emptyList())
    fun approve(p: Profile, channel: Entry) {
        if (p.id == current.id) return
        val now = approved(p)
        val next = if (now.any { it.url == channel.url }) now.filter { it.url != channel.url } else now + channel
        file(p).edit().putString("follows", JSONArray(next.map { it.json() }).toString()).apply()
        changes++
    }
    /** Grows with every approval, so the screen reads the list again. */
    var changes by mutableIntStateOf(0); private set

    // ---- Daily time ----

    private fun today() = LocalDate.now().toString()
    val out get() = day.on(today()).left(current.minutes) == 0L
    val left: Long? get() = day.on(today()).left(current.minutes)
    fun watched(ms: Long) { if (current.minutes > 0) keep(day.on(today()).let { it.copy(used = it.used + ms) }) }
    fun extend() = keep(day.on(today()).let { it.copy(extra = it.extra + 30 * 60_000, used = minOf(it.used, current.minutes * 60_000L + it.extra)) })
    private fun keep(d: Day) { day = d; file(current).edit().putString("day", d.date).putLong("used", d.used).putLong("extra", d.extra).apply() }
}

/** Four digits that keep a child in its profile. Only a salted hash is stored. */
object Pin {
    private val prefs: SharedPreferences by lazy { App.app.getSharedPreferences("app", 0) }
    val exists get() = prefs.contains("pin")
    /** Seconds until the next try, after several wrong ones. */
    val wait get() = ((prefs.getLong("pinWait", 0) - System.currentTimeMillis()).coerceIn(0, 60_000) + 999) / 1000

    fun set(digits: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString("pinSalt", salt.hex()).putString("pin", hash(digits, salt.hex())).remove("pinWrong").remove("pinWait").apply()
    }
    fun check(digits: String): Boolean {
        if (wait > 0) return false
        val right = MessageDigest.isEqual(hash(digits, prefs.getString("pinSalt", "")!!).toByteArray(), prefs.getString("pin", "")!!.toByteArray())
        val wrong = if (right) 0 else prefs.getInt("pinWrong", 0) + 1
        prefs.edit().putInt("pinWrong", wrong % 5).putLong("pinWait", if (wrong >= 5) System.currentTimeMillis() + 60_000 else 0).apply()
        return right
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    fun hash(digits: String, salt: String): String = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(digits.toCharArray(), salt.toByteArray(), 20_000, 256)).encoded.hex()
}

/** Digits on the screen, because most remotes have none. Number keys also work. */
@Composable fun PinPad(about: String, choose: Boolean = false, done: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf("") }
    fun type(d: Int) {
        if (typed.length >= 4) return
        wrong = ""
        typed += d
        if (typed.length < 4) return
        val pin = typed
        typed = ""
        when {
            choose -> { Pin.set(pin); done() }
            Pin.check(pin) -> done()
            else -> wrong = if (Pin.wait > 0) "Previše pokušaja. Sačekaj ${Pin.wait} s." else "Pogrešan PIN."
        }
    }
    Column(Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
        val d = e.nativeKeyEvent.keyCode.let { if (it in 7..16) it - 7 else if (it in 144..153) it - 144 else -1 }
        if (d >= 0 && e.type == KeyEventType.KeyDown) type(d)
        d >= 0
    }, Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Text(about, color = muted)
        Row(Modifier.padding(vertical = 10.dp), Arrangement.spacedBy(16.dp)) { repeat(4) { i -> Box(Modifier.size(18.dp).background(if (i < typed.length) accent else Color(0xff44474d), androidx.compose.foundation.shape.CircleShape)) } }
        listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(-1, 0)).forEach { line ->
            Row(Modifier.width(222.dp), Arrangement.spacedBy(12.dp)) {
                line.forEach { d ->
                    Choice("d$d", { if (d < 0) typed = typed.dropLast(1) else type(d) }, first = d == 5, corner = 33.dp, label = if (d < 0) "Obriši" else "$d") { focused ->
                        Box(Modifier.size(66.dp, 54.dp).background(if (focused) paper else Color(0xff2a2c31)), Alignment.Center) {
                            if (d < 0) Icon(Icons.Back, null, tint = if (focused) ink else paper) else Text("$d", color = if (focused) ink else paper, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            }
        }
        Text(wrong, color = love)
    }
}

/** "Who is watching?" over everything else. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable fun Gate() = Box(Modifier.fillMaxSize().background(back), Alignment.Center) {
    var locked by remember { mutableStateOf<Profile?>(null) }
    val page = remember { Page("gate", over = true) }
    CompositionLocalProvider(LocalPage provides page) {
        // The focus may leave only into the panel with digits.
        Column(Modifier.focusProperties { exit = { if (locked == null) FocusRequester.Cancel else FocusRequester.Default } }.focusGroup(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Ko gleda?", Modifier.padding(bottom = 34.dp), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            val everybody = Profiles.all + Profiles.visitor
            // Nine people fit in one row only with smaller circles.
            val size = if (everybody.size <= 5) 132.dp else 84.dp
            Row(horizontalArrangement = Arrangement.spacedBy(if (everybody.size <= 5) 28.dp else 18.dp)) {
                everybody.forEach { p ->
                    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
                        Choice("p|${p.id}", { if (Profiles.locked(p)) locked = p else Profiles.enter(p) }, first = p.id == Profiles.current.id, corner = size / 2, label = p.name) {
                            Box(Modifier.size(size).background(if (p.id == Profiles.visitor.id) Color(0xff3a3d43) else plain(p.name + p.id)), Alignment.Center) {
                                if (p.id == Profiles.visitor.id) Icon(Icons.Person, null, Modifier.size(size * .5f), tint = paper) else Text(p.name.take(1).uppercase(), fontSize = if (everybody.size <= 5) 52.sp else 34.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text(p.name, Modifier.padding(top = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        if (p.child) Text("Dečji", color = muted, style = MaterialTheme.typography.bodySmall)
                        else if (Profiles.locked(p)) Icon(Icons.Lock, "Traži PIN", Modifier.padding(top = 4.dp).size(16.dp), tint = muted)
                        else if (p.id == Profiles.visitor.id) Text("Bez istorije", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    locked?.let { p ->
        androidx.activity.compose.BackHandler { locked = null; page.wants = page.focused }
        SidePanel(p.name) { PinPad("Unesi PIN roditelja") { Profiles.enter(p) } }
    }
}

/** Changes of one profile. The name is typed on the television keyboard. */
@Composable fun ProfilePanel(id: String) {
    val p = Profiles.all.find { it.id == id } ?: return
    val page = LocalPage.current
    var name by remember { mutableStateOf(p.name) }
    var sure by remember { mutableStateOf(false) }
    Line("done", "Gotovo", Icons.Check, first = !p.child) { Nav.closeMenu() }
    Text("Ime", color = muted, style = MaterialTheme.typography.bodySmall)
    Field("name", name, { name = it.take(20); if (name.isNotBlank()) Profiles.change(p.copy(name = name.trim())) }, Modifier.fillMaxWidth(), "Ime", null) {}
    if (p.child) {
        Text("Dnevno gledanje", Modifier.padding(top = 10.dp), color = muted, style = MaterialTheme.typography.bodySmall)
        listOf(0, 30, 60, 90, 120, 180).forEach { m -> Line("m$m", if (m == 0) "Bez ograničenja" else if (m < 60) "$m minuta" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min", on = p.minutes == m, first = p.minutes == m) { Profiles.change(p.copy(minutes = m)) } }
        val channels = Profiles.changes.let { Profiles.approved(p) }
        Text(if (channels.isEmpty()) "Još nema odobrenih kanala. Nađi kanal u pretrazi, drži OK i izaberi „Odobri”." else "Odobreni kanali. OK uklanja kanal.", Modifier.padding(top = 10.dp), color = muted, style = MaterialTheme.typography.bodySmall)
        channels.forEach { c -> Line("c|${c.url}", c.title, Icons.Close) { Profiles.approve(p, c); page.wants = "m${p.minutes}" } }
    }
    if (p.id != Profiles.current.id && (p.child || Profiles.all.count { !it.child } > 1)) Line("remove", if (sure) "Pritisni ponovo za brisanje" else "Obriši profil i njegovu istoriju", Icons.Delete) { if (sure) { Nav.closeMenu(); Profiles.remove(p) } else sure = true }
}

@Composable fun ProfileSettings() {
    fun edit(p: Profile) { Nav.panel(p.name) { ProfilePanel(p.id) } }
    if (Profiles.guest) { Text("Gledaš kao gost. Istorija, pretrage i izmene se ne čuvaju, a profile ne možeš da menjaš.", color = muted, style = MaterialTheme.typography.bodySmall); Knob("switch", Icons.Person, "Promeni profil") { Profiles.ask() }; return }
    Text("Svako ima svoju početnu, istoriju i kanale. Dečji profil prikazuje samo kanale koje odobriš.", color = muted, style = MaterialTheme.typography.bodySmall)
    Profiles.all.chunked(4).forEach { part -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { part.forEach { p -> Knob("profile|${p.id}", if (p.child) Icons.Lock else Icons.Person, p.name, on = p.id == Profiles.current.id, first = p.id == Profiles.all[0].id) { edit(p) } } } }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (Profiles.all.size < 8) {
            Knob("adult", Icons.Add, "Dodaj profil") { edit(Profiles.add(false)) }
            Knob("child", Icons.Add, "Dodaj dečji profil") { if (Pin.exists) edit(Profiles.add(true)) else Nav.panel("Izaberi PIN") { PinPad("PIN čuva izlaz iz dečjeg profila. Zapamti ga.", true) { edit(Profiles.add(true)) } } }
        }
        if (Pin.exists) Knob("pin", Icons.Lock, "Promeni PIN") { Nav.panel("Nov PIN") { PinPad("Izaberi četiri cifre", true) { Nav.closeMenu() } } }
    }
}
