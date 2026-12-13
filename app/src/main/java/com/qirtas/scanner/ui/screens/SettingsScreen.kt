package com.qirtas.scanner.ui.screens

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.AppLockManager
import com.qirtas.scanner.BuildConfig
import com.qirtas.scanner.backup.BackupPrefs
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
 *
 * Layout (v0.1.0-mvp-4): grouped lists, iOS-style — the screen sits on
 * surfaceVariant, each section is a small icon + label header above a
 * rounded surface card, rows inside a card are separated by indented
 * dividers. No floating controls, no big empty gaps.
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
    var confirmingDisable by remember { mutableStateOf(false) }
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

    if (confirmingDisable) {
        PinVerifyScreen(
            title = stringResource(R.string.lock_enter_pin_to_disable),
            onVerified = {
                AppLockManager.setEnabled(context, false)
                lockEnabled = false
                confirmingDisable = false
            },
            onCancel = { confirmingDisable = false }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // Language.
        SettingsSection(title = stringResource(R.string.language_title), icon = Icons.Filled.Language) {
            SettingsRadioRow(
                selected = currentLang == LanguageManager.ARABIC,
                label = stringResource(R.string.language_arabic),
                onClick = { activity?.let { LanguageManager.setLanguage(it, LanguageManager.ARABIC) } }
            )
            SettingsDivider()
            SettingsRadioRow(
                selected = currentLang == LanguageManager.ENGLISH,
                label = stringResource(R.string.language_english),
                onClick = { activity?.let { LanguageManager.setLanguage(it, LanguageManager.ENGLISH) } }
            )
        }

        // Appearance (light default, dark option).
        SettingsSection(title = stringResource(R.string.theme_title), icon = Icons.Filled.Palette) {
            SettingsRadioRow(
                selected = !isDark,
                label = stringResource(R.string.theme_light),
                onClick = { ThemeManager.setDark(context, false) }
            )
            SettingsDivider()
            SettingsRadioRow(
                selected = isDark,
                label = stringResource(R.string.theme_dark),
                onClick = { ThemeManager.setDark(context, true) }
            )
        }

        // OCR engine (v1): Auto = PaddleOCR first, Tesseract fallback.
        SettingsSection(title = stringResource(R.string.ocr_engine_title), icon = Icons.Filled.DocumentScanner) {
            var ocrMode by remember { mutableStateOf(OcrEnginePref.getMode(context)) }
            SettingsRadioRow(
                selected = ocrMode == OcrEnginePref.Mode.AUTO,
                label = stringResource(R.string.ocr_engine_auto),
                onClick = {
                    OcrEnginePref.setMode(context, OcrEnginePref.Mode.AUTO)
                    ocrMode = OcrEnginePref.Mode.AUTO
                }
            )
            SettingsDivider()
            SettingsRadioRow(
                selected = ocrMode == OcrEnginePref.Mode.PADDLEOCR,
                label = stringResource(R.string.ocr_engine_paddle),
                onClick = {
                    OcrEnginePref.setMode(context, OcrEnginePref.Mode.PADDLEOCR)
                    ocrMode = OcrEnginePref.Mode.PADDLEOCR
                }
            )
            SettingsDivider()
            SettingsRadioRow(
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
        SettingsSection(title = stringResource(R.string.settings_camera_title), icon = Icons.Filled.PhotoCamera) {
            SettingsToggleRow(
                icon = null,
                title = stringResource(R.string.camera_auto_capture),
                subtitle = stringResource(R.string.camera_auto_capture_desc),
                checked = autoCapture,
                onCheckedChange = {
                    autoCapture = it
                    CameraSettings.setAutoCapture(context, it)
                }
            )
        }

        // App lock (v1): PIN exactly 4 digits + optional fingerprint.
        SettingsSection(title = stringResource(R.string.settings_lock_title), icon = Icons.Filled.Lock) {
            if (lockEnabled) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Button(
                        onClick = { settingPin = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.lock_change_pin))
                    }
                    Button(
                        onClick = { confirmingDisable = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.lock_disable))
                    }
                }
                if (AppLockManager.canUseBiometric(context)) {
                    SettingsDivider()
                    SettingsToggleRow(
                        icon = Icons.Filled.Fingerprint,
                        title = stringResource(R.string.lock_use_fingerprint),
                        subtitle = null,
                        checked = biometricOn,
                        onCheckedChange = {
                            biometricOn = it
                            AppLockManager.setBiometricEnabled(context, it)
                        }
                    )
                    // P0-4: nudge — fingerprint is the only way to set a new
                    // PIN after forgetting it; without it the only recovery
                    // is removing the lock from the lock screen.
                    if (!biometricOn) {
                        Text(
                            text = stringResource(R.string.lock_no_biometric_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                        )
                    }
                }
            } else {
                Row(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Button(
                        onClick = { settingPin = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.lock_set_pin_button))
                    }
                }
            }
            Text(
                text = stringResource(R.string.lock_ui_gate_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            )
        }

        // Local backup (v1): one zip. Destination: the app's own "backup"
        // folder by default, or a folder the user picks once. No restore in v1.
        var backupMode by remember { mutableStateOf(BackupPrefs.getMode(context)) }
        var backupFolderName by remember { mutableStateOf(BackupPrefs.getFolderName(context)) }
        fun onFolderPicked(uri: Uri?) {
            if (uri != null) {
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    // Permission not persistable; the write falls back to the app folder.
                }
                val name = BackupPrefs.displayNameOf(context, uri)
                    ?: context.getString(R.string.backup_location_custom)
                BackupPrefs.setCustomFolder(context, uri, name)
                backupMode = BackupPrefs.Mode.CUSTOM_FOLDER
                backupFolderName = name
            }
        }
        fun applyBackupMode(mode: BackupPrefs.Mode) {
            BackupPrefs.setMode(context, mode)
            backupMode = mode
        }
        // The SAF folder picker is a system launch like any other: wrap
        // it in the shared safeLaunch so a missing/broken handler shows
        // the backup status line instead of killing the app.
        fun chooseBackupFolder() {
            val activity = context as Activity
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            context.safeLaunch({
                PickerBypass.launch(activity, intent, PickerCodes.SETTINGS_FOLDER) { resultCode, data ->
                    if (resultCode == Activity.RESULT_OK) onFolderPicked(data?.data)
                }
            }) { backupStatus = it }
        }
        SettingsSection(title = stringResource(R.string.settings_backup_title), icon = Icons.Filled.Backup) {
            SettingsRadioRow(
                selected = backupMode == BackupPrefs.Mode.APP_FOLDER,
                label = stringResource(R.string.backup_location_app),
                onClick = { applyBackupMode(BackupPrefs.Mode.APP_FOLDER) }
            )
            SettingsDivider()
            SettingsRadioRow(
                selected = backupMode == BackupPrefs.Mode.CUSTOM_FOLDER,
                label = stringResource(R.string.backup_location_custom),
                onClick = {
                    if (BackupPrefs.getTreeUri(context) != null) {
                        applyBackupMode(BackupPrefs.Mode.CUSTOM_FOLDER)
                    } else {
                        chooseBackupFolder()
                    }
                }
            )
            if (backupMode == BackupPrefs.Mode.CUSTOM_FOLDER && backupFolderName != null) {
                SettingsDivider()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.backup_folder_chosen, backupFolderName!!),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { chooseBackupFolder() }) {
                        Text(stringResource(R.string.backup_choose_folder))
                    }
                }
            }
            SettingsDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val name = scannerViewModel.exportBackup(pdfViewModel.pdfsDirectory)
                            backupStatus = if (name != null) context.getString(R.string.backup_saved, name)
                            else context.getString(R.string.backup_failed)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.backup_button)) }
                if (backupStatus.isNotEmpty()) {
                    Text(
                        backupStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Signatures library (v1): multiple saved signatures, each
        // renameable/deletable; picking one stamps it on new files.
        SettingsSection(title = stringResource(R.string.signature_library_title), icon = Icons.Filled.Edit) {
            Column(modifier = Modifier.padding(16.dp)) {
                SignatureLibrarySection()
            }
        }

        // Updates (v1, user-approved): manual check + optional auto-check
        // (OFF by default — offline stays the default). The check reads
        // only the public GitHub Releases list; documents never leave
        // the device (see UpdateChecker.kt + the privacy note below).
        SettingsSection(title = stringResource(R.string.update_section_title), icon = Icons.Filled.SystemUpdate) {
            SettingsToggleRow(
                icon = Icons.Filled.Autorenew,
                title = stringResource(R.string.update_auto_check),
                subtitle = stringResource(R.string.update_auto_check_desc),
                checked = autoUpdate,
                onCheckedChange = {
                    autoUpdate = it
                    UpdatePrefs.setAutoCheckEnabled(context, it)
                }
            )
            SettingsDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        checkingUpdate = true
                        updateStatus = context.getString(R.string.update_checking)
                        scope.launch(Dispatchers.IO) {
                            val result = UpdateChecker.check(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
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
                    enabled = !checkingUpdate,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.update_check_button)) }
                if (updateStatus.isNotEmpty()) {
                    Text(
                        updateStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = stringResource(R.string.update_privacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // About.
        SettingsSection(title = stringResource(R.string.settings_about_title), icon = Icons.Filled.Info) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                // Launcher icon: the adaptive-icon XML (R.mipmap.ic_launcher)
                // is NOT a VectorDrawable/raster image, so painterResource
                // crashes on it ("Only VectorDrawables..."). Draw the
                // foreground PNG on the icon blue instead — same look as
                // the launcher icon.
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF083059)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(R.mipmap.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            SettingsDivider()
            Text(
                text = stringResource(R.string.settings_offline),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
            SettingsDivider()
            // No artificial limits (large-files study, rec 16): say so
            // plainly — no 10-page / 50-document caps like CamScanner free.
            Text(
                text = stringResource(R.string.no_limits_note),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }
    }
}

/**
 * Grouped-list section: a small icon + label header above a rounded
 * card. The screen sits on surfaceVariant, cards are surface.
 */
@Composable
private fun SettingsSection(
    title: String,
    icon: ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column { content() }
        }
    }
}

/** Divider between rows inside a grouped card, inset from the card edge. */
@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
}

/** A radio row inside a grouped card. */
@Composable
private fun SettingsRadioRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** A toggle row inside a grouped card: optional leading icon, title +
 * subtitle on the left, switch on the right. */
@Composable
private fun SettingsToggleRow(
    icon: ImageVector?,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** A small value pill (e.g. the signature-size value next to its label). */
@Composable
private fun SettingsPill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

/** Signatures library management (Settings): list + create + rename + delete + stamp defaults. */
@OptIn(ExperimentalLayoutApi::class)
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (pos in PdfAnnotations.AnnotPosition.values()) {
                FilterChip(
                    selected = position == pos,
                    onClick = {
                        position = pos
                        SignatureStampManager.setPosition(context, pos)
                    },
                    label = { Text(stringResource(signaturePositionLabel(pos)), maxLines = 1, softWrap = false) }
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                stringResource(R.string.signature_size_title),
                modifier = Modifier.weight(1f)
            )
            SettingsPill(stringResource(R.string.signature_size_value, widthPt.toInt()))
        }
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
