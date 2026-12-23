package com.oxide.browser

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Reports whether Oxide is the system's default browser and builds the intent
 * that asks the user to make it the default.
 */
object DefaultBrowser {

    private const val PROBE_URL = "https://example.com/"

    fun isDefault(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                return roleManager.isRoleHeld(RoleManager.ROLE_BROWSER)
            }
        }
        val intent = probeViewIntent()
        @Suppress("DEPRECATION")
        val resolved = context.packageManager.resolveActivity(
            intent,
            PackageManager.MATCH_DEFAULT_ONLY,
        ) ?: return false
        return resolved.activityInfo?.packageName == context.packageName
    }

    fun isSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                return true
            }
        }
        return settingsIntent(context) != null
    }

    fun requestIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                return roleManager.createRequestRoleIntent(RoleManager.ROLE_BROWSER)
            }
        }
        return settingsIntent(context)
    }

    private fun settingsIntent(context: Context): Intent? {
        val intent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        return if (intent.resolveActivity(context.packageManager) != null) intent else null
    }

    private fun probeViewIntent(): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(PROBE_URL)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
}
