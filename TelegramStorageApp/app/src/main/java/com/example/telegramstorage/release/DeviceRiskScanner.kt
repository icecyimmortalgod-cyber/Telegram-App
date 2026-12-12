package com.example.telegramstorage.release

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityManager
import com.example.telegramstorage.BuildConfig
import java.io.File
import java.security.MessageDigest

/** Best-effort warnings only. These checks cannot prove a phone is malware-free or untampered. */
object DeviceRiskScanner {
    fun scan(context: Context): List<String> {
        val warnings = mutableListOf<String>()
        if (isProbablyRooted()) {
            warnings += "This device may be rooted. A rooted system can read app memory and files."
        }
        if (!BuildConfig.DEBUG && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            warnings += "This app build has debug mode enabled unexpectedly. Reinstall from a trusted build."
        }
        val accessibility = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (accessibility?.isEnabled == true) {
            warnings += "An accessibility service is active (common for TalkBack or password managers). If you did not enable one, review Accessibility in Android Settings."
        }
        val displays = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        if (displays?.displays?.any { it.displayId != Display.DEFAULT_DISPLAY && it.state == Display.STATE_ON } == true) {
            warnings += "A secondary or casting display is active. Avoid opening sensitive files while screen casting."
        }
        return warnings
    }

    /** Returns the colon-separated SHA-256 fingerprint of the installed APK signing certificate, if readable. */
    @Suppress("DEPRECATION")
    fun signingCertificateSha256(context: Context): String? = runCatching {
        val pm = context.packageManager
        val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            val signers = if (signingInfo?.hasMultipleSigners() == true) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo?.signingCertificateHistory
            }
            signers?.firstOrNull()?.toByteArray()
        } else {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            info.signatures?.firstOrNull()?.toByteArray()
        }
        val raw = certBytes ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        digest.joinToString(":") { "%02X".format(it) }
    }.getOrNull()

    private fun isProbablyRooted(): Boolean {
        val paths = arrayOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/system/app/Superuser.apk", "/data/adb/magisk")
        return paths.any { File(it).exists() } || System.getenv("PATH").orEmpty().split(":").any { File(it, "su").exists() }
    }
}
