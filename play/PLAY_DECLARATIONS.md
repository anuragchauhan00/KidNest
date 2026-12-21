# KidNest — Play Console declarations (draft)

Answers for the forms Google makes you fill in before a kids app can go live.

---

## 1. QUERY_ALL_PACKAGES permission declaration

Play Console → App content → "Permissions" / the permission-declaration form will detect
`QUERY_ALL_PACKAGES` and require a justification.

**Permitted use to select:** *"Device search / Launcher"* — i.e. the app is a **home-screen
launcher** whose core purpose requires seeing the other installed apps.

**Justification text to paste:**

```
KidNest is a home-screen launcher (it declares the HOME intent category and can be set as
the device's default Home app). Its core parental feature lets a parent choose which of the
device's installed apps appear as large tiles on the child's home screen, and launch them.
To show this chooser and the selected tiles, the app must enumerate the installed launchable
applications (their names and icons). The app only reads this information to display the
app chooser and the chosen tiles on-device. It does not collect, store off-device, or
transmit the list of installed apps — the app has no internet permission.
```

Because KidNest genuinely declares `<category android:name="android.intent.category.HOME" />`,
it qualifies for the launcher exception for this permission.

---

## 2. Data safety form

Play Console → App content → Data safety.

- **Does your app collect or share any of the required user data types?** → **No.**
- **Is all of the user data encrypted in transit?** → Not applicable (no data is transmitted;
  the app has no internet permission).
- **Do you provide a way for users to request that their data is deleted?** → Data is stored
  only on the device and is removed when the app is uninstalled or its storage is cleared.

Result: the Data safety section will show "No data collected" and "No data shared", which is
accurate.

---

## 3. Content rating (IARC questionnaire)

Play Console → App content → Content ratings. Answer honestly; for KidNest:

- Category: **Utility / Productivity / Communication** (or the app's actual category).
- Violence, sexual content, profanity, controlled substances, gambling, user interaction,
  shares location, digital purchases → **No** to all.
- Expected rating: **Everyone / All ages (PEGI 3 / ESRB Everyone)**.

---

## 4. Target audience & content ("Designed for Families")

Play Console → App content → Target audience and content.

- **Target age group:** include the youngest band (e.g. "5 & under" / "Ages 5 and under"),
  since this is a toddler app. (This puts the app under Google Play's **Families policy**.)
- Confirm the app is **designed for children** and complies with the Families policy.
- A privacy policy URL is **required** for apps targeting children — use the hosted
  `privacy-policy.html`.
- Ads: declare **"No, my app does not contain ads."** (KidNest shows none.)

### Families-policy checklist (KidNest already satisfies these)
- [x] No ads, no in-app purchases, no third-party ad SDKs.
- [x] No collection of personal or sensitive information from children.
- [x] No internet access, so no data leaves the device.
- [x] Privacy policy provided.
- [x] Content appropriate for all ages.

---

## 5. App access (for review)

KidNest has no login. In Play Console → App content → App access, select
**"All functionality is available without special access"** so reviewers can test it directly.

The grown-up area is behind a PIN. Give reviewers the default PIN in the review notes:

```
The grown-up settings are opened from the small ⚙️ button at the top-right of the home
screen (or by long-pressing the top-left corner for ~3 seconds), then entering the
default PIN: 0000. Five wrong guesses pause the gate for 60 seconds. The PIN is only a
child-safety gate; the app itself has no accounts or sign-in.
```

---

## 6. Release-track note (new personal developer accounts)

New personal Play developer accounts must run a **closed test with ~20 testers for 14 days**
before the app can be promoted to production. Plan for that: create an internal/closed test,
add testers (emails or a Google Group), and keep it running for two weeks.

---

## 7. Accessibility service (KidNest Guard)

KidNest includes an optional accessibility service ("KidNest Guard") that, only while the
parent's kid lock is on, watches which app is in the foreground and, for the notification
shade, Settings or any non-allowed app, brings the child back to the KidNest home screen.
This is the standard public-API mechanism a launcher/kiosk app uses on stock Android to
enforce a child mode without being a system app.

- It does **not** read, store or transmit window content (`canRetrieveWindowContent="false"`).
  It only reacts to `TYPE_WINDOW_STATE_CHANGED` events (which package is in front).
- It is **off by default** — the parent explicitly enables it in Settings → Accessibility
  from the PIN-protected grown-up menu, and the guard only acts while kid lock is on.
- Data-safety impact: none (no content retrieved; no data leaves the device).

In the Play review notes, mention the guard and the one-tap enable path so reviewers can
find and assess it:

```
The optional "KidNest Guard" accessibility service is enabled by the parent from the
PIN-protected grown-up menu (long-press top-left corner ~3 s, PIN 0000 by default,
menu item "Enable KidNest Guard"). While kid lock is on it only watches which app is in
the foreground and returns the child to the KidNest home screen. It never reads or stores
screen content.
```
