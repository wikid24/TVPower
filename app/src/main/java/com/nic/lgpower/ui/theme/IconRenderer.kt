package com.nic.lgpower.ui.theme

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import java.io.File

/**
 * Shared in-memory [LruCache] and circular/letter-badge renderer for TV, Shield,
 * and PC shortcut icons. Avoids redundant flash reads and bitmap re-cropping when
 * switching devices or rebuilding shortcut grids.
 */
object IconRenderer {

    private const val CACHE_KB = 4 * 1024 // 4 MB cap

    private val cache = object : LruCache<String, Bitmap>(CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    // Fast zero-syscall lookup of decoded bitmaps by path, plus negative cache for missing files
    private val missingPaths = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** Pure in-memory lookup with zero filesystem syscalls (safe on the UI thread hot path). */
    fun loadCachedFileMemoryOnly(file: File): Bitmap? {
        val key = "file:${file.absolutePath}"
        return cache.get(key)?.takeIf { !it.isRecycled }
    }

    /** Decodes [file] from disk with an in-memory [LruCache] keyed by path (zero syscalls on hit). */
    fun loadCachedFile(file: File): Bitmap? {
        val path = file.absolutePath
        val key = "file:$path"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        if (missingPaths.contains(path)) return null
        if (!file.exists() || file.length() <= 0L) {
            missingPaths.add(path)
            return null
        }
        val decoded = runCatching { BitmapFactory.decodeFile(path) }.getOrNull() ?: return null
        cache.put(key, decoded)
        return decoded
    }

    /** Seeds the in-memory cache immediately after saving a freshly fetched icon to [file]. */
    fun putCachedFile(file: File, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        val path = file.absolutePath
        missingPaths.remove(path)
        cache.put("file:$path", bitmap)
    }

    /**
     * Center-crops [src] into an anti-aliased circle, optionally downscaling to [maxSizePx]
     * (useful for RemoteViews/widgets to keep Binder payloads tiny) and caching under [cacheKey].
     */
    fun toCircle(src: Bitmap, cacheKey: String? = null, maxSizePx: Int = 0): Bitmap {
        val fullKey = cacheKey?.let { if (maxSizePx > 0) "circle:$it:$maxSizePx" else "circle:$it" }
        if (fullKey != null) {
            cache.get(fullKey)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val cropSize = minOf(src.width, src.height)
        val outSize = if (maxSizePx > 0) minOf(cropSize, maxSizePx).coerceAtLeast(1) else cropSize
        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawCircle(outSize / 2f, outSize / 2f, outSize / 2f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val sx = (src.width - cropSize) / 2
        val sy = (src.height - cropSize) / 2
        canvas.drawBitmap(
            src,
            Rect(sx, sy, sx + cropSize, sy + cropSize),
            RectF(0f, 0f, outSize.toFloat(), outSize.toFloat()),
            paint,
        )
        if (fullKey != null) cache.put(fullKey, out)
        return out
    }

    /**
     * Renders a native PC app or Steam icon into a circular shortcut badge:
     * - Opaque Steam icons/art fill the circle edge-to-edge.
     * - Transparent Windows Shell icons sit centered on a circular [bgColor] badge with clean padding.
     */
    fun toPcShortcutCircle(src: Bitmap, bgColor: Int, targetSize: Int, cacheKey: String? = null): Bitmap {
        val fullKey = cacheKey?.let { "pc:$it:$bgColor:$targetSize" }
        if (fullKey != null) {
            cache.get(fullKey)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return toCircle(src, cacheKey)
        val hasAlphaCorners =
            Color.alpha(src.getPixel(0, 0)) < 240 ||
                Color.alpha(src.getPixel(w - 1, 0)) < 240 ||
                Color.alpha(src.getPixel(0, h - 1)) < 240 ||
                Color.alpha(src.getPixel(w - 1, h - 1)) < 240
        if (!hasAlphaCorners) return toCircle(src, cacheKey)

        val size = targetSize.coerceAtLeast(64)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, bgPaint)
        val pad = size * 0.19f
        val dst = RectF(pad, pad, size - pad, size - pad)
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, null, dst, bmpPaint)
        if (fullKey != null) cache.put(fullKey, out)
        return out
    }

    /** Renders a circular letter-badge fallback icon, cached by letter + colors + size. */
    fun makeLetterCircle(
        title: String,
        bgColor: Int,
        size: Int,
        textColor: Int = Color.WHITE,
    ): Bitmap {
        val letter = title.firstOrNull { it.isLetter() }?.uppercaseChar()?.toString()
            ?: title.firstOrNull()?.uppercaseChar()?.toString()
            ?: "?"
        val key = "letter:$letter:$bgColor:$textColor:$size"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.apply {
            color = textColor
            textSize = size * 0.42f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText(letter, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
        cache.put(key, bmp)
        return bmp
    }

    /**
     * Lightweight, zero-dependency replacement for `androidx.palette.graphics.Palette`:
     * samples a 12×12 grid across [bmp] and returns the most vibrant opaque color (falling back
     * to the dominant non-transparent pixel or [fallback]).
     */
    fun extractDominantColor(bmp: Bitmap, fallback: Int = 0xFF333355.toInt()): Int {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return fallback
        val stepX = (w / 12).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        val hsv = FloatArray(3)
        // Quantize to 12-bit RGB buckets (4 bits/channel) so nearby tones cluster cleanly
        val counts = HashMap<Int, Int>(64)
        val reps = HashMap<Int, Int>(64)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bmp.getPixel(x, y)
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
