package com.myframe.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.os.StatFs
import com.myframe.tv.core.MediaKind
import com.myframe.tv.core.StickLimits
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Why an art update brought nothing. Each one has a plain explanation and a fix (see [UpdateProblem.title]). */
enum class UpdateProblem {
    NO_NETWORK, NO_INTERNET, MUSEUMS_DOWN, STORAGE_FULL, ALL_PROTECTED, UNKNOWN;

    val title: String
        get() = when (this) {
            NO_NETWORK -> "Not connected to Wi-Fi"
            NO_INTERNET -> "Wi-Fi is on, but there is no internet"
            MUSEUMS_DOWN -> "The museums are not answering"
            STORAGE_FULL -> "The TV box is out of space"
            ALL_PROTECTED -> "No room for new paintings"
            UNKNOWN -> "New paintings could not be downloaded"
        }

    val howToFix: String
        get() = when (this) {
            NO_NETWORK -> "The TV box is not connected to a network. Open Wi-Fi settings, choose your home Wi-Fi, then press Retry."
            NO_INTERNET -> "The TV box is on the network but cannot reach the internet. Check that other devices are online, or switch the router off and on again, then press Retry."
            MUSEUMS_DOWN -> "The museum servers are busy or under maintenance. Nothing is wrong with the TV box. MyFrame tries again by itself every 30 minutes, or press Retry."
            STORAGE_FULL -> "There is not enough free space for new paintings. Delete some photos you no longer need, then press Retry."
            ALL_PROTECTED -> "Every downloaded painting is a favourite or in a collection, so none can be swapped for a new one. Remove a few from favourites or collections, then press Retry."
            UNKNOWN -> "Something unexpected went wrong. Press Retry. If it keeps happening, restart the TV box."
        }

    /** Problems the user can fix by connecting the box to a network. */
    val needsWifi: Boolean get() = this == NO_NETWORK || this == NO_INTERNET
}

/** What the art updater did last, for Settings and the Home screen. Saved, so it survives a restart. */
data class ArtUpdateStatus(
    val running: Boolean = false,
    val lastAttemptAt: Long = 0,
    val lastSuccessAt: Long = 0,
    val lastAdded: Int = 0,
    val problem: UpdateProblem? = null,
    val detail: String = "",
)

/** One painting a museum offers, before anything is downloaded. */
data class ArtCandidate(
    val title: String,
    val artist: String,
    val date: String,
    val credit: String,
    val pageUrl: String,
    val imageUrl: String,
    /** Year the work was finished, when the museum says; used to keep the collection classical. */
    val endYear: Int?,
)

/** A candidate whose details may need one more request. [key] is its page URL, known before that request. */
class Pending(val key: String, val load: () -> ArtCandidate?)

/** A museum with an open-access (public domain / CC0) collection API that needs no key. */
interface ArtSource {
    val name: String
    /** A random batch from the museum's public-domain paintings. Throws if the museum cannot be reached. */
    fun batch(net: ArtUpdater.Net, size: Int): List<Pending>
}

/**
 * Adds new public-domain paintings over Wi-Fi from three museums (The Met, the Art Institute of Chicago and the
 * Cleveland Museum of Art), at most once a day, and retires the oldest downloaded ones once [MAX_DOWNLOADED] is
 * reached or space runs low, so the collection keeps changing without filling the stick.
 * Favourites and works in any collection are never retired. Only classical, representational work is added
 * (see [isClassic]), so no abstract art arrives.
 *
 * Every attempt records an [ArtUpdateStatus]. A failure says why ([UpdateProblem]) and is retried
 * after [RETRY_MS], or as soon as the box reconnects to a network.
 */
class ArtUpdater(
    private val context: Context,
    private val repo: MediaRepository,
    private val importer: MediaImporter,
    private val enabled: () -> Boolean = { true },
) {
    private val prefs = context.getSharedPreferences("art_updater", Context.MODE_PRIVATE)
    private val gate = kotlinx.coroutines.sync.Mutex()
    private val net = Net()
    private val sources: List<ArtSource> = listOf(MetSource(prefs), ChicagoSource(prefs), ClevelandSource(prefs))

    private val _status = MutableStateFlow(loadStatus())
    val status: StateFlow<ArtUpdateStatus> = _status

    /**
     * Runs when due: a day after the last success, or [RETRY_MS] after a failure.
     * [afterReconnect] skips the failure wait, because a network that just came back is worth trying at once.
     * Returns how many works were added.
     */
    suspend fun runIfDue(now: Long = System.currentTimeMillis(), afterReconnect: Boolean = false): Int {
        if (!enabled()) return 0
        val s = _status.value
        if (now - s.lastSuccessAt < INTERVAL_MS && s.problem == null) return 0
        if (s.problem != null && !afterReconnect && now - s.lastAttemptAt < RETRY_MS) return 0
        return run(now) ?: 0
    }

    /** Runs straight away, whatever the schedule says (the Retry and "Get new paintings now" buttons). */
    suspend fun runNow(): Int? = run(System.currentTimeMillis())

    /** Returns the number added, or null when the run failed (the reason is in [status]). */
    private suspend fun run(now: Long): Int? {
        if (gate.isLocked) return null
        return gate.withLock {
            _status.value = _status.value.copy(running = true)
            val outcome = try {
                attempt()
            } catch (e: Exception) {
                android.util.Log.w("MyFrame", "Art update failed", e)
                Failure(classify(e), e.message.orEmpty())
            }
            val next = when (outcome) {
                is Added -> ArtUpdateStatus(lastAttemptAt = now, lastSuccessAt = now, lastAdded = outcome.count)
                is Failure -> _status.value.copy(running = false, lastAttemptAt = now, problem = outcome.problem, detail = outcome.detail.take(200))
            }
            saveStatus(next)
            _status.value = next
            (outcome as? Added)?.count
        }
    }

    private sealed interface Outcome
    private data class Added(val count: Int) : Outcome
    private data class Failure(val problem: UpdateProblem, val detail: String = "") : Outcome

    private suspend fun attempt(): Outcome {
        if (!hasNetwork()) return Failure(UpdateProblem.NO_NETWORK)
        return fetchNew(MAX_PER_RUN)
    }

    private fun hasNetwork(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.activeNetwork != null
    }

    private suspend fun fetchNew(limit: Int): Outcome = withContext(Dispatchers.IO) {
        val have = repo.media.everyOfKind(MediaKind.ART)
        // Works already shown or retired are not offered again, so a hidden painting cannot return after its row is gone.
        val known = have.mapTo(HashSet()) { it.sourceUrl }.also { it += retiredUrls(); it += hiddenUrls() }

        // Ask every museum for a batch. One museum being down does not stop the others, and a museum that asked
        // us to slow down (HTTP 429/503) is left alone until its wait is over.
        val errors = mutableListOf<Throwable>()
        val ready = sources.filter { blockedUntil(it.name) <= System.currentTimeMillis() }
        if (ready.isEmpty()) return@withContext Failure(UpdateProblem.MUSEUMS_DOWN, "The museums asked MyFrame to wait before asking again.")
        val batches = ready.shuffled().mapNotNull { source ->
            runCatching { source.batch(net, CANDIDATES).map { source.name to it } }
                .onFailure { errors += it; noteThrottle(source.name, it); android.util.Log.w("MyFrame", "${source.name} unavailable", it) }
                .getOrNull()
        }
        if (batches.isEmpty()) return@withContext Failure(classifyAll(errors), errors.firstOrNull()?.message.orEmpty())

        var added = 0
        var downloadErrors = 0
        var lastError: Throwable? = null
        val throttled = HashSet<String>()
        fun failed(source: String, e: Throwable) {
            lastError = e
            downloadErrors++
            if (noteThrottle(source, e)) throttled += source
        }
        for ((source, pending) in interleave(batches)) {
            if (added >= limit) break
            if (source in throttled || pending.key in known) continue
            val c = runCatching { pending.load() }.onFailure { failed(source, it) }.getOrNull() ?: continue
            if (c.imageUrl.isBlank() || c.pageUrl in known || !isClassic(c.artist, c.endYear)) continue
            known += c.pageUrl
            // Open the picture first. Nothing is retired until a healthy image is actually in hand, so a refused
            // connection, an HTTP error or a bad image never shrinks the library.
            // null: the image is larger than any painting needs to be. Skipped quietly; that is not a network problem.
            // Stage the download in a temp file and check it: a usable JPEG/PNG/WebP that is not already here.
            // Only a picture that passes all of that may cause anything to be retired.
            val staged = File(context.cacheDir, "art-pending.tmp")
            val fetched = try { stageImage(c.imageUrl, staged) } catch (e: Exception) { failed(source, e); false }
            if (!fetched) { staged.delete(); continue }
            if (!usablePicture(staged)) { staged.delete(); continue }
            if (repo.media.bySha(sha256Hex(staged)) != null) { staged.delete(); continue }
            // Short of space: make room by retiring the oldest unprotected downloads, now that the picture is verified.
            if (lowOnSpace()) makeRoom()
            if (!hasRoom()) {
                staged.delete()
                if (added == 0) return@withContext Failure(if (lowOnSpace()) UpdateProblem.STORAGE_FULL else UpdateProblem.ALL_PROTECTED)
                break
            }
            val result = try {
                importer.import(FileInputStream(staged), "${c.title}.jpg", "art")
            } finally {
                staged.delete()
            }
            when (result) {
                is ImportResult.Added -> {
                    repo.media.update(
                        result.media.copy(
                            kind = MediaKind.ART, title = c.title, artist = c.artist, dateText = c.date,
                            credit = c.credit, sourceUrl = c.pageUrl,
                        ),
                    )
                    added++
                    // Retire only after a new painting was really stored, so a failed download never shrinks the library.
                    retire()
                }
                is ImportResult.Rejected -> when (result.reason) {
                    // The connection broke while the picture was arriving: a network failure, not a bad picture.
                    ImportResult.Reason.IO -> failed(source, IOException(result.detail.ifBlank { "Download interrupted" }))
                    ImportResult.Reason.NO_SPACE -> if (!makeRoom()) {
                        if (added == 0) return@withContext Failure(UpdateProblem.STORAGE_FULL)
                        break
                    }
                    // Too large, damaged or an unusual format: skip this one and try the next painting.
                    else -> Unit
                }
                is ImportResult.Duplicate -> Unit
            }
        }
        when {
            added > 0 -> Added(added)
            // Every download failed: the connection dropped half-way, or the image servers are down.
            downloadErrors > 0 && lastError != null -> Failure(classify(lastError), lastError.message.orEmpty())
            // The museums answered but everything offered was already here: not a problem, try again tomorrow.
            else -> Added(0)
        }
    }

    /** Downloads [url] into [dest], refusing anything over [MAX_IMAGE_BYTES] even when the server sends no length. */
    private fun stageImage(url: String, dest: File): Boolean {
        val ins = openImage(url) ?: return false
        ins.use { input ->
            dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_IMAGE_BYTES) throw IOException("Image too large")
                    out.write(buf, 0, n)
                }
            }
        }
        return true
    }

    /** True for a picture the importer can store: a JPEG, PNG or WebP that decodes to a real size. */
    private fun usablePicture(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (!(o.outWidth > 0 && o.outHeight > 0 && o.outMimeType in setOf("image/jpeg", "image/png", "image/webp"))) return false
        // A valid header is not enough: the whole picture must decode, or it would be rejected after eviction.
        // Sampled down so the check itself stays small in memory.
        val full = BitmapFactory.Options().apply { inSampleSize = 4 }
        val bmp = BitmapFactory.decodeFile(f.path, full) ?: return false
        bmp.recycle()
        return true
    }

    private fun sha256Hex(f: File): String =
        MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    /** Works the user placed in any collection are protected from retirement, like favourites. */
    private suspend fun protectedIds(): Set<Long> = repo.media.inUserAlbums().toHashSet()

    private fun freeBytes(): Long = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    private fun lowOnSpace(): Boolean = freeBytes() < LOW_SPACE_BYTES

    /**
     * Retires the oldest unprotected downloads, one at a time, until free space is back above [LOW_SPACE_BYTES]
     * plus [HEADROOM_BYTES] or nothing more may be retired. Counts bytes, not paintings, so big new arrivals
     * cannot slowly eat the reserve. Returns true if anything was freed.
     */
    private suspend fun makeRoom(): Boolean {
        var freed = false
        while (freeBytes() < LOW_SPACE_BYTES + HEADROOM_BYTES) {
            val downloaded = repo.media.everyOfKind(MediaKind.ART).filter { !it.isAsset }
            val victim = oldestRetirable(downloaded, 1, protectedIds()).firstOrNull() ?: break
            val removed = repo.retireDownloaded(listOf(victim.id))
            if (removed.isEmpty()) break
            rememberHidden(removed.filter { it.hidden }.map { it.sourceUrl })
            rememberRetired(removed.filter { !it.hidden }.map { it.sourceUrl })
            freed = true
        }
        return freed
    }

    private fun blockedUntil(source: String): Long = prefs.getLong("blockedUntil_$source", 0L)

    /** Records a museum's request to slow down (HTTP 429 or 503). Returns true if [e] was one. */
    private fun noteThrottle(source: String, e: Throwable): Boolean {
        val err = e as? HttpError ?: return false
        if (err.code != 429 && err.code != 503) return false
        val wait = maxOf(RETRY_MS, (err.retryAfterSec ?: 0L) * 1000L).coerceAtMost(INTERVAL_MS)
        prefs.edit().putLong("blockedUntil_$source", System.currentTimeMillis() + wait).apply()
        return true
    }

    /** True when one more painting can be added: below the cap with space to spare, or something older can be retired. */
    private suspend fun hasRoom(): Boolean {
        val downloaded = repo.media.everyOfKind(MediaKind.ART).filter { !it.isAsset }
        return canAdd(downloaded, protectedIds(), lowOnSpace())
    }

    /**
     * Keeps at most [MAX_DOWNLOADED] downloaded paintings (fewer when space runs low) by removing the oldest ones
     * that are not favourites and not in a collection. Their source URLs are remembered so they are not downloaded straight back.
     */
    private suspend fun retire() {
        val downloaded = repo.media.everyOfKind(MediaKind.ART).filter { !it.isAsset }
        if (lowOnSpace()) makeRoom()
        val excess = downloaded.size - MAX_DOWNLOADED
        if (excess <= 0) return
        val victims = oldestRetirable(downloaded, excess, protectedIds())
        if (victims.isEmpty()) return
        val removed = repo.retireDownloaded(victims.map { it.id })
        // A work the user hid is remembered for good (it is a decision, and there are few of them).
        // Others only need to stay out of the next few thousand candidates, so that list is capped.
        rememberHidden(removed.filter { it.hidden }.map { it.sourceUrl })
        rememberRetired(removed.filter { !it.hidden }.map { it.sourceUrl })
    }

    private fun retiredUrls(): Set<String> =
        prefs.getString("retired", "").orEmpty().split('\n').filter { it.isNotBlank() }.toHashSet()

    private fun hiddenUrls(): Set<String> =
        prefs.getString("hidden", "").orEmpty().split('\n').filter { it.isNotBlank() }.toHashSet()

    private fun rememberHidden(urls: List<String>) {
        val add = urls.filter { it.isNotBlank() }
        if (add.isEmpty()) return
        prefs.edit().putString("hidden", (hiddenUrls() + add).joinToString("\n")).apply()
    }

    private fun rememberRetired(urls: List<String>) {
        val all = (prefs.getString("retired", "").orEmpty().split('\n').filter { it.isNotBlank() } + urls.filter { it.isNotBlank() })
            .distinct().takeLast(MAX_REMEMBERED)
        prefs.edit().putString("retired", all.joinToString("\n")).apply()
    }

    private fun loadStatus(): ArtUpdateStatus {
        val problem = prefs.getString("problem", null)?.let { name -> UpdateProblem.entries.firstOrNull { it.name == name } }
        return ArtUpdateStatus(
            lastAttemptAt = prefs.getLong("lastAttempt", 0L),
            // "lastRun" is the success time saved by versions before 1.2.0.
            lastSuccessAt = prefs.getLong("lastSuccess", prefs.getLong("lastRun", 0L)),
            lastAdded = prefs.getInt("lastAdded", 0),
            problem = problem,
            detail = prefs.getString("detail", "").orEmpty(),
        )
    }

    private fun saveStatus(s: ArtUpdateStatus) {
        prefs.edit()
            .putLong("lastAttempt", s.lastAttemptAt).putLong("lastSuccess", s.lastSuccessAt).putInt("lastAdded", s.lastAdded)
            .putString("problem", s.problem?.name).putString("detail", s.detail)
            .apply()
    }

    /** The returned stream closes the connection with it. Any failure on the way disconnects right here. */
    private fun openImage(url: String): InputStream? {
        val c = net.open(url, readTimeout = 30_000)
        try {
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw HttpError(code, retryAfter(c))
            if (c.contentLengthLong > MAX_IMAGE_BYTES) {
                c.disconnect()
                return null
            }
            val body = c.inputStream
            return object : java.io.FilterInputStream(body) {
                override fun close() {
                    try { super.close() } finally { c.disconnect() }
                }
            }
        } catch (e: Exception) {
            c.errorStream?.runCatching { close() }
            c.disconnect()
            throw e
        }
    }

    /** A museum answered with an HTTP error. [retryAfterSec] is its Retry-After header, when it sent one in seconds. */
    class HttpError(val code: Int, val retryAfterSec: Long? = null) : IOException("HTTP $code")

    /** Small HTTP helper shared by the sources. */
    class Net {
        fun open(url: String, readTimeout: Int = 15_000, headers: Map<String, String> = emptyMap()): HttpURLConnection {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = readTimeout
            c.setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            return c
        }

        fun text(url: String, headers: Map<String, String> = emptyMap()): String {
            val c = open(url, headers = headers)
            try {
                val code = c.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw HttpError(code, retryAfter(c))
                return c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }

        fun json(url: String, headers: Map<String, String> = emptyMap()) = JSONObject(text(url, headers))
    }

    companion object {
        internal fun retryAfter(c: HttpURLConnection): Long? = c.getHeaderField("Retry-After")?.trim()?.toLongOrNull()

        /** Extra free space [makeRoom] aims for above [LOW_SPACE_BYTES], so one large painting cannot hit the reserve. */
        const val HEADROOM_BYTES = 64L * 1024 * 1024
        const val USER_AGENT = "MyFrame/1.3 (TV art frame)"
        const val INTERVAL_MS = 24 * 60 * 60 * 1000L
        /** After a failure, the next automatic attempt waits this long (or until the network comes back). */
        const val RETRY_MS = 30 * 60 * 1000L
        const val MAX_PER_RUN = 30
        /** About 1 GB at roughly 1 MB per painting. Fewer are kept when free space runs low (see [LOW_SPACE_BYTES]). */
        const val MAX_DOWNLOADED = 1000
        /** Below this much free space, each new painting replaces an old one instead of adding to the total. */
        val LOW_SPACE_BYTES = StickLimits.STORAGE_RESERVE_BYTES + 512L * 1024 * 1024
        const val CANDIDATES = 100
        const val MAX_IMAGE_BYTES = 30L * 1024 * 1024
        /** How many retired source URLs are remembered (tens of KB). */
        const val MAX_REMEMBERED = 3000
        /** Works finished up to this year are classical enough even when the painter is not on [REPRESENTATIONAL]. */
        const val CLASSIC_UNTIL = 1890

        /** Painters whose later work is still recognisably representational. */
        val REPRESENTATIONAL = listOf(
            "Monet", "Renoir", "Degas", "Cézanne", "Cezanne", "Van Gogh", "Vermeer", "Rembrandt", "Sargent", "Manet",
            "Pissarro", "Sisley", "Morisot", "Cassatt", "Corot", "Turner", "Constable", "Friedrich", "Hokusai", "Hiroshige",
            "Bierstadt", "Frederic Edwin Church", "Winslow Homer", "Gainsborough", "Reynolds", "Canaletto", "Watteau",
            "Fragonard", "Chardin", "Bruegel", "Leutze", "Thomas Cole", "Hals", "Ruisdael", "Gauguin", "Seurat",
            "Caillebotte", "Whistler", "Eakins", "Sorolla", "Zorn", "Bonnard", "Vuillard", "Toulouse-Lautrec", "Signac",
            "Childe Hassam", "Twachtman", "Inness", "Moran", "Remington", "Tanner", "Waterhouse", "Alma-Tadema", "Bouguereau",
            "Millet", "Courbet", "Fantin-Latour", "Boudin", "Guillaumin", "Kroyer", "Krøyer", "Larsson", "Hammershøi",
            "Repin", "Levitan", "Shishkin", "Aivazovsky", "Klimt", "Mucha", "Sargent", "Chase", "Benson", "Tarbell",
        )

        /** Classical enough for MyFrame: by a listed painter, or finished by [CLASSIC_UNTIL]. */
        fun isClassic(artist: String, endYear: Int?): Boolean =
            REPRESENTATIONAL.any { artist.contains(it, ignoreCase = true) } || (endYear != null && endYear in 1..CLASSIC_UNTIL)

        /** Takes one from each list in turn, so every museum is represented in a run. */
        fun <T> interleave(lists: List<List<T>>): List<T> {
            val out = ArrayList<T>(lists.sumOf { it.size })
            val longest = lists.maxOfOrNull { it.size } ?: 0
            for (i in 0 until longest) lists.forEach { if (i < it.size) out += it[i] }
            return out
        }

        /** Maps a network failure to something the user can act on. */
        fun classify(e: Throwable): UpdateProblem = when (e) {
            is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketTimeoutException, is SSLException -> UpdateProblem.NO_INTERNET
            is HttpError -> UpdateProblem.MUSEUMS_DOWN
            is IOException -> UpdateProblem.NO_INTERNET
            is org.json.JSONException -> UpdateProblem.MUSEUMS_DOWN
            else -> UpdateProblem.UNKNOWN
        }

        /** All museums failed: if any failure was a connection problem, the internet is the likely cause. */
        fun classifyAll(errors: List<Throwable>): UpdateProblem {
            val kinds = errors.map { classify(it) }
            return when {
                kinds.isEmpty() -> UpdateProblem.UNKNOWN
                UpdateProblem.NO_INTERNET in kinds -> UpdateProblem.NO_INTERNET
                kinds.all { it == UpdateProblem.MUSEUMS_DOWN } -> UpdateProblem.MUSEUMS_DOWN
                else -> kinds.first()
            }
        }

        /** The [count] oldest works that may be retired: never a favourite, never one in [protectedIds]. Oldest = smallest id. */
        fun oldestRetirable(downloaded: List<Media>, count: Int, protectedIds: Set<Long> = emptySet()): List<Media> =
            downloaded.filter { !it.favorite && it.id !in protectedIds }.sortedBy { it.id }.take(count.coerceAtLeast(0))

        /** One more painting fits below the cap with space to spare, or when an older one may be retired to make room. */
        fun canAdd(downloaded: List<Media>, protectedIds: Set<Long> = emptySet(), lowSpace: Boolean = false): Boolean =
            (downloaded.size < MAX_DOWNLOADED && !lowSpace) || oldestRetirable(downloaded, 1, protectedIds).isNotEmpty()
    }
}

/** org.json turns JSON null into the text "null"; this returns "" instead. */
private fun JSONObject.str(key: String): String = optString(key).takeIf { it != "null" }.orEmpty()

/** The Met's European Paintings department (CC0). Details need one request per work. */
private class MetSource(private val prefs: android.content.SharedPreferences) : ArtSource {
    override val name = "The Met"
    override fun batch(net: ArtUpdater.Net, size: Int): List<Pending> {
        val total = prefs.getInt("total", 0)
        val offset = if (total > size) kotlin.random.Random.nextInt(total - size) else 0
        val page = net.json("$SEARCH&limit=$size&offset=$offset")
        prefs.edit().putInt("total", page.optInt("total")).apply()
        val ids = page.optJSONArray("objectIDs") ?: return emptyList()
        return (0 until ids.length()).map { ids.getLong(it) }.shuffled().map { id ->
            Pending("https://www.metmuseum.org/art/collection/search/$id") {
                val o = net.json("$BASE/objects/$id")
                if (!o.optBoolean("isPublicDomain")) return@Pending null
                ArtCandidate(
                    title = o.str("title"), artist = o.str("artistDisplayName"), date = o.str("objectDate"),
                    credit = o.str("creditLine"), pageUrl = o.str("objectURL").ifBlank { "https://www.metmuseum.org/art/collection/search/$id" },
                    imageUrl = o.str("primaryImage"), endYear = o.optInt("objectEndDate", 0).takeIf { it != 0 },
                )
            }
        }
    }

    companion object {
        const val BASE = "https://collectionapi.metmuseum.org/public/collection/v1"
        /** European Paintings (department 11), public domain, with an image. */
        const val SEARCH = "https://collectionapi.metmuseum.org/public/collection/v1.1/search?isPublicDomain=true&hasImages=true&departmentId=11&q=painting"
    }
}

/** Art Institute of Chicago: public-domain paintings (CC0 data, IIIF images). */
private class ChicagoSource(private val prefs: android.content.SharedPreferences) : ArtSource {
    override val name = "Art Institute of Chicago"
    override fun batch(net: ArtUpdater.Net, size: Int): List<Pending> {
        // The search API pages at most 10,000 results deep.
        val pages = prefs.getInt("aicPages", 1).coerceIn(1, 10_000 / size)
        val page = kotlin.random.Random.nextInt(pages) + 1
        val res = net.json("$SEARCH&limit=$size&page=$page", HEADERS)
        prefs.edit().putInt("aicPages", res.optJSONObject("pagination")?.optInt("total_pages", 1) ?: 1).apply()
        val data = res.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { i ->
            val o = data.getJSONObject(i)
            val imageId = o.optString("image_id").takeIf { it.isNotBlank() && it != "null" } ?: return@mapNotNull null
            val pageUrl = "https://www.artic.edu/artworks/${o.optLong("id")}"
            val c = ArtCandidate(
                title = o.str("title"), artist = o.str("artist_title"),
                date = o.str("date_display"), credit = "Art Institute of Chicago. " + o.str("credit_line"),
                pageUrl = pageUrl, imageUrl = "https://www.artic.edu/iiif/2/$imageId/full/1686,/0/default.jpg",
                endYear = o.optInt("date_end", 0).takeIf { it != 0 },
            )
            Pending(pageUrl) { c }
        }.shuffled()
    }

    companion object {
        private val HEADERS = mapOf("AIC-User-Agent" to ArtUpdater.USER_AGENT)
        const val SEARCH = "https://api.artic.edu/api/v1/artworks/search" +
            "?query%5Bbool%5D%5Bmust%5D%5B0%5D%5Bterm%5D%5Bis_public_domain%5D=true" +
            "&query%5Bbool%5D%5Bmust%5D%5B1%5D%5Bterm%5D%5Bartwork_type_title.keyword%5D=Painting" +
            "&fields=id,title,artist_title,date_display,date_end,credit_line,image_id"
    }
}

/** Cleveland Museum of Art Open Access: CC0 paintings with print-size images. */
private class ClevelandSource(private val prefs: android.content.SharedPreferences) : ArtSource {
    override val name = "Cleveland Museum of Art"
    override fun batch(net: ArtUpdater.Net, size: Int): List<Pending> {
        val total = prefs.getInt("cmaTotal", 0)
        val skip = if (total > size) kotlin.random.Random.nextInt(total - size) else 0
        val res = net.json("$SEARCH&limit=$size&skip=$skip")
        prefs.edit().putInt("cmaTotal", res.optJSONObject("info")?.optInt("total", 0) ?: 0).apply()
        val data = res.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { i ->
            val o = data.getJSONObject(i)
            val images = o.optJSONObject("images")
            val image = images?.optJSONObject("print")?.optString("url").orEmpty()
                .ifBlank { images?.optJSONObject("web")?.optString("url").orEmpty() }
            if (image.isBlank()) return@mapNotNull null
            val creator = o.optJSONArray("creators")?.optJSONObject(0)?.str("description").orEmpty()
            val pageUrl = o.str("url").ifBlank { return@mapNotNull null }
            val c = ArtCandidate(
                title = o.str("title"), artist = creator.substringBefore(" ("),
                date = o.str("creation_date"), credit = "Cleveland Museum of Art. " + o.str("credit_line"),
                pageUrl = pageUrl, imageUrl = image, endYear = o.optInt("creation_date_latest", 0).takeIf { it != 0 },
            )
            Pending(pageUrl) { c }
        }.shuffled()
    }

    companion object {
        const val SEARCH = "https://openaccess-api.clevelandart.org/api/artworks/?cc0&has_image=1&type=Painting"
    }
}
