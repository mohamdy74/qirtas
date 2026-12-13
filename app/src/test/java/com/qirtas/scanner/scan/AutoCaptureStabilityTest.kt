package com.qirtas.scanner.scan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCaptureStabilityTest {
    private val stablePage = listOf(
        10.0 to 10.0,
        390.0 to 10.0,
        390.0 to 470.0,
        10.0 to 470.0
    )

    @Test
    fun requiresSeveralStableSamplesBeforeCapture() {
        val tracker = AutoCaptureStability()

        assertFalse(tracker.observe(stablePage, 400, 480))
        assertFalse(tracker.observe(stablePage, 400, 480))
        assertFalse(tracker.observe(stablePage, 400, 480))
        assertFalse(tracker.observe(stablePage, 400, 480))
        assertTrue(tracker.observe(stablePage, 400, 480))
    }

    @Test
    fun movementResetsTheStabilityWindow() {
        val tracker = AutoCaptureStability()
        repeat(3) { tracker.observe(stablePage, 400, 480) }
        val moved = stablePage.map { (x, y) -> (x + 40.0) to y }

        assertFalse(tracker.observe(moved, 400, 480))
        repeat(3) { assertFalse(tracker.observe(moved, 400, 480)) }
        assertTrue(tracker.observe(moved, 400, 480))
    }

    @Test
    fun smallOrMissingDocumentResetsTheStabilityWindow() {
        val tracker = AutoCaptureStability()
        repeat(3) { tracker.observe(stablePage, 400, 480) }
        val small = listOf(150.0 to 180.0, 250.0 to 180.0, 250.0 to 300.0, 150.0 to 300.0)

        assertFalse(tracker.observe(small, 400, 480))
        assertFalse(tracker.observe(null, 400, 480))
        repeat(4) { assertFalse(tracker.observe(stablePage, 400, 480)) }
        assertTrue(tracker.observe(stablePage, 400, 480))
    }
}
