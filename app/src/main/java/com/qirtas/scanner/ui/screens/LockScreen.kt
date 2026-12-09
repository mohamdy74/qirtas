package com.qirtas.scanner.ui.screens

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.qirtas.scanner.AppLockManager
import com.qirtas.scanner.R

/**
 * App-lock gate (v1): shown instead of the app content while locked.
 * PIN pad (exactly 4 digits, ✓ to confirm) always; fingerprint button
 * when biometrics are enrolled and the user enabled them. The PIN hash
 * check is local.
 * NOTE: MainActivity must extend FragmentActivity for BiometricPrompt.
 */
@Composable
fun LockScreen(onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity
    // P0-8: saveable — rotation must not clear a half-typed PIN or
    // drop the user out of the recovery flow.
    var pin by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(false) }
    var mismatch by rememberSaveable { mutableStateOf(false) }
    var biometricFailed by rememberSaveable { mutableStateOf(false) }
    // P0-4 recovery: 0 = normal unlock, 1 = enter a new PIN,
    // 2 = confirm the new PIN (after biometric recovery).
    var recoveryStep by rememberSaveable { mutableStateOf(0) }
    var newPinFirst by rememberSaveable { mutableStateOf("") }
    var showResetDialog by rememberSaveable { mutableStateOf(false) }

    fun tryPin(candidate: String) {
        if (candidate.length < 4) return
        when (recoveryStep) {
            1 -> {
                newPinFirst = candidate
                pin = ""
                error = false
                mismatch = false
                recoveryStep = 2
            }
            2 -> {
                if (candidate == newPinFirst) {
                    AppLockManager.setPin(context, candidate)
                    onUnlocked()
                } else {
                    mismatch = true
                    pin = ""
                    recoveryStep = 1
                }
            }
            else -> {
                if (AppLockManager.verifyPin(context, candidate)) onUnlocked()
                else {
                    error = true
                    pin = ""
                }
            }
        }
    }

    fun promptBiometric(forRecovery: Boolean = false, onSuccess: () -> Unit = { onUnlocked() }) {
        val fragActivity = activity ?: return
        val executor = ContextCompat.getMainExecutor(fragActivity)
        val prompt = BiometricPrompt(
            fragActivity, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationFailed() {
                    biometricFailed = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // User cancelled or a hard error — stay on the PIN pad.
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) biometricFailed = true
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(
                context.getString(
                    if (forRecovery) R.string.lock_recovery_biometric_title
                    else R.string.lock_biometric_title
                )
            )
            .setSubtitle(
                context.getString(
                    if (forRecovery) R.string.lock_recovery_biometric_subtitle
                    else R.string.lock_biometric_subtitle
                )
            )
            .setNegativeButtonText(context.getString(R.string.lock_use_pin))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        prompt.authenticate(info)
    }

    // Offer biometrics immediately when enabled and available.
    LaunchedEffect(Unit) {
        if (AppLockManager.isBiometricEnabled(context) && AppLockManager.canUseBiometric(context)) {
            promptBiometric()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
    ) {
        Text(
            text = stringResource(
                when (recoveryStep) {
                    1 -> R.string.lock_set_new_pin
                    2 -> R.string.lock_confirm_new_pin
                    else -> R.string.lock_title
                }
            ),
            style = MaterialTheme.typography.headlineMedium
        )
        Text(
            text = "●".repeat(pin.length) + "○".repeat((4 - pin.length).coerceAtLeast(0)),
            style = MaterialTheme.typography.headlineMedium,
            color = if (error || mismatch) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary
        )
        if (error) {
            Text(
                text = stringResource(R.string.lock_wrong_pin),
                color = MaterialTheme.colorScheme.error
            )
        }
        if (mismatch) {
            Text(
                text = stringResource(R.string.lock_pin_mismatch),
                color = MaterialTheme.colorScheme.error
            )
        }
        if (biometricFailed) {
            Text(
                text = stringResource(R.string.lock_biometric_failed),
                color = MaterialTheme.colorScheme.error
            )
        }
        PinPad(
            pin = pin,
            onPinChange = { pin = it; error = false; mismatch = false },
            onConfirm = { tryPin(pin) }
        )
        if (AppLockManager.isBiometricEnabled(context) && AppLockManager.canUseBiometric(context)) {
            Button(onClick = { promptBiometric() }) {
                Text(stringResource(R.string.lock_use_fingerprint))
            }
        }
        // P0-4: a forgotten PIN must not mean permanent lockout.
        if (recoveryStep == 0 && AppLockManager.hasPin(context)) {
            TextButton(onClick = {
                if (AppLockManager.canUseBiometric(context)) {
                    promptBiometric(forRecovery = true) {
                        recoveryStep = 1
                        pin = ""
                        error = false
                        mismatch = false
                    }
                } else {
                    showResetDialog = true
                }
            }) {
                Text(stringResource(R.string.lock_forgot_pin))
            }
        }
        if (showResetDialog) {
            AlertDialog(
                onDismissRequest = { showResetDialog = false },
                title = { Text(stringResource(R.string.lock_reset_title)) },
                text = { Text(stringResource(R.string.lock_reset_message)) },
                confirmButton = {
                    Button(onClick = {
                        AppLockManager.clearLock(context)
                        showResetDialog = false
                        onUnlocked()
                    }) { Text(stringResource(R.string.lock_reset_confirm)) }
                },
                dismissButton = {
                    OutlinedButton(onClick = { showResetDialog = false }) {
                        Text(stringResource(R.string.lock_cancel))
                    }
                }
            )
        }
    }
}

/** Shared 3x4 PIN pad: digits, backspace, ✓ to confirm. */
@Composable
private fun PinPad(
    pin: String,
    onPinChange: (String) -> Unit,
    onConfirm: () -> Unit
) {
    val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "✓")
    keys.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { key ->
                OutlinedButton(
                    onClick = {
                        when (key) {
                            "⌫" -> onPinChange(pin.dropLast(1))
                            "✓" -> onConfirm()
                            else -> if (pin.length < 4) onPinChange(pin + key)
                        }
                    },
                    enabled = key != "✓" || pin.length == 4,
                    modifier = Modifier.size(72.dp)
                ) { Text(key, style = MaterialTheme.typography.headlineSmall) }
            }
        }
    }
}

/** Shared shell for the PIN setup/verify screens: title + 4-slot dots +
 *  optional error line + content slot + cancel button. LockScreen keeps
 *  its own Column (biometric button, forgot-PIN, reset dialog). */
@Composable
private fun PinShell(
    title: String,
    dots: String,
    isError: Boolean,
    errorText: String?,
    cancelLabel: Int,
    onCancel: () -> Unit,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium
        )
        Text(
            text = dots,
            style = MaterialTheme.typography.headlineMedium
        )
        if (isError && errorText != null) {
            Text(
                text = errorText,
                color = MaterialTheme.colorScheme.error
            )
        }
        content()
        OutlinedButton(onClick = onCancel) { Text(stringResource(cancelLabel)) }
    }
}

/** PIN setup pad: collects a PIN twice (enter + confirm). */
@Composable
fun PinSetupScreen(
    onDone: (String) -> Unit,
    onCancel: () -> Unit
) {
    var pin by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var step by rememberSaveable { mutableStateOf(0) } // 0 = enter, 1 = confirm
    var error by rememberSaveable { mutableStateOf(false) }
    val entered = if (step == 0) pin else confirm

    PinShell(
        title = stringResource(
            if (step == 0) R.string.lock_set_pin else R.string.lock_confirm_pin
        ),
        dots = "●".repeat(entered.length) + "○".repeat((4 - entered.length).coerceAtLeast(0)),
        isError = error,
        errorText = if (error) stringResource(R.string.lock_pin_mismatch) else null,
        cancelLabel = R.string.lock_cancel,
        onCancel = onCancel
    ) {
        if (step == 0) {
            PinPad(
                pin = pin,
                onPinChange = { pin = it; error = false },
                onConfirm = { if (pin.length == 4) step = 1 }
            )
        } else {
            PinPad(
                pin = confirm,
                onPinChange = { confirm = it; error = false },
                onConfirm = {
                    if (confirm == pin) onDone(pin)
                    else {
                        error = true
                        pin = ""
                        confirm = ""
                        step = 0
                    }
                }
            )
        }
    }
}

/** PIN verify screen: enter the current PIN to confirm a sensitive action (e.g. disabling the lock). */
@Composable
fun PinVerifyScreen(
    title: String,
    onVerified: () -> Unit,
    onCancel: () -> Unit
) {
    var pin by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    PinShell(
        title = title,
        dots = "●".repeat(pin.length) + "○".repeat((4 - pin.length).coerceAtLeast(0)),
        isError = error,
        errorText = if (error) stringResource(R.string.lock_wrong_pin) else null,
        cancelLabel = R.string.lock_cancel,
        onCancel = onCancel
    ) {
        PinPad(
            pin = pin,
            onPinChange = { pin = it; error = false },
            onConfirm = {
                if (AppLockManager.verifyPin(context, pin)) onVerified()
                else {
                    error = true
                    pin = ""
                }
            }
        )
    }
}
