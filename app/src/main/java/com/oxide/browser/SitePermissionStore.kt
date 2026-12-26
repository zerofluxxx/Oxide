package com.oxide.browser

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import java.net.URI

data class SitePermissionEntry(
    val origin: String,
    val kind: SitePermissionKind,
)

/**
 * JSON map of origin -> permission kind -> allow/deny. Kept free of Android so
 * the persistence format can be tested without a device.
 */
object SitePermissionCodec {

    fun decision(raw: String?, origin: String, kind: SitePermissionKind): SiteDecision? {
        val permissions = originObject(raw, origin) ?: return null
        return SiteDecision.fromId(permissions.optString(kind.id).takeIf { it.isNotEmpty() })
    }

    fun set(
        raw: String?,
        origin: String,
        kind: SitePermissionKind,
        decision: SiteDecision,
    ): String {
        val root = parse(raw)
        val permissions = root.optJSONObject(origin) ?: JSONObject()
        permissions.put(kind.id, decision.id)
        root.put(origin, permissions)
        return root.toString()
    }

    fun remove(raw: String?, origin: String, kind: SitePermissionKind?): String {
        val root = parse(raw)
        if (kind == null) {
            root.remove(origin)
        } else {
            val permissions = root.optJSONObject(origin) ?: return root.toString()
            permissions.remove(kind.id)
            if (permissions.length() == 0) {
                root.remove(origin)
            } else {
                root.put(origin, permissions)
            }
        }
        return root.toString()
    }

    fun entries(raw: String?): List<SitePermissionEntry> {
        val root = parse(raw)
        val entries = ArrayList<SitePermissionEntry>()
        for (origin in root.keys()) {
            val permissions = root.optJSONObject(origin) ?: continue
            for (kind in SitePermissionKind.entries) {
                if (SiteDecision.fromId(permissions.optString(kind.id)) != null) {
                    entries.add(SitePermissionEntry(origin, kind))
                }
            }
        }
        return entries.sortedWith(compareBy({ it.origin }, { it.kind.ordinal }))
    }

    private fun originObject(raw: String?, origin: String): JSONObject? =
        parse(raw).optJSONObject(origin)

    private fun parse(raw: String?): JSONObject =
        try {
            JSONObject(raw.orEmpty().ifEmpty { "{}" })
        } catch (_: Exception) {
            JSONObject()
        }
}

class SitePermissionStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun decision(origin: String, kind: SitePermissionKind): SiteDecision? = synchronized(lock) {
        SitePermissionCodec.decision(prefs.getString(KEY_PERMISSIONS, null), origin, kind)
    }

    fun set(origin: String, kind: SitePermissionKind, decision: SiteDecision) {
        synchronized(lock) {
            prefs.edit()
                .putString(
                    KEY_PERMISSIONS,
                    SitePermissionCodec.set(
                        prefs.getString(KEY_PERMISSIONS, null),
                        origin,
                        kind,
                        decision,
                    ),
                )
                .commit()
        }
    }

    fun remove(origin: String, kind: SitePermissionKind) {
        synchronized(lock) {
            prefs.edit()
                .putString(
                    KEY_PERMISSIONS,
                    SitePermissionCodec.remove(prefs.getString(KEY_PERMISSIONS, null), origin, kind),
                )
                .commit()
        }
    }

    fun removeOrigin(origin: String) {
        synchronized(lock) {
            prefs.edit()
                .putString(
                    KEY_PERMISSIONS,
                    SitePermissionCodec.remove(prefs.getString(KEY_PERMISSIONS, null), origin, null),
                )
                .commit()
        }
    }

    fun clear() {
        synchronized(lock) {
            prefs.edit().remove(KEY_PERMISSIONS).commit()
        }
    }

    fun entries(): List<SitePermissionEntry> = synchronized(lock) {
        SitePermissionCodec.entries(prefs.getString(KEY_PERMISSIONS, null))
    }

    /** "https://example.com:8443" from a page URL, so decisions survive paths. */
    fun originOf(raw: String?): String? = normalizeOrigin(raw)

    companion object {
        private const val PREFS_NAME = "oxide_site_permissions"
        private const val KEY_PERMISSIONS = "permissions"

        fun normalizeOrigin(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                return null
            }
            return try {
                val uri = URI(trimmed)
                val scheme = uri.scheme?.lowercase() ?: return null
                if (scheme != "http" && scheme != "https") {
                    return null
                }
                val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
                val port = uri.port
                when {
                    port == -1 ->
                        "$scheme://$host"
                    scheme == "http" && port == 80 ->
                        "$scheme://$host"
                    scheme == "https" && port == 443 ->
                        "$scheme://$host"
                    else ->
                        "$scheme://$host:$port"
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** Android runtime permissions behind the site permission kinds. */
object SitePermissionAndroid {

    const val PERM_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    fun isApplicable(context: Context, permission: String): Boolean {
        if (permission == Manifest.permission.POST_NOTIFICATIONS &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        ) {
            return false
        }
        // targetSdk 36 still gets local network access through INTERNET; the
        // ACCESS_LOCAL_NETWORK runtime prompt only applies from targetSdk 37.
        if (permission == PERM_ACCESS_LOCAL_NETWORK &&
            context.applicationInfo.targetSdkVersion < 37
        ) {
            return false
        }
        return true
    }

    fun isGranted(context: Context, kind: SitePermissionKind): Boolean {
        val permission = kind.androidPermission ?: return true
        if (!isApplicable(context, permission)) {
            return true
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun promptLabelRes(kind: SitePermissionKind): Int = when (kind) {
        SitePermissionKind.LOCATION -> R.string.permission_dialog_location
        SitePermissionKind.NOTIFICATIONS -> R.string.permission_dialog_notifications
        SitePermissionKind.PERSISTENT_STORAGE ->
            R.string.permission_dialog_persistent_storage
        SitePermissionKind.CROSS_SITE_COOKIES ->
            R.string.permission_dialog_cross_site_cookies
        SitePermissionKind.DRM_CONTENT -> R.string.permission_dialog_drm_content
        SitePermissionKind.LOCAL_NETWORK -> R.string.permission_dialog_local_network
        SitePermissionKind.CAMERA -> R.string.permission_dialog_camera
        SitePermissionKind.MICROPHONE -> R.string.permission_dialog_microphone
        SitePermissionKind.AUTOPLAY -> R.string.settings_site_permission_autoplay
    }
}

/** Resets the matching Gecko permission so the next request reaches us again. */
object SitePermissionGecko {

    fun revoke(runtime: GeckoRuntime, origin: String, kind: SitePermissionKind) {
        if (kind.geckoPermissions.isEmpty()) {
            return
        }
        try {
            runtime.storageController.getAllPermissions().accept(
                { permissions ->
                    permissions?.forEach { permission ->
                        val matchesOrigin =
                            normalize(permission.uri) == origin ||
                                normalize(permission.thirdPartyOrigin) == origin
                        if (!permission.privateMode &&
                            permission.permission in kind.geckoPermissions &&
                            matchesOrigin
                        ) {
                            runtime.storageController.setPermission(
                                permission,
                                GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT,
                            )
                        }
                    }
                },
                { },
            )
        } catch (_: Exception) {
        }
    }

    private fun normalize(uri: String?): String? = SitePermissionStore.normalizeOrigin(uri)
}
