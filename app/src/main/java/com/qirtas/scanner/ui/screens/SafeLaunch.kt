package com.qirtas.scanner.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import com.qirtas.scanner.R
import com.qirtas.scanner.diagnostics.Crumbs

/** Detail string used in every launch/bind error path: "Class: message". */
internal fun Throwable.detail(): String = "${javaClass.simpleName}: $message"

/**
 * Launch a system picker/intent safely: a missing or broken handler shows a
 * message instead of terminating the app. Catch Exception rather than
 * Throwable: VM-fatal errors (for example OutOfMemoryError and ThreadDeath)
 * must not be converted into ordinary UI failures.
 *
 * Returns false when the synchronous launch fails. A successful return only
 * means Android accepted the launch; it does not imply that the external
 * activity completed successfully.
 */
fun Context.safeLaunch(launch: () -> Unit, onError: (String) -> Unit): Boolean {
    return try {
        Crumbs.mark("launch.before")
        launch()
        Crumbs.mark("launch.ok")
        true
    } catch (e: ActivityNotFoundException) {
        val detail = e.detail()
        onError(getString(R.string.status_no_picker) + " ($detail)")
        Crumbs.mark("launch.THROW $detail")
        false
    } catch (e: Exception) {
        val detail = e.detail()
        onError(getString(R.string.status_import_failed) + " ($detail)")
        Crumbs.mark("launch.THROW $detail")
        false
    }
}
