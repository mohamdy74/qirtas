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
 * "Can only use lower 16 bits for requestCode". Direct startActivityForResult
 * with small explicit codes passes the framework check. MainActivity forwards
 * onActivityResult / onRequestPermissionsResult here.
 *
 * Callbacks are process-local: they survive configuration changes but not
 * process death. Request codes are single-flight; a duplicate launch is
 * rejected rather than silently replacing the callback for an open picker.
 */
object PickerBypass {
    private val resultCallbacks = mutableMapOf<Int, (Int, Intent?) -> Unit>()
    private val permissionCallbacks = mutableMapOf<Int, (Boolean) -> Unit>()

    private fun requireValidRequestCode(requestCode: Int) {
        require(requestCode in 0..0xFFFF) {
            "requestCode must fit in the lower 16 bits: $requestCode"
        }
    }

    @Suppress("DEPRECATION")
    @Synchronized
    fun launch(activity: Activity, intent: Intent, requestCode: Int, onResult: (Int, Intent?) -> Unit) {
        requireValidRequestCode(requestCode)
        check(!resultCallbacks.containsKey(requestCode)) {
            "A picker is already pending for requestCode=$requestCode"
        }
        resultCallbacks[requestCode] = onResult
        try {
            activity.startActivityForResult(intent, requestCode)
        } catch (e: RuntimeException) {
            resultCallbacks.remove(requestCode)
            throw e
        }
    }

    @Synchronized
    fun requestPermission(activity: Activity, permission: String, requestCode: Int, onResult: (Boolean) -> Unit) {
        requireValidRequestCode(requestCode)
        check(!permissionCallbacks.containsKey(requestCode)) {
            "A permission request is already pending for requestCode=$requestCode"
        }
        permissionCallbacks[requestCode] = onResult
        try {
            ActivityCompat.requestPermissions(activity, arrayOf(permission), requestCode)
        } catch (e: RuntimeException) {
            permissionCallbacks.remove(requestCode)
            throw e
        }
    }

    @Synchronized
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        val callback = resultCallbacks.remove(requestCode) ?: return false
        callback(resultCode, data)
        return true
    }

    @Synchronized
    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray): Boolean {
        val callback = permissionCallbacks.remove(requestCode) ?: return false
        callback(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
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
