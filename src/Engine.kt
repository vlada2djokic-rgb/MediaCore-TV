package rs.mediacore.tv

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rs.mediacore.alpha.Pipes
import rs.mediacore.alpha.Pipes.Entry

/** Items chosen on a page. The player goes through them in order. */
object Queue {
    var items by mutableStateOf(listOf<Entry>()); private set
    var index by mutableStateOf(0); private set
    val current get() = items.getOrNull(index)
    /** Where the first item starts, or -1 to continue where it stopped the last time. */
    private var from = -1L
    fun set(all: List<Entry>, at: Int, start: Long = -1) { program = null; items = all; index = at.coerceIn(0, maxOf(0, all.size - 1)); from = start }
    fun from() = from.also { from = -1 }
    /** A program adds new items before the last ones are played. */
    var program by mutableStateOf<Program?>(null); private set
    private var loading = false
    fun program(p: Program, first: List<Entry>) { set(first, 0); program = p }
    fun refill() {
        val p = program ?: return
        if (loading || items.size - index > 3) return
        loading = true
        App.scope.launch { try { val more = p.more(); if (program === p) items = items + more } finally { loading = false } }
    }
    fun move(by: Int): Boolean { val to = index + by; if (to !in items.indices) return false; index = to; return true }
}

/** Choices of the picture height. 0 follows the speed of the connection. */
val qualities = listOf(0, 2160, 1440, 1080, 720, 480)
fun qualityName(q: Int) = when (q) { 0 -> "Automatski"; 2160 -> "4K"; else -> "${q}p" }

/** The highest picture of the automatic choice. The adaptive stream itself goes up to 4K at 60 frames and HDR, which can overload a television. */
const val AUTO = 1080
/** How many bytes of a video may wait in memory. The player's own limit of about 140 MB is too much for a small television. */
fun budget(heapMb: Int, low: Boolean) = (if (low) 16 else (heapMb / 5).coerceIn(16, 48)) * 1024 * 1024

private fun budget(c: Context) = c.getSystemService(ActivityManager::class.java).let { budget(it.memoryClass, it.isLowRamDevice) }

/** What to give to the player: one address, or a picture and a sound apart. */
data class Plan(val main: String, val hls: Boolean, val sound: String? = null)

/**
 * The adaptive stream follows the connection, so it is used up to 1080p. A chosen higher resolution comes from separate
 * files, and so do items without an adaptive stream.
 * @param separate the adaptive stream did not work
 */
fun choose(play: List<Pipes.Choice>, save: List<Pipes.Choice>, kind: String, quality: Int, separate: Boolean = false): Plan? {
    if (kind != Kind.VIDEO) {
        val sounds = play.filter { !it.video }
        val best = Pipes.sound(sounds.filter { !it.hls }) ?: sounds.firstOrNull() ?: return play.firstOrNull()?.let { Plan(it.url, it.hls) }
        return Plan(best.url, best.hls)
    }
    val adaptive = play.firstOrNull { it.video && it.hls }
    val limit = if (quality == 0) AUTO else quality
    val files = save.filter { it.video && !it.hls }
    val file = if (limit > 1080) files.filter { it.quality in 1081..limit }.maxByOrNull { it.quality } else null
    if (file != null) return Plan(file.url, false, file.sound?.url)
    if (adaptive != null && !(separate && files.isNotEmpty())) return Plan(adaptive.url, true)
    val other = Pipes.picture(files, limit) ?: return null
    return Plan(other.url, other.hls, other.sound?.url)
}

/** Plays the queue. It lives only while the player is on the screen, so nothing plays in the background. */
@OptIn(UnstableApi::class)
class Engine(private val context: Context, private val scope: CoroutineScope, private val finish: () -> Unit) : Player.Listener {
    enum class State { LOADING, PLAYING, OFFLINE, FAILED, TIME }
    var state by mutableStateOf(State.LOADING); private set
    /** Why the item cannot be played. */
    var reason by mutableStateOf(""); private set
    var item by mutableStateOf<Entry?>(null); private set
    var media by mutableStateOf<Pipes.Media?>(null); private set
    var playing by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var position by mutableLongStateOf(0L); private set
    var buffered by mutableLongStateOf(0L); private set
    var length by mutableLongStateOf(0L); private set
    var ratio by mutableStateOf(16 / 9f); private set
    /** Height of the picture that is shown now. */
    var height by mutableStateOf(0); private set
    var cues by mutableStateOf(""); private set
    var speed by mutableStateOf(1f); private set
    /** Parts that viewers marked as advertising. */
    var skips by mutableStateOf(listOf<Skip>()); private set
    /** The part that was just skipped. The left arrow returns to it. */
    var skipped by mutableStateOf<Skip?>(null); private set
    private val kept = HashSet<Skip>()
    private var marks: Job? = null
    val chapters get() = media?.chapters.orEmpty()
    val live get() = item?.kind == Kind.RADIO || media?.live == true

    private val http = DefaultHttpDataSource.Factory().setUserAgent(Pipes.USER_AGENT).setConnectTimeoutMs(12_000).setReadTimeoutMs(15_000).setAllowCrossProtocolRedirects(false)
    private val data: DataSource.Factory = ResolvingDataSource.Factory(DefaultDataSource.Factory(context, http)) { spec ->
        // Without a range YouTube sends a file at about playback speed, which stutters.
        val slow = spec.uri.host.orEmpty().endsWith("googlevideo.com") && spec.uri.path == "/videoplayback"
        if (slow && spec.position == 0L && spec.length == -1L) spec.withAdditionalHeaders(mapOf("Range" to "bytes=0-")) else spec
    }
    private val sources = DefaultMediaSourceFactory(data)
    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 1500, 3000)
            .setTargetBufferBytes(budget(context)).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build()
    /** For the voice assistant and the buttons on headphones. */
    private val session = MediaSession.Builder(context, player).setId("tv").build()
    private var job: Job? = null
    private var attempts = 0
    private var separate = false
    private var closed = false
    /** Playback time that is not yet counted for the daily limit. */
    private var spent = 0L
    private fun count() { Profiles.watched(spent); spent = 0 }
    /** A parent allowed more time. */
    fun resume() { val at = position; if (state == State.TIME) load(if (at > 0 || length > 0) at else Store.at(item?.url.orEmpty())) }
    /** When a key was last pressed. */
    var touched = android.os.SystemClock.elapsedRealtime()
    private val asleep get() = android.os.SystemClock.elapsedRealtime() - touched > 3 * 3600_000

    init {
        player.addListener(this)
        scope.launch {
            var ticks = 0
            var last = android.os.SystemClock.elapsedRealtime()
            while (!closed) {
                delay(500)
                val now = android.os.SystemClock.elapsedRealtime()
                if (playing) spent += now - last
                last = now
                // Not every half second: each entry is written to the storage.
                if (spent >= 10_000) { count(); if (Profiles.out) { remember(); position = player.currentPosition; job?.cancel(); player.stop(); state = State.TIME } }
                if (state != State.PLAYING) continue
                position = player.currentPosition
                buffered = player.bufferedPosition
                length = player.duration.takeIf { it != C.TIME_UNSET && !live } ?: 0
                if (playing && ++ticks % 20 == 0) remember()
                if (playing) skip()
            }
        }
    }

    /** @param at where to start, or -1 to continue where the item stopped the last time */
    fun start(at: Long = -1) {
        val e = Queue.current ?: return finish()
        Queue.refill()
        attempts = 0
        separate = false
        media = null
        item = e
        skips = emptyList()
        skipped = null
        kept.clear()
        marks?.cancel()
        marks = null
        cues = ""
        height = 0
        length = 0
        buffered = 0
        val from = Queue.from()
        if (Profiles.out) { position = 0; job?.cancel(); player.stop(); state = State.TIME; return }
        load(if (at >= 0) at else if (from >= 0) from else Store.at(e.url))
    }

    private fun skip() {
        val e = item ?: return
        if (e.kind != Kind.VIDEO || length <= 0 || Store.skip == 0) return
        // The marks belong to one cut of the video, so its exact length has to be known first.
        if (marks == null) { val total = length; marks = scope.launch { skips = withContext(Dispatchers.IO) { runCatching { Skips.ask(e.url, total, Store.skip) }.getOrDefault(emptyList()) } } }
        val part = skips.at(position, kept) ?: return
        skipped = part
        seek(part.to)
        scope.launch { delay(6000); if (skipped === part) skipped = null }
    }
    /** Shows the skipped part after all. */
    fun unskip() { val part = skipped ?: return; kept += part; skipped = null; seek(part.from) }
    /** Reads the marks again after a change in the settings. */
    fun skipAgain() { marks?.cancel(); marks = null; skips = emptyList(); skipped = null }

    private fun load(at: Long) {
        val e = item ?: return
        job?.cancel()
        player.stop()
        position = at
        state = State.LOADING
        job = scope.launch {
            if (!online()) { state = State.OFFLINE; while (!online()) delay(1000); state = State.LOADING }
            val source = try {
                if (e.kind == Kind.RADIO) source(Plan(e.url, false), e)
                else {
                    val m = withContext(Dispatchers.IO) { Pipes.media(e.url) }
                    media = m
                    source(choose(m.play, m.save, e.kind, Store.quality, separate) ?: throw IllegalStateException("No stream"), e)
                }
            } catch (x: CancellationException) { throw x } catch (x: Exception) { return@launch failed(x) } catch (x: LinkageError) { return@launch failed(x) }
            limit()
            player.setMediaSource(source, at)
            player.setPlaybackSpeed(if (live) 1f else speed)
            player.prepare()
            player.play()
            state = State.PLAYING
        }
    }

    private fun source(p: Plan, e: Entry): MediaSource {
        val about = MediaMetadata.Builder().setTitle(e.title).setArtist(e.author).setArtworkUri(e.image.takeIf { it.isNotEmpty() }?.let(Uri::parse)).build()
        val main = MediaItem.Builder().setUri(p.main).setMediaId(e.url).setMediaMetadata(about)
        if (p.hls) main.setMimeType(MimeTypes.APPLICATION_M3U8)
        media?.subs?.find { it.code == Store.subtitles }?.let { s ->
            main.setSubtitleConfigurations(listOf(MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url)).setMimeType(MimeTypes.TEXT_VTT).setLanguage(s.code).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()))
        }
        val picture = sources.createMediaSource(main.build())
        return if (p.sound == null) picture else MergingMediaSource(picture, sources.createMediaSource(MediaItem.fromUri(p.sound)))
    }

    /** Applies the chosen quality to the adaptive stream. */
    private fun limit() {
        val q = Store.quality
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setMaxVideoSize(Int.MAX_VALUE, if (q == 0) AUTO else q).setMinVideoSize(0, if (q == 0) 0 else q)
            // Every television decodes H.264 in hardware. VP9 comes in 10 bits too, and some decoders fail on it.
            .setPreferredVideoMimeType(MimeTypes.VIDEO_H264)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, Store.subtitles.isEmpty()).build()
    }

    /** Loads the same item again at the same place, after a change of quality or subtitles. */
    fun reload() { if (state == State.TIME) return; attempts = 0; remember(); load(if (live) 0 else player.currentPosition) }

    private fun failed(x: Throwable) {
        android.util.Log.w("MediaCoreTV", "Playback failed", x)
        val at = maxOf(position, player.currentPosition)
        // Offline does not count as an attempt: load() waits for the connection.
        if (!online()) return load(at)
        val why = Pipes.reason(x)
        if (why.isEmpty() && attempts++ < 3) {
            separate = attempts % 2 == 1
            job = scope.launch { delay(700L * attempts); load(at) }
            return
        }
        state = State.FAILED
        reason = when (why) { "unavailable" -> "Ovaj snimak nije dostupan."; "captcha" -> "YouTube trenutno odbija zahteve. Pokušaj malo kasnije."; else -> "Izvor trenutno ne odgovara." }
    }
    fun retry() { attempts = 0; load(position) }

    /** The pictures that the player may switch between, for the log. */
    override fun onTracksChanged(tracks: Tracks) {
        val may = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { g -> (0 until g.length).filter { g.isTrackSelected(it) }.map { g.getTrackFormat(it) } }.maxByOrNull { it.height } ?: return
        android.util.Log.i("MediaCoreTV", "Best picture ${may.width}x${may.height} ${may.codecs}, memory ${budget(context) / 1024 / 1024} MB")
    }
    override fun onPlayerError(error: PlaybackException) = failed(error)
    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying; if (isPlaying && state == State.TIME) player.pause() }
    override fun onVideoSizeChanged(v: VideoSize) { if (v.height > 0) { android.util.Log.i("MediaCoreTV", "Picture ${v.width}x${v.height} ${player.videoFormat?.sampleMimeType}"); ratio = v.width * v.pixelWidthHeightRatio / v.height; height = v.height } }
    override fun onCues(group: CueGroup) { cues = group.cues.mapNotNull { it.text?.toString() }.joinToString("\n").trim() }
    override fun onPlaybackStateChanged(s: Int) {
        buffering = s == Player.STATE_BUFFERING
        if (s == Player.STATE_READY) attempts = 0
        if (s == Player.STATE_ENDED) {
            item?.let { Store.seen(Seen(it, length, length)) }
            // Nobody has touched the remote for three hours.
            if (!asleep && (Store.autoplay || Queue.program != null) && Queue.move(1)) start() else finish()
        }
    }

    fun toggle() { if (state == State.TIME) return; if (state == State.FAILED) retry() else if (player.playWhenReady) { player.pause(); remember() } else player.play() }
    fun seek(to: Long) { if (live) return; val at = to.coerceIn(0, maxOf(0, length - 1000)); position = at; player.seekTo(at) }
    fun next() { remember(); if (Queue.move(1)) start() }
    /** The first press returns to the beginning, the second one goes to the previous item. */
    fun previous() { if (!live && player.currentPosition > 8000) seek(0) else { remember(); if (Queue.move(-1)) start() } }
    /** Goes to a later item of the same queue. */
    fun ahead(by: Int) { remember(); if (Queue.move(by)) start() }
    fun jump(all: List<Entry>, at: Int, from: Long = -1) { remember(); Queue.set(all, at, from); start() }
    fun changeSpeed(s: Float) { speed = s; player.setPlaybackSpeed(s) }

    private fun remember() {
        val e = item ?: return
        if (state != State.PLAYING || e.kind != Kind.VIDEO) { if (e.kind != Kind.VIDEO && Store.history.firstOrNull()?.item?.url != e.url) Store.seen(Seen(e, 0, 0)); return }
        val total = length
        // A link or an old entry can be without details, which are known now.
        val full = media?.let { m -> Entry(e.title.ifBlank { m.title }, e.url, e.kind, e.author.ifBlank { m.author }, e.image.ifBlank { m.image }, if (e.seconds > 0) e.seconds else m.seconds, e.channel.ifBlank { m.channel }) } ?: e
        Store.seen(Seen(full, if (total > 0) player.currentPosition else 0, total))
    }

    private fun online(): Boolean {
        val m = context.getSystemService(ConnectivityManager::class.java)
        return m.getNetworkCapabilities(m.activeNetwork ?: return false)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    /** Returns the place where playback stopped. */
    fun close(): Long {
        val at = if (state == State.PLAYING) player.currentPosition else position
        remember()
        count()
        closed = true
        job?.cancel()
        session.release()
        player.release()
        return at
    }
}
