package com.qirtas.scanner.scan

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Thread-confined tracker for auto-capture. A document must occupy enough
 * of the frame and remain within a small corner displacement for several
 * consecutive analysis samples before capture is allowed.
 */
internal class AutoCaptureStability(
    private val minimumAreaFraction: Double = 0.25,
    private val maximumCornerMovementPx: Double = 20.0,
    private val requiredStableTransitions: Int = 4
) {
    private var previousCorners: List<Pair<Double, Double>>? = null
    private var stableTransitions = 0

    fun observe(
        corners: List<Pair<Double, Double>>?,
        frameWidth: Int,
        frameHeight: Int
    ): Boolean {
        if (corners == null || corners.size != 4 || frameWidth <= 0 || frameHeight <= 0) {
            reset()
            return false
        }

        val area = polygonArea(corners)
        if (area / (frameWidth.toDouble() * frameHeight.toDouble()) <= minimumAreaFraction) {
            reset()
            return false
        }

        val previous = previousCorners
        val stable = previous != null && corners.indices.all { index ->
            val current = corners[index]
            val prior = previous[index]
            hypot(current.first - prior.first, current.second - prior.second) < maximumCornerMovementPx
        }
        stableTransitions = if (stable) stableTransitions + 1 else 0
        previousCorners = corners.toList()
        return stableTransitions >= requiredStableTransitions
    }

    fun reset() {
        previousCorners = null
        stableTransitions = 0
    }

    private fun polygonArea(points: List<Pair<Double, Double>>): Double {
        var twiceArea = 0.0
        points.indices.forEach { index ->
            val current = points[index]
            val next = points[(index + 1) % points.size]
            twiceArea += current.first * next.second - next.first * current.second
        }
        return abs(twiceArea) / 2.0
    }
}
