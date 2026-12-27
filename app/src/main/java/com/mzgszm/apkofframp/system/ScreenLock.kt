package com.mzgszm.apkofframp.system

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent

object ScreenLock {
    /**
     * Android's own screen that asks for the PIN, pattern, password or fingerprint, or null when the phone has no
     * screen lock. The newer BiometricPrompt cannot ask for a PIN alone before Android 11, and needs a permission.
     */
    @Suppress("DEPRECATION")
    fun intent(context: Context, title: String, reason: String): Intent? =
        context.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, reason)
}
