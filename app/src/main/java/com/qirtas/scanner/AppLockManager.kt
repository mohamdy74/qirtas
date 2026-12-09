package com.qirtas.scanner

import android.content.Context
import androidx.biometric.BiometricManager
import java.security.MessageDigest

/**
 * Fingerprint / PIN app lock (v1, local only).
 * - PIN: exactly 4 digits, stored as a SHA-256 hex hash in private prefs —
 *   the PIN itself is never stored.
 * - Fingerprint: Android BiometricPrompt, strong biometrics only; it
 *   only confirms the user is present (no keystore-bound crypto — this
 *   is an app lock, not a vault).
 * - The gate re-checks on every cold start; it does NOT re-lock when
 *   the app merely goes to background (v1 simplification, recorded
 *   in DESIGN.md). Disabling the lock from inside the app asks for the
 *   current PIN first (Settings confirms with PinVerifyScreen).
 */
object AppLockManager {

    private const val PREFS = "app_lock"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PIN_HASH = "pin_hash"
    private const val KEY_BIOMETRIC = "biometric"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    /** Alias used by the cold-start gate in MainActivity. */
    fun isLockEnabled(context: Context): Boolean = isEnabled(context)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun hasPin(context: Context): Boolean =
        prefs(context).getString(KEY_PIN_HASH, null) != null

    /**
     * P0-4 recovery: removes ONLY the lock prefs (enabled / PIN hash /
     * biometric flag). Documents are NOT encrypted with the PIN — the
     * lock is a UI gate only — so clearing it never touches the
     * library. Called only from the explicit two-step "remove lock"
     * confirmation on the lock screen.
     */
    fun clearLock(context: Context) {
        prefs(context).edit()
            .remove(KEY_ENABLED).remove(KEY_PIN_HASH).remove(KEY_BIOMETRIC)
            .apply()
    }

    fun setPin(context: Context, pin: String) {
        require(pin.length == 4 && pin.all { it.isDigit() }) { "PIN must be exactly 4 digits" }
        prefs(context).edit().putString(KEY_PIN_HASH, sha256(pin)).apply()
    }

    fun verifyPin(context: Context, pin: String): Boolean {
        val stored = prefs(context).getString(KEY_PIN_HASH, null) ?: return false
        return sha256(pin) == stored
    }

    fun isBiometricEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BIOMETRIC, false)

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BIOMETRIC, enabled).apply()
    }

    fun canUseBiometric(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        ) == BiometricManager.BIOMETRIC_SUCCESS

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
