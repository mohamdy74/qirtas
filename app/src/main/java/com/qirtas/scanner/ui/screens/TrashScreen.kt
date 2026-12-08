package com.qirtas.scanner.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.pdf.TrashBin
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap

/**
 * Batch 4 (v1): trash bin. Deleted files stay here 30 days, restorable;
 * after 30 days they are purged automatically on app start. "Delete
 * forever" and "Empty trash" remove the file from disk for good.
 */
@Composable
fun TrashScreen(
    viewModel: PdfViewModel = viewModel()
) {
    val trash by viewModel.trash.collectAsState()
    var status by remember { mutableStateOf("") }
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = stringResource(R.string.trash_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)
        )
        Text(
            text = stringResource(R.string.trash_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (trash.isNotEmpty()) {
            OutlinedButton(
                onClick = {
                    viewModel.emptyTrash()
                    status = context.getString(R.string.status_trash_emptied)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Text(stringResource(R.string.trash_empty_all))
            }
        }
        if (trash.isEmpty()) {
            Text(
                text = stringResource(R.string.trash_empty),
                modifier = Modifier.padding(top = 16.dp)
            )
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(trash, key = { it.id }) { record ->
                    val daysLeft = record.deletedAt?.let {
                        TrashBin.daysLeft(it, System.currentTimeMillis())
                    } ?: 0
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bidiWrap(record.name),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1
                            )
                            Text(
                                text = context.getString(
                                    R.string.trash_days_left, daysLeft
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            viewModel.restorePdf(record)
                            status = context.getString(R.string.status_restored)
                        }) {
                            Icon(
                                Icons.Filled.Restore,
                                contentDescription = stringResource(R.string.trash_restore)
                            )
                        }
                        IconButton(onClick = {
                            viewModel.deletePdf(record)
                            status = context.getString(R.string.status_deleted_forever)
                        }) {
                            Icon(
                                Icons.Filled.DeleteForever,
                                contentDescription = stringResource(R.string.trash_delete_forever)
                            )
                        }
                    }
                }
            }
        }
        if (status.isNotEmpty()) {
            Text(text = status, modifier = Modifier.padding(vertical = 8.dp))
        }
    }
}
