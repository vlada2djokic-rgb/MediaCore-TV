package rs.mediacore.tv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent

import android.media.tv.TvContract.WatchNextPrograms as Row
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Started videos in the "continue watching" row on the home screen of the television. */
object HomeRow {
    const val CONTINUE = "rs.mediacore.tv.CONTINUE"
    private const val LIMIT = 5
    private val prefs by lazy { App.app.getSharedPreferences("app", 0) }
    private val lock = Mutex()
    private val state by lazy { mutableStateOf(prefs.getBoolean("row", true)) }
    val on get() = state.value

    fun choose(next: Boolean) { state.value = next; prefs.edit().putBoolean("row", next).apply(); refresh() }

    /** Brings the row in line with the history. Boxes without a television provider have no such row. */
    fun refresh() {
        val wanted = if (on) Store.history.filter { it.unfinished }.take(LIMIT) else emptyList()
        App.scope.launch(Dispatchers.IO) { lock.withLock { runCatching { write(App.app, wanted) }.onFailure { Log.i("MediaCoreTV", "No home row: $it") } } }
    }

    class Known(val row: Long, val time: Long, val visible: Boolean)
    fun known(c: Context): Map<String, Known> = HashMap<String, Known>().also { map ->
        c.contentResolver.query(Row.CONTENT_URI, arrayOf(Row._ID, Row.COLUMN_INTERNAL_PROVIDER_ID, Row.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, Row.COLUMN_BROWSABLE), null, null, null)?.use {
            while (it.moveToNext()) map[it.getString(1).orEmpty()] = Known(it.getLong(0), it.getLong(2), it.getInt(3) != 0)
        }
    }

    fun write(c: Context, wanted: List<Seen>) {
        val old = known(c)
        val r = c.contentResolver
        fun remove(k: Known) = r.delete(ContentUris.withAppendedId(Row.CONTENT_URI, k.row), null, null)
        old.filterKeys { url -> wanted.none { it.item.url == url } }.values.forEach { remove(it) }
        wanted.forEach { s ->
            val k = old[s.item.url]
            when {
                k == null -> r.insert(Row.CONTENT_URI, values(c, s))
                // The person removed the item from the row. It returns only after it is played again.
                !k.visible -> if (s.time > k.time) { remove(k); r.insert(Row.CONTENT_URI, values(c, s)) }
                s.time != k.time -> r.update(ContentUris.withAppendedId(Row.CONTENT_URI, k.row), values(c, s), null, null)
            }
        }
    }

    private fun values(c: Context, s: Seen) = ContentValues().apply {
        val e = s.item
        put(Row.COLUMN_TYPE, Row.TYPE_CLIP)
        put(Row.COLUMN_WATCH_NEXT_TYPE, Row.WATCH_NEXT_TYPE_CONTINUE)
        put(Row.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, s.time)
        put(Row.COLUMN_TITLE, e.title)
        put(Row.COLUMN_SHORT_DESCRIPTION, e.author)
        if (e.image.isNotEmpty()) put(Row.COLUMN_POSTER_ART_URI, e.image)
        put(Row.COLUMN_POSTER_ART_ASPECT_RATIO, Row.ASPECT_RATIO_16_9)
        put(Row.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, s.at.toInt())
        put(Row.COLUMN_DURATION_MILLIS, s.length.toInt())
        put(Row.COLUMN_INTERNAL_PROVIDER_ID, e.url)
        put(Row.COLUMN_INTENT_URI, Intent(c, Main::class.java).setAction(CONTINUE).putExtra("url", e.url).toUri(Intent.URI_INTENT_SCHEME))
    }
}
