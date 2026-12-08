package com.qirtas.scanner.update

import android.content.Intent
import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.qirtas.scanner.R

/**
 * Dismissible update notice (shared by the Settings manual check and
 * the MainActivity auto-check). Non-intrusive: one dialog, no
 * background work, no auto-download — Download just opens the release
 * page in the browser for a sideload install.
 */
@Composable
fun UpdateAvailableDialog(
    info: UpdateChecker.UpdateInfo,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_available_title)) },
        text = {
            Text(stringResource(R.string.update_available_body, info.latestTag))
        },
        confirmButton = {
            TextButton(onClick = {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(info.releaseUrl))
                context.startActivity(intent)
                onDismiss()
            }) { Text(stringResource(R.string.update_download_button)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.update_later_button))
            }
        }
    )
}
