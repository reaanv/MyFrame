package com.myframe.tv.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.media.FaceDetector
import android.os.SystemClock
import com.myframe.tv.core.NormRect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/** Optional local face hints. A slow or unavailable native detector must never hold up playback. */
object FaceFinder {
    private const val TIMEOUT_MS = 300L
    private const val CACHE_SIZE = 128
    private const val MAX_FACES = 32
    private val cache = object : LinkedHashMap<Long, List<NormRect>?>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<NormRect>?>): Boolean = size > CACHE_SIZE
    }
    // One worker and no queued detections: even a stuck native call cannot accumulate work or bitmaps.
    private val busy = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "MyFrame-faces").apply { isDaemon = true }
    }

    suspend fun find(mediaId: Long, bitmap: Bitmap): List<NormRect>? {
        synchronized(cache) { if (cache.containsKey(mediaId)) return cache[mediaId] }
        if (!busy.compareAndSet(false, true)) return null
        val result = CompletableDeferred<List<NormRect>?>()
        try {
            worker.execute {
                try {
                    result.complete(detect(bitmap))
                } finally {
                    busy.set(false)
                }
            }
        } catch (_: Exception) {
            busy.set(false)
            return null
        }
        val faces = withTimeoutOrNull(TIMEOUT_MS) { result.await() }
        // Cache failures too, so unsupported devices do not retry the same photo every rotation.
        synchronized(cache) { cache[mediaId] = faces }
        return faces
    }

    private fun detect(source: Bitmap): List<NormRect>? {
        val started = SystemClock.elapsedRealtime()
        var copy: Bitmap? = null
        return try {
            val factor = min(1f, 320f / maxOf(source.width, source.height))
            val w = ((source.width * factor).toInt() / 2 * 2).coerceAtLeast(2)
            val h = ((source.height * factor).toInt() / 2 * 2).coerceAtLeast(2)
            val rgb = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            copy = rgb
            Canvas(rgb).drawBitmap(source, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            if (SystemClock.elapsedRealtime() - started > TIMEOUT_MS) return null
            val detector = FaceDetector(w, h, MAX_FACES)
            val found = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
            val count = detector.findFaces(rgb, found)
            if (SystemClock.elapsedRealtime() - started > TIMEOUT_MS) return null
            // A full buffer might omit other faces, so avoid promising a safe crop in that case.
            if (count == MAX_FACES) return null
            val faces = (0 until count).mapNotNull { i ->
                found[i]?.let { face ->
                    val midpoint = PointF()
                    face.getMidPoint(midpoint)
                    val eyes = face.eyesDistance()
                    NormRect(
                        ((midpoint.x - 1.3f * eyes) / w).coerceIn(0f, 1f),
                        ((midpoint.y - 1.6f * eyes) / h).coerceIn(0f, 1f),
                        ((midpoint.x + 1.3f * eyes) / w).coerceIn(0f, 1f),
                        ((midpoint.y + 1.6f * eyes) / h).coerceIn(0f, 1f),
                    )
                }
            }
            faces.takeIf { SystemClock.elapsedRealtime() - started <= TIMEOUT_MS }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        } finally {
            copy?.recycle()
        }
    }
}
