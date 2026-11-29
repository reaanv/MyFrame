package com.myframe.tv.data

import android.content.Context
import android.graphics.BitmapFactory
import android.os.StatFs
import androidx.exifinterface.media.ExifInterface
import com.myframe.tv.core.AppJson
import com.myframe.tv.core.AppSettings
import com.myframe.tv.core.FrameConfig
import com.myframe.tv.core.FrameStyle
import com.myframe.tv.core.MediaKind
import com.myframe.tv.core.MediaSource
import com.myframe.tv.core.PlayOrder
import com.myframe.tv.core.PlaybackConfig
import com.myframe.tv.core.PlaylistBuilder
import com.myframe.tv.core.ScaleMode
import com.myframe.tv.core.Source
import com.myframe.tv.core.SourceType
import com.myframe.tv.core.StickLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max

/** Persistent app-wide settings, held in memory and written through on every change. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = state
    val value: AppSettings get() = state.value

    private fun load(): AppSettings = prefs.getString("json", null)
        ?.let { runCatching { AppJson.decodeFromString(AppSettings.serializer(), it) }.getOrNull() }
        ?: AppSettings()

    fun update(block: (AppSettings) -> AppSettings) {
        val next = block(state.value)
        state.value = next
        prefs.edit().putString("json", AppJson.encodeToString(AppSettings.serializer(), next)).apply()
    }
}

@Serializable
private data class ArtEntry(
    val file: String, val title: String, val artist: String = "", val date: String = "",
    val width: Int, val height: Int, val credit: String = "", val license: String = "", val source: String = "",
)

@Serializable
private data class ArtCatalog(val version: Int = 1, val items: List<ArtEntry> = emptyList())

data class StorageInfo(val freeBytes: Long, val totalBytes: Long, val photoBytes: Long, val cacheBytes: Long, val photos: Int, val art: Int)

class MediaRepository(
    private val context: Context,
    val db: AppDatabase,
    val images: ImageStore,
) : MediaSource<Media> {
    val media: MediaDao = db.media()
    val albums: AlbumDao = db.albums()
    val presets: PresetDao = db.presets()

    /** Counts automatic retirements, so a running slideshow can rebuild its playlist when works disappear. */
    val retirements = kotlinx.coroutines.flow.MutableStateFlow(0)

    /**
     * One lock for every change to stored picture files. Files are named by content hash, so an import and a
     * deletion can target the same path; holding this lock makes "check, write or delete, update rows" atomic.
     */
    val storageGate = Mutex()

    /** Deletes [m]'s file unless another row still uses it. Call only while holding [storageGate]. */
    private suspend fun deleteFileIfUnused(m: Media) {
        images.forget(m)
        if (media.countByUri(m.uri) == 0) runCatching { File(m.uri).delete() }
    }

    /** Idempotent first-run setup: bundled artwork, the built-in modes and the sample presets. */
    /** Serialises seeding: the activity and the screensaver service may both call [ensureSeeded] at once. Kept apart from [storageGate]. */
    private val seedGate = Mutex()

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        seedGate.withLock {
            seedArt()
            seedDefaults()
        }
    }

    private suspend fun seedArt() {
        val text = runCatching { context.assets.open("art/catalog.json").bufferedReader().use { it.readText() } }.getOrNull() ?: return
        val catalog = runCatching { AppJson.decodeFromString(ArtCatalog.serializer(), text) }.getOrNull() ?: return
        val prefs = context.getSharedPreferences("seed", Context.MODE_PRIVATE)
        if (prefs.getInt("artVersion", 0) == catalog.version && media.count(MediaKind.ART) > 0) return
        val now = System.currentTimeMillis()
        for (a in catalog.items) {
            // sha256 is unique, so re-running after an update only adds the new works.
            media.insert(
                Media(
                    kind = MediaKind.ART, title = a.title, artist = a.artist, dateText = a.date,
                    credit = listOf(a.credit, a.license).filter { it.isNotBlank() }.joinToString(" · "),
                    sourceUrl = a.source, uri = "asset:art/${a.file}", width = a.width, height = a.height,
                    addedAt = now, sha256 = "asset:${a.file}", origin = "bundled", fileName = a.file,
                )
            )
        }
        // Works dropped from the bundle would otherwise linger as rows pointing at a missing asset.
        val current = catalog.items.map { "asset:art/${it.file}" }.toSet()
        media.delete(media.bundled().filter { it.uri !in current }.map { it.id })
        // A bundled picture can be re-cropped in an update: refresh its size and drop the cached copies of the old file.
        val byUri = catalog.items.associateBy { "asset:art/${it.file}" }
        for (row in media.bundled()) {
            val a = byUri[row.uri] ?: continue
            if (row.width != a.width || row.height != a.height) {
                images.forget(row)
                media.update(row.copy(width = a.width, height = a.height))
            }
        }
        prefs.edit().putInt("artVersion", catalog.version).apply()
    }

    private suspend fun seedDefaults() {
        val now = System.currentTimeMillis()
        // 1.3.0: Art Mode fills the whole screen with no frame. Applied once to existing installs, after which the user's own choice wins.
        val seedPrefs = context.getSharedPreferences("seed", Context.MODE_PRIVATE)
        if (!seedPrefs.getBoolean("artFullScreen14", false)) {
            // 1.4.0: every preset that shows only paintings is full-screen with no frame, blurred backdrop at the edges.
            // Mixed and photo presets keep their own frames. Applied once; afterwards the user's own choice wins.
            presets.listAll().forEach { p ->
                val c = p.config
                if (c.sources.isNotEmpty() && c.sources.all { it.type == SourceType.ALL_ART }) {
                    presets.update(p.with(c.copy(scaleMode = ScaleMode.FILL, frame = FrameConfig.of(FrameStyle.BORDERLESS), blurBackground = true)))
                }
            }
            seedPrefs.edit().putBoolean("artFullScreen14", true).apply()
        }
        // 1.4.0: downloads from before the reviewed art list were never looked at. Remove them once. Favourites and anything in
        // a collection stay; so do bundled pieces (those were reviewed). New art now comes only from the reviewed manifest.
        if (!seedPrefs.getBoolean("wipeUnreviewed14", false)) {
            val keep = media.inUserAlbums().toHashSet()
            val victims = media.everyOfKind(MediaKind.ART).filter { !it.isAsset && !it.favorite && it.id !in keep }.map { it.id }
            if (victims.isNotEmpty()) retireDownloaded(victims)
            seedPrefs.edit().putBoolean("wipeUnreviewed14", true).apply()
        }
        // 1.4.0: remove frames and mats from every existing preset once; later user choices are preserved.
        if (!seedPrefs.getBoolean("noFrames14", false)) {
            presets.listAll().forEach { p ->
                presets.update(p.with(p.config.copy(frame = FrameConfig.of(FrameStyle.BORDERLESS))))
            }
            seedPrefs.edit().putBoolean("noFrames14", true).apply()
        }
        if (albums.bySystem(SELECTION) == null) {
            albums.insert(Album(name = "My Selection", systemKey = SELECTION, sortOrder = -1, createdAt = now))
        }
        if (presets.byBuiltin(BUILTIN_ART) != null) return
        val family = albums.insert(Album(name = "Family", createdAt = now))
        val travel = albums.insert(Album(name = "Travel", createdAt = now))
        fun preset(name: String, order: Int, config: PlaybackConfig, builtin: String = "") =
            Preset(name = name, builtin = builtin, sortOrder = order, configJson = AppJson.encodeToString(PlaybackConfig.serializer(), config))

        presets.insert(preset("Art Mode", 0, PlaybackConfig(sources = listOf(Source(SourceType.ALL_ART)), durationSec = 120, scaleMode = ScaleMode.FILL, blurBackground = true, frame = FrameConfig.of(FrameStyle.BORDERLESS)), BUILTIN_ART))
        presets.insert(preset("My Photos", 1, PlaybackConfig(sources = listOf(Source(SourceType.ALL_PHOTOS)), durationSec = 20), BUILTIN_PHOTOS))
        presets.insert(preset("Living Room Art", 10, PlaybackConfig(sources = listOf(Source(SourceType.ALL_ART)), order = PlayOrder.SHUFFLE, durationSec = 600, showMetadata = true)))
        presets.insert(preset("Family Memories", 11, PlaybackConfig(sources = listOf(Source(SourceType.COLLECTION, family), Source(SourceType.FAV_PHOTOS)), durationSec = 15, kenBurns = true)))
        presets.insert(preset("Travel Photos", 12, PlaybackConfig(sources = listOf(Source(SourceType.COLLECTION, travel)), order = PlayOrder.SHUFFLE, durationSec = 12, kenBurns = true, scaleMode = ScaleMode.FIT, blurBackground = true, showDate = true, frame = FrameConfig.of(FrameStyle.BORDERLESS))))
        presets.insert(preset("Mixed Gallery", 13, PlaybackConfig(sources = listOf(Source(SourceType.ALL_ART), Source(SourceType.ALL_PHOTOS)), order = PlayOrder.SHUFFLE, durationSec = 45)))
    }

    /** Favourites play as chosen; everything else is limited to pictures that cover the 16:9 screen without heavy cropping. */
    override suspend fun art(favOnly: Boolean): List<Media> {
        val all = media.list(MediaKind.ART, favOnly)
        return if (favOnly) all else com.myframe.tv.core.CoverPolicy.rotation(all, { it.width }, { it.height })
    }
    /** New downloads that fill the screen without heavy cropping, like the normal rotation. */
    override suspend fun recentArt(sinceMs: Long): List<Media> =
        media.recentDownloads(sinceMs).filter { com.myframe.tv.core.CoverPolicy.cropFraction(it.width, it.height) <= com.myframe.tv.core.CoverPolicy.MAX_CROP + 1e-4f }
    override suspend fun photos(favOnly: Boolean): List<Media> = media.list(MediaKind.PHOTO, favOnly)
    override suspend fun collection(id: Long): List<Media> = albums.items(id).filter { !it.hidden }

    suspend fun playlist(sources: List<Source>): List<Media> = PlaylistBuilder.build(sources, this) { it.id }

    suspend fun selectionId(): Long = albums.bySystem(SELECTION)?.id ?: 0

    suspend fun updateConfig(presetId: Long, block: (PlaybackConfig) -> PlaybackConfig) {
        val p = presets.byId(presetId) ?: return
        presets.update(p.with(block(p.config)))
    }

    /** Removes imported photos from storage. Bundled artwork cannot be deleted, only hidden. */
    suspend fun deleteMedia(ids: List<Long>) = storageGate.withLock { withContext(Dispatchers.IO) {
        val items = media.byIds(ids)
        val removable = items.filter { !it.isAsset }
        media.delete(removable.map { it.id })
        removable.forEach { deleteFileIfUnused(it) }
        items.filter { it.isAsset }.forEach { media.setHidden(it.id, true) }
    } }

    /**
     * Removes downloaded works unless they were favourited in the meantime (the check is part of the delete
     * statement). Files are cleaned up only for rows that were really removed. Returns those rows.
     */
    suspend fun retireDownloaded(ids: List<Long>): List<Media> = storageGate.withLock { withContext(Dispatchers.IO) {
        val rows = media.byIds(ids).filter { !it.isAsset }
        if (rows.isEmpty()) return@withContext emptyList()
        // Favourite and collection checks are part of the DELETE itself, so a late change by the user still wins.
        media.deleteIfRetirable(rows.map { it.id })
        val stillThere = media.byIds(rows.map { it.id }).mapTo(HashSet()) { it.id }
        val removed = rows.filter { it.id !in stillThere }
        // Under storageGate no import can claim the same hash-named path between the row delete and this cleanup.
        removed.forEach { deleteFileIfUnused(it) }
        if (removed.isNotEmpty()) retirements.value += 1
        removed
    } }

    suspend fun storage(): StorageInfo = withContext(Dispatchers.IO) {
        val stat = StatFs(context.filesDir.path)
        StorageInfo(
            freeBytes = stat.availableBytes, totalBytes = stat.totalBytes, photoBytes = media.photoBytes(),
            cacheBytes = images.cacheBytes(), photos = media.count(MediaKind.PHOTO), art = media.count(MediaKind.ART),
        )
    }

    companion object {
        const val SELECTION = "selection"
        const val BUILTIN_ART = "art"
        const val BUILTIN_PHOTOS = "photos"
    }
}

sealed interface ImportResult {
    data class Added(val media: Media) : ImportResult
    data class Duplicate(val media: Media) : ImportResult
    data class Rejected(val reason: Reason, val detail: String = "") : ImportResult
    enum class Reason { TOO_LARGE, UNSUPPORTED, NO_SPACE, CORRUPT, IO }
}

/**
 * The single way pictures enter the library, whatever the source (phone upload, device storage,
 * Google Photos, the adb inbox). Files are named by their content hash, never by a client-supplied name.
 */
class MediaImporter(
    private val context: Context,
    private val repo: MediaRepository,
    private val settings: SettingsStore,
) {
    private val mediaDir = File(context.filesDir, "media")
    private val tmpDir = File(context.cacheDir, "import")
    suspend fun import(input: InputStream, displayName: String, origin: String, albumId: Long = 0): ImportResult =
        // Shared with deletion and retirement (see MediaRepository.storageGate): same hash, same file path.
        repo.storageGate.withLock { withContext(Dispatchers.IO) {
            val tmp = try {
                tmpDir.mkdirs()
                File.createTempFile("import", ".tmp", tmpDir)
            } catch (e: IOException) {
                runCatching { input.close() }
                return@withContext ImportResult.Rejected(ImportResult.Reason.IO, e.message ?: "")
            }
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                input.use { ins ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) return@withContext ImportResult.Rejected(ImportResult.Reason.TOO_LARGE)
                            if (freeBytes() - n < RESERVE_BYTES) return@withContext ImportResult.Rejected(ImportResult.Reason.NO_SPACE)
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                store(tmp, sha, displayName, origin, albumId)
            } catch (e: IOException) {
                ImportResult.Rejected(ImportResult.Reason.IO, e.message ?: "")
            } finally {
                tmp.delete()
            }
        } }

    private suspend fun store(tmp: File, sha: String, rawName: String, origin: String, albumId: Long): ImportResult {
        repo.media.bySha(sha)?.let { existing ->
            if (albumId > 0) repo.albums.addItems(albumId, listOf(existing.id))
            return ImportResult.Duplicate(existing)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(tmp.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ImportResult.Rejected(ImportResult.Reason.CORRUPT)
        val ext = SUPPORTED[bounds.outMimeType] ?: return ImportResult.Rejected(ImportResult.Reason.UNSUPPORTED, bounds.outMimeType ?: "")

        val exif = runCatching { ExifInterface(tmp.path) }.getOrNull()
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) ?: ExifInterface.ORIENTATION_NORMAL
        val takenAt = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { parseExifDate(it) } ?: 0L

        mediaDir.mkdirs()
        val optimized = settings.value.optimizeImports && max(bounds.outWidth, bounds.outHeight) > MAX_EDGE
        val dest = File(mediaDir, if (optimized) "$sha.jpg" else "$sha.$ext")
        val w: Int
        val h: Int
        try {
            if (optimized) {
                // A 1080p screen never needs more; this turns a 6 MB phone photo into well under 1 MB.
                val bmp = ImageStore.decode({ tmp.inputStream() }, MAX_EDGE, MAX_EDGE, cover = false)
                    ?: return ImportResult.Rejected(ImportResult.Reason.CORRUPT)
                // Encode in memory first: the re-encoded JPEG can be larger than the original, and its real size
                // is checked against the reserve BEFORE any byte reaches storage.
                val buffer = java.io.ByteArrayOutputStream()
                val encodedOk = bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, buffer)
                val encoded = buffer.toByteArray()
                if (!encodedOk || encoded.isEmpty()) return ImportResult.Rejected(ImportResult.Reason.CORRUPT, "encode failed")
                w = bmp.width
                h = bmp.height
                if (freeBytes() < encoded.size + RESERVE_BYTES) return ImportResult.Rejected(ImportResult.Reason.NO_SPACE)
                dest.writeBytes(encoded)
            } else {
                // Move the verified temp file into place: no second copy, so no extra space is needed.
                if (!tmp.renameTo(dest)) {
                    // Only a real copy needs a second payload's worth of space.
                    if (freeBytes() < tmp.length() + RESERVE_BYTES) return ImportResult.Rejected(ImportResult.Reason.NO_SPACE)
                    tmp.copyTo(dest, overwrite = true)
                }
                val swapped = orientation in ROTATED
                w = if (swapped) bounds.outHeight else bounds.outWidth
                h = if (swapped) bounds.outWidth else bounds.outHeight
            }
        } catch (e: IOException) {
            dest.delete()
            return ImportResult.Rejected(ImportResult.Reason.IO, e.message ?: "")
        }
        val name = cleanName(rawName)
        val item = Media(
            kind = MediaKind.PHOTO, title = name.substringBeforeLast('.').ifBlank { "Photo" }, uri = dest.absolutePath,
            width = w, height = h, takenAt = takenAt, addedAt = System.currentTimeMillis(), sha256 = sha,
            sizeBytes = dest.length(), origin = origin, fileName = name,
        )
        val id = try {
            repo.media.insert(item)
        } catch (e: Exception) {
            dest.delete()
            return ImportResult.Rejected(ImportResult.Reason.IO, e.message ?: "")
        }
        if (id == -1L) {
            // Another import of the same picture won the race. Keep its file; ours is the same bytes under the same name.
            val existing = repo.media.bySha(sha) ?: return ImportResult.Rejected(ImportResult.Reason.IO)
            if (albumId > 0) repo.albums.addItems(albumId, listOf(existing.id))
            return ImportResult.Duplicate(existing)
        }
        if (albumId > 0) repo.albums.addItems(albumId, listOf(id))
        return ImportResult.Added(item.copy(id = id))
    }

    /** Imports anything dropped into the app's external "inbox" folder (handy with adb push). */
    suspend fun importInbox(): Int = withContext(Dispatchers.IO) {
        val inbox = context.getExternalFilesDir("inbox") ?: return@withContext 0
        var added = 0
        inbox.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { f ->
            val result = runCatching { import(f.inputStream(), f.name, "inbox") }.getOrNull()
            if (result is ImportResult.Added) added++
            if (result != null && result !is ImportResult.Rejected) f.delete()
        }
        added
    }

    private fun freeBytes(): Long = runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    companion object {
        const val MAX_BYTES = 40L * 1024 * 1024
        const val MAX_EDGE = StickLimits.IMPORT_EDGE
        /** Leave Android, app updates and streamed music enough room on an 8 GB stick. */
        const val RESERVE_BYTES = StickLimits.STORAGE_RESERVE_BYTES
        val SUPPORTED = mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp")
        private val ROTATED = setOf(
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE,
        )

        /** Display names are only ever shown, never used as paths; still strip anything path-like. */
        fun cleanName(raw: String): String =
            raw.substringAfterLast('/').substringAfterLast('\\').filter { !it.isISOControl() }.trim().take(120)

        fun parseExifDate(s: String): Long? =
            runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(s)?.time }.getOrNull()
    }
}
