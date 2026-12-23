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

    /** Returns a software-readable, non-recycled copy of [bmp], or null if unusable. */
    private fun ensureSoftwareReadable(bmp: Bitmap): Bitmap? {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        if (bmp.config == Bitmap.Config.HARDWARE) {
            return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
        return bmp
    }

    /**
     * Renders [src] into an anti-aliased circle, optionally downscaling to [maxSizePx]
     * (useful for RemoteViews/widgets to keep Binder payloads tiny) and caching under [cacheKey].
     *
     * - Square / near-square icons (`aspect <= 1.25`) fill the circle edge-to-edge.
     * - Wide landscape TV banners (e.g. NVIDIA Shield 320×180 Leanback banners & Roku banners)
     *   are aspect-fitted inside the circle's inscribed safe area over a seamless gradient sampled
     *   from the banner's own top/bottom edges so wide wordmarks aren't clipped off.
     */
    fun toCircle(src: Bitmap, cacheKey: String? = null, maxSizePx: Int = 0): Bitmap {
        val fullKey = cacheKey?.let { if (maxSizePx > 0) "circle:$it:$maxSizePx" else "circle:$it" }
        if (fullKey != null) {
            cache.get(fullKey)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val readable = ensureSoftwareReadable(src) ?: return src
        val w = readable.width
        val h = readable.height

        val isWideBanner = w > h * 1.25f
        val baseSize = if (isWideBanner) maxOf(w, h).coerceAtMost(256) else minOf(w, h)
        val outSize = if (maxSizePx > 0) minOf(baseSize, maxSizePx).coerceAtLeast(1) else baseSize
        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val sizeF = outSize.toFloat()
        val radius = sizeF / 2f

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawCircle(radius, radius, radius, maskPaint)

        val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        val savedLayer = canvas.saveLayer(0f, 0f, sizeF, sizeF, layerPaint)
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (isWideBanner) {
            // Seamlessly extend the banner's own top & bottom edge colors into the circular backdrop
            val fallbackBg = extractDominantColor(readable, fallback = 0xFF1E1E24.toInt())
            val topBg = sampleHorizontalEdgeColor(readable, top = true, fallback = fallbackBg)
            val botBg = sampleHorizontalEdgeColor(readable, top = false, fallback = topBg)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                if (topBg == botBg) {
                    color = topBg
                } else {
                    shader = android.graphics.LinearGradient(
                        0f,
                        0f,
                        0f,
                        sizeF,
                        topBg,
                        botBg,
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                }
            }
            canvas.drawRect(0f, 0f, sizeF, sizeF, bgPaint)

            // Fit the full banner inside the circle's inscribed rectangle (94% for crisp edge margin)
            val aspect = w.toFloat() / h.toFloat()
            val maxInscribedW = sizeF / kotlin.math.sqrt(1f + (1f / (aspect * aspect)))
            val dstW = maxInscribedW * 0.94f
            val dstH = dstW / aspect
            val left = (sizeF - dstW) / 2f
            val top = (sizeF - dstH) / 2f
            canvas.drawBitmap(readable, null, RectF(left, top, left + dstW, top + dstH), bmpPaint)
        } else {
            val cropSize = minOf(w, h)
            val sx = (w - cropSize) / 2
            val sy = (h - cropSize) / 2
            canvas.drawBitmap(
                readable,
                Rect(sx, sy, sx + cropSize, sy + cropSize),
                RectF(0f, 0f, sizeF, sizeF),
                bmpPaint,
            )
        }
        canvas.restoreToCount(savedLayer)

        if (fullKey != null) cache.put(fullKey, out)
        return out
    }

    /** Samples the dominant opaque color along the top or bottom edge strip of a wide TV banner. */
    private fun sampleHorizontalEdgeColor(bmp: Bitmap, top: Boolean, fallback: Int): Int {
        val readable = ensureSoftwareReadable(bmp) ?: return fallback
        val w = readable.width
        val h = readable.height
        val y = if (top) (h * 0.04f).toInt().coerceIn(0, h - 1) else (h * 0.96f).toInt().coerceIn(0, h - 1)
        val step = (w / 24).coerceAtLeast(1)
        val counts = HashMap<Int, Int>(16)
        val reps = HashMap<Int, Int>(16)
        var x = step / 2
        while (x < w) {
            val px = readable.getPixel(x, y)
            if (Color.alpha(px) >= 200) {
                val opaque = Color.rgb(Color.red(px), Color.green(px), Color.blue(px))
                val bucket = ((Color.red(opaque) ushr 3) shl 10) or
                    ((Color.green(opaque) ushr 3) shl 5) or
                    (Color.blue(opaque) ushr 3)
                counts[bucket] = (counts[bucket] ?: 0) + 1
                reps.putIfAbsent(bucket, opaque)
            }
            x += step
        }
        val bestBucket = counts.maxByOrNull { it.value }?.key ?: return fallback
        return reps[bestBucket] ?: fallback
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
        val readable = ensureSoftwareReadable(src) ?: return src
        val w = readable.width
        val h = readable.height
        val hasAlphaCorners =
            Color.alpha(readable.getPixel(0, 0)) < 240 ||
                Color.alpha(readable.getPixel(w - 1, 0)) < 240 ||
                Color.alpha(readable.getPixel(0, h - 1)) < 240 ||
                Color.alpha(readable.getPixel(w - 1, h - 1)) < 240
        if (!hasAlphaCorners) return toCircle(readable, cacheKey, maxSizePx = targetSize)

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
        canvas.drawBitmap(readable, null, dst, bmpPaint)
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
        val safeSize = size.coerceAtLeast(1)
        val letter = title.firstOrNull { it.isLetter() }?.uppercaseChar()?.toString()
            ?: title.firstOrNull()?.uppercaseChar()?.toString()
            ?: "?"
        val key = "letter:$letter:$bgColor:$textColor:$safeSize"
        cache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        canvas.drawCircle(safeSize / 2f, safeSize / 2f, safeSize / 2f, paint)
        paint.apply {
            color = textColor
            textSize = safeSize * 0.42f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText(letter, safeSize / 2f, safeSize / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
        cache.put(key, bmp)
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
        // Quantize to 12-bit RGB buckets (4 bits/channel) so nearby tones cluster cleanly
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
