package com.breasyclick.util

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

/** Resolve nome/ícone/intent de um app sem espalhar try/catch pela UI. */
object Apps {

    fun label(pm: PackageManager, packageName: String): String = try {
        @Suppress("DEPRECATION")
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    fun icon(pm: PackageManager, packageName: String): Drawable? = try {
        @Suppress("DEPRECATION")
        pm.getApplicationIcon(packageName)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun launchIntent(pm: PackageManager, packageName: String): Intent? =
        pm.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
