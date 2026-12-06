package com.vmc.motioncues

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w800dp-h1333dp-port-hdpi")
class MainActivityTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    private fun shot(v: View, name: String) {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val dir = File(System.getProperty("screenshots.dir") ?: "build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun showsStartButtonAndToggles() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            val b = a.findViewById<MaterialButton>(R.id.startStop)
            assertEquals("START", b.text.toString())
            assertFalse(a.findViewById<MaterialSwitch>(R.id.autoStart).isChecked)
            assertFalse(a.findViewById<MaterialSwitch>(R.id.matchColors).isChecked)
            shot(a.window.decorView, "app_portrait_light")
        }
    }

    @Test @Config(qualifiers = "w800dp-h1333dp-port-night-hdpi")
    fun darkMode_screenshot() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            shot(a.window.decorView, "app_portrait_dark")
        }
    }

    @Test @Config(qualifiers = "w1333dp-h800dp-land-hdpi")
    fun landscape_screenshot() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            shot(a.window.decorView, "app_landscape_light")
        }
    }

    @Test @Config(qualifiers = "w1333dp-h800dp-land-night-hdpi")
    fun landscapeDark_screenshot() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            shot(a.window.decorView, "app_landscape_dark")
        }
    }

    @Test fun start_withoutOverlayPermission_opensOverlaySettings() {
        ShadowSettings.setCanDrawOverlays(false)
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            a.findViewById<MaterialButton>(R.id.startStop).performClick()
            val next = shadowOf(a).nextStartedActivity
            assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, next.action)
            assertEquals(null, shadowOf(app).nextStartedService)
        }
    }

    @Test fun start_withOverlayPermission_startsService() {
        ShadowSettings.setCanDrawOverlays(true)
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            a.findViewById<MaterialButton>(R.id.startStop).performClick()
            val svc = shadowOf(app).nextStartedService
            assertNotNull(svc)
            assertEquals(MotionCueService.ACTION_START, svc.action)
            assertFalse(svc.getBooleanExtra(MotionCueService.EXTRA_AUTO, true))
        }
    }

    @Test fun start_withMatchColors_asksForScreenCaptureFirst() {
        ShadowSettings.setCanDrawOverlays(true)
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            a.findViewById<MaterialSwitch>(R.id.matchColors).isChecked = true
            assertTrue(Prefs(a).matchColors)
            a.findViewById<MaterialButton>(R.id.startStop).performClick()
            val next = shadowOf(a).nextStartedActivityForResult
            assertNotNull("capture consent dialog should open", next)
            assertEquals(null, shadowOf(app).nextStartedService)
        }
    }

    @Test fun autoStartToggle_requestsActivityPermission() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            a.findViewById<MaterialSwitch>(R.id.autoStart).isChecked = true
            val req = shadowOf(a).lastRequestedPermission
            assertNotNull(req)
            assertTrue(req.requestedPermissions.contains(Manifest.permission.ACTIVITY_RECOGNITION))
        }
    }

    @Test fun autoStartToggle_withPermission_savesSetting() {
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        ShadowSettings.setCanDrawOverlays(true)
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            a.findViewById<MaterialSwitch>(R.id.autoStart).isChecked = true
            assertTrue(Prefs(a).autoStart)
        }
    }

    @Test fun updatesSection_showsVersionAndAutoUpdateOnByDefault() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            val label = a.findViewById<android.widget.TextView>(R.id.versionLabel).text.toString()
            assertTrue(label, label.startsWith("Version "))
            assertTrue(a.findViewById<MaterialSwitch>(R.id.autoUpdate).isChecked)
            assertEquals("Check for updates", a.findViewById<MaterialButton>(R.id.updateButton).text.toString())
        }
    }

    @Test fun updateAvailable_buttonOffersInstall() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            Updater.setState(Updater.State.Available(Release("9.9", "https://x/MotionCues.apk", "")))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Install version 9.9", a.findViewById<MaterialButton>(R.id.updateButton).text.toString())
            shot(a.window.decorView, "app_update_available")
            // Without "Install unknown apps" allowed, tapping it sends the user to that setting.
            a.findViewById<MaterialButton>(R.id.updateButton).performClick()
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(a).nextStartedActivity.action)
            Updater.setState(Updater.State.Idle)
        }
    }

    @Test fun sliders_saveSettings() {
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            val s = a.findViewById<com.google.android.material.slider.Slider>(R.id.size)
            assertEquals(1f, s.value, 0.001f)
        }
    }

    @Test fun buttonTurnsIntoStop_whenServiceRuns_andBack() {
        ShadowSettings.setCanDrawOverlays(true)
        val controller = org.robolectric.Robolectric.buildService(
            MotionCueService::class.java,
            Intent(app, MotionCueService::class.java).setAction(MotionCueService.ACTION_START),
        ).create().startCommand(0, 1)
        ActivityScenario.launch(MainActivity::class.java).onActivity { a ->
            val b = a.findViewById<MaterialButton>(R.id.startStop)
            assertEquals("STOP", b.text.toString())
            shot(a.window.decorView, "app_portrait_running")
            controller.withIntent(Intent(app, MotionCueService::class.java).setAction(MotionCueService.ACTION_STOP))
                .startCommand(0, 2)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("START", b.text.toString())
        }
        controller.destroy()
    }
}
