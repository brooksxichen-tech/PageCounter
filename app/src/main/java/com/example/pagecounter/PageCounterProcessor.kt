package com.example.pagecounter

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.roundToInt

enum class RecognitionMode(val label: String, val hint: String) {
    NEAT_STACK("齐整叠放", "纸张齐整叠放，拍摄侧面边缘"),
    FANNED("搓开扇形", "将纸张搓开呈阶梯状再拍摄")
}

data class ProcessingParams(
    val mode: RecognitionMode = RecognitionMode.FANNED,
    val sensitivity: Float = 0.5f,
    val cannyLow: Float = 50f,
    val cannyHigh: Float = 150f
)

object PageCounterProcessor {

    fun countPages(bitmap: Bitmap, params: ProcessingParams = ProcessingParams()): Int {
        return when (params.mode) {
            RecognitionMode.NEAT_STACK -> countByHoughLines(bitmap, params)
            RecognitionMode.FANNED -> countByProfile(bitmap, params)
        }
    }

    // ── Mode 1: Neat stack → HoughLinesP horizontal-line detection ──────────

    private fun countByHoughLines(bitmap: Bitmap, params: ProcessingParams): Int {
        val src = Mat()
        val gray = Mat()
        val edges = Mat()
        val lines = Mat()
        return try {
            Utils.bitmapToMat(bitmap, src)

            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)

            Imgproc.Canny(gray, edges, params.cannyLow.toDouble(), params.cannyHigh.toDouble())

            val voteThreshold = (80 - 60 * params.sensitivity).roundToInt().coerceAtLeast(10)
            val minLength = (gray.cols() * 0.05).coerceAtLeast(30.0)
            val maxGap = (gray.cols() * 0.02).coerceAtLeast(10.0)
            Imgproc.HoughLinesP(edges, lines, 1.0, Math.PI / 180, voteThreshold, minLength, maxGap)

            val yCoords = mutableListOf<Double>()
            for (i in 0 until lines.rows()) {
                val v = lines.get(i, 0)
                val angle = abs(Math.atan2(v[3] - v[1], v[2] - v[0]) * 180.0 / Math.PI)
                if (angle < 15.0 || angle > 165.0) {
                    yCoords.add((v[1] + v[3]) / 2.0)
                }
            }
            yCoords.sort()

            val basePx = gray.rows() * 0.003
            val clusterPx = (basePx * (2.0 - params.sensitivity)).coerceAtLeast(2.0)
            clusterCoordinates(yCoords, clusterPx)
        } finally {
            src.release()
            gray.release()
            edges.release()
            lines.release()
        }
    }

    // ── Mode 2: Fanned paper → Sobel-Y projection + peak counting ───────────
    //
    // When paper is fanned out (搓开, like before stamping 骑缝章), each page
    // edge creates a horizontal "step". We detect these by computing the
    // vertical gradient (Sobel Y), projecting it onto the Y-axis to get a 1-D
    // intensity profile, then counting local maxima (peaks) in that signal.

    private fun countByProfile(bitmap: Bitmap, params: ProcessingParams): Int {
        val src = Mat()
        val gray = Mat()
        val sobelY = Mat()
        val rowAvg = Mat()
        return try {
            Utils.bitmapToMat(bitmap, src)

            Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)

            Imgproc.Sobel(gray, sobelY, CvType.CV_64F, 0, 1)
            Core.convertScaleAbs(sobelY, sobelY)

            Core.reduce(sobelY, rowAvg, 1, Core.REDUCE_AVG, CvType.CV_64F)

            val profile = DoubleArray(rowAvg.rows()) { rowAvg.get(it, 0)[0] }
            if (profile.isEmpty()) return 0

            val sigma = 1.5 + 1.5 * (1.0 - params.sensitivity)
            val smoothed = gaussianSmooth1D(profile, sigma)
            if (smoothed.isEmpty()) return 0

            val sorted = smoothed.copyOf().apply { sort() }
            val pctIndex = (sorted.size * (0.5 + 0.4 * (1.0 - params.sensitivity)))
                .toInt().coerceIn(0, sorted.size - 1)
            val threshold = sorted[pctIndex]

            val baseDist = gray.rows() * 0.003
            val minDist = (baseDist * (2.0 - params.sensitivity)).roundToInt().coerceAtLeast(3)
            countPeaks(smoothed, threshold, minDist)
        } finally {
            src.release()
            gray.release()
            sobelY.release()
            rowAvg.release()
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun clusterCoordinates(sortedY: List<Double>, threshold: Double): Int {
        if (sortedY.isEmpty()) return 0
        var count = 1
        var lastY = sortedY[0]
        for (i in 1 until sortedY.size) {
            if (sortedY[i] - lastY > threshold) {
                count++
                lastY = sortedY[i]
            }
        }
        return count
    }

    private fun gaussianSmooth1D(data: DoubleArray, sigma: Double): DoubleArray {
        val radius = (sigma * 3).roundToInt()
        val kernel = DoubleArray(2 * radius + 1) { i ->
            val x = i - radius
            Math.exp(-(x * x) / (2.0 * sigma * sigma))
        }
        val sum = kernel.sum()
        kernel.indices.forEach { kernel[it] /= sum }

        return DoubleArray(data.size) { i ->
            var v = 0.0
            for (k in kernel.indices) {
                v += data[(i + k - radius).coerceIn(data.indices)] * kernel[k]
            }
            v
        }
    }

    private fun countPeaks(data: DoubleArray, threshold: Double, minDist: Int): Int {
        val peaks = mutableListOf<Int>()
        for (i in 1 until data.size - 1) {
            if (data[i] > threshold && data[i] > data[i - 1] && data[i] > data[i + 1]) {
                if (peaks.isEmpty() || i - peaks.last() >= minDist) {
                    peaks.add(i)
                }
            }
        }
        return peaks.size
    }
}
