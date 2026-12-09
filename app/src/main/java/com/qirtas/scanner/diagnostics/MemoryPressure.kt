package com.qirtas.scanner.diagnostics

import android.os.Debug

/**
 * OOM work (2026-12-09): the mvp-6 process was killed by low memory
 * (11:45) and then died with a Java-heap OutOfMemoryError at the
 * 512 MB cap (11:50) — while QirtasApp's onTrimMemory only WROTE A
 * CRUMB and released nothing. Two jobs live here:
 *
 * 1. A releaser registry: any cache that can be rebuilt on demand
 *    (e.g. PdfViewModel's thumbnail cache) registers a callback that
 *    DROPS ITS REFERENCES on memory pressure (the trim level tells it how much to drop). Releasers must NEVER
 *    recycle a bitmap — a visible card may still be drawing the
 *    cache-owned bitmap, and recycling it mid-draw crashes with
 *    "Canvas: trying to use a recycled bitmap" (PdfViewModel P0-2).
 *    Dropping the reference is enough: the bitmap becomes GC-able
 *    the moment no screen holds it.
 * 2. A one-line heap snapshot for crumbs, so the NEXT low-memory
 *    incident records how full the heap actually was instead of
 *    just "trimMemory level=N".
 *
 * Diagnostic + release only — never throws.
 */
object MemoryPressure {

    private val releasers = mutableListOf<(Int) -> Unit>()

    /** Registers a level-aware drop-references releaser (see the class doc) and returns an unregister callback. */
    @Synchronized
    fun register(releaser: (Int) -> Unit): () -> Unit {
        releasers.add(releaser)
        return { unregister(releaser) }
    }

    @Synchronized
    fun unregister(releaser: (Int) -> Unit) {
        releasers.remove(releaser)
    }

    /** How many releasers are registered (for the crumb line). */
    @Synchronized
    fun releaserCount(): Int = releasers.size

    /** Runs every registered releaser with the given trim level, best effort, never throws. */
    @Synchronized
    fun release(level: Int) {
        val copy = releasers.toList()
        for (releaser in copy) {
            try {
                releaser(level)
            } catch (_: Exception) {
            }
        }
    }

    /** "heap=412/512MB free=38MB native=96MB" — Java heap used/max,
     *  Java free, and native heap allocated. */
    fun heapSnapshot(): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
        val maxMb = rt.maxMemory() / 1048576
        val freeMb = rt.freeMemory() / 1048576
        val nativeMb = Debug.getNativeHeapAllocatedSize() / 1048576
        return "heap=${usedMb}/${maxMb}MB free=${freeMb}MB native=${nativeMb}MB"
    }
}
