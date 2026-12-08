package com.qirtas.scanner.ui.screens

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.AppLockManager
import com.qirtas.scanner.BuildConfig
import com.qirtas.scanner.CameraSettings
import com.qirtas.scanner.LanguageManager
import com.qirtas.scanner.OcrEnginePref
import com.qirtas.scanner.R
import com.qirtas.scanner.SignatureStampManager
import com.qirtas.scanner.ThemeManager
import com.qirtas.scanner.pdf.PdfAnnotations
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.ScannerViewModel
import com.qirtas.scanner.update.UpdateAvailableDialog
import com.qirtas.scanner.update.UpdateChecker
import com.qirtas.scanner.update.UpdatePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings: language (Arabic default) + appearance (light default) +
 * camera (auto-capture toggle, OFF by default) + app lock (PIN /
 * fingerprint) + local backup + signatures library + updates
 * (manual check + optional auto-check, OFF by default) + about.
 * No account — everything here is local except the update check,
 * which only reads the public GitHub Releases list.
 */
@Composable
fun SettingsScreen(
    scannerViewModel: ScannerViewModel = viewModel(),
    pdfViewModel: PdfViewModel = viewModel()
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val currentLang = LanguageManager.currentTag(context)
    val isDark by ThemeManager.isDark.collectAsState()

    var settingPin by remember { mutableStateOf(false) }
    var lockEnabled by remember { mutableStateOf(AppLockManager.isEnabled(context)) }
    var biometricOn by remember { mutableStateOf(AppLockManager.isBiometricEnabled(context)) }
    var autoCapture by remember { mutableStateOf(CameraSettings.isAutoCapture(context)) }
    var backupStatus by remember { mutableStateOf("") }
    // Updates (v1): manual check + optional auto-check, OFF by default.
    var autoUpdate by remember { mutableStateOf(UpdatePrefs.isAutoCheckEnabled(context)) }
    var updateStatus by remember { mutableStateOf("") }
    var updateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }

    if (updateInfo != null) {
        UpdateAvailableDialog(info = updateInfo!!, onDismiss = { updateInfo = null })
    }

    if (settingPin) {
        PinSetupScreen(
            onDone = { pin ->
                AppLockManager.setPin(context, pin)
                AppLockManager.setEnabled(context, true)
                lockEnabled = true
                settingPin = false
            },
            onCancel = { settingPin = false }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // Language.
        Text(
            text = stringResource(R.string.language_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LanguageRow(
                selected = currentLang == LanguageManager.ARABIC,
                label = stringResource(R.string.language_arabic),
                onClick = { activity?.let { LanguageManager.setLanguage(it, LanguageManager.ARABIC) } }
            )
            LanguageRow(
                selected = currentLang == LanguageManager.ENGLISH,
                label = stringResource(R.string.language_english),
                onClick = { activity?.let { LanguageManager.setLanguage(it, LanguageManager.ENGLISH) } }
            )
        }

        // Appearance (light default, dark option).
        Text(
            text = stringResource(R.string.theme_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LanguageRow(
                selected = !isDark,
                label = stringResource(R.string.theme_light),
                onClick = { ThemeManager.setDark(context, false) }
            )
            LanguageRow(
                selected = isDark,
                label = stringResource(R.string.theme_dark),
                onClick = { ThemeManager.setDark(context, true) }
            )
        }

        // OCR engine (v1): Auto = PaddleOCR first, Tesseract fallback.
        Text(
            text = stringResource(R.string.ocr_engine_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            var ocrMode by remember { mutableStateOf(OcrEnginePref.getMode(context)) }
            LanguageRow(
                selected = ocrMode == OcrEnginePref.Mode.AUTO,
                label = stringResource(R.string.ocr_engine_auto),
                onClick = {
                    OcrEnginePref.setMode(context, OcrEnginePref.Mode.AUTO)
                    ocrMode = OcrEnginePref.Mode.AUTO
                }
            )
            LanguageRow(
                selected = ocrMode == OcrEnginePref.Mode.PADDLEOCR,
                label = stringResource(R.string.ocr_engine_paddle),
                onClick = {
                    OcrEnginePref.setMode(context, OcrEnginePref.Mode.PADDLEOCR)
                    ocrMode = OcrEnginePref.Mode.PADDLEOCR
                }
            )
            LanguageRow(
                selected = ocrMode == OcrEnginePref.Mode.TESSERACT,
                label = stringResource(R.string.ocr_engine_tesseract),
                onClick = {
                    OcrEnginePref.setMode(context, OcrEnginePref.Mode.TESSERACT)
                    ocrMode = OcrEnginePref.Mode.TESSERACT
                }
            )
        }

        // Camera: auto-capture (v1) — OFF by default; manual shutter is
        // the default behavior. Enabling it captures when a full
        // document is detected and stable.
        Text(
            text = stringResource(R.string.settings_camera_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.camera_auto_capture))
                Text(
                    stringResource(R.string.camera_auto_capture_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = autoCapture,
                onCheckedChange = {
                    autoCapture = it
                    CameraSettings.setAutoCapture(context, it)
                }
            )
        }

        // App lock (v1): PIN 4–6 digits + optional fingerprint.
        Text(
            text = stringResource(R.string.settings_lock_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        if (lockEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { settingPin = true }) {
                    Text(stringResource(R.string.lock_change_pin))
                }
                Button(onClick = {
                    AppLockManager.setEnabled(context, false)
                    lockEnabled = false
                }) { Text(stringResource(R.string.lock_disable)) }
            }
            if (AppLockManager.canUseBiometric(context)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.lock_use_fingerprint))
                    Switch(
                        checked = biometricOn,
                        onCheckedChange = {
                            biometricOn = it
                            AppLockManager.setBiometricEnabled(context, it)
                        }
                    )
                }
                // P0-4: nudge — fingerprint is the only way to set a new
                // PIN after forgetting it; without it the only recovery
                // is removing the lock from the lock screen.
                if (!biometricOn) {
                    Text(
                        text = stringResource(R.string.lock_no_biometric_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        } else {
            Button(onClick = { settingPin = true }) {
                Text(stringResource(R.string.lock_set_pin_button))
            }
        }

        // Local backup (v1): one zip into Downloads/Qirtas. No restore in v1.
        Text(
            text = stringResource(R.string.settings_backup_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Button(onClick = {
            scope.launch {
                val name = scannerViewModel.exportBackup(pdfViewModel.pdfsDirectory)
                backupStatus = if (name != null) context.getString(R.string.backup_saved, name)
                else context.getString(R.string.backup_failed)
            }
        }) { Text(stringResource(R.string.backup_button)) }
        if (backupStatus.isNotEmpty()) Text(backupStatus)

        // Signatures library (v1): multiple saved signatures, each
        // renameable/deletable; picking one stamps it on new files.
        Text(
            text = stringResource(R.string.signature_library_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        SignatureLibrarySection()

        // Updates (v1, user-approved): manual check + optional auto-check
        // (OFF by default — offline stays the default). The check reads
        // only the public GitHub Releases list; documents never leave
        // the device (see UpdateChecker.kt + the privacy note below).
        Text(
            text = stringResource(R.string.update_section_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.update_auto_check))
                Text(
                    stringResource(R.string.update_auto_check_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = autoUpdate,
                onCheckedChange = {
                    autoUpdate = it
                    UpdatePrefs.setAutoCheckEnabled(context, it)
                }
            )
        }
        Button(
            onClick = {
                checkingUpdate = true
                updateStatus = context.getString(R.string.update_checking)
                scope.launch(Dispatchers.IO) {
                    val result = UpdateChecker.check(BuildConfig.VERSION_NAME)
                    withContext(Dispatchers.Main) {
                        checkingUpdate = false
                        when (result) {
                            is UpdateChecker.Result.Available -> {
                                updateInfo = result.info
                                updateStatus = ""
                            }
                            UpdateChecker.Result.UpToDate ->
                                updateStatus = context.getString(R.string.update_up_to_date)
                            UpdateChecker.Result.Failed ->
                                updateStatus = context.getString(R.string.update_failed)
                        }
                    }
                }
            },
            enabled = !checkingUpdate
        ) { Text(stringResource(R.string.update_check_button)) }
        if (updateStatus.isNotEmpty()) Text(updateStatus)
        Text(
            text = stringResource(R.string.update_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // About.
        Text(
            text = stringResource(R.string.settings_about_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = stringResource(R.string.settings_offline),
            style = MaterialTheme.typography.bodyMedium
        )
        // No artificial limits (large-files study, rec 16): say so
        // plainly — no 10-page / 50-document caps like CamScanner free.
        Text(
            text = stringResource(R.string.no_limits_note),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LanguageRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Signatures library management (Settings): list + create + rename + delete + stamp defaults. */
@Composable
private fun SignatureLibrarySection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(SignatureStampManager.listSignatures(context)) }
    var bitmaps by remember { mutableStateOf<Map<Long, Bitmap>>(emptyMap()) }
    var confirmDeleteId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameText by rememberSaveable { mutableStateOf("") }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var createMode by rememberSaveable { mutableStateOf(0) } // 0 = draw, 1 = type
    var createName by rememberSaveable { mutableStateOf("") }
    var typedText by rememberSaveable { mutableStateOf("") }
    val padState = rememberSignaturePadState()
    var position by remember { mutableStateOf(SignatureStampManager.getPosition(context)) }
    var widthPt by remember { mutableStateOf(SignatureStampManager.getWidthPt(context)) }
    var autoStamp by remember { mutableStateOf(SignatureStampManager.isAutoStamp(context)) }

    fun reload() {
        entries = SignatureStampManager.listSignatures(context)
        scope.launch(Dispatchers.IO) {
            val map = entries.mapNotNull { e ->
                SignatureStampManager.loadSignature(context, e.id)?.let { e.id to it }
            }.toMap()
            withContext(Dispatchers.Main) { bitmaps = map }
        }
    }

    LaunchedEffect(Unit) { reload() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (entries.isEmpty()) {
            Text(stringResource(R.string.signature_library_empty))
        }
        entries.forEach { entry ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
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
                    if (SignatureStampManager.getDefaultId(context) == entry.id) {
                        Text(
                            stringResource(R.string.signature_default),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = {
                        renameId = entry.id
                        renameText = entry.name
                    }) {
                        Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.signature_rename))
                    }
                    IconButton(onClick = {
                        if (confirmDeleteId == entry.id) {
                            SignatureStampManager.deleteSignature(context, entry.id)
                            confirmDeleteId = null
                            reload()
                        } else confirmDeleteId = entry.id
                    }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(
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
                    SignatureStampManager.saveSignature(
                        context, bitmap,
                        createName.ifBlank { context.getString(R.string.signature_default_name) }
                    )
                    padState.clear()
                    createName = ""
                    typedText = ""
                    showCreate = false
                    reload()
                }
            }) { Text(stringResource(R.string.signature_save)) }
        }
        // Stamp defaults: position + size + auto-stamp on export.
        Text(stringResource(R.string.signature_stamp_defaults))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pos in PdfAnnotations.AnnotPosition.values()) {
                FilterChip(
                    selected = position == pos,
                    onClick = {
                        position = pos
                        SignatureStampManager.setPosition(context, pos)
                    },
                    label = { Text(stringResource(signaturePositionLabel(pos))) }
                )
            }
        }
        Text(stringResource(R.string.signature_size_label, widthPt.toInt()))
        Slider(
            value = widthPt,
            onValueChange = {
                widthPt = it
                SignatureStampManager.setWidthPt(context, it)
            },
            valueRange = 120f..240f
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.signature_auto_stamp))
            Switch(
                checked = autoStamp,
                onCheckedChange = {
                    autoStamp = it
                    SignatureStampManager.setAutoStamp(context, it)
                }
            )
        }
    }
}

private fun signaturePositionLabel(pos: PdfAnnotations.AnnotPosition): Int = when (pos) {
    PdfAnnotations.AnnotPosition.TOP_LEFT -> R.string.position_top_left
    PdfAnnotations.AnnotPosition.TOP_RIGHT -> R.string.position_top_right
    PdfAnnotations.AnnotPosition.BOTTOM_LEFT -> R.string.position_bottom_left
    PdfAnnotations.AnnotPosition.BOTTOM_RIGHT -> R.string.position_bottom_right
    PdfAnnotations.AnnotPosition.CENTER -> R.string.position_center
}
