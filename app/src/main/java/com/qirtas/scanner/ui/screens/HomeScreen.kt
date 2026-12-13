package com.qirtas.scanner.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.ui.ScannerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Scans tab: documents list, search (title + OCR text + tags), and
 * folder filter chips (v1). Folders are created/managed from the
 * folder dialog; a document's folder is picked on its detail screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onScanClick: () -> Unit,
    onDocumentClick: (Long) -> Unit,
    onExpensesClick: () -> Unit = {},
    viewModel: ScannerViewModel = viewModel()
) {
    val documents by viewModel.documents.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val folderFilter by viewModel.folderFilter.collectAsState()
    val query by viewModel.query.collectAsState()
    var showFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.home_title)) }) },
        floatingActionButton = {
            FloatingActionButton(onClick = onScanClick) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.scan_button))
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { viewModel.setQuery(it) },
                label = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { viewModel.setQuery("") }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.search_clear)
                            )
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item {
                    FilterChip(
                        selected = folderFilter == null,
                        onClick = { viewModel.setFolderFilter(null) },
                        label = { Text(stringResource(R.string.folder_all)) }
                    )
                }
                items(folders, key = { it.id }) { folder ->
                    FilterChip(
                        selected = folderFilter == folder.id,
                        onClick = { viewModel.setFolderFilter(folder.id) },
                        label = { Text(folder.name) }
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = { showFolderDialog = true },
                        label = { Text(stringResource(R.string.folder_manage)) }
                    )
                }
                item {
                    TextButton(onClick = onExpensesClick) {
                        Text(stringResource(R.string.expenses_title))
                    }
                }
            }
            if (documents.isEmpty()) {
                Text(stringResource(R.string.empty_documents))
            } else {
                val folderNames = folders.associate { it.id to it.name }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(documents) { doc ->
                        Card(
                            onClick = { onDocumentClick(doc.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // First-page thumbnail (display-size decode only;
                            // the bitmap is dropped, never recycled while shown).
                            var thumb by remember(doc.id, doc.updatedAt) { mutableStateOf<Bitmap?>(null) }
                            LaunchedEffect(doc.id, doc.updatedAt) {
                                val decoded = withContext(Dispatchers.IO) {
                                    val first = viewModel.pagesOf(doc.id).firstOrNull() ?: return@withContext null
                                    viewModel.loadBitmap(viewModel.pageFile(first), maxSide = 256)
                                }
                                if (decoded != null) thumb = decoded
                            }
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    thumb?.takeIf { !it.isRecycled }?.let { bmp ->
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(doc.title)
                                    val folderName = doc.folderId?.let { folderNames[it] }
                                    Text(
                                        (folderName?.let { "$it · " } ?: "") +
                                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                                .format(Date(doc.updatedAt)),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFolderDialog) {
        AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            title = { Text(stringResource(R.string.folder_manage)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newFolderName,
                        onValueChange = { newFolderName = it },
                        label = { Text(stringResource(R.string.folder_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        viewModel.createFolder(newFolderName)
                        newFolderName = ""
                    }) { Text(stringResource(R.string.folder_create)) }
                    folders.forEach { folder ->
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(folder.name, modifier = Modifier.padding(vertical = 12.dp))
                            IconButton(onClick = { viewModel.deleteFolder(folder) }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = stringResource(R.string.delete_folder)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFolderDialog = false }) {
                    Text(stringResource(R.string.ocr_close))
                }
            }
        )
    }
}
