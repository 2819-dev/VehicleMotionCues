package com.vmc.motioncues

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.common.internal.safeparcel.SafeParcelableSerializer
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionEvent
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class MotionCueServiceTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val wm get() = app.getSystemService(WindowManager::class.java)
    private fun overlayViews() = (Shadow.extract<ShadowWindowManagerImpl>(wm)).views
    private var controller: ServiceController<MotionCueService>? = null

    @Before fun setUp() {
        ShadowSettings.setCanDrawOverlays(true)
        app.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    @After fun tearDown() {
        controller?.destroy()
    }

    private fun startService(auto: Boolean = false): ServiceController<MotionCueService> {
        val c = Robolectric.buildService(
            MotionCueService::class.java,
            Intent(app, MotionCueService::class.java).setAction(MotionCueService.ACTION_START)
                .putExtra(MotionCueService.EXTRA_AUTO, auto),
        ).create().startCommand(0, 1)
        controller = c
        return c
    }

    private fun send(c: ServiceController<MotionCueService>, action: String) =
        c.withIntent(Intent(app, MotionCueService::class.java).setAction(action)).startCommand(0, 9)

    @Test fun start_addsNonTouchableOverlay_andForegroundNotification() {
        val c = startService()
        val dots = overlayViews().filterIsInstance<DotsView>()
        assertEquals(1, dots.size)
        val lp = dots[0].layoutParams as WindowManager.LayoutParams
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, lp.type)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertTrue("touches must pass through on Android 12+", lp.alpha <= 0.8f)
        assertTrue(MotionCueService.running)
        assertFalse(MotionCueService.matching)
        val notif = shadowOf(c.get()).lastForegroundNotification
        assertNotNull(notif)
        assertEquals(1, notif.actions.size) // "Stop"
    }

    @Test fun stop_removesOverlay() {
        val c = startService()
        send(c, MotionCueService.ACTION_STOP)
        assertTrue(overlayViews().filterIsInstance<DotsView>().isEmpty())
        assertFalse(MotionCueService.running)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
    }

    @Test fun noOverlayPermission_stopsImmediately() {
        ShadowSettings.setCanDrawOverlays(false)
        val c = startService()
        assertTrue(overlayViews().filterIsInstance<DotsView>().isEmpty())
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        assertFalse(MotionCueService.running)
    }

    @Test fun usesFusedSensorsWhenAvailable() {
        val sm = app.getSystemService(SensorManager::class.java)
        shadowOf(sm).addSensor(ShadowSensor.newInstance(Sensor.TYPE_LINEAR_ACCELERATION))
        shadowOf(sm).addSensor(ShadowSensor.newInstance(Sensor.TYPE_GRAVITY))
        shadowOf(sm).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        startService()
        val l = shadowOf(sm).listeners.single()
        assertTrue(shadowOf(sm).hasListener(l, sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)))
        assertTrue(shadowOf(sm).hasListener(l, sm.getDefaultSensor(Sensor.TYPE_GRAVITY)))
        assertFalse(shadowOf(sm).hasListener(l, sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)))
    }

    @Test fun sensorsUnregisteredOnStop() {
        val sm = app.getSystemService(SensorManager::class.java)
        shadowOf(sm).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        val c = startService()
        assertEquals(1, shadowOf(sm).listeners.size)
        send(c, MotionCueService.ACTION_STOP)
        assertEquals(0, shadowOf(sm).listeners.size)
    }

    @Test fun settingsChange_appliesLive() {
        startService()
        Prefs(app).dotSize = 1.7f
        Prefs(app).sensitivity = 2.2f
        val v = overlayViews().filterIsInstance<DotsView>().single()
        assertEquals(1.7f, v.dotScale, 0.001f)
        assertEquals(2.2f, v.sensitivity, 0.001f)
    }

    @Test fun autoExit_stopsAutoStartedSession() {
        val c = startService(auto = true)
        send(c, MotionCueService.ACTION_AUTO_EXIT)
        assertFalse(MotionCueService.running)
    }

    @Test fun autoExit_leavesManualSessionRunning() {
        val c = startService(auto = false)
        send(c, MotionCueService.ACTION_AUTO_EXIT)
        assertTrue(MotionCueService.running)
        assertEquals(1, overlayViews().filterIsInstance<DotsView>().size)
    }

    // ---- Vehicle transition receiver ----

    private fun transitionIntent(type: Int, ageMs: Long = 0): Intent {
        val i = Intent(app, VehicleTransitionReceiver::class.java).setAction(VehicleDetection.ACTION)
        val ev = ActivityTransitionEvent(
            DetectedActivity.IN_VEHICLE, type, SystemClock.elapsedRealtimeNanos() - ageMs * 1_000_000,
        )
        SafeParcelableSerializer.serializeToIntentExtra(
            ActivityTransitionResult(listOf(ev)), i,
            "com.google.android.location.internal.EXTRA_ACTIVITY_TRANSITION_RESULT",
        )
        return i
    }

    @Test fun enteringVehicle_withAutoStart_startsDots() {
        SystemClock.setCurrentTimeMillis(10 * 60_000L)
        Prefs(app).autoStart = true
        assertTrue(ActivityTransitionResult.hasResult(transitionIntent(ActivityTransition.ACTIVITY_TRANSITION_ENTER)))
        app.sendBroadcast(transitionIntent(ActivityTransition.ACTIVITY_TRANSITION_ENTER))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val svc = shadowOf(app).nextStartedService
        assertNotNull(svc)
        assertTrue(svc.getBooleanExtra(MotionCueService.EXTRA_AUTO, false))
        // The bootstrap overlay is shown so the background start is allowed on Android 15.
        assertEquals(1, overlayViews().size)
        BootstrapOverlay.remove(app)
    }

    @Test fun enteringVehicle_withAutoStartOff_doesNothing() {
        Prefs(app).autoStart = false
        app.sendBroadcast(transitionIntent(ActivityTransition.ACTIVITY_TRANSITION_ENTER))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun staleEnterEvent_isIgnored() {
        SystemClock.setCurrentTimeMillis(60 * 60_000L)
        Prefs(app).autoStart = true
        app.sendBroadcast(transitionIntent(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ageMs = 30 * 60_000L))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun leavingVehicle_sendsAutoExitToRunningService() {
        startService(auto = true)
        shadowOf(app).clearStartedServices()
        app.sendBroadcast(transitionIntent(ActivityTransition.ACTIVITY_TRANSITION_EXIT))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(MotionCueService.ACTION_AUTO_EXIT, shadowOf(app).nextStartedService?.action)
    }

    @Test fun notificationChannelIsQuiet() {
        startService()
        val ch = app.getSystemService(NotificationManager::class.java).getNotificationChannel("cues")
        assertEquals(NotificationManager.IMPORTANCE_LOW, ch.importance)
    }
}
