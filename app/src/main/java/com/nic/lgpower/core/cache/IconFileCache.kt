package com.nic.lgpower.core.cache

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import android.util.LruCache
import java.io.File

/**
 * UI-agnostic in-memory [LruCache] for decoded icon files and lightweight dominant-color sampling.
 * Shared by [AppIconCache], device clients (e.g. `WifiPcClient`), and UI renderers without pulling
 * any UI/theme dependencies into `core/` or `devices/`.
 */
object IconFileCache {

    private const val CACHE_KB = 2 * 1024 // 2 MB cap for raw decoded icon files (paired with 2 MB in IconRenderer)
    private const val MAX_MISSING_ENTRIES = 256
    private const val MISSING_TTL_MS = 60_000L

    private val cache = object : LruCache<String, Bitmap>(CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    // Bounded negative cache with TTL so missing icon files avoid repeated syscalls without leaking memory
    private val missingPaths = LruCache<String, Long>(MAX_MISSING_ENTRIES)

    /** Pure in-memory lookup with zero filesystem syscalls (safe on the UI thread hot path). */
    fun loadMemoryOnly(file: File): Bitmap? {
        val key = "file:${file.absolutePath}"
        return cache.get(key)?.takeIf { !it.isRecycled }
    }

    /** Decodes [file] from disk with an in-memory [LruCache] keyed by path (zero syscalls on hit). */
    fun load(file: File): Bitmap? {
        val path = file.absolutePath
        val key = "file:$path"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        val missingAt = missingPaths.get(path)
        if (missingAt != null) {
            if ((SystemClock.uptimeMillis() - missingAt) < MISSING_TTL_MS) return null
            missingPaths.remove(path)
        }
        if (!file.exists() || file.length() <= 0L) {
            missingPaths.put(path, SystemClock.uptimeMillis())
            return null
        }
        val decoded = runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        if (decoded == null) {
            runCatching { file.delete() }
            missingPaths.put(path, SystemClock.uptimeMillis())
            return null
        }
        cache.put(key, decoded)
        return decoded
    }

    /** Seeds the in-memory cache immediately after saving a freshly fetched icon to [file]. */
    fun put(file: File, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        val path = file.absolutePath
        missingPaths.remove(path)
        cache.put("file:$path", bitmap)
    }

    /** Returns a software-readable, non-recycled copy of [bmp], or null if unusable. */
    fun ensureSoftwareReadable(bmp: Bitmap): Bitmap? {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        if (bmp.config == Bitmap.Config.HARDWARE) {
            return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
        return bmp
    }

    /**
     * Lightweight, zero-dependency replacement for `androidx.palette.graphics.Palette`:
     * samples a 12×12 grid across [bmp] and returns the most vibrant opaque color (falling back
     * to the dominant non-transparent pixel or [fallback]).
     */
    fun extractDominantColor(bmp: Bitmap, fallback: Int = 0xFF333355.toInt()): Int {
        val readable = ensureSoftwareReadable(bmp) ?: return fallback
        val w = readable.width
        val h = readable.height
        val stepX = (w / 12).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        val hsv = FloatArray(3)
        val counts = HashMap<Int, Int>(64)
        val reps = HashMap<Int, Int>(64)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = readable.getPixel(x, y)
                if (Color.alpha(px) >= 180) {
                    val bucket = ((Color.red(px) ushr 4) shl 8) or
                        ((Color.green(px) ushr 4) shl 4) or
                        (Color.blue(px) ushr 4)
                    counts[bucket] = (counts[bucket] ?: 0) + 1
                    reps.putIfAbsent(bucket, px)
                }
                x += stepX
            }
            y += stepY
        }
        if (counts.isEmpty()) return fallback
        var bestVibrant = 0
        var bestVibrantScore = -1f
        var bestDominant = fallback
        var bestDominantCount = 0
        for ((bucket, count) in counts) {
            val rgb = reps[bucket] ?: continue
            if (count > bestDominantCount) {
                bestDominantCount = count
                bestDominant = rgb
            }
            Color.colorToHSV(rgb, hsv)
            val sat = hsv[1]
            val value = hsv[2]
            if (sat >= 0.25f && value >= 0.20f) {
                val score = count * (0.5f + sat * 1.5f) * (0.5f + value)
                if (score > bestVibrantScore) {
                    bestVibrantScore = score
                    bestVibrant = rgb
                }
            }
        }
        return if (bestVibrantScore > 0f) bestVibrant else bestDominant
    }
}
