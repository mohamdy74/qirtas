package com.qirtas.scanner.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.qirtas.scanner.R
import com.qirtas.scanner.pdf.LongOperation

/**
 * Progress + cancel dialog for long operations (large-files study,
 * rec 8; audit F8): real progress ("Page X of Y") instead of an
 * indeterminate spinner, and a Cancel button that actually cancels —
 * the user never has to wonder whether the app hung (the exact
 * complaint CamScanner gets in its reviews). Shown by MainActivity
 * whenever either ViewModel reports an in-flight operation.
 */
@Composable
fun LongOperationDialog(
    operation: LongOperation,
    onCancel: () -> Unit
) {
    val fraction = if (operation.total > 0) {
        (operation.done.toFloat() / operation.total).coerceIn(0f, 1f)
    } else 0f
    AlertDialog(
        onDismissRequest = { /* must use Cancel — no silent dismiss */ },
        title = { Text(stringResource(operation.labelRes)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                LinearProgressIndicator(
                    progress = fraction,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(
                        R.string.operation_progress, operation.done, operation.total
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.operation_cancel_button))
            }
        },
        modifier = Modifier.padding(8.dp)
    )
}
