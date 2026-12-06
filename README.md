# Vehicle Motion Cues for Android

A small Android tablet app (built for the Lenovo Tab P11 family, Android 11+) that helps with car
sickness. It shows animated dots on the screen that move with the car, so what your eyes see
matches what your body feels. It works like Apple's Vehicle Motion Cues.

![Scripted drive: speeding up, left turn, braking](screenshots/demo/drive_demo.gif)

| Main screen (light) | Main screen (dark) | Dots on, over the home screen |
|---|---|---|
| ![](screenshots/emulator/1_app_landscape_off.png) | ![](screenshots/app_landscape_dark.png) | ![](screenshots/emulator/3_dots_over_home_screen.png) |

| Gentle motion: a few dots | Left turn: many dots, matched colors | Hard braking, ringed dots |
|---|---|---|
| ![](screenshots/demo/2b_gentle_motion_few_dots.png) | ![](screenshots/demo/3_left_turn_matched_colors.png) | ![](screenshots/demo/4_hard_braking_ringed.png) |

`screenshots/emulator/` holds real captures from an Android 11 emulator set up like a
Tab P11 (2000×1200). The other images are rendered by the test suite from the app's own drawing
code.

## What you see

- **4 dots on the left and 4 on the right**, always on and **fixed in place**, spread from top
  to bottom. They're steady landmarks, like the edge of a window.
- **More dots appear as the car moves.** Gentle motion brings out a few; harder braking, speeding
  up or turning brings out more, until they fill the space between the side columns. They flow
  the way your body is pushed: speeding up → down, braking → up, turning left → right. When the
  ride smooths out they fade away again.
- The dots **float over every app** (video, games, browser) and never block touches.

## Controls

| Control | What it does |
|---|---|
| **START / STOP** | Turns the dots on or off. You can also stop them from the notification. |
| **Automatically start in vehicle** | Uses Google Play services activity recognition. It starts the dots about a minute into a car ride and turns them off when you get out. A session you started yourself only stops when you press STOP. |
| **Match dot colors to screen** | Off: dots are gray with a contrasting ring, following the tablet's dark/light mode. On: each dot turns dark over bright content and light over dark content. Android asks you to allow screen capture each time you press START. The screen is read as a tiny 64-px-wide brightness map in memory and nothing is saved. Automatic starts always use the ringed dots, because there is nobody to approve the capture prompt. |
| **Dot size / Sensitivity** | Changes take effect immediately, even while the dots are on. |

The app screen itself follows the system dark/light theme.

## Install

1. On the tablet, download `dist/MotionCues.apk` from this repository. You can also get it from
   the **Build APK** GitHub Actions run (Actions → latest run → *MotionCues-apk*).
2. Open it and allow "Install unknown apps" for your browser or file manager when asked.
3. Open **Motion Cues** and press **START**. When asked, allow **Display over other apps** and
   notifications.
4. For auto-start, turn on the toggle and allow **Physical activity**.

Tip: Lenovo's battery manager can stop background apps. If auto-start stops working, go to
Settings → Battery → App battery management (or Apps → Motion Cues → Battery) and set the app to
**Unrestricted / Don't optimize**.

Note: Android hides every app's overlay while its own **Settings** app (and a few system
dialogs) is open, as a security measure. The dots come back as soon as you leave Settings.

## Build

```bash
./gradlew assembleRelease   # → app/build/outputs/apk/release/app-release.apk
```

```bash
./gradlew testReleaseUnitTest   # 51 tests; also regenerates the screenshots
```

The APK is signed with `keystore/sideload.jks`, a key kept in the repository so that every build
installs over the previous one. It is only for sideloading. Do not use it for a Play Store
release.

## How motion is measured

The gravity sensor gives "up". The screen's horizontal axis, projected flat, gives "sideways".
`up × sideways` gives "forward" (the direction you face). This works whether the tablet is held
upright, tilted, or lying flat, in portrait or landscape. Tablets with a gyroscope use Android's
fused linear-acceleration sensor. Tablets without one fall back to the accelerometer with a slow
gravity filter. A 15-second bias filter re-centres the dots while cruising.
