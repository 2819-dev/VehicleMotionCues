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
import android.view.View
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
    private val updateListener: (Updater.State) -> Unit = { renderUpdate(it); resumePendingInstall(it) }
    private lateinit var updateButton: MaterialButton
    private lateinit var updateStatus: TextView
    private lateinit var updateProgress: com.google.android.material.progressindicator.LinearProgressIndicator
    /** Set while the user is in Settings allowing "Install unknown apps". */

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

        // ---- Updates ----
        updateButton = findViewById(R.id.updateButton)
        updateStatus = findViewById(R.id.updateStatus)
        updateProgress = findViewById(R.id.updateProgress)
        findViewById<TextView>(R.id.versionLabel).text =
            getString(R.string.version_label, Updater.currentVersion(this))
        val autoUpdate = findViewById<MaterialSwitch>(R.id.autoUpdate)
        autoUpdate.isChecked = prefs.autoUpdate
        autoUpdate.setOnCheckedChangeListener { _, checked ->
            prefs.autoUpdate = checked
            if (checked) UpdateWorker.checkSoon(this)
        }
        updateButton.setOnClickListener {
            when (val st = Updater.state) {
                is Updater.State.Available -> installUpdate(st.release)
                else -> Updater.checkNow(this)
            }
        }
        UpdateWorker.schedule(this)

        size.addOnChangeListener { _, v, fromUser -> if (fromUser) prefs.dotSize = v }
        sens.addOnChangeListener { _, v, fromUser -> if (fromUser) prefs.sensitivity = v }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        MotionCueService.addListener(stateListener)
        Updater.addListener(updateListener)
        render()
        renderUpdate(Updater.state)
        // Quietly look for a new version each time the app is opened.
        if (Updater.state is Updater.State.Idle) Updater.checkNow(this)
    }

    override fun onResume() {
        super.onResume()
        resumePendingInstall(Updater.state)
        if (pendingStartAfterOverlay && Settings.canDrawOverlays(this)) {
            pendingStartAfterOverlay = false
            onStartPressed()
        }
        render()
    }

    override fun onStop() {
        visible = false
        MotionCueService.removeListener(stateListener)
        Updater.removeListener(updateListener)
        super.onStop()
    }

    private fun installUpdate(r: Release) {
        if (MotionCueService.running) {
            // Installing restarts the app, which would stop the dots mid-ride.
            Toast.makeText(this, R.string.update_stop_first, Toast.LENGTH_LONG).show()
            return
        }
        if (!Updater.canInstall(this)) {
            prefs.pendingInstallVersion = r.versionName
            Toast.makeText(this, R.string.update_need_permission, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        Updater.downloadAndInstall(this, r)
    }

    /**
     * Continues an install the user started before granting "Install unknown apps". Granting it
     * restarts the app, so the request is kept in [Prefs]; once the check finds that version
     * again, it installs without another tap.
     */
    private fun resumePendingInstall(st: Updater.State) {
        val wanted = prefs.pendingInstallVersion ?: return
        if (!Updater.canInstall(this) || MotionCueService.running) return
        when {
            st is Updater.State.Available && st.release.versionName == wanted -> {
                prefs.pendingInstallVersion = null
                Updater.downloadAndInstall(this, st.release)
            }
            st is Updater.State.UpToDate || st is Updater.State.Available ->
                prefs.pendingInstallVersion = null   // already installed, or a newer one appeared
        }
    }

    private fun renderUpdate(st: Updater.State) {
        updateProgress.visibility = View.GONE
        updateButton.isEnabled = true
        updateButton.text = getString(R.string.check_updates)
        updateStatus.text = when (st) {
            Updater.State.Idle -> ""
            Updater.State.Checking -> { updateButton.isEnabled = false; getString(R.string.update_checking) }
            is Updater.State.UpToDate -> getString(R.string.update_up_to_date)
            is Updater.State.Available -> {
                updateButton.text = getString(R.string.install_update, st.release.versionName)
                getString(R.string.update_available, st.release.versionName)
            }
            is Updater.State.Downloading -> {
                updateButton.isEnabled = false
                updateProgress.visibility = View.VISIBLE
                updateProgress.isIndeterminate = st.percent < 0
                if (st.percent >= 0) updateProgress.setProgressCompat(st.percent, true)
                getString(R.string.update_downloading, st.release.versionName, st.percent.coerceAtLeast(0))
            }
            Updater.State.Installing -> { updateButton.isEnabled = false; getString(R.string.update_installing) }
            Updater.State.WaitingForConfirmation -> getString(R.string.update_confirm)
            is Updater.State.Error -> st.message
        }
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

    companion object {
        /** True while the main screen is on screen (used to decide how to ask about installs). */
        @Volatile var visible = false
            private set
    }
}
