package com.qirtas.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.qirtas.scanner.pdf.PdfAnnotations
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Signatures LIBRARY (v1, replaces the single saved signature):
 * the user saves MULTIPLE signatures (drawn by hand or typed); when
 * applying a signature to a new file, a list opens — pick one or create
 * a new one. Each saved signature can be renamed and deleted.
 * All stored locally only: PNGs under filesDir/signatures/ + a small
 * JSON index in private prefs. Nothing leaves the device.
 *
 * This is NOT the removed one-time manual signing (draw fresh for one
 * document — removed 2026-12-08 by user request); the library is
 * reusable saved signatures applied automatically.
 */
object SignatureStampManager {

    private const val PREFS = "signature_library"
    private const val KEY_INDEX = "index"
    private const val KEY_DEFAULT_ID = "default_id"
    private const val KEY_POSITION = "position"
    private const val KEY_WIDTH_PT = "width_pt"
    private const val KEY_AUTO_STAMP = "auto_stamp"

    data class SavedSignature(
        val id: Long,
        val name: String,
        val createdAt: Long
    )

    private fun signaturesDir(context: Context): File =
        File(context.filesDir, "signatures").apply { mkdirs() }

    fun signatureFile(context: Context, id: Long): File =
        File(signaturesDir(context), "sig_$id.png")

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun listSignatures(context: Context): List<SavedSignature> {
        val raw = prefs(context).getString(KEY_INDEX, null) ?: return emptyList()
        val out = mutableListOf<SavedSignature>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.getLong("id")
                // Drop index entries whose PNG is gone (e.g. cleared storage).
                if (!signatureFile(context, id).exists()) continue
                out += SavedSignature(id, o.getString("name"), o.getLong("createdAt"))
            }
        } catch (e: Exception) {
            // Corrupt index: start fresh rather than crash the app.
            return emptyList()
        }
        return out.sortedByDescending { it.createdAt }
    }

    private fun saveIndex(context: Context, list: List<SavedSignature>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("createdAt", s.createdAt)
            })
        }
        prefs(context).edit().putString(KEY_INDEX, arr.toString()).apply()
    }

    /** Saves a new signature PNG + index entry. Returns the saved entry. */
    fun saveSignature(context: Context, bitmap: Bitmap, name: String): SavedSignature {
        val id = java.util.UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        FileOutputStream(signatureFile(context, id)).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val entry = SavedSignature(id, name.trim().ifBlank { "Signature" }, id)
        val list = listSignatures(context) + entry
        saveIndex(context, list)
        // First signature becomes the default automatically.
        if (getDefaultId(context) == null) setDefaultId(context, id)
        return entry
    }

    fun renameSignature(context: Context, id: Long, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val list = listSignatures(context).map {
            if (it.id == id) it.copy(name = clean) else it
        }
        saveIndex(context, list)
    }

    fun deleteSignature(context: Context, id: Long) {
        signatureFile(context, id).delete()
        val list = listSignatures(context).filter { it.id != id }
        saveIndex(context, list)
        if (getDefaultId(context) == id) {
            setDefaultId(context, list.firstOrNull()?.id)
        }
    }

    fun loadSignature(context: Context, id: Long): Bitmap? {
        val file = signatureFile(context, id)
        return if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
    }

    fun hasSignature(context: Context): Boolean = listSignatures(context).isNotEmpty()

    fun getDefaultId(context: Context): Long? {
        val id = prefs(context).getLong(KEY_DEFAULT_ID, -1L)
        return if (id == -1L) null else id
    }

    fun setDefaultId(context: Context, id: Long?) {
        prefs(context).edit().putLong(KEY_DEFAULT_ID, id ?: -1L).apply()
    }

    /** The default signature (first saved, or the last one picked). Null when the library is empty. */
    fun getDefaultSignature(context: Context): SavedSignature? {
        val list = listSignatures(context)
        if (list.isEmpty()) return null
        val defaultId = getDefaultId(context)
        return list.firstOrNull { it.id == defaultId } ?: list.first()
    }

    fun loadDefaultSignature(context: Context): Bitmap? {
        val entry = getDefaultSignature(context) ?: return null
        return loadSignature(context, entry.id)
    }

    fun getPosition(context: Context): PdfAnnotations.AnnotPosition = try {
        PdfAnnotations.AnnotPosition.valueOf(
            prefs(context).getString(KEY_POSITION, PdfAnnotations.AnnotPosition.BOTTOM_RIGHT.name)
                ?: PdfAnnotations.AnnotPosition.BOTTOM_RIGHT.name
        )
    } catch (e: IllegalArgumentException) {
        PdfAnnotations.AnnotPosition.BOTTOM_RIGHT
    }

    fun setPosition(context: Context, position: PdfAnnotations.AnnotPosition) {
        prefs(context).edit().putString(KEY_POSITION, position.name).apply()
    }

    fun getWidthPt(context: Context): Float =
        prefs(context).getFloat(KEY_WIDTH_PT, 180f)

    fun setWidthPt(context: Context, widthPt: Float) {
        prefs(context).edit().putFloat(KEY_WIDTH_PT, widthPt.coerceIn(120f, 240f)).apply()
    }

    fun isAutoStamp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_STAMP, false)

    fun setAutoStamp(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_STAMP, enabled).apply()
    }
}
