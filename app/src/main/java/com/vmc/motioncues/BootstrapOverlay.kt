package com.vmc.motioncues

import android.content.Context
import android.graphics.PixelFormat
import android.view.View
import android.view.WindowManager

/**
 * A 1×1 invisible overlay window shown for a moment before an automatic start.
 * Android 15 only lets an app with "Display over other apps" start a foreground service from
 * the background while one of its overlay windows is showing.
 */
object BootstrapOverlay {
    private var view: View? = null

    fun show(ctx: Context) {
        if (view != null) return
        val app = ctx.applicationContext
        val v = View(app)
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { alpha = 0f }
        try {
            app.getSystemService(WindowManager::class.java).addView(v, lp)
            view = v
        } catch (_: Exception) {}
    }

    fun remove(ctx: Context) {
        val v = view ?: return
        view = null
        try { ctx.applicationContext.getSystemService(WindowManager::class.java).removeView(v) } catch (_: Exception) {}
    }
}
