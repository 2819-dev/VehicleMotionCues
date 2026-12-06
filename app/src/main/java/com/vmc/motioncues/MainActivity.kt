package com.vmc.motioncues

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var button: MaterialButton
    private lateinit var status: TextView
    private lateinit var autoSwitch: MaterialSwitch
    private lateinit var matchSwitch: MaterialSwitch

    /** What to do once the overlay permission comes back. */
    private var pendingStartAfterOverlay = false

    private val stateListener: () -> Unit = { runOnUiThread { render() } }

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                MotionCueService.start(this, projCode = res.resultCode, projData = res.data)
            } else if (!MotionCueService.running) {
                // Capture declined: start anyway with always-visible dots.
                MotionCueService.start(this)
            }
        }

    private val activityPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                prefs.autoStart = true
                VehicleDetection.enable(this)
                ensureOverlayPermission(startAfter = false)
            } else {
                autoSwitch.isChecked = false
                Toast.makeText(this, R.string.activity_needed, Toast.LENGTH_LONG).show()
            }
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startNow() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        button = findViewById(R.id.startStop)
        status = findViewById(R.id.status)
        autoSwitch = findViewById(R.id.autoStart)
        matchSwitch = findViewById(R.id.matchColors)
        val size = findViewById<Slider>(R.id.size)
        val sens = findViewById<Slider>(R.id.sensitivity)

        autoSwitch.isChecked = prefs.autoStart && VehicleDetection.hasPermission(this)
        matchSwitch.isChecked = prefs.matchColors
        size.value = prefs.dotSize.coerceIn(size.valueFrom, size.valueTo).snap(0.1f)
        sens.value = prefs.sensitivity.coerceIn(sens.valueFrom, sens.valueTo).snap(0.1f)

        button.setOnClickListener {
            if (MotionCueService.running) {
                MotionCueService.send(this, MotionCueService.ACTION_STOP)
            } else {
                onStartPressed()
            }
        }

        autoSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                if (VehicleDetection.hasPermission(this)) {
                    prefs.autoStart = true
                    VehicleDetection.enable(this)
                    ensureOverlayPermission(startAfter = false)
                } else {
                    activityPermission.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                }
            } else {
                prefs.autoStart = false
                VehicleDetection.disable(this)
            }
        }

        matchSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.matchColors = checked
            if (MotionCueService.running) {
                if (checked && !MotionCueService.matching) requestCapture()
                if (!checked) MotionCueService.send(this, MotionCueService.ACTION_DETACH_PROJECTION)
            }
        }

        size.addOnChangeListener { _, v, fromUser -> if (fromUser) prefs.dotSize = v }
        sens.addOnChangeListener { _, v, fromUser -> if (fromUser) prefs.sensitivity = v }
    }

    override fun onStart() {
        super.onStart()
        MotionCueService.addListener(stateListener)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (pendingStartAfterOverlay && Settings.canDrawOverlays(this)) {
            pendingStartAfterOverlay = false
            onStartPressed()
        }
        render()
    }

    override fun onStop() {
        MotionCueService.removeListener(stateListener)
        super.onStop()
    }

    private fun onStartPressed() {
        if (!ensureOverlayPermission(startAfter = true)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("once", MODE_PRIVATE).getBoolean("asked_notif", false)
        ) {
            getSharedPreferences("once", MODE_PRIVATE).edit().putBoolean("asked_notif", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startNow()
    }

    private fun startNow() {
        if (prefs.matchColors) requestCapture() else MotionCueService.start(this)
    }

    private fun requestCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            // Whole screen, so the dots can match whatever app is showing.
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        captureLauncher.launch(intent)
    }

    /** Returns true if the overlay permission is already granted. */
    private fun ensureOverlayPermission(startAfter: Boolean): Boolean {
        if (Settings.canDrawOverlays(this)) return true
        pendingStartAfterOverlay = startAfter
        Toast.makeText(this, R.string.overlay_needed, Toast.LENGTH_LONG).show()
        startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        )
        return false
    }

    private fun render() {
        val on = MotionCueService.running
        button.text = getString(if (on) R.string.stop else R.string.start)
        button.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (on) R.color.stop_red else R.color.start_green)
        )
        status.text = getString(
            when {
                !on -> R.string.status_off
                MotionCueService.matching -> R.string.status_on_matching
                else -> R.string.status_on
            }
        )
    }

    private fun Float.snap(step: Float) = Math.round(this / step) * step
}
