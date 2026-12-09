package com.qirtas.scanner.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/**
 * Backup destination (v0.1.0-mvp-4, user-requested):
 * - APP_FOLDER: the zip goes straight into the app's own files, in a
 *   folder named "backup" (getExternalFilesDir("backup")) — no picker,
 *   no questions. This is the default.
 * - CUSTOM_FOLDER: the user picks a folder once (SAF OpenDocumentTree);
 *   the permission is persisted, so later backups go there directly.
 */
object BackupPrefs {
    private const val PREFS = "backup_location"
    private const val KEY_MODE = "mode"
    private const val KEY_TREE_URI = "tree_uri"
    private const val KEY_FOLDER_NAME = "folder_name"

    enum class Mode { APP_FOLDER, CUSTOM_FOLDER }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getMode(context: Context): Mode =
        runCatching { Mode.valueOf(prefs(context).getString(KEY_MODE, null) ?: "") }
            .getOrDefault(Mode.APP_FOLDER)

    fun setMode(context: Context, mode: Mode) {
        prefs(context).edit().putString(KEY_MODE, mode.name).apply()
    }

    fun getTreeUri(context: Context): Uri? =
        prefs(context).getString(KEY_TREE_URI, null)?.let { Uri.parse(it) }

    fun setCustomFolder(context: Context, uri: Uri, displayName: String) {
        prefs(context).edit()
            .putString(KEY_TREE_URI, uri.toString())
            .putString(KEY_FOLDER_NAME, displayName)
            .putString(KEY_MODE, Mode.CUSTOM_FOLDER.name)
            .apply()
    }

    fun getFolderName(context: Context): String? =
        prefs(context).getString(KEY_FOLDER_NAME, null)

    /** Display name of a tree URI (the folder's name), or null. */
    fun displayNameOf(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
