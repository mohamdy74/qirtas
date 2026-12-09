package com.qirtas.scanner.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.qirtas.scanner.R
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap
import com.qirtas.scanner.ui.pdfMeta

/**
 * Batch 4 (v1): long-press quick preview — peek at a file (first page)
 * without opening it. Shows the first page, name, page count and size.
 */
@Composable
fun QuickPreviewDialog(
    record: PdfFile,
    viewModel: PdfViewModel,
    onOpen: () -> Unit,
    onDismiss: () -> Unit
) {
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(record.id) {
        val src = viewModel.renderThumbnail(record, 0)
        val copy = src?.takeIf { !it.isRecycled }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        if (copy != null) {
            val old = thumb
            thumb = copy
            old?.recycle()
        }
    }
    DisposableEffect(record.id) {
        onDispose { thumb?.recycle(); thumb = null }
    }
    val context = LocalContext.current
    val meta = pdfMeta(context, record)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.quick_preview_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(8.dp)
                        )
                ) {
                    thumb?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Text(
                    text = bidiWrap(record.name),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onOpen) { Text(stringResource(R.string.preview_open)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.preview_close)) }
        }
    )
}
