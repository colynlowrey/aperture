package com.colynlowrey.aperture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.os.Debug
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.Future

// TEACHING NOTE -- the capture-side port of look-lab/process.py:
// The live viewfinder uses a GPU color matrix (see LookRecipe.kt). The
// captured photo runs the FULL recipe on the CPU, stage order matching
// Python exactly:
//
//   crush -> contrast -> lift -> [matrix: warmth+tint+sat inside canvas draw]
//   -> local contrast -> grain -> sharpen (0, always off by default)
//
// This is the "what you see is what you save" promise, plus the two
// stages the preview can't show (local contrast + grain).
object LookLab {

    // TEACHING NOTE -- phone readiness: memory. A 12MP photo is ~48MB as
    // a bitmap; the old full-size `pixels` + `blurPixels` arrays added
    // 96MB on top of the output and blur bitmaps (~240MB peak) -- right
    // at Android's default ~256MB heap limit. We now:
    //   1. CONSUME the source after the matrix draw (it's spent; frees
    //      48MB before the blur exists)
    //   2. process in row BANDS (~1M pixels, 8MB of buffers total)
    // Peak drops to ~104MB, and the manifest adds largeHeap as insurance.
    // Band order is still row-major, so the seeded grain pattern is
    // byte-identical to the old full-array version.
    // Slice 5 diagnostics: peak native heap observed during apply().
    // Bitmap pixels live in NATIVE memory on API 26+ (the Java heap would
    // show almost nothing), so we sample Debug.getNativeHeapAllocatedSize()
    // at the hot points -- matrix draw, blur existence -- and keep the max.
    // (The band loop allocates only Java IntArrays now, and runs on 4
    // threads, so it no longer samples native heap per band.) Reset by
    // every apply(); read by MainActivity for the diagnostics overlay
    // after the call returns.
    var peakNativeBytes: Long = 0L
        private set

    // Seeded Gaussian noise table: 4096 samples from Random(7), built
    // once. Grain draws from this via a per-band LCG instead of calling
    // Random.nextGaussian() per pixel (see the speed note in apply()).
    private val gaussianLut = FloatArray(4096).also { table ->
        val seeded = Random(7)
        for (i in table.indices) table[i] = seeded.nextGaussian().toFloat()
    }

    // Workers for the grain/local-contrast loop. The output does NOT
    // depend on this number -- each band seeds its own noise from its
    // row offset (see processBand), so results are byte-identical
    // however the bands get scheduled.
    private const val WORKERS = 4

    fun apply(source: Bitmap, recipe: LookRecipe): Bitmap {
        peakNativeBytes = 0L
        val w = source.width
        val h = source.height

        // 1-5: linear stages (crush, contrast, lift, warmth, saturation)
        // via the SAME matrix the viewfinder shows.
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(recipe.toColorMatrix())
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        // Sample here, while source + output are BOTH alive -- this stage
        // is a real peak candidate.
        peakNativeBytes = Debug.getNativeHeapAllocatedSize()
        // Source consumed -- caller must not recycle it after this call.
        source.recycle()

        if (recipe.grain <= 0f && recipe.local <= 0f) return bitmap

        // 6: local contrast. Approximate the Look Lab's large-radius blur
        // by downscaling 16x and upscaling back (box-ish blur, cheap and
        // accurate enough), then out = px + amount*(px - blurred).
        // Bright side of every transition brightens, dark side darkens --
        // light sources snap against black.
        var blurred: Bitmap? = null
        if (recipe.local > 0f) {
            val small = Bitmap.createScaledBitmap(
                bitmap, (w / 16).coerceAtLeast(2), (h / 16).coerceAtLeast(2), true
            )
            blurred = Bitmap.createScaledBitmap(small, w, h, true)
            small.recycle()
            // Output + full-size blur both alive -- the banded path's peak.
            peakNativeBytes = maxOf(peakNativeBytes, Debug.getNativeHeapAllocatedSize())
        }

        // ~1M pixels per band = ~4MB per buffer, whatever the photo size.
        val bandRows = (1_048_576 / w).coerceAtLeast(1)

        // 7: grain -- sigma = amount * 0.045 in normalized units,
        // visibility follows exposure (strong in shadows, gone in
        // highlights). Same model as the lab; no clump blur here (the
        // per-pixel version reads slightly finer than the lab's).
        //
        // SPEED NOTE (2026-12-18, measured on-device): the old loop
        // called Random.nextGaussian() PER PIXEL -- that method is
        // SYNCHRONIZED and does rejection-sampled log/cos math, and it
        // alone cost ~2.5s of the measured 3.3s look stage on a 5MP
        // crop. Noise values now come from the fixed 4096-entry
        // Gaussian table above via a plain int LCG: statistically the
        // same grain, still seeded (reproducible), ~100x cheaper per
        // pixel.
        val std = recipe.grain * 0.045f * 255f

        // The band loop is embarrassingly parallel -- disjoint row
        // ranges, read-only shared bitmaps, no shared scratch state.
        // 4 workers over the ~5 bands of a 5MP crop. Each band's noise
        // seed derives from its ROW OFFSET (never from scheduling
        // order), so output is byte-identical however threads land.
        val pool = Executors.newFixedThreadPool(WORKERS)
        try {
            val jobs = ArrayList<Future<*>>(h / bandRows + 1)
            var bandTop = 0
            while (bandTop < h) {
                val top = bandTop
                val rows = minOf(bandRows, h - top)
                jobs.add(pool.submit {
                    processBand(bitmap, blurred, w, top, rows, recipe.local, std)
                })
                bandTop += rows
            }
            for (job in jobs) job.get()
        } finally {
            pool.shutdown()
        }

        blurred?.recycle()
        return bitmap
    }

    // One row band: local contrast + grain over rows [top, top+rows).
    // Own IntArrays (one pair per band), read-only shared bitmaps,
    // disjoint setPixels regions -- safe on concurrent workers. The
    // LCG seed is a pure function of the band's row offset, so the
    // grain pattern never depends on thread count or completion order.
    private fun processBand(
        bitmap: Bitmap,
        blurred: Bitmap?,
        w: Int,
        top: Int,
        rows: Int,
        local: Float,
        std: Float,
    ) {
        val count = rows * w
        val pixels = IntArray(count)
        val blurPixels = if (blurred != null) IntArray(count) else null
        bitmap.getPixels(pixels, 0, w, 0, top, w, rows)
        if (blurred != null && blurPixels != null) {
            blurred.getPixels(blurPixels, 0, w, 0, top, w, rows)
        }

        var rnd = (top * 0x45D9F3B + 0x1234567) or 1
        for (i in 0 until count) {
            var p = pixels[i]
            var r = ((p shr 16) and 0xFF).toFloat()
            var g = ((p shr 8) and 0xFF).toFloat()
            var b = (p and 0xFF).toFloat()

            if (blurPixels != null) {
                val bp = blurPixels[i]
                val br = ((bp shr 16) and 0xFF).toFloat()
                val bg = ((bp shr 8) and 0xFF).toFloat()
                val bb = (bp and 0xFF).toFloat()
                r += local * (r - br)
                g += local * (g - bg)
                b += local * (b - bb)
            }

            if (std > 0f) {
                rnd = rnd * 1664525 + 1013904223
                val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                val visibility = (1f - luma) * (1f - luma)
                val noise = gaussianLut[(rnd ushr 16) and 4095] * std * visibility
                r += noise
                g += noise
                b += noise
            }

            r = r.coerceIn(0f, 255f)
            g = g.coerceIn(0f, 255f)
            b = b.coerceIn(0f, 255f)
            pixels[i] = (0xFF shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
        }

        bitmap.setPixels(pixels, 0, w, 0, top, w, rows)
    }
}
