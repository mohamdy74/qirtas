package com.qirtas.scanner.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.qirtas.scanner.R
import com.qirtas.scanner.SignatureStampManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
/**
 * Signatures library picker: pick a saved signature (or create a new
 * one inline) and stamp it on every page. Picking also sets the default
 * signature for future exports.
 */
@Composable
fun SignatureLibraryDialog(
    onApply: (Bitmap) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember {
        mutableStateOf(SignatureStampManager.listSignatures(context))
    }
    var bitmaps by remember { mutableStateOf<Map<Long, Bitmap>>(emptyMap()) }
    var selectedId by rememberSaveable {
        mutableStateOf(SignatureStampManager.getDefaultId(context))
    }
    var confirmDeleteId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameText by rememberSaveable { mutableStateOf("") }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var createMode by rememberSaveable { mutableStateOf(0) } // 0 = draw, 1 = type
    var createName by rememberSaveable { mutableStateOf("") }
    var typedText by rememberSaveable { mutableStateOf("") }
    // P0-8 note: padState (in-progress drawn strokes) is intentionally
    // NOT saveable — strokes are not Bundle-safe; a rotation during
    // drawing loses the in-progress strokes only, never a saved signature.
    val padState = rememberSignaturePadState()

    fun reload() {
        entries = SignatureStampManager.listSignatures(context)
        // OOM fix: recycle the previous thumbnails before loading new
        // ones — reload() re-decodes fresh bitmaps each time and the old
        // map was never recycled. Done on the calling (Main) thread
        // after dropping them from state, so no draw can reference them.
        val old = bitmaps
        bitmaps = emptyMap()
        old.values.forEach { if (!it.isRecycled) it.recycle() }
        scope.launch(Dispatchers.IO) {
            val map = entries.mapNotNull { e ->
                SignatureStampManager.loadSignature(context, e.id)?.let { e.id to it }
            }.toMap()
            withContext(Dispatchers.Main) { bitmaps = map }
        }
    }

    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.annotate_signature)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty()) {
                    Text(stringResource(R.string.signature_library_empty))
                }
                entries.forEach { entry ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedId = entry.id }
                    ) {
                        if (renameId == entry.id) {
                            OutlinedTextField(
                                value = renameText,
                                onValueChange = { renameText = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                SignatureStampManager.renameSignature(context, entry.id, renameText)
                                renameId = null
                                reload()
                            }) { Text(stringResource(R.string.signature_save)) }
                        } else {
                            bitmaps[entry.id]?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(64.dp, 32.dp)
                                )
                            }
                            Text(entry.name, modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                renameId = entry.id
                                renameText = entry.name
                            }) {
                                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.signature_rename))
                            }
                            TextButton(onClick = {
                                if (confirmDeleteId == entry.id) {
                                    SignatureStampManager.deleteSignature(context, entry.id)
                                    if (selectedId == entry.id) selectedId = null
                                    confirmDeleteId = null
                                    reload()
                                } else confirmDeleteId = entry.id
                            }) {
                                Text(
                                    stringResource(
                                        if (confirmDeleteId == entry.id) R.string.signature_delete_confirm
                                        else R.string.signature_delete
                                    )
                                )
                            }
                        }
                    }
                }
                TextButton(onClick = { showCreate = !showCreate }) {
                    Text(stringResource(R.string.signature_new))
                }
                if (showCreate) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = createMode == 0,
                            onClick = { createMode = 0 },
                            label = { Text(stringResource(R.string.signature_draw)) }
                        )
                        FilterChip(
                            selected = createMode == 1,
                            onClick = { createMode = 1 },
                            label = { Text(stringResource(R.string.signature_type)) }
                        )
                    }
                    if (createMode == 0) {
                        SignaturePad(state = padState)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { padState.undo() },
                                enabled = padState.canUndo
                            ) { Text(stringResource(R.string.signature_undo)) }
                        }
                    } else {
                        OutlinedTextField(
                            value = typedText,
                            onValueChange = { typedText = it },
                            label = { Text(stringResource(R.string.signature_type_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = createName,
                        onValueChange = { createName = it },
                        label = { Text(stringResource(R.string.signature_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        val bitmap = if (createMode == 0) padState.toBitmap()
                        else renderTypedSignature(typedText)
                        if (bitmap != null) {
                            val saved = SignatureStampManager.saveSignature(
                                context, bitmap,
                                createName.ifBlank { context.getString(R.string.signature_default_name) }
                            )
                            selectedId = saved.id
                            padState.clear()
                            createName = ""
                            typedText = ""
                            showCreate = false
                            reload()
                        }
                    }) { Text(stringResource(R.string.signature_save)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val id = selectedId ?: return@TextButton
                    val bitmap = SignatureStampManager.loadSignature(context, id) ?: return@TextButton
                    SignatureStampManager.setDefaultId(context, id)
                    onApply(bitmap)
                },
                enabled = selectedId != null
            ) { Text(stringResource(R.string.annotate_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ocr_close)) }
        }
    )
}
