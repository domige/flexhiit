# FlexHITT — Workout & HIIT Timer for Android

A modern, dark-themed native Android interval timer for HIIT, circuit training
and daily workout plans. FlexHITT combines a multi-set training timer with
synchronized voice coaching, two independent floating balls (a workout
controller and a target-time countdown), plan management with drag sorting and
swipe-to-delete, a training-history view, and full **Chinese / English /
Japanese** localization for both the UI and the text-to-speech coaching.

- **Author:** Nancy Deng
- **License:** MIT (see [LICENSE](./LICENSE))
- **Language:** Kotlin, Android SDK 34, min SDK 24 (Android 7.0)
- **Package:** `com.flexhitt.app`

---

## Features

### Training plans

- Create unlimited plans, each with an ordered list of sets
  (`training seconds` + `rest seconds`).
- Long-press and drag cards to reorder; swipe a card left to delete with a
  3-second **Undo** Snackbar.
- One-tap **Apply to all sets** to normalize work/rest durations.
- Set durations are edited through a wheel-style **NumberPicker** dialog in
  seconds and minutes.
- Plans and all preferences are persisted locally as JSON in
  `SharedPreferences` — no account and no server required for daily use.

### Guided training session

- Two-stage start sequence: the group announcement
  (*“\<plan\> training, group X of N”*) is spoken first, followed by a
  synchronized **3 – 2 – 1** countdown and the **Start** cue.
- Large glowing auto-sizing monospaced timer with a phase pill
  (preparing / training / resting / finished) and per-set progress.
- Tap the ring to pause / resume; long-press the ring for 2 seconds to draw
  the end arc and finish the session early (release cancels).
- End-of-set warning during the final seconds with a synchronized 3-2-1
  countdown and a spoken **End** cue.
- Voice announcements for rest periods are spoken in natural minutes and
  seconds, in the language selected in settings.
- While a workout is running, the plan list disables every **Start** button
  until the session ends.

### Training history

- Finished sessions are recorded (up to 500 entries, most recent first):
  plan name, date, duration and set count.
- Revealed by swiping right on the plan list; each entry shows a spoken
  completion message personalised with the user's chosen training nickname.

### Two independent floating balls

- **Workout ball** (`FloatingBallService`) — live phase, remaining time and
  set progress; tap to pause/resume, drag anywhere. If the session is still
  running when the app goes to the background or the back button is pressed
  on the run screen, the ball is raised so the workout keeps going.
- **Countdown ball** (`CountdownBallService`) — always-on countdown to the
  nearest occurrence of a daily target time (default **19:00**, configurable).
  During the final 5 seconds the display switches to a fast **`S.s`**
  tenths-of-a-second readout (e.g. `5.0 → 0.1`). At zero it plays the alarm
  ringtone, vibrates and speaks the target time; after the voice announcement
  finishes the ball closes itself (with minimum-visible and hard timeout
  safeguards).
- Both balls can be on screen at the same time and remember their own
  positions.

### System integration

- Four dynamic launcher shortcuts: **Workout floating ball**, **Countdown
  floating ball**, and **Start Top-1 / Top-2 plan** (the first two plans in
  the user's drag-sort order).
- Global settings screen: pre-set preparation lead seconds, countdown target
  time picker, language switcher, custom training nickname, and an in-app
  **Check for updates** action.
- In-app updater (`UpdateInstaller`): downloads a new APK through
  `DownloadManager`, shows a progress dialog, verifies the SHA-256 from the
  version manifest, then hands the file to the system installer via
  `FileProvider`. Auto-checks shortly after launch when an update exists.
- Global crash handler writes a stack trace to `crash_log.txt`; the launcher
  activity shows it on the next start for easy diagnosis.

### Internationalization

- UI and voice coaching support **中文 (Chinese, default)**, **English** and
  **日本語 (Japanese)**.
- Switch at runtime from **Settings → Language**; the activity is recreated
  through `AppCompatDelegate` per-app locales and the chosen language is
  remembered for later launches and for the TTS engine. The TTS voice locale
  follows the same preference dynamically.

---

## Architecture overview

The app is a single-module native Android project (`:app`) with no dependency
injection framework. Components communicate through Android broadcasts,
bound-free started services and a small JSON store.

| Module / File | Responsibility |
| --- | --- |
| `App` (`CrashHandler.kt`) | Application entry; installs the global uncaught-exception logger. |
| `Models.kt` | `Plan` / `SetItem` / `HistoryRecord` data classes with JSON (de)serialization and the `Store` preferences facade (plans, preparation seconds, countdown target, fired-key de-duplication, language, nickname, history). |
| `MainActivity.kt` | Plan list, `RecyclerView` adapter, drag-reorder + swipe-delete (`ItemTouchHelper`) with undo, swipe-right history dialog, workout-active broadcast receiver (disables Start buttons), and dynamic launcher shortcuts. |
| `PlanEditActivity.kt` | Create/edit a plan and its set rows with a bottom-anchored one-handed layout; wheel pickers for work/rest durations; bulk apply values. |
| `RunActivity.kt` | Full-screen training session UI; renders timer state broadcast by `TimerService`; ring tap pause / long-press end arc; back-button callback that keeps the workout ball alive. |
| `TimerService.kt` | Foreground service and the timer state machine: head announcement → start countdown → work/rest phases → end countdown → finish; owns TTS, history persistence, and broadcasts tick / phase / done / stopped state. |
| `TtsHelper.kt` | Async initialization-safe TTS wrapper with a pending queue, per-utterance completion callbacks and dynamic locale refresh. |
| `FloatingBallService.kt` | Overlay workout ball; subscribes to timer broadcasts and forwards tap/drag actions to `TimerService`. |
| `CountdownBallService.kt` | Overlay target-time countdown ball; resolves the nearest daily target, drives the last-5-seconds precision mode, alarm/vibration/voice fire sequence and auto-close. |
| `ShortcutDispatcherActivity.kt` | Transparent router for launcher shortcuts; handles overlay-permission flow and the multi-plan picker for the workout ball. |
| `SettingsActivity.kt` | Preparation seconds, countdown target time, language switcher, training nickname and update check. |
| `UpdateChecker.kt` | Fetches and parses the remote version manifest on a background thread and compares `versionCode`. |
| `UpdateInstaller.kt` | DownloadManager-based APK download with progress dialog, SHA-256 verification and `FileProvider` hand-off to the package installer. |
| `CrashActivity.kt` | Launcher entry; shows the persisted crash log (if any) or forwards into `MainActivity`. |

### Key design notes

- **Timer state is service-owned.** `TimerService` computes the remaining
  seconds from wall-clock timestamps, so backgrounding the UI never drifts the
  clock. Activities and balls are pure renderers of broadcast state; a
  process-level `workoutActive` flag plus a `BC_STOPPED` broadcast let every
  screen react to the session lifecycle.
- **TTS startup race is handled.** Utterances requested before the system TTS
  engine finishes initializing are queued in `TtsHelper` and flushed in order,
  which prevents the first group announcement from being dropped.
- **Countdown de-duplication.** The fired alarm for a target minute is
  recorded by a `yyyyMMddHHmm` key in `Store`, so repeated ticks or service
  restarts within the fire window do not re-alarm.
- **No custom drawing dependency.** The modern look is built from Material 3
  components, layer-list drawables (glass cards, gradient ring, pill and
  glowing dot) and a single bundled photographic background in
  `res/drawable-nodpi/`.

---

## Project structure

```
WorkoutTimer/
├── build.gradle                 # Root Gradle config
├── settings.gradle              # rootProject.name = "WorkoutTimer", :app
├── gradle.properties
├── LICENSE                      # MIT
├── README.md
└── app/
    ├── build.gradle             # Android module config (SDK 34, Compose-free)
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/flexhitt/app/   # 14 Kotlin source files
        └── res/
            ├── layout/          # Activities, list items, floating ball
            ├── values/          # Default strings (中文), colors, themes
            ├── values-en/       # English strings
            ├── values-ja/       # Japanese strings
            ├── xml/             # locales_config.xml, file_paths.xml
            ├── drawable/        # Vector icons and shape/layer drawables
            ├── drawable-nodpi/  # Full-bleed background artwork
            └── mipmap-*/        # Launcher icons
```

---

## Requirements

- **JDK 17**
- **Android SDK Platform 34** and Android SDK Build-Tools (any recent 34.x)
- **Gradle 8.4+** (or open the project in a recent Android Studio which
  provides the toolchain)
- A device or emulator running **Android 7.0 (API 24) or newer**

## Build & run

### Android Studio

1. Open the `WorkoutTimer/` directory in Android Studio.
2. Let Gradle sync and install any missing SDK components.
3. Select the `app` configuration and press **Run**, or use
   **Build → Build APK(s)**. The debug APK is written to
   `app/build/outputs/apk/debug/app-debug.apk`.

### Command line

From the `WorkoutTimer/` directory with JDK 17 and the Android SDK configured
(`local.properties` or `ANDROID_HOME`):

```bash
gradle assembleDebug          # Debug APK
gradle testDebugUnitTest      # Unit tests (if present)
gradle installDebug           # Build and install on a connected device
```

On Windows PowerShell the equivalent is:

```powershell
$env:JAVA_HOME = "<path-to-jdk-17>"
& "<path-to-gradle-8.4>\bin\gradle.bat" -p "<path-to>\WorkoutTimer" assembleDebug --no-daemon
```

### Release signing

The project ships with the default debug signing config for direct sideload
distribution. To publish your own release build, create a keystore and add a
standard `signingConfigs.release` block in `app/build.gradle`; do not commit
keystore passwords.

---

## Permissions

| Permission | Why it is needed |
| --- | --- |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `FOREGROUND_SERVICE_SPECIAL_USE` | Keep the training timer and floating-ball services alive and show their persistent notifications. |
| `SYSTEM_ALERT_WINDOW` | Draw the two floating balls over other apps (granted through the system overlay-settings screen). |
| `POST_NOTIFICATIONS` | Show foreground-service notifications on Android 13+. |
| `VIBRATE` | Vibrate on the countdown target alarm. |
| `WAKE_LOCK`, `SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM` | Keep the countdown reliable around the target time on locked devices. |
| `REQUEST_INSTALL_PACKAGES` | Hand a downloaded update APK to the system installer. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Only used by the optional **Check for updates** feature to fetch a version manifest. |

No personal data is collected or uploaded. Plans, history and settings stay on
the device.

---

## Localization

All user-facing copy lives in `res/values*/strings.xml`; layouts and Kotlin
code only reference string resources. The in-app language switcher writes the
selected tag (`zh`, `en`, `ja`) to `Store` and applies it with
`AppCompatDelegate.setApplicationLocales(...)`. The TTS helper reads the same
preference and selects `Locale.SIMPLIFIED_CHINESE`, `Locale.US` or
`Locale.JAPANESE`.

To add another language, create `res/values-<tag>/strings.xml` with the same
key set and add the `<locale>` entry to `res/xml/locales_config.xml`.

---

## Updates and self-hosting

**Settings → Check for updates** fetches a JSON manifest from
`UpdateChecker.MANIFEST_URL`. The manifest schema is:

```json
{
  "versionCode": 6,
  "versionName": "1.5",
  "apkUrl": "https://<your-host>/FlexHITT-1.5.apk",
  "downloadPage": "https://<your-host>/download.html",
  "sizeBytes": 7517429,
  "sha256": "<apk-sha-256-hex>",
  "notes": "Release notes shown in the update dialog.",
  "publishedAt": "2026-12-24"
}
```

If you fork FlexHITT, change `MANIFEST_URL` in `UpdateChecker.kt` to your own
host and publish the APK plus this manifest at that location. The update
dialog downloads and verifies the APK itself, and offers to open
`downloadPage` (or `apkUrl` when no page is set) as a fallback.

---

## Contributing

Contributions are welcome. Please:

1. Fork the repository and create a feature branch.
2. Keep all user-facing text in string resources and provide translations for
   `zh`, `en` and `ja` where possible (all three files must keep identical
   key sets).
3. Write English code comments with `@author` tags for new modules.
4. Make sure `gradle assembleDebug` succeeds before opening a pull request.

---

## License

Released under the **MIT License**. Copyright © 2026 **Nancy Deng**. See
[LICENSE](./LICENSE) for the full text.
