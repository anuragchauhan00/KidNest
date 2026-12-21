# KidNest

An ad-free, offline home-screen launcher for toddlers (Android).

Kid-Space-style parental features (modelled on OPPO ChildrenSpace, built on public AOSP APIs
only — no OEM dependencies):

- **Per-sitting time limit** with a "Time for a break!" screen and a 30-second countdown,
  after which the break screen stays (it never exits to the normal home screen). A sitting
  starts at first launch or after a 15+ minute screen-off; the parent can add 15 minutes or
  lift the limit from the break screen (PIN-gated).
- **Games with natural endings**: every built-in game (Trace, Feed, Stack, Sort, Match,
  Bubbles, Parade, Shapes, Count, Puzzle) finishes after a few rounds with an "All done!"
  screen; nothing scrolls or re-deals forever. Draw and Music stay open-ended.
- **Volume cap** (default 60%) for media in kid mode, set from the grown-up menu.
- **Per-sitting usage statistics** (resets when a new sitting starts), plus the existing
  daily usage report.
- **PIN hardening**: stored only as a salted PBKDF2 hash; the default 0000 must be replaced
  on the first grown-up visit; 5 wrong tries lock the grown-up gate for 60 seconds.
  "Forgot PIN?" asks a grown-up sum before it lowers the lock for the screen-lock check.
- **Quick Settings tile** to switch KidNest on from the notification shade.
- **Eye comfort**: warm colour overlay over the whole kid experience (PIN-gated toggle).
- **Low-light nudge**: the ambient light sensor shows a friendly "let's find some light"
  reminder when the room is dark.
- **KidNest Guard**: an accessibility service that blocks the notification shade, Settings
  and the Play Store while kid lock is on (parent enables it via the grown-up menu →
  Accessibility).
- Device-owner mode (optional one-time adb setup) additionally blocks app installs,
  network changes and the power menu.

## Open in Android Studio
**File → Open…** and select this folder (`~/Documents/KidNest`). Let it sync Gradle.
It targets Android 16 (API 36); Android Studio may offer to download that SDK if missing.

## Run / build
- Run on a device/emulator: the green ▶ Run button (app module).
- Release App Bundle for Play: **Build → Generate Signed Bundle / APK**, or
  `./gradlew :app:bundleRelease` → `app/build/outputs/bundle/release/app-release.aab`.
  Signing is already wired via `keystore.properties` + `kidnest-release.jks`.

## ⚠️ Back up `kidnest-release.jks` + `keystore.properties`
Lose them and you can never update the published app. Keep them private (gitignored).

## Publishing
See the `play/` folder: privacy policy (host the .html), store listing copy,
Play Console declarations, and the full release guide (`RELEASING.md`).
