# FlexHIIT — Workout & HIIT Timer for Android

A modern, dark-themed native Android interval timer for HIIT, circuit training
and daily workout plans. FlexHIIT combines a multi-set training timer with
synchronized voice coaching, two independent floating balls (a workout
controller and a target-time countdown), plan management with drag sorting and
swipe-to-delete, a training-history view, and full **Chinese / English /
Japanese** localization for both the UI and the text-to-speech coaching.

- **Author:** Nancy Deng
- **License:** MIT (see [LICENSE](./LICENSE))
- **Language:** Kotlin, Android SDK 34, min SDK 24 (Android 7.0)
- **Package:** `com.flexhiit.app`
- **Download:** [GitHub Releases](https://github.com/domige/flexhiit/releases/latest) (`FlexHIIT-<version>.apk`)

## Install & in-app updates

Download the latest signed APK from [GitHub Releases](https://github.com/domige/flexhiit/releases/latest)
and sideload it. From then on the app keeps itself up to date: on launch (and
under **Settings → Check for updates**) it reads the version manifest at
`update/flexhiit-version.json` in this repository, shows the release notes when
a newer `versionCode` exists, downloads the APK from the matching GitHub
Release, verifies its SHA-256 and hands it to the system installer.

---

## Screenshots

<p align="center">
  <img src="docs/screenshots/01-home.jpg" alt="Home screen with a workout plan card" width="208" />
  <img src="docs/screenshots/02-plan-editor.jpg" alt="Plan editor with draggable set rows" width="208" />
  <img src="docs/screenshots/03-settings.jpg" alt="Settings screen" width="208" />
</p>
<p align="center">
  <img src="docs/screenshots/06-home-ja.jpg" alt="Home screen in Japanese" width="208" />
  <img src="docs/screenshots/04-shortcuts.jpg" alt="Long-press launcher shortcuts" width="190" />
  <img src="docs/screenshots/05-floating-balls.jpg" alt="Workout and countdown floating balls over another app" width="250" />
</p>

1. **Home (English)** — plan cards with start/edit actions, drag sorting and swipe gestures; the start button stays on one line in every language.
2. **Plan editor** — per-set work/rest pickers, bulk apply and the daily start time.
3. **Settings** — language, prep reminder, countdown target and update check.
4. **Home (Japanese)** — same card with the full `トレーニング開始` / `プランを編集` labels on one line.
5. **Launcher shortcuts** — up to four dynamic shortcuts (two balls + top plans).
6. **Floating balls** — the workout ball during a rest phase (`休息 3/5 · 03:32`; while a set is running it shows `第 1/5 组` with the remaining seconds) and the target-time countdown ball (`距19:00 · 08:26:29`) floating over the launcher.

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

- Up to four dynamic launcher shortcuts: **Workout floating ball**,
  **Countdown floating ball**, and **Start Top-1 / Top-2 plan** (the first
  two plans in the user's drag-sort order; plan shortcuts only appear once
  plans exist).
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

- UI and voice coaching support **中文 (Chinese)**, **English** and
  **日本語 (Japanese)**.
- On a fresh install the app **follows the system language**: an English or
  Japanese system gets that language, and every other system locale falls
  back to Simplified Chinese.
- A fixed language can be chosen at runtime from **Settings → Language**
  (including **Follow system** to revert). The activity is recreated through
  `AppCompatDelegate` per-app locales, the choice is remembered for later
  launches, and the TTS engine resolves the same effective locale dynamically.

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
FlexHIIT/
├── build.gradle                 # Root Gradle config
├── settings.gradle              # rootProject.name = "FlexHIIT", :app
├── gradle.properties
├── LICENSE                      # MIT
├── README.md
└── app/
    ├── build.gradle             # Android module config (SDK 34, Compose-free)
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/flexhiit/app/   # 14 Kotlin source files
        └── res/
            ├── layout/          # Activities, list items, floating ball
            ├── values/          # Default strings (Simplified Chinese fallback), colors, themes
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

1. Open the `FlexHIIT/` directory in Android Studio.
2. Let Gradle sync and install any missing SDK components.
3. Select the `app` configuration and press **Run**, or use
   **Build → Build APK(s)**. The debug APK is written to
   `app/build/outputs/apk/debug/app-debug.apk`.

### Command line

From the `FlexHIIT/` directory with JDK 17 and the Android SDK configured
(`local.properties` or `ANDROID_HOME`):

```bash
gradle assembleDebug          # Debug APK
gradle testDebugUnitTest      # Unit tests (if present)
gradle installDebug           # Build and install on a connected device
```

On Windows PowerShell the equivalent is:

```powershell
$env:JAVA_HOME = "<path-to-jdk-17>"
& "<path-to-gradle-8.4>\bin\gradle.bat" -p "<path-to>\FlexHIIT" assembleDebug --no-daemon
```

### Release signing

Release builds are signed with the FlexHIIT release key through
`signingConfigs.release` in `app/build.gradle`. The key location and passwords
are read from `keystore.properties` at the project root (git-ignored):

```properties
storeFile=keystore/flexhiit-release.jks
storePassword=<password>
keyAlias=flexhiit
keyPassword=<password>
```

```bash
gradle assembleRelease   # signed APK -> app/build/outputs/apk/release/app-release.apk
```

Keep the keystore file and `keystore.properties` backed up and never commit
them: every future release must be signed with the same key, otherwise Android
refuses to install it over an existing copy. Without `keystore.properties`
(e.g. in a fresh clone) `gradle assembleRelease` still runs but produces an
unsigned APK; debug builds are unaffected.

---

## Permissions

| Permission | Why it is needed |
| --- | --- |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `FOREGROUND_SERVICE_SPECIAL_USE` | Run the timer (`mediaPlayback` FGS type) and the two floating-ball services (`specialUse` FGS type) and show their persistent notifications; the special-use permission is required on Android 14 (API 34+). |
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
code only reference string resources. The stored preference is a language tag
in `Store` — `""` (default, follow the system), `"zh"`, `"en"` or `"ja"`.
`resolveLanguageTag()` maps the active system locale to `"en"` / `"ja"` when
it matches and falls back to Simplified Chinese for every other language.
An explicit choice is applied with
`AppCompatDelegate.setApplicationLocales(...)`; selecting **Follow system**
installs an empty locale list. The TTS helper resolves the same effective tag
and selects `Locale.SIMPLIFIED_CHINESE`, `Locale.US` or `Locale.JAPANESE`.

To add another language, create `res/values-<tag>/strings.xml` with the same
key set and add the `<locale>` entry to `res/xml/locales_config.xml`.

---

## Updates and self-hosting

**Settings → Check for updates** (plus a silent check shortly after launch)
fetches a JSON manifest from `UpdateChecker.MANIFEST_URL`. In the official
repository it points to the manifest committed next to the source and served
raw by GitHub:

`https://raw.githubusercontent.com/domige/flexhiit/main/update/flexhiit-version.json`

The manifest schema is:

```json
{
  "versionCode": 8,
  "versionName": "1.7",
  "apkUrl": "https://github.com/domige/flexhiit/releases/download/v1.7/FlexHIIT-1.7.apk",
  "downloadPage": "https://github.com/domige/flexhiit/releases/latest",
  "sizeBytes": 7520111,
  "sha256": "<apk-sha-256-hex>",
  "notes": "Release notes shown in the update dialog.",
  "publishedAt": "2026-12-27"
}
```

Each GitHub Release carries `FlexHIIT-<version>.apk` as a release asset; the
manifest's `apkUrl` points at it and `downloadPage` points at the releases
page. To publish a new version:

1. Bump `versionCode` / `versionName` in `app/build.gradle`.
2. Run `gradle assembleRelease` (needs `keystore.properties`, see
   [Release signing](#release-signing)).
3. Create a GitHub Release tagged `v<versionName>`, titled `FlexHIIT v<versionName>`,
   and attach the APK renamed to `FlexHIIT-<versionName>.apk`.
4. Update `update/flexhiit-version.json` with the new `versionCode`,
   `versionName`, `apkUrl`, `sizeBytes`, `sha256`, `notes` and `publishedAt`,
   then push to `main`.

The app compares `versionCode` with the installed build, and the update dialog
downloads and verifies the APK itself; it offers to open `downloadPage` (or
`apkUrl` when no page is set) as a fallback.

If you fork FlexHIIT, change `MANIFEST_URL` in `UpdateChecker.kt` to your own
manifest (e.g. the raw file of your fork) and host the APK wherever you like —
a plain static host or your own GitHub Releases both work.

---

## Contributing

Contributions are welcome. Please:

1. Fork the repository and create a feature branch.
2. Keep all user-facing text in string resources and provide translations for
   `zh`, `en` and `ja` where possible (all three files must keep identical
   key sets, except strings marked `translatable="false"` such as the
   manifest-referenced foreground-service subtypes, which live only in the
   default `values/strings.xml`).
3. Write English code comments with `@author` tags for new modules.
4. Make sure `gradle assembleDebug` succeeds before opening a pull request.

---

## License

Released under the **MIT License**. Copyright © 2026 **Nancy Deng**. See
[LICENSE](./LICENSE) for the full text.
