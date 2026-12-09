package com.qirtas.scanner.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import com.qirtas.scanner.R
import com.qirtas.scanner.diagnostics.Crumbs

/** Detail string used in every launch/bind error path: "Class: message". */
internal fun Throwable.detail(): String = "${javaClass.simpleName}: $message"

/**
 * Launch a system picker/intent safely: a missing/broken handler shows a
 * message instead of killing the app. Catches Throwable, not just
 * Exception: R8/native failures surface as Error. Returns false on failure.
 */
fun Context.safeLaunch(launch: () -> Unit, onError: (String) -> Unit): Boolean {
    return try {
        Crumbs.mark("launch.before")
        launch()
        true
    } catch (e: ActivityNotFoundException) {
        val d = e.detail()
        onError(getString(R.string.status_no_picker) + " ($d)")
        Crumbs.mark("launch.THROW $d")
        false
    } catch (t: Throwable) {
        val d = t.detail()
        onError(getString(R.string.status_import_failed) + " ($d)")
        Crumbs.mark("launch.THROW $d")
        false
    }
}
