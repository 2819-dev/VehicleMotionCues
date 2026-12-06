package com.vmc.motioncues

import android.content.Context
import android.content.SharedPreferences

/** All user settings, stored in one SharedPreferences file. */
class Prefs(context: Context) {
    val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var autoStart: Boolean
        get() = sp.getBoolean(KEY_AUTO_START, false)
        set(v) = sp.edit().putBoolean(KEY_AUTO_START, v).apply()

    var matchColors: Boolean
        get() = sp.getBoolean(KEY_MATCH_COLORS, false)
        set(v) = sp.edit().putBoolean(KEY_MATCH_COLORS, v).apply()

    var autoUpdate: Boolean
        get() = sp.getBoolean(KEY_AUTO_UPDATE, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_UPDATE, v).apply()

    /**
     * Version the user asked to install before granting "Install unknown apps". Saved because
     * granting that permission makes Android restart the app, which would lose the request.
     */
    var pendingInstallVersion: String?
        get() = sp.getString(KEY_PENDING_INSTALL, null)
        set(v) = sp.edit().putString(KEY_PENDING_INSTALL, v).apply()

    /** Dot size multiplier, 0.5 – 2.0 (1.0 = medium). */
    var dotSize: Float
        get() = sp.getFloat(KEY_SIZE, 1f)
        set(v) = sp.edit().putFloat(KEY_SIZE, v).apply()

    /** Motion gain multiplier, 0.3 – 3.0 (1.0 = moderate). */
    var sensitivity: Float
        get() = sp.getFloat(KEY_SENSITIVITY, 1f)
        set(v) = sp.edit().putFloat(KEY_SENSITIVITY, v).apply()

    companion object {
        const val KEY_AUTO_START = "auto_start"
        const val KEY_MATCH_COLORS = "match_colors"
        const val KEY_SIZE = "dot_size"
        const val KEY_AUTO_UPDATE = "auto_update"
        const val KEY_SENSITIVITY = "sensitivity"
        const val KEY_PENDING_INSTALL = "pending_install_version"
    }
}
