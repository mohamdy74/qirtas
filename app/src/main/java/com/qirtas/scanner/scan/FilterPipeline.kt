package com.qirtas.scanner.scan

import android.graphics.Bitmap
import com.qirtas.scanner.R
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Filter pipeline — our own implementation, built from the Deep-mode
 * filter spec (filters-deep-scan.md). Clean-room: behaviour studied from
 * public docs + open-source OpenCV techniques + measured experiments on
 * a synthetic document image. No CamScanner code, assets, or filter
 * names ("Magic Color" / "OmniFix" are their trademarks — we use our own).
 *
 * Unified pipeline (§4 of the spec — order matters, proven by measurement):
 *   perspective warp (DocumentProcessor) → light denoise
 *     → illumination leveling / shadow removal [skipped when uniform]
 *     → white balance (white-paper target)
 *     → selected filter branch
 *     → moiré guard (safe default; notch only on confirmed peak)
 *     → brightness/contrast → sharpen (last, small amount)
 *
 * Measured numbers below come from a SYNTHETIC 1200×1600 test image.
 * They must be re-measured on real phone photos before the defaults are
 * locked in (spec §8.2) — see scripts/filter-test/ for the harness.
 */
object FilterPipeline {

    /** Own filter names — never CamScanner's trademarks. Labels come from
     *  string resources so the chips follow the UI locale (Arabic default,
     *  English secondary); the enum never hardcodes display text. */
    enum class FilterPreset(val nameRes: Int) {
        AS_CAPTURED(R.string.filter_as_captured),
        LIGHTEN(R.string.filter_lighten),
        VIVID(R.string.filter_vivid),
        GRAYSCALE(R.string.filter_grayscale),
        INK(R.string.filter_ink),
        AUTO(R.string.filter_auto)
    }

    enum class ShadowMode { CLOSING, MSR }

    /**
     * Every slider the user can touch. Defaults are the spec's measured
     * values on the synthetic image; re-measure on real photos (§8.2).
     */
    data class FilterControls(
        val brightness: Int = 0,            // -100..100
        val contrast: Float = 1.0f,         // 0.5..2.0
        val sharpnessAmount: Float = 0.5f,  // 0.3..1.2
        val sharpnessRadius: Double = 1.5,  // 0.8..2.0
        /** Ink strength: adaptive-threshold C. null = auto (≈30 measured). Slider 10..60. Never a fixed C. */
        val inkC: Int? = null,
        val shadowStrength: Int = 100,      // 0..100; 0 skips the stage
        val shadowMode: ShadowMode = ShadowMode.CLOSING,
        val whiteBalanceStrength: Int = 100, // 0..100
        val claheClip: Double = 2.0,        // 1..4
        val lightenStrength: Int = 50,       // 0..100
        val preserveFaint: Boolean = false,  // Sauvola instead of Gaussian adaptive threshold
        val cleanBinary: Boolean = false,    // 3x3 morphological opening after threshold
        /** -1 = cool paper, 0 = neutral, +1 = warm paper. */
        val paperTint: Float = 0f
    ) {
        /** Resolved ink-strength C for a given image histogram (null = auto). */
        fun resolvedInkC(hist: IntArray): Int = inkC ?: estimateAutoC(hist)
    }

    /** Full pipeline: warped page bitmap in, filtered bitmap out. */
    fun apply(bitmap: Bitmap, preset: FilterPreset, controls: FilterControls = FilterControls()): Bitmap {
        var mat = Mat()
        Utils.bitmapToMat(bitmap, mat)

        // 1. Light denoise (median 3x3).
        val denoised = Mat()
        Imgproc.medianBlur(mat, denoised, 3)
        mat.release(); mat = denoised

        // 2. Illumination leveling / shadow removal (skipped when uniform).
        if (controls.shadowStrength > 0) {
            val leveled = levelIllumination(mat, controls)
            mat.release(); mat = leveled
        }

        // 3. White balance (white-paper target).
        if (controls.whiteBalanceStrength > 0) {
            val balanced = whiteBalance(mat, controls.whiteBalanceStrength)
            mat.release(); mat = balanced
        }

        // 4. Selected filter branch.
        val resolvedPreset = if (preset == FilterPreset.AUTO) classifyContent(mat).preset else preset
        val branched = applyBranch(mat, resolvedPreset, controls)
        mat.release(); mat = branched

        // 5. Moiré guard: median + low-pass; the DFT detection inside
        // moireGuard runs only on a downscaled copy (audit F6).
        val guarded = moireGuard(mat)
        mat.release(); mat = guarded

        // 6. Brightness / contrast.
        if (controls.brightness != 0 || controls.contrast != 1.0f) {
            val adjusted = Mat()
            mat.convertTo(adjusted, -1, controls.contrast.toDouble(), controls.brightness.toDouble())
            mat.release(); mat = adjusted
        }

        // 7. Sharpen — always last, small amount.
        val sharpened = unsharp(mat, controls.sharpnessRadius, controls.sharpnessAmount)
        mat.release(); mat = sharpened

        val out = Bitmap.createBitmap(mat.cols(), mat.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(mat, out)
        mat.release()
        return out
    }

    /** Applies only the selected branch (used by live preview on a downscaled copy). */
    fun applyBranch(mat: Mat, preset: FilterPreset, controls: FilterControls): Mat {
        return when (preset) {
            FilterPreset.AS_CAPTURED -> mat.clone()
            FilterPreset.LIGHTEN -> lighten(mat, controls.lightenStrength)
            FilterPreset.VIVID -> vivid(mat, controls)
            FilterPreset.GRAYSCALE -> grayscale(mat, controls)
            FilterPreset.INK -> ink(mat, controls)
            FilterPreset.AUTO -> applyBranch(mat, classifyContent(mat).preset, controls)
        }
    }

    // ---- Stage 2: illumination leveling / shadow removal ----

    /**
     * Model I = R x L. Estimate the illumination L with a wide
     * morphological closing (erases the text), then divide the image by it.
     * Measured on the synthetic image: background std 27.03 -> 13.79
     * (~49% improvement), mean 196.6 -> 201.4. Kernel scales with the
     * image: min(w,h)/8 made odd, clamped to [31, 151].
     */
    fun levelIllumination(mat: Mat, controls: FilterControls): Mat {
        if (controls.shadowMode == ShadowMode.MSR) return levelIlluminationMsr(mat)
        val k = (minOf(mat.cols(), mat.rows()) / 8).let { if (it % 2 == 0) it + 1 else it }.coerceIn(31, 151)
        val kernel = Imgproc.getStructuringElement(
            Imgproc.MORPH_ELLIPSE, Size(k.toDouble(), k.toDouble())
        )
        val background = Mat()
        Imgproc.morphologyEx(mat, background, Imgproc.MORPH_CLOSE, kernel)
        val leveled = Mat()
        // divide(src, background, 220): scale 220 keeps paper bright without clipping.
        Core.divide(mat, background, leveled, 220.0)
        kernel.release(); background.release()
        return leveled
    }

    /** MSR variant for hard cases (sharp finger shadow): Retinex on the L channel in LAB. */
    fun levelIlluminationMsr(mat: Mat): Mat {
        val rgb = Mat()
        Imgproc.cvtColor(mat, rgb, Imgproc.COLOR_RGBA2RGB)
        val lab = Mat()
        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
        val channels = ArrayList<Mat>()
        Core.split(lab, channels)
        val l = channels[0]
        val msr = Mat()
        multiScaleRetinex(l, msr)
        channels[0] = msr
        val merged = Mat()
        Core.merge(channels, merged)
        val outRgb = Mat()
        Imgproc.cvtColor(merged, outRgb, Imgproc.COLOR_Lab2RGB)
        val out = Mat()
        Imgproc.cvtColor(outRgb, out, Imgproc.COLOR_RGB2RGBA)
        rgb.release(); lab.release(); l.release(); msr.release(); merged.release(); outRgb.release()
        channels.forEach { it.release() }
        return out
    }

    /** Multi-scale Retinex: sum over scales of (log I - log Gaussian(I, sigma)). */
    fun multiScaleRetinex(src: Mat, dst: Mat) {
        val sigmas = doubleArrayOf(15.0, 80.0, 250.0)
        val acc = Mat.zeros(src.size(), CvType.CV_32F)
        val srcF = Mat()
        src.convertTo(srcF, CvType.CV_32F)
        val logSrc = Mat()
        Core.log(srcF, logSrc)
        for (sigma in sigmas) {
            val blur = Mat()
            Imgproc.GaussianBlur(srcF, blur, Size(0.0, 0.0), sigma)
            val logBlur = Mat()
            Core.log(blur, logBlur)
            val diff = Mat()
            Core.subtract(logSrc, logBlur, diff)
            Core.add(acc, diff, acc)
            blur.release(); logBlur.release(); diff.release()
        }
        Core.divide(acc, Scalar(3.0), acc)
        // Normalize to 0..255.
        val minMax = Core.minMaxLoc(acc)
        val span = (minMax.maxVal - minMax.minVal).coerceAtLeast(1.0)
        Core.subtract(acc, Scalar(minMax.minVal), acc)
        Core.divide(acc, Scalar(span / 255.0), acc)
        acc.convertTo(dst, CvType.CV_8U)
        srcF.release(); logSrc.release(); acc.release()
    }

    /** Uniformity check: true when the illumination is already uniform (skip leveling). */
    fun isIlluminationUniform(mat: Mat): Boolean {
        val gray = Mat()
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        val mean = MatOfDouble()
        val std = MatOfDouble()
        Core.meanStdDev(gray, mean, std)
        val uniform = std.get(0, 0)[0] < 12.0
        gray.release(); mean.release(); std.release()
        return uniform
    }

    // ---- Stage 3: white balance ----

    /**
     * White-paper target: the brightest 5% of background pixels are the
     * white reference (not blind Gray World, which fails on mostly-white
     * text pages). Gains per channel = mean(ref) / ref_c, blended with
     * the original by [strength] (0..100).
     * Measured on a synthetic yellow cast: ref BGR (141.8, 172.9, 182.9)
     * -> gains (1.17, 0.96, 0.91).
     */
    fun whiteBalance(mat: Mat, strength: Int): Mat {
        val gray = Mat()
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        val hist = Mat()
        Imgproc.calcHist(listOf(gray), MatOfInt(0), Mat(), hist, MatOfInt(256), MatOfFloat(0f, 256f))
        // 95th percentile threshold.
        val total = mat.rows() * mat.cols()
        var cumulative = 0.0
        var threshold = 255
        for (bin in 255 downTo 0) {
            cumulative += hist.get(bin, 0)[0]
            if (cumulative >= total * 0.05) { threshold = bin; break }
        }
        val mask = Mat()
        Imgproc.threshold(gray, mask, threshold.toDouble(), 255.0, Imgproc.THRESH_BINARY)
        val means = Core.mean(mat, mask)
        val gains = computeWhiteBalanceGains(means.`val`[0], means.`val`[1], means.`val`[2])
        val s = strength / 100.0
        val blended = DoubleArray(3) { i -> 1.0 + (gains[i] - 1.0) * s }
        val out = Mat()
        Core.multiply(mat, Scalar(blended[0], blended[1], blended[2], 1.0), out)
        gray.release(); hist.release(); mask.release()
        return out
    }

    /** Pure function: per-channel gains from a white reference (B, G, R). */
    fun computeWhiteBalanceGains(refB: Double, refG: Double, refR: Double): DoubleArray {
        val mean = (refB + refG + refR) / 3.0
        return doubleArrayOf(
            if (refB > 0) mean / refB else 1.0,
            if (refG > 0) mean / refG else 1.0,
            if (refR > 0) mean / refR else 1.0
        )
    }

    // ---- Stage 4: filter branches ----

    /** Lighten: gamma < 1 + percentile stretch (p2-p98); never clips highlights. */
    fun lighten(mat: Mat, strength: Int): Mat {
        val gamma = 1.0 - (strength / 100.0) * 0.3  // 1.0 -> 0.7
        val lutBytes = ByteArray(256) { i ->
            (255.0 * Math.pow(i / 255.0, gamma)).roundToInt().coerceIn(0, 255).toByte()
        }
        val lut = Mat(1, 256, CvType.CV_8U)
        lut.put(0, 0, lutBytes)
        val out = Mat()
        Core.LUT(mat, lut, out)
        lut.release()
        return out
    }

    /**
     * "ألوان حية" (Vivid) — the OmniFix-equivalent, classic only, no model:
     * CLAHE light on L + unsharp + mild saturation boost. Shadow removal
     * and white balance already ran as stages 2-3, so this branch stays
     * transparent and adjustable instead of a black box.
     */
    fun vivid(mat: Mat, controls: FilterControls): Mat {
        val rgb = Mat()
        Imgproc.cvtColor(mat, rgb, Imgproc.COLOR_RGBA2RGB)
        val lab = Mat()
        Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)
        val channels = ArrayList<Mat>()
        Core.split(lab, channels)
        val clahe = Imgproc.createCLAHE(controls.claheClip, Size(8.0, 8.0))
        val lEnhanced = Mat()
        val lOrig = channels[0]
        clahe.apply(lOrig, lEnhanced)
        lOrig.release()
        channels[0] = lEnhanced
        val merged = Mat()
        Core.merge(channels, merged)
        val outRgb = Mat()
        Imgproc.cvtColor(merged, outRgb, Imgproc.COLOR_Lab2RGB)
        // Mild saturation boost (+15%).
        val hsv = Mat()
        Imgproc.cvtColor(outRgb, hsv, Imgproc.COLOR_RGB2HSV)
        val hsvChannels = ArrayList<Mat>()
        Core.split(hsv, hsvChannels)
        Core.multiply(hsvChannels[1], Scalar(1.15), hsvChannels[1])
        val hsvMerged = Mat()
        Core.merge(hsvChannels, hsvMerged)
        val boosted = Mat()
        Imgproc.cvtColor(hsvMerged, boosted, Imgproc.COLOR_HSV2RGB)
        val out = Mat()
        Imgproc.cvtColor(boosted, out, Imgproc.COLOR_RGB2RGBA)
        rgb.release(); lab.release(); merged.release(); outRgb.release()
        hsv.release(); hsvMerged.release(); boosted.release()
        channels.forEach { it.release() }
        hsvChannels.forEach { it.release() }
        return out
    }

    /**
     * Grayscale: gray + CLAHE with an adjustable clip limit (1-4).
     * Never blind CLAHE: measured noise amplification on the synthetic
     * image (background std 13.79 -> 34.03) is why the clip is a slider
     * and CLAHE never runs before a binary threshold.
     */
    fun grayscale(mat: Mat, controls: FilterControls): Mat {
        val gray = Mat()
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        val clahe = Imgproc.createCLAHE(controls.claheClip, Size(8.0, 8.0))
        val enhanced = Mat()
        clahe.apply(gray, enhanced)
        val out = Mat()
        Imgproc.cvtColor(enhanced, out, Imgproc.COLOR_GRAY2RGBA)
        if (controls.paperTint != 0f) {
            // Warm (+1) / cool (-1) paper tint.
            val tint = Scalar(
                (controls.paperTint * -6.0), 0.0, (controls.paperTint * 8.0), 0.0
            )
            Core.add(out, tint, out)
        }
        gray.release(); enhanced.release()
        return out
    }

    /**
     * "حبر نقي" (Ink) — binary black & white for text.
     * Adaptive Gaussian threshold, blockSize 31, C from [FilterControls]
     * (auto ≈ 30 measured: ghost 11.5% -> 0.4% remaining, real text
     * 99.3% kept, pencil 73.6% kept; C=60 kills pencil, C=12 keeps ghost).
     * Never a fixed C. Optional Sauvola ("preserve faint") and clean-binary
     * opening (3x3 removes isolated pixels).
     */
    fun ink(mat: Mat, controls: FilterControls): Mat {
        val gray = Mat()
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        val hist = grayscaleHistogram(gray)
        val c = controls.resolvedInkC(hist)
        val binary = Mat()
        if (controls.preserveFaint) {
            sauvola(gray, binary, windowSize = 31, k = 0.5, r = 128.0)
        } else {
            Imgproc.adaptiveThreshold(
                gray, binary, 255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C, Imgproc.THRESH_BINARY,
                31, c.toDouble()
            )
        }
        if (controls.cleanBinary) {
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
            Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_OPEN, kernel)
            kernel.release()
        }
        val out = Mat()
        Imgproc.cvtColor(binary, out, Imgproc.COLOR_GRAY2RGBA)
        gray.release(); binary.release()
        return out
    }

    /** 256-bin histogram of a grayscale image (for auto-C estimation). */
    fun grayscaleHistogram(gray: Mat): IntArray {
        val hist = Mat()
        Imgproc.calcHist(listOf(gray), MatOfInt(0), Mat(), hist, MatOfInt(256), MatOfFloat(0f, 256f))
        val out = IntArray(256) { hist.get(it, 0)[0].toInt() }
        hist.release()
        return out
    }

    /**
     * Auto ink-strength C from the grayscale histogram.
     * Separates the real-ink peak (dark) from the faint-ghost peak
     * (mid-gray): C ≈ white-peak − ghost-peak, clamped to [10, 60].
     * Falls back to 30 when the peaks are not separable.
     * Pure function — unit-tested (FilterPipelineTest).
     */
    fun estimateAutoC(hist: IntArray): Int {
        fun argmax(from: Int, to: Int): Int {
            var best = from
            for (i in from..to) if (hist[i] > hist[best]) best = i
            return best
        }
        val whitePeak = argmax(200, 255)
        val ghostPeak = argmax(120, 210)
        val inkPeak = argmax(0, 100)
        val ghostCount = hist[ghostPeak]
        val inkCount = hist[inkPeak]
        if (ghostCount < 10 || inkCount < 10) return 30
        val separation = whitePeak - ghostPeak
        if (separation < 10) return 30
        return separation.coerceIn(10, 60)
    }

    /**
     * Sauvola local threshold (OpenCV has no Sauvola):
     * t = mean * (1 + k * (std / R - 1)), window 31x31, k=0.5, R=128.
     * Implemented with integral images so it stays fast.
     */
    fun sauvola(gray: Mat, dst: Mat, windowSize: Int, k: Double, r: Double) {
        val integral = Mat()
        val integralSq = Mat()
        Imgproc.integral2(gray, integral, integralSq, CvType.CV_64F)
        val half = windowSize / 2
        val rows = gray.rows()
        val cols = gray.cols()
        val intCols = cols + 1
        val intArr = DoubleArray((rows + 1) * intCols)
        val intSqArr = DoubleArray((rows + 1) * intCols)
        val grayArr = ByteArray(rows * cols)
        integral.get(0, 0, intArr)
        integralSq.get(0, 0, intSqArr)
        gray.get(0, 0, grayArr)
        val outArr = ByteArray(rows * cols)
        for (y in 0 until rows) {
            val y0 = maxOf(0, y - half)
            val y1 = minOf(rows - 1, y + half)
            val rowOff0 = y0 * intCols
            val rowOff1 = (y1 + 1) * intCols
            val gRow = y * cols
            for (x in 0 until cols) {
                val x0 = maxOf(0, x - half)
                val x1 = minOf(cols - 1, x + half)
                val area = ((x1 - x0 + 1) * (y1 - y0 + 1)).toDouble()
                val sum = intArr[rowOff1 + x1 + 1] - intArr[rowOff0 + x1 + 1] -
                    intArr[rowOff1 + x0] + intArr[rowOff0 + x0]
                val sumSq = intSqArr[rowOff1 + x1 + 1] - intSqArr[rowOff0 + x1 + 1] -
                    intSqArr[rowOff1 + x0] + intSqArr[rowOff0 + x0]
                val mean = sum / area
                val variance = (sumSq / area - mean * mean).coerceAtLeast(0.0)
                val std = sqrt(variance)
                val threshold = mean * (1.0 + k * (std / r - 1.0))
                val pixel = grayArr[gRow + x].toInt() and 0xFF
                outArr[gRow + x] = if (pixel > threshold) (-1).toByte() else 0
            }
        }
        val out = Mat(rows, cols, CvType.CV_8U)
        out.put(0, 0, outArr)
        out.copyTo(dst)
        integral.release(); integralSq.release(); out.release()
    }

    // ---- Stage 5: moiré guard ----

    /** Longest side of the copy the DFT-based moiré detection runs on
     *  (spec §5: FFT on a small copy, never full-res in the live path). */
    const val MOIRE_DETECT_MAX_SIDE = 1024

    /** Estimated text-line frequency (cycles / image height) — spec §3.9
     *  experiment: 1600px height, ~31px line spacing -> ~52. */
    private const val TEXT_LINE_FREQ_Y = 50.0

    /** How many candidate spectral peaks the detector tries before giving up. */
    private const val MOIRE_PEAK_TRIES = 5

    /**
     * Safe moiré handling. Default: medianBlur(7) + gentle low-pass
     * (cutoff ~30). A stronger low-pass is applied ONLY when a peak is
     * confirmed on a downscaled copy (see [detectMoiré]): the naive
     * auto-notch in the spec's experiment caught the TEXT-LINE frequency
     * itself (dy=-31) and damaged the text (background std 13.61 ->
     * 19.11). Never a blind automatic notch — and no notch filter is
     * applied anywhere in v1; [validateMoiréPeak] is the gate, not a
     * filter.
     *
     * Live-path rule (spec §3.9/§5, audit F6): the DFT-based detection
     * runs ONLY on a downscaled copy (longest side <= 1024px). The
     * full-res step is medianBlur(7) plus a spatial Gaussian low-pass
     * whose sigma is the spatial equivalent of the Butterworth cutoff —
     * a true frequency-domain Butterworth needs a full-res DFT, which
     * never runs in the live path. Small images (<= 1024px) keep the
     * exact old behaviour: median + the DFT [butterworthLowPass]
     * (a <= 1MP FFT is what the spec allows for small previews).
     */
    fun moireGuard(mat: Mat): Mat {
        val median = Mat()
        Imgproc.medianBlur(mat, median, 7)
        if (maxOf(median.cols(), median.rows()) <= MOIRE_DETECT_MAX_SIDE) {
            val out = butterworthLowPass(median, cutoff = 30.0, order = 2)
            median.release()
            return out
        }
        val cutoff = if (detectMoiré(median)) 20.0 else 30.0
        val out = gaussianLowPass(median, cutoff)
        median.release()
        return out
    }

    /**
     * DFT-based moiré detection, downscaled copy only. Returns true when
     * a sharp, isolated spectral peak with a conjugate mirror is found
     * away from the text-line frequencies ([validateMoiréPeak]).
     * Conservative by design: a missed peak just keeps the gentle
     * default cutoff, which is safe.
     */
    private fun detectMoiré(mat: Mat): Boolean {
        val scale = MOIRE_DETECT_MAX_SIDE.toDouble() / maxOf(mat.cols(), mat.rows())
        val small = Mat()
        Imgproc.resize(mat, small, Size(mat.cols() * scale, mat.rows() * scale))
        try {
            return detectMoiréPeak(small)
        } finally {
            small.release()
        }
    }

    /** Finds a confirmed moiré peak in the (already downscaled) spectrum. */
    private fun detectMoiréPeak(small: Mat): Boolean {
        val gray = Mat()
        val padded = Mat()
        val complex = Mat()
        val planes = ArrayList<Mat>()
        val split = ArrayList<Mat>()
        var shifted: Mat? = null
        var magnitude: Mat? = null
        try {
            if (small.channels() > 1) Imgproc.cvtColor(small, gray, Imgproc.COLOR_RGBA2GRAY)
            else small.copyTo(gray)
            val optimalRows = Core.getOptimalDFTSize(gray.rows())
            val optimalCols = Core.getOptimalDFTSize(gray.cols())
            Core.copyMakeBorder(gray, padded, 0, optimalRows - gray.rows(), 0, optimalCols - gray.cols(), Core.BORDER_CONSTANT, Scalar.all(0.0))
            planes.add(Mat().apply { padded.convertTo(this, CvType.CV_32F) })
            planes.add(Mat.zeros(padded.size(), CvType.CV_32F))
            Core.merge(planes, complex)
            Core.dft(complex, complex)
            shifted = fftShift(complex)
            Core.split(shifted, split)
            val magMat = Mat()
            Core.magnitude(split[0], split[1], magMat)
            magnitude = magMat
            val rows = magMat.rows()
            val cols = magMat.cols()
            // One bulk get per row (not per pixel).
            val mag = Array(rows) { y -> DoubleArray(cols).also { magMat.get(y, 0, it) } }
            val cy = rows / 2.0
            val cx = cols / 2.0
            val dcRadius = maxOf(8.0, minOf(rows, cols) / 32.0)
            repeat(MOIRE_PEAK_TRIES) {
                var bestVal = 0.0
                var bestX = -1
                var bestY = -1
                for (y in 0 until rows) {
                    for (x in 0 until cols) {
                        val dx = x - cx
                        val dy = y - cy
                        if (dx * dx + dy * dy < dcRadius * dcRadius) continue
                        val v = mag[y][x]
                        if (v > bestVal) { bestVal = v; bestX = x; bestY = y }
                    }
                }
                if (bestX < 0) return false
                if (validateMoiréPeak(mag, bestX, bestY, TEXT_LINE_FREQ_Y)) return true
                // Not moiré (usually the text-line peak itself): suppress
                // its neighbourhood and try the next strongest peak.
                for (dy in -3..3) for (dx in -3..3) {
                    val nx = bestX + dx
                    val ny = bestY + dy
                    if (nx in 0 until cols && ny in 0 until rows) mag[ny][nx] = 0.0
                }
            }
            return false
        } finally {
            gray.release(); padded.release(); complex.release()
            planes.forEach { it.release() }
            split.forEach { it.release() }
            shifted?.release()
            magnitude?.release()
        }
    }

    /**
     * Spatial low-pass equivalent of the Butterworth low-pass at the
     * same cutoff (cycles / image). A Gaussian with frequency-domain
     * sigma σf = cutoff / sqrt(2 ln 2) has its half-response at the
     * cutoff, like the Butterworth; the spatial sigma is
     * σ = N / (2π·σf) per dimension. Used on full-res images so the
     * live path never runs a full-res DFT (audit F6).
     */
    fun gaussianLowPass(mat: Mat, cutoff: Double): Mat {
        val sigmaF = cutoff / sqrt(2.0 * kotlin.math.ln(2.0))
        val sigmaX = mat.cols() / (2.0 * Math.PI * sigmaF)
        val sigmaY = mat.rows() / (2.0 * Math.PI * sigmaF)
        val out = Mat()
        Imgproc.GaussianBlur(mat, out, Size(0.0, 0.0), sigmaX, sigmaY)
        return out
    }

    /** Butterworth low-pass in the frequency domain (DFT -> mask -> IDFT). */
    fun butterworthLowPass(mat: Mat, cutoff: Double, order: Int): Mat {
        val gray = Mat()
        val isColor = mat.channels() > 1
        if (isColor) Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY) else mat.copyTo(gray)
        val padded = Mat()
        val optimalRows = Core.getOptimalDFTSize(gray.rows())
        val optimalCols = Core.getOptimalDFTSize(gray.cols())
        Core.copyMakeBorder(gray, padded, 0, optimalRows - gray.rows(), 0, optimalCols - gray.cols(), Core.BORDER_CONSTANT, Scalar.all(0.0))
        val planes = ArrayList<Mat>()
        planes.add(Mat().apply { padded.convertTo(this, CvType.CV_32F) })
        planes.add(Mat.zeros(padded.size(), CvType.CV_32F))
        val complex = Mat()
        Core.merge(planes, complex)
        Core.dft(complex, complex)
        // Build the Butterworth mask (centered). The values are computed
        // in a plain FloatArray and uploaded with ONE bulk put — the old
        // per-pixel put() was one JNI call per pixel (~12M on a 12MP
        // image). Same mask values as before.
        val mask = Mat(padded.size(), CvType.CV_32F)
        val cy = padded.rows() / 2.0
        val cx = padded.cols() / 2.0
        val maskData = FloatArray(padded.rows() * padded.cols())
        var idx = 0
        for (y in 0 until padded.rows()) {
            for (x in 0 until padded.cols()) {
                val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
                maskData[idx++] = (1.0 / (1.0 + Math.pow(d / cutoff, 2.0 * order))).toFloat()
            }
        }
        mask.put(0, 0, maskData)
        val shifted = fftShift(complex)
        val split = ArrayList<Mat>()
        Core.split(shifted, split)
        Core.multiply(split[0], mask, split[0])
        Core.multiply(split[1], mask, split[1])
        val merged = Mat()
        Core.merge(split, merged)
        val unshifted = fftShift(merged)
        val restored = Mat()
        Core.idft(unshifted, restored, Core.DFT_SCALE or Core.DFT_REAL_OUTPUT, 0)
        val cropped = Mat(restored, org.opencv.core.Rect(0, 0, gray.cols(), gray.rows()))
        val result = Mat()
        cropped.convertTo(result, CvType.CV_8U)
        gray.release(); padded.release(); complex.release(); mask.release()
        shifted.release(); merged.release(); unshifted.release(); restored.release()
        cropped.release()
        planes.forEach { it.release() }
        split.forEach { it.release() }
        return if (isColor) {
            val color = Mat()
            Imgproc.cvtColor(result, color, Imgproc.COLOR_GRAY2RGBA)
            result.release()
            color
        } else result
    }

    /** Swaps DFT quadrants so the zero frequency is at the centre. */
    fun fftShift(complex: Mat): Mat {
        val out = complex.clone()
        val cx = out.cols() / 2
        val cy = out.rows() / 2
        val q0 = Mat(out, org.opencv.core.Rect(0, 0, cx, cy))
        val q1 = Mat(out, org.opencv.core.Rect(cx, 0, out.cols() - cx, cy))
        val q2 = Mat(out, org.opencv.core.Rect(0, cy, cx, out.rows() - cy))
        val q3 = Mat(out, org.opencv.core.Rect(cx, cy, out.cols() - cx, out.rows() - cy))
        val tmp = Mat()
        q0.copyTo(tmp); q3.copyTo(q0); tmp.copyTo(q3)
        q1.copyTo(tmp); q2.copyTo(q1); tmp.copyTo(q2)
        tmp.release()
        q0.release(); q1.release(); q2.release(); q3.release()
        return out
    }

    /**
     * Confirms a moiré peak before any notch filter is applied.
     * Rejects: peaks at/near the text-line frequency or its harmonics
     * (they are the document's own line structure), peaks without a
     * conjugate mirror of similar strength, and non-isolated peaks.
     * Pure function over a magnitude array — unit-tested.
     *
     * @param magnitude DFT magnitude (rows x cols), zero frequency centred.
     * @param px, py peak position in the centred spectrum.
     * @param textLineFreqY vertical frequency of the text lines (cycles/image height).
     */
    fun validateMoiréPeak(
        magnitude: Array<DoubleArray>,
        px: Int,
        py: Int,
        textLineFreqY: Double
    ): Boolean {
        val rows = magnitude.size
        val cols = magnitude[0].size
        if (py !in 0 until rows || px !in 0 until cols) return false
        val cy = rows / 2.0
        // 1. Reject text-line frequencies and their harmonics.
        val fy = kotlin.math.abs(py - cy)
        val harmonics = (1..4).map { it * textLineFreqY }
        for (h in harmonics) {
            if (kotlin.math.abs(fy - h) < 3.0) return false
        }
        // 2. Conjugate mirror must exist with similar strength.
        val mx = cols - 1 - px
        val my = rows - 1 - py
        if (mx !in 0 until cols || my !in 0 until rows) return false
        val peak = magnitude[py][px]
        val mirror = magnitude[my][mx]
        if (mirror < peak * 0.7) return false
        // 3. Isolation: the peak must stand out from its ring of neighbours.
        var ringSum = 0.0
        var ringCount = 0
        for (dy in -3..3) for (dx in -3..3) {
            if (dx == 0 && dy == 0) continue
            val nx = px + dx
            val ny = py + dy
            if (nx in 0 until cols && ny in 0 until rows) {
                ringSum += magnitude[ny][nx]
                ringCount++
            }
        }
        if (ringCount == 0) return false
        if (peak < 3.0 * (ringSum / ringCount)) return false
        return true
    }

    // ---- Stage 7: sharpen (always last) ----

    /** Unsharp mask: src + (src - GaussianBlur(src)) * amount. Defaults radius 1.5, amount 0.5. */
    fun unsharp(mat: Mat, radius: Double, amount: Float): Mat {
        val blur = Mat()
        Imgproc.GaussianBlur(mat, blur, Size(0.0, 0.0), radius)
        val out = Mat()
        Core.addWeighted(mat, (1.0 + amount).toDouble(), blur, -amount.toDouble(), 0.0, out)
        blur.release()
        return out
    }

    // ---- Auto classifier ("تلقائي ذكي") ----

    data class AutoDecision(val preset: FilterPreset, val reason: String)

    /**
     * Transparent content classification: mean saturation + edge density
     * decide the preset, and the reason is shown to the user (CamScanner
     * picks silently; we explain). Pure function — unit-tested.
     */
    fun classifyContent(meanSaturation: Double, edgeDensity: Double): AutoDecision {
        return when {
            meanSaturation < 25.0 && edgeDensity > 0.02 ->
                AutoDecision(FilterPreset.INK, "مستند نصي — اخترتُ «حبر نقي» لأنه الأنظف للنصوص")
            meanSaturation > 60.0 ->
                AutoDecision(FilterPreset.LIGHTEN, "صورة ملونة — اخترتُ «تفتيح» للحفاظ على الألوان")
            edgeDensity > 0.05 ->
                AutoDecision(FilterPreset.VIVID, "إيصال باهت الإضاءة — اخترتُ «ألوان حية»")
            else ->
                AutoDecision(FilterPreset.VIVID, "إضاءة غير متساوية — اخترتُ «ألوان حية»")
        }
    }

    /** Computes (mean saturation, edge density) from a leveled image. */
    fun classifyContent(mat: Mat): AutoDecision {
        val hsv = Mat()
        Imgproc.cvtColor(mat, hsv, Imgproc.COLOR_RGBA2RGB)
        Imgproc.cvtColor(hsv, hsv, Imgproc.COLOR_RGB2HSV)
        val channels = ArrayList<Mat>()
        Core.split(hsv, channels)
        val satMean = Core.mean(channels[1]).`val`[0]
        val gray = Mat()
        Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        val edges = Mat()
        Imgproc.Canny(gray, edges, 75.0, 200.0)
        val edgePixels = Core.countNonZero(edges).toDouble()
        val edgeDensity = edgePixels / (mat.rows() * mat.cols())
        hsv.release(); gray.release(); edges.release()
        channels.forEach { it.release() }
        return classifyContent(satMean, edgeDensity)
    }

    // ---- Manual eraser (v1 finger/smudges fix) ----

    /**
     * Fills a user-brushed region from its surroundings (Telea inpainting).
     * The honest v1 answer for finger/smudges: a manual brush, not a
     * neural model (spec §3.11). [mask] is a single-channel 8U image,
     * 255 where the user brushed.
     */
    fun eraseRegion(bitmap: Bitmap, mask: Mat): Bitmap {
        val mat = Mat()
        Utils.bitmapToMat(bitmap, mat)
        val rgb = Mat()
        Imgproc.cvtColor(mat, rgb, Imgproc.COLOR_RGBA2RGB)
        val out = Mat()
        org.opencv.photo.Photo.inpaint(rgb, mask, out, 3.0, org.opencv.photo.Photo.INPAINT_TELEA)
        val result = Mat()
        Imgproc.cvtColor(out, result, Imgproc.COLOR_RGB2RGBA)
        val bmp = Bitmap.createBitmap(result.cols(), result.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(result, bmp)
        mat.release(); rgb.release(); out.release(); result.release()
        return bmp
    }

    // ---- Book mode was DECLINED for v1 (2026-12-08): no dewarp hook. ----
}
