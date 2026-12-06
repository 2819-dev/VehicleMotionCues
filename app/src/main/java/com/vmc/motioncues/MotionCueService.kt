package com.vmc.motioncues

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Foreground service that owns the dots overlay, the motion sensors and (optionally) the
 * screen sampler. Runs until the user presses STOP, taps Stop in the notification, or — for
 * auto-started sessions — the vehicle ride ends.
 */
class MotionCueService : Service(), SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var prefs: Prefs
    private lateinit var windowManager: WindowManager
    private lateinit var display: Display
    private var motion: MotionProcessor? = null
    private var dots: DotsView? = null
    private var sampler: ScreenSampler? = null
    @Volatile private var rotation = 0
    private var autoStarted = false
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        windowManager = getSystemService(WindowManager::class.java)
        display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        rotation = display.rotation
        prefs.sp.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything(); return START_NOT_STICKY
            }
            ACTION_DETACH_PROJECTION -> {
                sampler?.release(); sampler = null; dots?.luminanceAt = null
                updateNotification(); notifyState()
                return START_NOT_STICKY
            }
            ACTION_AUTO_EXIT -> {
                if (autoStarted) stopEverything()
                return START_NOT_STICKY
            }
        }

        val isNewSession = dots == null
        if (isNewSession) autoStarted = intent?.getBooleanExtra(EXTRA_AUTO, false) == true

        val code = intent?.getIntExtra(EXTRA_PROJ_CODE, 0) ?: 0
        val data: Intent? = intent?.let {
            if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra(EXTRA_PROJ_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") it.getParcelableExtra(EXTRA_PROJ_DATA)
        }
        val projecting = code == Activity.RESULT_OK && data != null

        // Must be in the foreground (with the media-projection type, if capturing) before
        // touching MediaProjection.
        goForeground(projecting || sampler != null)
        BootstrapOverlay.remove(this)

        if (!Settings.canDrawOverlays(this)) {
            stopEverything(); return START_NOT_STICKY
        }
        if (isNewSession) showDots()
        if (projecting) startSampler(code, data!!)

        notifyState()
        return START_NOT_STICKY
    }

    private fun goForeground(projection: Boolean) {
        var type = 0
        if (Build.VERSION.SDK_INT >= 34) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (projection) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)
        inForeground = true
    }

    private fun showDots() {
        val sm = getSystemService(SensorManager::class.java)
        val m = MotionProcessor(sm) { rotation }.also { it.start() }
        motion = m
        val v = DotsView(this, m).apply {
            dotScale = prefs.dotSize
            sensitivity = prefs.sensitivity
            onSizeChangedListener = { w, h -> sampler?.resize(w, h) }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // Android 12+ only lets touches pass through overlays at or below 80% opacity.
            alpha = 0.8f
            title = "Motion cues"
        }
        v.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        windowManager.addView(v, lp)
        dots = v
    }

    private fun startSampler(code: Int, data: Intent) {
        sampler?.release()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val projection = try { mpm.getMediaProjection(code, data) } catch (e: Exception) { null }
            ?: return
        val bounds = windowManager.currentWindowMetrics.bounds
        val s = ScreenSampler(projection, resources.displayMetrics.densityDpi) {
            // User revoked capture (e.g. from the status bar chip) — fall back to plain dots.
            dots?.post {
                sampler = null; dots?.luminanceAt = null
                updateNotification(); notifyState()
            }
        }
        s.start(bounds.width(), bounds.height())
        sampler = s
        dots?.luminanceAt = { fx, fy -> s.luminanceAt(fx, fy) }
        updateNotification()
    }

    /** `adb shell dumpsys activity service com.vmc.motioncues` prints live state. */
    override fun dump(fd: java.io.FileDescriptor?, pw: java.io.PrintWriter, args: Array<out String>?) {
        pw.println("running=${dots != null} autoStarted=$autoStarted matching=${sampler != null}")
        pw.println("sensors=${motion?.mode} rotation=$rotation")
        pw.println("lateral=${motion?.lateral} forward=${motion?.forward}")
        dots?.let {
            pw.println("view=${it.width}x${it.height} attached=${it.isAttachedToWindow} shown=${it.isShown}")
            pw.println("level=${it.level} motionDots=${it.visibleMotionDots()} flowX=${it.flowX} flowY=${it.flowY}")
            pw.println("dotScale=${it.dotScale} sensitivity=${it.sensitivity}")
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rotation = display.rotation
        dots?.invalidate()
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        dots?.dotScale = prefs.dotSize
        dots?.sensitivity = prefs.sensitivity
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MotionCueService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(if (autoStarted) R.string.notif_text_auto else R.string.notif_text))
            .setContentIntent(open)
            .addAction(0, getString(R.string.notif_stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification() {
        if (!inForeground) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun stopEverything() {
        if (!inForeground) {
            // Satisfy the startForegroundService() contract even when stopping immediately.
            goForeground(false)
        }
        BootstrapOverlay.remove(this)
        sampler?.release(); sampler = null
        motion?.stop(); motion = null
        dots?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        dots = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        stopSelf()
        running = false; matching = false
        notifyListeners()
        // An update may have been waiting for the dots to be turned off.
        UpdateWorker.checkSoon(this)
    }

    private fun notifyState() {
        running = dots != null
        matching = sampler != null
        notifyListeners()
    }

    override fun onDestroy() {
        prefs.sp.unregisterOnSharedPreferenceChangeListener(this)
        sampler?.release(); sampler = null
        motion?.stop(); motion = null
        dots?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        dots = null
        running = false; matching = false
        notifyListeners()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.vmc.motioncues.START"
        const val ACTION_STOP = "com.vmc.motioncues.STOP"
        const val ACTION_AUTO_EXIT = "com.vmc.motioncues.AUTO_EXIT"
        const val ACTION_DETACH_PROJECTION = "com.vmc.motioncues.DETACH_PROJECTION"
        const val EXTRA_AUTO = "auto"
        const val EXTRA_PROJ_CODE = "proj_code"
        const val EXTRA_PROJ_DATA = "proj_data"
        private const val CHANNEL = "cues"
        private const val NOTIF_ID = 1

        @Volatile var running = false; private set
        @Volatile var matching = false; private set
        private val listeners = mutableSetOf<() -> Unit>()

        fun addListener(l: () -> Unit) { synchronized(listeners) { listeners += l } }
        fun removeListener(l: () -> Unit) { synchronized(listeners) { listeners -= l } }
        private fun notifyListeners() {
            val copy = synchronized(listeners) { listeners.toList() }
            copy.forEach { it() }
        }

        fun start(ctx: Context, auto: Boolean = false, projCode: Int = 0, projData: Intent? = null) {
            val i = Intent(ctx, MotionCueService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_AUTO, auto)
            if (projData != null) i.putExtra(EXTRA_PROJ_CODE, projCode).putExtra(EXTRA_PROJ_DATA, projData)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun send(ctx: Context, action: String) {
            if (!running) return
            ctx.startService(Intent(ctx, MotionCueService::class.java).setAction(action))
        }
    }
}
