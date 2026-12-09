package com.qirtas.scanner.ui.screens

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.ActivityCompat

/**
 * Direct startActivityForResult replacement for ActivityResultLauncher.
 *
 * On this device (vivo V2543, Android 16) every launcher.launch() throws
 * "Can only use lower 16 bits for requestCode" — the Activity Result
 * registry path is broken, so system pickers never open. Direct
 * startActivityForResult with small explicit codes (< 65536) passes the
 * framework check. MainActivity forwards onActivityResult /
 * onRequestPermissionsResult here.
 *
 * Callbacks live in this process-wide object, so they survive a config
 * change while the picker is open; only a process death drops them.
 */
object PickerBypass {
    private val resultCallbacks = mutableMapOf<Int, (Int, Intent?) -> Unit>()
    private val permissionCallbacks = mutableMapOf<Int, (Boolean) -> Unit>()

    @Suppress("DEPRECATION")
    fun launch(activity: Activity, intent: Intent, requestCode: Int, onResult: (Int, Intent?) -> Unit) {
        resultCallbacks[requestCode] = onResult
        activity.startActivityForResult(intent, requestCode)
    }

    fun requestPermission(activity: Activity, permission: String, requestCode: Int, onResult: (Boolean) -> Unit) {
        permissionCallbacks[requestCode] = onResult
        ActivityCompat.requestPermissions(activity, arrayOf(permission), requestCode)
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        val cb = resultCallbacks.remove(requestCode) ?: return false
        cb(resultCode, data)
        return true
    }

    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray): Boolean {
        val cb = permissionCallbacks.remove(requestCode) ?: return false
        cb(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        return true
    }
}

/** URIs from a GET_CONTENT / OPEN_DOCUMENT result (ClipData or single data). */
fun Intent?.pickUris(): List<Uri> {
    if (this == null) return emptyList()
    val clip = clipData
    if (clip != null) return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    return listOfNotNull(data)
}

/** Small explicit request codes — all < 65536 (framework lower-16-bits rule). */
object PickerCodes {
    const val HOME_IMAGES = 1001
    const val HOME_PDFS = 1002
    const val HOME_SINGLE_PDF = 1003
    const val HOME_OCR = 1004
    const val CAMERA_IMAGES = 1005
    const val CAMERA_FILES = 1006
    const val CAMERA_PERMISSION = 1007
    const val FILES_PDFS = 1008
    const val SETTINGS_FOLDER = 1009
}
