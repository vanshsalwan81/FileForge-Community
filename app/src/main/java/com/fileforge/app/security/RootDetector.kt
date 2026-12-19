package com.fileforge.app.security

import java.io.File

/**
 * Best-effort local root detection.
 *
 * This is a deterrent, not a tamper-proof security boundary. Root hiding,
 * custom ROMs, and instrumentation can evade or spoof local checks.
 */
object RootDetector {
    private val rootIndicators = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/system/app/Superuser.apk",
        "/system/app/SuperSU.apk",
        "/data/adb/magisk",
        "/data/adb/ksu",
        "/data/adb/ap",
        "/debug_ramdisk/.magisk",
        "/cache/magisk.log"
    )

    fun isRooted(): Boolean {
        if (rootIndicators.any { path -> File(path).exists() }) return true

        // Check common PATH locations without executing su or requesting root.
        val pathDirs = (System.getenv("PATH") ?: "").split(":")
        if (pathDirs.any { dir -> File(dir, "su").exists() }) return true

        // Common root-related build property; this is only one signal.
        val buildTags = android.os.Build.TAGS.orEmpty()
        if (buildTags.contains("test-keys", ignoreCase = true)) return true

        return false
    }
}
