# KidNest 2.0.0 — release notes

**versionCode 20 · versionName 2.0.0 · minSdk 31 (Android 12+)**

## Play Console "What's new" (≤500 chars)

```
KidNest 2.0 — the full kid-space experience:
• Per-sitting time limit + automatic "Time for a break!" countdown
• Per-sitting usage stats and a Quick Settings tile
• Eye-comfort overlay + low-light reminder
• KidNest Guard blocks Settings, Play Store and notifications
• Stronger PIN; a forgotten PIN can be reset via the tablet's screen lock
• App picker with search
• New offline games: Trace, Feed, Stack, Sort, Match, Parade
• Optional hard-kiosk mode (one-time tablet setup)
```

## Changelog (detailed)

### New in 2.0.0 (modelled on OPPO ChildrenSpace, public AOSP APIs only)

- **Per-sitting time limit** — "duration allowed each time": the parent sets 10–60 min
  per sitting; a sitting starts at first launch or after a 15+ minute screen-off.
- **"Time for a break!" screen** — at the limit, a 30-second live countdown appears and
  KidNest closes itself to the normal home (PIN-gated: add 15 min / lift limit / close now).
- **Per-sitting usage report** — per-app time for the current sitting; resets on a new
  sitting.
- **PIN hardening** — changeable 4+ digit PIN (grown-up menu), wrong-try counter, 5 fails
  → 60-second lockout with countdown; wrong guesses keep the dialog open with an inline
  "N tries left" hint; menu nags while the default `0000` is still in use.
- **Forgot PIN recovery** — "Forgot PIN?" on the gate asks the parent to confirm the
  tablet's own screen lock (system credential prompt: PIN/pattern/password/biometric),
  then sets a new KidNest PIN. Without a device screen lock there is nothing to verify
  against, so KidNest explains that and links to the screen-lock settings.
- **Visible ⚙️ button** — PIN-gated grown-up entry on the home screen (the hidden
  top-left long-press still works everywhere as the secondary path).
- **App picker with search** — "Choose apps" (and the + Add tile) lists every launchable
  app with a checkbox, a live search box that matches name or package, and a running
  "(N selected)" count.
- **Visible 🏠 Home button in every activity** — a big friendly button floats in the top
  corner of each built-in game/activity and returns straight to the KidNest grid, so a
  toddler never has to know the Back gesture to get out.
- **Six new offline motor-skill games** (all drawn in code, no assets, no network):
  - **Trace** — follow the pulsing dot along a circle, wave, zigzag or rainbow; the ink
    follows the finger, milestones buzz, and finishing sparkles, chimes and rolls the next
    shape. Pre-writing practice.
  - **Feed** — drag fruit into a bear's mouth: the bear opens up as fruit approaches,
    chomps with a two-note sound, and the fruit returns in a free slot. Drag-and-drop and
    hand-eye coordination.
  - **Stack** — tap to drop a sliding block onto the tower: a forgiving magnet snaps good
    drops into place, a big miss topples and you simply try again. Aim and timing.
  - **Sort** — drag each ball into the cup of its own colour; a wrong cup just bounces the
    ball home. Colour recognition + controlled drag; a full set sparkles and re-deals.
  - **Match** — flip the cards to find six animal pairs; matches glow and stay open, misses
    turn back after a beat, and a full set rains confetti before a fresh shuffle.
  - **Parade** — an endless vertical scroll of twenty characters (Pup, Kitty, Panda,
    Sparkle, Inky, Rex…); flick to glide, and each new friend met pops in with their own
    colour, name and note. Builds the swipe/flick motor skill, with a "friends met" counter
    to keep counts going.
- **Quick Settings tile** — "KidNest" tile in the notification shade switches kid mode on
  with one tap.
- **Eye comfort** — warm colour overlay across the whole kid experience (PIN-gated toggle).
- **Low-light nudge** — ambient light sensor shows a friendly "let's find some light"
  reminder when the room stays dark.
- **KidNest Guard (accessibility service) — now registered and one-tap enable** from the
  grown-up menu; blocks the shade, power menu, Settings and unallowed apps while kid lock
  is on.
- **Device-owner hard-kiosk mode** (one-time `adb shell dpm set-device-owner`):
  - status bar + keyguard disabled system-wide, lock task re-pinned on every resume
  - restrictions: no app installs, no factory reset, no add user, no airplane mode,
    no Wi-Fi/mobile/Bluetooth/tethering changes, no safe boot
  - the kid lock can no longer be toggled off through the menu while the device is
    owned — "turn off" now routes to the explicit "Release tablet control" flow
  - boot receiver re-enters KidNest after a reboot
- **Sticky default home helper** — one-time `cmd package set-home-activity` keeps the
  normal launcher unreachable after a kill/restart.

### Fixes

- Force-stop/restart and reboot now always land back in KidNest (sticky home + boot
  receiver).
- Notification shade / Quick Settings can no longer be opened while kid lock is on
  (guard + owner-level status bar disable), including the "no app in front" edge case.
- Settings and other non-allowed apps are blocked at the lock-task level in owner mode.
- Guard now dismisses SystemUI panels *and* brings KidNest back to the front.
- Enforcement failures are logged under the `KidNestLock` tag instead of failing
  silently.

### Notes for review (data safety / accessibility)

- No INTERNET permission; all data (usage stats, PIN, settings) stays on-device.
- Accessibility service ("KidNest Guard") is off by default, reads no window content
  (`canRetrieveWindowContent="false"`), reacts only to foreground-window changes, and
  acts only while kid lock is on. See `PLAY_DECLARATIONS.md` §7.
