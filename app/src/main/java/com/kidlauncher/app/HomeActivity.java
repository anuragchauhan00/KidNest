package com.kidlauncher.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * KidNest - a tiny, ad-free, offline home launcher built for a 2-year-old.
 *
 * Design goals:
 *  - One screen, a few huge friendly tiles. Nothing to buy, no network, no ads.
 *  - Back button never leaves the nest; it only returns to the home grid.
 *  - The grown-up exit is hidden: long-press the top-left corner, then a PIN.
 *  - Set as the device HOME app so the Home button always lands back here.
 *
 * Kid-Space-style features (modelled on OPPO ChildrenSpace, built on public AOSP APIs only):
 *  - Per-sitting time limit with a "Time for a break!" screen and a 30-second auto-exit
 *    countdown (a sitting starts at boot or after a 15+ minute screen-off).
 *  - Per-sitting usage statistics, reset when a new sitting starts.
 *  - PIN hardening: changeable 4+ digit PIN; 5 wrong tries locks the gate for 60 seconds;
 *    a forgotten PIN can be reset after confirming the tablet's own screen lock.
 *  - Quick Settings tile (KidsTile) to switch the kid mode on from the shade.
 *  - Eye comfort: a warm colour overlay; low-light nudge from the ambient light sensor.
 *  - KidNest Guard (KidGuardService): an accessibility service that blocks the shade,
 *    Settings and the Play Store while kid lock is on.
 */
public class HomeActivity extends Activity {

    private static final String PREFS = "kidnest";
    private static final String KEY_PIN = "pin";
    private static final String KEY_APPS = "apps";          // parent-chosen app packages
    private static final String KEY_CHILD_NAME = "child_name"; // name shown in the greeting
    private static final String KEY_LIMIT = "limit_min";       // daily screen-time limit (minutes; 0 = off)
    private static final String KEY_NAMES = "usage_names";  // every activity/app name ever used
    private static final String KEY_KIOSK = "kid_lock";      // kid lock on/off (device owner only)
    private static final String KEY_VIDEO_LIMIT = "video_limit_min"; // daily Videos allowance (0 = off)
    private static final String VIDEOS = "Videos";
    private static final Object GAME_TAG = new Object();      // marks a game screen (orientation held)            // usage-tracking name of the Videos tile
    private static final String DEFAULT_PIN = "0000";
    private static final String YT_KIDS_PKG = "com.google.android.apps.youtube.kids";
    private static final int REQ_CONFIRM_RESET_PIN = 41;

    // Colour pairs (deep, light) reused for parent-added app tiles.
    private static final String[][] APP_PALETTE = {
            {"#FF4D96FF", "#FF86BEFF"}, {"#FFEF5DA8", "#FFF99BC9"}, {"#FF43AA8B", "#FF8FD9C4"},
            {"#FFF4A259", "#FFF9C6A0"}, {"#FF5D8BF4", "#FF9DBDF9"}, {"#FFB5651D", "#FFD9A066"}};

    private FrameLayout root;
    private View homeView;
    private int lastOrientation;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Vibrator vibrator;

    // State for the hidden parent gate (long-press top-left corner).
    private Runnable gateRunnable;

    // Tiles kept so we can play the bouncy entrance animation each time we show home.
    private final ArrayList<View> tileCards = new ArrayList<>();

    // Usage tracking (private, on-device only): name of the activity/app in use + when it started.
    private String curItem;
    private long curStartMs;

    private View topGuard, bottomGuard;

    // ---------------------------------------------------------------- sitting
    // A "sitting" is one stretch of use: it starts at first launch, or when the screen has
    // been off for 15+ minutes (screenWatch records the screen-off timestamp). Kid Space
    // counts usage "this time" and resets on exit; for an always-home launcher, a long
    // screen-off is the equivalent boundary.

    private long sittingStart = 0;
    private View breakView;
    private TextView breakCountText;
    private int breakCountdown;
    private final Runnable breakTicker = new Runnable() {
        @Override public void run() {
            breakCountdown--;
            updateBreakLabel();
            // At zero the break screen simply stays (and the screen is allowed to sleep). It
            // never unlocks anything: a new sitting starts after 15+ minutes with the screen off.
            if (breakCountdown <= 0) { breakNap(); return; }
            handler.postDelayed(this, 1000);
        }
    };

    // Eye comfort + ambient light.
    private View eyeOverlay;
    private View darkReminder;
    private android.hardware.Sensor lightSensor;
    private long darkSince = 0;
    private long lastDarkReminder = 0;
    private final android.hardware.SensorEventListener lightListener =
            new android.hardware.SensorEventListener() {
        @Override public void onSensorChanged(android.hardware.SensorEvent e) {
            if (e.values == null || e.values.length < 1) return;
            long now = System.currentTimeMillis();
            if (e.values[0] < 20f) {                    // lux: fairly dark
                if (darkSince == 0) darkSince = now;
                if (now - darkSince >= 10_000 && now - lastDarkReminder >= 5 * 60_000) {
                    lastDarkReminder = now;
                    showDarkReminder();
                }
            } else {
                darkSince = 0;
            }
        }
        @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) { }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashHandler();
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        lastOrientation = getResources().getConfiguration().orientation;
        root = new FrameLayout(this);
        setContentView(root);
        addEdgeGuards();
        android.content.IntentFilter sf = new android.content.IntentFilter();
        sf.addAction(Intent.ACTION_SCREEN_OFF);
        sf.addAction(Intent.ACTION_SCREEN_ON);
        sf.addAction(VOLUME_CHANGED);   // the volume cap reacts to every change, even in other apps
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenWatch, sf, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenWatch, sf);
        if (Build.VERSION.SDK_INT >= 33) {
            // Android 16 (targetSdk 36) routes Back here instead of onBackPressed.
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
        }
        checkSitting();
        showHome();
    }

    // True between onStart and onStop. Game tickers idle while false, so nothing animates at
    // 60 fps behind a turned-off screen or while YouTube Kids is in front.
    private boolean uiVisible = true;

    @Override
    protected void onStart() {
        super.onStart();
        uiVisible = true;
    }

    @Override
    protected void onStop() {
        uiVisible = false;
        super.onStop();
    }

    /**
     * Screen on/off can only be heard by a receiver registered at runtime (a manifest receiver
     * never gets them). Screen-off time must not count as play, and 15+ minutes off starts a
     * fresh "sitting".
     */
    private final android.content.BroadcastReceiver screenWatch = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (VOLUME_CHANGED.equals(i.getAction())) { enforceVolumeCap(); return; }
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            long now = System.currentTimeMillis();
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                bankSession();                            // stop the clock while it's dark
                p.edit().putLong("last_screen_off", now).apply();
            } else if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) {
                curStartMs = SystemClock.elapsedRealtime();   // restart the clock from now
                long off = p.getLong("last_screen_off", 0);
                SharedPreferences.Editor ed = p.edit().remove("last_screen_off");  // used once
                if (off > 0 && now - off >= 15L * 60 * 1000) {
                    ed.putLong("sitting_start", now);   // a fresh sitting
                    sittingStart = now;
                }
                ed.apply();
            }
        }
    };

    /**
     * Rotating the device rebuilds the home grid with the best column count for the new shape
     * (2 across in portrait, 4-5 across in landscape, 3-5 on a tablet). The manifest keeps the
     * activity alive through rotation, so the grid has to be rebuilt by hand here.
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (root == null || newConfig.orientation == lastOrientation) return;
        lastOrientation = newConfig.orientation;
        goImmersive();
        // The home screen re-lays itself out from its own size change (see buildHome), so
        // nothing to rebuild here.
    }

    private void addEdgeGuards() {
        int guardHeight = (int) (40 * getResources().getDisplayMetrics().density);

        topGuard = new View(this) {
            @Override public boolean onTouchEvent(MotionEvent e) { return true; }
        };
        topGuard.setClickable(true);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, guardHeight, Gravity.TOP);
        root.addView(topGuard, topLp);

        bottomGuard = new View(this) {
            @Override public boolean onTouchEvent(MotionEvent e) { return true; }
        };
        bottomGuard.setClickable(true);
        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, guardHeight, Gravity.BOTTOM);
        root.addView(bottomGuard, bottomLp);

        updateEdgeGuards();
    }

    private void updateEdgeGuards() {
        boolean show = kidLockWanted();
        if (topGuard == null || bottomGuard == null || root == null) return;
        if (show) {
            // Re-add them whenever a screen swap has detached them from the root.
            int guardHeight = (int) (40 * getResources().getDisplayMetrics().density);
            if (topGuard.getParent() == null)
                root.addView(topGuard, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, guardHeight, Gravity.TOP));
            if (bottomGuard.getParent() == null)
                root.addView(bottomGuard, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, guardHeight, Gravity.BOTTOM));
        }
        topGuard.setVisibility(show ? View.VISIBLE : View.GONE);
        bottomGuard.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            topGuard.bringToFront();
            bottomGuard.bringToFront();
        }
    }

    // ---------------------------------------------------------------- immersive

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) goImmersive();
    }

    // Set true when we launch an external app so onResume knows to close that usage session.
    private boolean leftForApp;

    // Periodic check so the limit trips even mid-activity, not only on navigation.
    private final Runnable limitTicker = new Runnable() {
        @Override public void run() {
            View top = root != null ? root.getChildAt(0) : null;
            if (isOverSittingLimit()) {
                if (top != breakView) showBreak();
            } else if (isOverLimit()) {
                if (top != lockView) showLock();
            } else if (top != null && (top == lockView || top == breakView)) {
                showHome();
            }
            handler.postDelayed(this, 20000);
        }
    };

    // The first startLockTask() after launch can be silently ignored (the activity is not
    // fully foreground yet); then no further onResume comes to retry it. This bounded
    // retry re-requests the pin until it sticks (or the kid lock goes off).
    private int pinRetries;
    private final Runnable pinSelfHeal = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (pinRetries++ >= 8) return;
            if (kidLockWanted() && !isDeviceOwner() && !inLockTask()) {
                try { startLockTask(); } catch (Exception ignored) { }
                handler.postDelayed(this, 1500);
            }
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        boolean wasVideos = VIDEOS.equals(curItem);
        if (leftForApp) {
            leftForApp = false;
            endSession();
        } else if (curItem != null) {
            // onPause already banked the time; the gap while paused (screen off, a dialog,
            // a system screen) must not be counted as play.
            curStartMs = SystemClock.elapsedRealtime();
        }
        handler.removeCallbacks(awayCutoff);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("guard_paused_until").apply();
        handler.removeCallbacks(limitTicker);
        handler.postDelayed(limitTicker, 20000);
        checkSitting();
        View top = root != null ? root.getChildAt(0) : null;
        if (isOverSittingLimit()) {
            if (top != breakView) showBreak();
        } else if (isOverLimit()) {
            if (top != lockView) showLock();
        } else if (videosDonePending || (wasVideos && videosSleeping())) {
            showVideosDone();
        } else if (top != null && (top == lockView || top == breakView)) {
            showHome();   // a new day / a new sitting / extra time: lift the lock by itself
        }
        videosDonePending = false;
        goImmersive();
        // Device-owner mode is a hard kiosk: the kid lock re-applies every time the app
        // comes back to the front, no matter what the (PIN-gated) menu last set.
        applyKidLock(isDeviceOwner() || kidLockWanted());
        promptDefaultHomeIfNeeded();
        setupLightSensor();
        updateEyeOverlay();
        enforceVolumeCap();
    }

    private boolean isDefaultHome() {
        Intent homeIntent = new Intent(Intent.ACTION_MAIN);
        homeIntent.addCategory(Intent.CATEGORY_HOME);
        ResolveInfo ri = getPackageManager().resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
        return ri != null && ri.activityInfo != null && getPackageName().equals(ri.activityInfo.packageName);
    }

    private boolean homePromptShown = false;

    private void promptDefaultHomeIfNeeded() {
        if (isDefaultHome() || homePromptShown) return;
        homePromptShown = true;
        // Enable a fake alias to force the system to re-show the home picker
        PackageManager pm = getPackageManager();
        ComponentName fake = new ComponentName(this, getPackageName() + ".HomePicker");
        pm.setComponentEnabledSetting(fake, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            pm.setComponentEnabledSetting(fake, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        }, 500);
        Intent pick = new Intent(Intent.ACTION_MAIN);
        pick.addCategory(Intent.CATEGORY_HOME);
        pick.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(pick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        bankSession();   // save time used so far (survives screen-off / activity destruction)
        handler.removeCallbacks(limitTicker);
        handler.removeCallbacks(breakTicker);
        handler.removeCallbacks(pinSelfHeal);
        teardownLightSensor();
    }

    @Override
    protected void onDestroy() {
        stopMixer();
        try { unregisterReceiver(screenWatch); } catch (Exception ignored) { }
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }



    @SuppressWarnings("deprecation")
    private void goImmersive() {
        View d = getWindow().getDecorView();
        d.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    // ---------------------------------------------------------------- navigation

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra("videos_done")) {
            // Brought back by awayCutoff: onResume (next) shows the break / lock / hand-over.
            videosDonePending = intent.getBooleanExtra("videos_done", false);
            return;
        }
        if (root == null || intent == null || !intent.hasCategory(Intent.CATEGORY_HOME)) return;
        View top = root.getChildAt(0);
        if (top != lockView && top != breakView && top != homeView) showHome();
    }

    /** Back never exits the nest. From an activity it returns home; on home it does nothing. */
    @Override
    public void onBackPressed() {
        // Can't back out of the time-up lock or the break countdown.
        if (root.getChildAt(0) == lockView || root.getChildAt(0) == breakView) return;
        if (root.getChildAt(0) != homeView) {
            showHome();
        }
        // else: swallow. The toddler cannot leave.
    }

    private void setScreen(View v) {
        if (!(v instanceof FrameLayout && ((FrameLayout) v).getTag() == GAME_TAG)) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR);
        }
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        eyeOverlay = null;     // removeAllViews dropped it: let updateEyeOverlay re-add it
        updateEyeOverlay();
        updateEdgeGuards();   // guards are children of root — re-attach after the swap
        goImmersive();
    }

    // ---------------------------------------------------------------- home grid

    private void showHome() {
        endSession();              // returning home closes any built-in activity session
        if (isOverSittingLimit()) { showBreak(); return; }
        if (isOverLimit()) { showLock(); return; }
        homeView = buildHome();    // rebuild so parent-added apps appear immediately
        setScreen(homeView);
        animateTilesIn();
    }

    // Open a built-in mini-activity (stays inside this app) and start timing it.
    private void openBuiltin(String name, View v) {
        if (isOverSittingLimit()) { showBreak(); return; }
        if (isOverLimit()) { showLock(); return; }
        startSession(name);
        // Toddlers tilt the tablet constantly: hold the current orientation while a game is
        // open (a rotation would re-lay out and reset the game mid-play). Home rotates freely.
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);

        // Wrap the game so a big, friendly Home button floats over it. Toddlers don't know
        // the Back gesture, so this is the primary "I'm done" exit out of each activity.
        // Every finger that lands gets a bright ring: a visible "I felt that" for small kids,
        // and the stand-in for haptics on tablets with no vibration motor (Draw is skipped,
        // its own ink is the feedback there).
        final TouchRipples ripples = v instanceof PaintView ? null : new TouchRipples(this);
        FrameLayout wrap = new FrameLayout(this) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent e) {
                int a = e.getActionMasked();
                if (ripples != null && (a == MotionEvent.ACTION_DOWN
                        || a == MotionEvent.ACTION_POINTER_DOWN)) {
                    int i = e.getActionIndex();
                    ripples.add(e.getX(i), e.getY(i));
                }
                return super.dispatchTouchEvent(e);
            }
        };
        wrap.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (ripples != null) {
            wrap.addView(ripples, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        TextView homeBtn = new TextView(this);
        homeBtn.setText("🏠");
        homeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        homeBtn.setGravity(Gravity.CENTER);
        GradientDrawable hbBg = new GradientDrawable();
        hbBg.setColor(Color.parseColor("#F2FFFFFF")); // solid-ish so it reads on any game
        hbBg.setCornerRadius(dp(48));
        homeBtn.setBackground(hbBg);
        homeBtn.setElevation(dp(6));
        homeBtn.setContentDescription("Go to home");
        homeBtn.setOnClickListener(b -> {
            buzz(15);
            playBlip(880, 80, 0.3);
            showHome();
        });
        // Sits in the empty top-left slot, level with the in-game tool strips (Draw / Music
        // start their content at HOME_INSET_X so the button never covers a real control).
        FrameLayout.LayoutParams hbLp = new FrameLayout.LayoutParams(dp(70), dp(70),
                Gravity.TOP | Gravity.START);
        hbLp.setMargins(dp(14), dp(44), 0, 0); // 44dp top: below the kid-lock edge guard band
        wrap.addView(homeBtn, hbLp);
        wrap.setTag(GAME_TAG);
        gameWrap = wrap;
        roundsLeft = roundsFor(name);
        setScreen(wrap);
    }

    // ---------------------------------------------------------------- natural endings
    // Every built-in game ends by itself after a few rounds with an "All done!" screen, so
    // there is always a natural stopping point (no endless re-deals). Draw and Music are
    // open-ended creative tools and stay that way; the sitting limit still applies to them.

    private int roundsLeft = -1;   // rounds still to play in the open game; -1 = open-ended
    private View gameWrap;         // the game screen those rounds belong to

    private static int roundsFor(String name) {
        switch (name) {
            case "Trace":   return 5;    // shapes traced
            case "Feed":    return 12;   // fruits eaten
            case "Stack":   return 3;    // towers built
            case "Sort":    return 4;    // full sets sorted
            case "Match":   return 4;    // boards cleared (2, 3, 4, 5 pairs)
            case "Bubbles": return 40;   // bubbles popped
            case "Parade":  return 20;   // every friend met once
            case "Shapes":  return 6;
            case "Count":   return 5;
            case "Puzzle":  return 4;
            default:        return -1;   // Draw, Music: free play
        }
    }

    /** A game reports one finished round; after the last, "All done!" takes over. */
    private void roundDone() {
        if (roundsLeft <= 0) return;
        if (--roundsLeft > 0) return;
        final View wrapNow = gameWrap;
        // Let the round's own celebration play out first.
        handler.postDelayed(() -> {
            if (root != null && wrapNow != null && root.getChildAt(0) == wrapNow) showAllDone();
        }, 1800);
    }

    private View allDoneView;
    private final Runnable allDoneHome = () -> {
        if (root != null && allDoneView != null && root.getChildAt(0) == allDoneView) showHome();
    };

    /** Big, calm finish screen: a star, "All done!", and one huge Home button. */
    private void showAllDone() {
        endSession();
        roundsLeft = -1;
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFFFFF3C4, 0xFFFFD6A5}));
        wrap.setClickable(true);   // taps on the background do nothing

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        TextView star = new TextView(this);
        star.setText("⭐");
        star.setTextSize(TypedValue.COMPLEX_UNIT_SP, 110);
        star.setGravity(Gravity.CENTER);
        col.addView(star);

        TextView t1 = new TextView(this);
        t1.setText("All done!");
        t1.setTextColor(0xFF3A2E5C);
        t1.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        t1.setGravity(Gravity.CENTER);
        col.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText("Great playing! 👏");
        t2.setTextColor(0xCC3A2E5C);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t2.setGravity(Gravity.CENTER);
        t2.setPadding(0, dp(8), 0, 0);
        col.addView(t2);

        TextView home = new TextView(this);
        home.setText("🏠");
        home.setTextSize(TypedValue.COMPLEX_UNIT_SP, 48);
        home.setGravity(Gravity.CENTER);
        GradientDrawable hb = new GradientDrawable();
        hb.setShape(GradientDrawable.OVAL);
        hb.setColor(0xF2FFFFFF);
        home.setBackground(hb);
        home.setElevation(dp(6));
        home.setContentDescription("Go to home");
        home.setOnClickListener(v -> { buzz(15); playBlip(880, 80, 0.3); showHome(); });
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(120), dp(120));
        hlp.topMargin = dp(28);
        col.addView(home, hlp);

        wrap.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        star.setScaleX(0f);
        star.setScaleY(0f);
        star.animate().scaleX(1f).scaleY(1f).setDuration(500)
                .setInterpolator(new OvershootInterpolator(2.5f)).start();
        allDoneView = wrap;
        setScreen(wrap);
        playFanfare();
        buzz(30);
        // Nobody tapped Home? Go back to the grid by itself after a short while.
        handler.removeCallbacks(allDoneHome);
        handler.postDelayed(allDoneHome, 12_000);
    }

    // Launch an external app; onResume will close the timing when the child comes back.
    private void openApp(String name, String pkg) {
        if (isOverSittingLimit()) { showBreak(); return; }
        if (isOverLimit()) { showLock(); return; }
        startSession(name);
        leftForApp = true;
        launch(pkg);
        scheduleAwayCutoff();
    }

    // ---------------------------------------------------------------- home layout
    //
    // The home screen is laid out from the REAL size of its own container (not DisplayMetrics,
    // which goes stale across rotation / density changes and used to leave the grid squeezed
    // to the left). A layout listener rebuilds the content whenever that size changes, so a
    // rotation re-flows by itself.
    //
    //   ┌──────────────────────────────────────┐
    //   │ ☀            Hi Name! 👋           ⚙ │   header (sun peeks from the corner)
    //   │                                      │
    //   │     ▢   ▢   ▢        big, chunky     │   games: as large as fits, no scrolling,
    //   │     ▢   ▢   ▢        toy buttons     │   rows centred and balanced (3·3·2·2,
    //   │       ▢   ▢                          │   5·5 in landscape)
    //   │       ▢   ▢                          │
    //   │  ~~~~~~~~~~~~ green hill ~~~~~~~~~~~ │
    //   │   (◯) (◯) (◯) (◯) (+)                │   dock: grown-up-added apps as round icons
    //   └──────────────────────────────────────┘

    // Largest game tile, so 2-3 games on a phone never turn into dinner plates.
    private static final int MAX_TILE_DP = 230;

    // Gentle "tap me" wiggle on a random game tile every few seconds while home is idle.
    private final Random wiggleRnd = new Random();
    private final Runnable homeWiggle = new Runnable() {
        @Override public void run() {
            if (root == null || homeView == null || root.getChildAt(0) != homeView) return;
            if (hasWindowFocus() && !tileCards.isEmpty()) {
                View c = tileCards.get(wiggleRnd.nextInt(tileCards.size()));
                if (c.isAttachedToWindow() && !c.isPressed()) {
                    c.animate().rotation(-5f).setDuration(90).withEndAction(() ->
                            c.animate().rotation(5f).setDuration(110).withEndAction(() ->
                                    c.animate().rotation(-3f).setDuration(100).withEndAction(() ->
                                            c.animate().rotation(0f).setDuration(120).start())
                                            .start()).start()).start();
                }
            }
            handler.postDelayed(this, 6000);
        }
    };

    private void startHomeWiggle() {
        handler.removeCallbacks(homeWiggle);
        handler.postDelayed(homeWiggle, 4000);
    }

    /** Built-in toddler activities: the big tiles. */
    private ArrayList<Tile> gameTiles() {
        ArrayList<Tile> tiles = new ArrayList<>();
        tiles.add(new Tile("🎨", "Draw", "#FF1FB5AB", "#FF6FE7DE",
                () -> openBuiltin("Draw", new PaintView(this))));
        tiles.add(new Tile(Build.VERSION.SDK_INT >= 33 ? "🫧" : "🔵", "Bubbles", "#FF9B5DE5", "#FFC79BF2",
                () -> openBuiltin("Bubbles", new BubbleView(this))));
        tiles.add(new Tile("✏️", "Trace", "#FF3D7EDB", "#FF8DB8FF",
                () -> openBuiltin("Trace", new TraceView(this))));
        tiles.add(new Tile("🐻", "Feed", "#FFE07B39", "#FFF7B98C",
                () -> openBuiltin("Feed", new FeedView(this))));
        tiles.add(new Tile("🧱", "Stack", "#FFE5484D", "#FFFF9A9D",
                () -> openBuiltin("Stack", new StackView(this))));
        tiles.add(new Tile("🧺", "Sort", "#FF5C6BC0", "#FF9FA8DA",
                () -> openBuiltin("Sort", new SortView(this))));
        tiles.add(new Tile("🐾", "Match", "#FFEC407A", "#FFFF8AA3",
                () -> openBuiltin("Match", new MatchView(this))));
        tiles.add(new Tile("🔷", "Shapes", "#FF00A6A6", "#FF6EDCD9",
                () -> openBuiltin("Shapes", new ShapesView(this))));
        tiles.add(new Tile("🍎", "Count", "#FFE85D75", "#FFFF9EAE",
                () -> openBuiltin("Count", new CountView(this))));
        tiles.add(new Tile("🧩", "Puzzle", "#FF2E9E5B", "#FF86D9A7",
                () -> openBuiltin("Puzzle", new PuzzleView(this))));
        tiles.add(new Tile("🎠", "Parade", "#FF7C4DFF", "#FFC1A8FF",
                () -> openBuiltin("Parade", new ParadeView(this))));
        tiles.add(new Tile("🎵", "Music", "#FFF59A23", "#FFFFD089",
                () -> openBuiltin("Music", new MusicView(this))));
        // Videos goes LAST: the games get the first, most tempting spots. Once today's video
        // allowance is used up it shows as a sleeping TV that leads back to play.
        if (videosOn() && isInstalled(YT_KIDS_PKG)) {   // opt-in: only once a grown-up turns it on
            if (videosSleeping()) {
                tiles.add(new Tile("😴", VIDEOS, "#FF8E9AAF", "#FFC3CBD9", this::showVideosDone));
            } else {
                tiles.add(new Tile("📺", VIDEOS, "#FFFF6B6B", "#FFFFA3A3", this::openVideos));
            }
        }
        return tiles;
    }

    /** Apps the grown-up added (real icon + name), alphabetical: they live in the hill dock. */
    private ArrayList<Tile> appTiles() {
        ArrayList<Tile> tiles = new ArrayList<>();
        PackageManager pm = getPackageManager();
        int palette = 0;
        for (String pkg : savedApps()) {
            if (pkg.equals(YT_KIDS_PKG) || !isInstalled(pkg)) continue; // YT Kids is the Videos tile
            try {
                final String label = pm.getApplicationLabel(
                        pm.getApplicationInfo(pkg, 0)).toString();
                Drawable icon = pm.getApplicationIcon(pkg);
                String[] pair = APP_PALETTE[palette++ % APP_PALETTE.length];
                tiles.add(new Tile(icon, label, pair[0], pair[1], pkg,
                        () -> openApp(label, pkg)));
            } catch (Exception ignored) {
            }
        }
        Collections.sort(tiles, (a, b) -> a.label.compareToIgnoreCase(b.label));
        return tiles;
    }

    private View buildHome() {
        FrameLayout wrap = new FrameLayout(this);
        tileCards.clear();

        // Playful sky background drawn entirely in code (sun, clouds, sparkles, hill).
        final SkyView sky = new SkyView(this);
        wrap.addView(sky, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final FrameLayout content = new FrameLayout(this);
        wrap.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final ArrayList<Tile> games = gameTiles();
        final ArrayList<Tile> apps = appTiles();
        final int[] built = {0, 0};
        content.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            final int w = r - l, h = b - t;
            if (w <= 0 || h <= 0 || (w == built[0] && h == built[1])) return;
            boolean first = built[0] == 0;
            built[0] = w;
            built[1] = h;
            // Never add views inside a layout pass: post so the new children get their own.
            content.post(() -> {
                if (built[0] != w || built[1] != h) return;   // a newer size is on its way
                layoutHome(content, sky, games, apps, w, h);
                if (first) animateTilesIn();
            });
        });

        // Hidden grown-up gate: a small transparent hotspot in the top-left corner.
        View hotspot = new View(this);
        hotspot.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                gateRunnable = this::askPin;
                handler.postDelayed(gateRunnable, 2500);
            } else if (e.getAction() == MotionEvent.ACTION_UP
                    || e.getAction() == MotionEvent.ACTION_CANCEL) {
                if (gateRunnable != null) handler.removeCallbacks(gateRunnable);
            }
            return true;
        });
        wrap.addView(hotspot, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.TOP | Gravity.LEFT));
        startHomeWiggle();
        return wrap;
    }

    /** Lay the home out for a container of exactly w×h pixels. */
    private void layoutHome(FrameLayout content, SkyView sky, ArrayList<Tile> games,
                            ArrayList<Tile> apps, int w, int h) {
        content.removeAllViews();
        tileCards.clear();
        boolean land = w > h;
        boolean guards = kidLockWanted();
        // Kid lock puts 40dp touch-eating bands on the top and bottom edges: keep every
        // control clear of them, or taps there silently do nothing.
        int topEdge = guards ? dp(44) : dp(18);
        int bottomEdge = guards ? dp(42) : dp(12);
        int side = Math.max(dp(18), Math.round(w * 0.035f));

        // ---- header: centred greeting, gear in the corner, sun peeking from the other corner
        int headerH = land ? dp(58) : dp(92);
        FrameLayout header = new FrameLayout(this);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setGravity(Gravity.CENTER);
        String who = childName();
        TextView hi = new TextView(this);
        hi.setText(who == null ? "Hi there! 👋" : "Hi " + who + "! 👋");
        hi.setTextColor(Color.parseColor("#FF2B2150"));
        hi.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
        hi.setTextSize(TypedValue.COMPLEX_UNIT_SP, land ? 28 : 36);
        hi.setLetterSpacing(-0.01f);
        hi.setIncludeFontPadding(false);
        hi.setMaxLines(1);
        hi.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hi.setGravity(Gravity.CENTER);
        titles.addView(hi);
        if (!land) {
            TextView sub = new TextView(this);
            sub.setText("What shall we play?");
            sub.setTextColor(Color.parseColor("#FF5E5680"));
            sub.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(6), 0, 0);
            titles.addView(sub);
        }
        int gearSize = dp(48);
        FrameLayout.LayoutParams titlesLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        // Leave room for the sun (left) and the gear (right) so a long name never runs under them.
        titlesLp.leftMargin = dp(96);
        titlesLp.rightMargin = gearSize + dp(16);
        header.addView(titles, titlesLp);

        // Grown-up gear: small and quiet, PIN-gated. A toddler tapping it only gets a PIN pad.
        TextView gear = new TextView(this);
        gear.setText("⚙️");
        gear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        gear.setGravity(Gravity.CENTER);
        GradientDrawable gearBg = new GradientDrawable();
        gearBg.setShape(GradientDrawable.OVAL);
        gearBg.setColor(Color.parseColor("#B3FFFFFF"));
        gear.setBackground(gearBg);
        gear.setElevation(dp(3));
        gear.setContentDescription("Grown-up settings");
        gear.setOnClickListener(v -> askPin(this::parentMenu));
        header.addView(gear, new FrameLayout.LayoutParams(gearSize, gearSize,
                Gravity.END | Gravity.CENTER_VERTICAL));

        FrameLayout.LayoutParams headerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, headerH, Gravity.TOP);
        headerLp.topMargin = topEdge;
        headerLp.leftMargin = side;
        headerLp.rightMargin = side;
        content.addView(header, headerLp);

        // ---- dock: grown-up-added apps as round icons sitting on the hill, "+" at the end
        int icon = land ? dp(60) : dp(70);
        int dockH = icon + dp(30);            // bubble + one line of label
        int dockTop = h - bottomEdge - dockH;
        HorizontalScrollView dockScroll = new HorizontalScrollView(this);
        dockScroll.setHorizontalScrollBarEnabled(false);
        dockScroll.setFillViewport(true);
        dockScroll.setClipToPadding(false);
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER);
        for (Tile t : apps) dock.addView(buildDockIcon(t, icon), dockItemLp(icon));
        dock.addView(buildDockAdd(icon), dockItemLp(icon));
        dockScroll.addView(dock, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dockH, Gravity.TOP);
        dockLp.topMargin = dockTop;
        content.addView(dockScroll, dockLp);

        // ---- the scene: hill crest just above the dock, sun peeking from the top-left
        sky.setScene(dockTop - dp(land ? 18 : 26), dp(land ? 26 : 34),
                dp(land ? 40 : 46), topEdge + headerH / 2f - dp(land ? 8 : 14));

        // ---- games: the biggest tiles that fit between header and hill, no scrolling
        int areaTop = topEdge + headerH + dp(land ? 6 : 14);
        int areaBottom = dockTop - dp(land ? 22 : 68);   // clear of the hill crest
        int areaW = w - 2 * side;
        int areaH = Math.max(dp(80), areaBottom - areaTop);
        int n = games.size();
        int bestRows = 1;
        int bestPitch = 0;
        int bestWaste = Integer.MAX_VALUE;
        for (int rows = 1; rows <= n; rows++) {
            int cols = (n + rows - 1) / rows;
            int pitch = Math.min(areaW / cols, areaH / rows);
            int waste = cols * rows - n;
            if (pitch > bestPitch || (pitch == bestPitch && waste < bestWaste)) {
                bestRows = rows;
                bestPitch = pitch;
                bestWaste = waste;
            }
        }
        int tile = Math.min(Math.round(bestPitch * 0.86f), dp(MAX_TILE_DP));
        tile = Math.max(tile, dp(72));
        int gap = Math.max(dp(8), Math.min(bestPitch - tile, dp(28)));

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.CENTER);
        // Balanced rows (10 games in 4 rows → 3,3,2,2), each centred: no lonely last tile.
        int base = n / bestRows, extra = n % bestRows, idx = 0;
        for (int r = 0; r < bestRows; r++) {
            int inRow = base + (r < extra ? 1 : 0);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            row.setClipChildren(false);
            for (int c = 0; c < inRow; c++) {
                View card = buildTileCard(games.get(idx++), tile);
                tileCards.add(card);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tile, tile);
                lp.setMargins(gap / 2, gap / 2, gap / 2, gap / 2);
                row.addView(card, lp);
            }
            grid.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        grid.setClipChildren(false);
        // Tiny screens only: if even the smallest tiles overflow, the games scroll.
        ScrollView gameScroll = new ScrollView(this);
        gameScroll.setFillViewport(true);
        gameScroll.setVerticalScrollBarEnabled(false);
        gameScroll.setClipChildren(false);
        gameScroll.setClipToPadding(false);
        gameScroll.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams areaLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, areaH, Gravity.TOP);
        areaLp.topMargin = areaTop;
        areaLp.leftMargin = side;
        areaLp.rightMargin = side;
        content.addView(gameScroll, areaLp);
        content.setClipChildren(false);
    }

    private LinearLayout.LayoutParams dockItemLp(int icon) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                icon + dp(24), ViewGroup.LayoutParams.MATCH_PARENT);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    /** Squishy press feedback shared by tiles and dock icons (returns false: click still fires). */
    private final View.OnTouchListener squish = (v, e) -> {
        if (e.getAction() == MotionEvent.ACTION_DOWN) {
            v.animate().scaleX(0.9f).scaleY(0.9f).translationY(dp(3)).setDuration(80).start();
        } else if (e.getAction() == MotionEvent.ACTION_UP
                || e.getAction() == MotionEvent.ACTION_CANCEL) {
            v.animate().scaleX(1f).scaleY(1f).translationY(0).setDuration(160)
                    .setInterpolator(new OvershootInterpolator(2.5f)).start();
        }
        return false;
    };

    private static int shade(int color, float f) {
        return Color.argb(Color.alpha(color), Math.round(Color.red(color) * f),
                Math.round(Color.green(color) * f), Math.round(Color.blue(color) * f));
    }

    /**
     * A chunky toy button: a glossy two-tone face sitting on a darker "lip", with a huge emoji
     * in a white bubble. Toddlers can't read, so the picture does the work; the label is for
     * the grown-up (and for learning words).
     */
    private View buildTileCard(final Tile t, int tileSize) {
        int deep = Color.parseColor(t.color), light = Color.parseColor(t.colorLight);
        int radius = Math.round(tileSize * 0.26f);
        int lip = Math.max(dp(4), Math.round(tileSize * 0.045f));

        GradientDrawable base = new GradientDrawable();
        base.setColor(shade(deep, 0.78f));
        base.setCornerRadius(radius);
        GradientDrawable face = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{light, deep});
        face.setCornerRadius(radius);
        GradientDrawable gloss = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x40FFFFFF, 0x00FFFFFF});
        gloss.setCornerRadius(radius);
        android.graphics.drawable.LayerDrawable bg = new android.graphics.drawable.LayerDrawable(
                new Drawable[]{base, face, gloss});
        bg.setLayerInset(1, 0, 0, 0, lip);
        bg.setLayerInset(2, 0, 0, 0, tileSize / 2);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackground(bg);
        card.setPadding(0, 0, 0, lip);
        card.setElevation(dp(6));
        card.setClickable(true);
        card.setContentDescription(t.label);
        card.setOnClickListener(v -> {
            buzz(20);
            playBlip(740, 70, 0.22);
            t.action.run();
        });
        card.setOnTouchListener(squish);

        int bubble = Math.round(tileSize * 0.56f);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.parseColor("#F5FFFFFF"));
        TextView glyph = new TextView(this);
        glyph.setText(t.glyph);
        glyph.setTextSize(TypedValue.COMPLEX_UNIT_PX, bubble * 0.52f);
        glyph.setGravity(Gravity.CENTER);
        glyph.setIncludeFontPadding(false);
        glyph.setBackground(circle);
        card.addView(glyph, new LinearLayout.LayoutParams(bubble, bubble));

        TextView label = new TextView(this);
        label.setText(t.label);
        label.setTextColor(Color.WHITE);
        label.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, Math.max(dp(14), tileSize * 0.115f));
        label.setShadowLayer(dp(3), 0, dp(1), 0x66000000);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        label.setIncludeFontPadding(false);
        label.setPadding(dp(6), Math.round(tileSize * 0.07f), dp(6), 0);
        card.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    /** One grown-up-added app on the hill: real icon in a white bubble, name underneath. */
    private View buildDockIcon(final Tile t, int icon) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        item.setClickable(true);
        item.setContentDescription(t.label);
        item.setOnClickListener(v -> {
            buzz(20);
            playBlip(740, 70, 0.22);
            t.action.run();
        });
        // Long-press (grown-up, PIN-gated) removes the app from the home screen.
        item.setOnLongClickListener(v -> {
            askPin(() -> confirmRemove(t.pkg, t.label));
            return true;
        });
        item.setOnTouchListener(squish);

        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.WHITE);
        circle.setStroke(dp(3), Color.parseColor(t.colorLight));
        ImageView iv = new ImageView(this);
        iv.setImageDrawable(t.icon);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int ip = Math.round(icon * 0.17f);
        iv.setPadding(ip, ip, ip, ip);
        iv.setBackground(circle);
        iv.setElevation(dp(4));
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(icon, icon);
        ivLp.topMargin = dp(2);
        item.addView(iv, ivLp);

        TextView label = new TextView(this);
        label.setText(t.label);
        label.setTextColor(Color.parseColor("#FF1E4D2B"));
        label.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setPadding(0, dp(5), 0, 0);
        item.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return item;
    }

    /** Quiet dashed "+" at the end of the dock: PIN, then the app picker. */
    private View buildDockAdd(int icon) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        item.setClickable(true);
        item.setContentDescription("Add apps (grown-ups)");
        item.setOnClickListener(v -> askPin(this::pickApps));
        item.setOnTouchListener(squish);

        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x40FFFFFF);
        circle.setStroke(dp(3), 0xCCFFFFFF, dp(8), dp(6));
        TextView plus = new TextView(this);
        plus.setText("+");
        plus.setTextColor(Color.WHITE);
        plus.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        plus.setTextSize(TypedValue.COMPLEX_UNIT_PX, icon * 0.5f);
        plus.setGravity(Gravity.CENTER);
        plus.setIncludeFontPadding(false);
        plus.setBackground(circle);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(icon, icon);
        lp.topMargin = dp(2);
        item.addView(plus, lp);
        return item;
    }

    /** Bouncy staggered entrance so the tiles "pop" in each time home appears. */
    private void animateTilesIn() {
        for (int i = 0; i < tileCards.size(); i++) {
            final View c = tileCards.get(i);
            c.setScaleX(0f);
            c.setScaleY(0f);
            c.animate()
                    .scaleX(1f).scaleY(1f)
                    .setStartDelay(80L * i)
                    .setDuration(420)
                    .setInterpolator(new OvershootInterpolator(2.2f))
                    .start();
        }
    }

    // ---------------------------------------------------------------- parent gate

    private void askPin() {
        askPin(this::parentMenu);
    }

    /**
     * Ask for the grown-up PIN; run onOk only if it matches.
     * 5 wrong tries in a row lock the gate for 60 seconds (Kid Space also rate-limits
     * its password with a retry countdown).
     */
    private void askPin(final Runnable onOk) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        long lockedUntil = p.getLong("pin_locked_until", 0);
        long now = System.currentTimeMillis();
        if (now < lockedUntil) {
            long s = (lockedUntil - now) / 1000 + 1;
            new AlertDialog.Builder(this)
                    .setTitle("Grown-ups only")
                    .setMessage("Too many wrong tries.\nTry again in " + s + " seconds.")
                    .setPositiveButton("OK", null)
                    .show();
            goImmersive();
            return;
        }
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setHint("PIN");
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Grown-ups only")
                .setView(in)
                .setPositiveButton("OK", null)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Forgot PIN?", null)
                .create();
        dlg.setOnShowListener(d -> {
            // Validate in place: a wrong guess must NOT close the dialog (and must show why).
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (pinMatches(in.getText().toString())) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("pin_attempts", 0).apply();
                    dlg.dismiss();
                    // First grown-up visit: the default 0000 has to be replaced before anything
                    // else opens. Only someone who knew 0000 gets here, so a toddler mashing
                    // keys can never set a PIN the parent doesn't know.
                    if (pinIsDefault()) changePin(true, onOk);
                    else onOk.run();
                    return;
                }
                int att = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("pin_attempts", 0) + 1;
                if (att >= 5) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("pin_attempts", 0)
                            .putLong("pin_locked_until", System.currentTimeMillis() + 60_000)
                            .apply();
                    dlg.dismiss();
                    new AlertDialog.Builder(this)
                            .setTitle("Too many tries")
                            .setMessage("Wait 1 minute, then try again.")
                            .setPositiveButton("OK", null).show();
                } else {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("pin_attempts", att).apply();
                    in.setText("");
                    in.setError("Wrong PIN — " + (5 - att) + " tries left");
                }
            });
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                dlg.dismiss();
                forgotPin();
            });
            in.requestFocus();
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        });
        dlg.show();
        goImmersive();
    }

    /**
     * Recover from a forgotten PIN without weakening the gate: make the parent confirm the
     * tablet's own screen lock (PIN/pattern/password/biometric) through the system credential
     * prompt, then let them set a fresh KidNest PIN. A child cannot pass the system prompt.
     * If the tablet has no screen lock there is nothing to verify against, so we explain why.
     */
    private void forgotPin() {
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        Intent confirm = (km != null && km.isDeviceSecure())
                ? km.createConfirmDeviceCredentialIntent(
                        "Reset the grown-up PIN",
                        "Confirm the tablet's screen lock to reset the KidNest PIN")
                : null;
        if (confirm == null) {
            new AlertDialog.Builder(this)
                    .setTitle("Can't reset the PIN here")
                    .setMessage("This tablet has no screen lock, so there is no grown-up check "
                            + "KidNest can rely on.\n\nSet a PIN, pattern or password in the "
                            + "Android screen-lock settings. After that, “Forgot PIN?” can reset "
                            + "the KidNest PIN.")
                    // No shortcut into Settings here: this dialog is reachable without the PIN.
                    .setPositiveButton("OK", null)
                    .show();
            goImmersive();
            return;
        }
        // "Forgot PIN?" is reachable without the PIN, and the next step lowers the kid lock,
        // so a grown-up has to pass a sum a toddler can't before anything is lifted.
        grownUpCheck(() -> startPinResetCheck(confirm));
    }

    /**
     * Parental gate: type the answer to a random sum (answers 50-198). Wrong answers count
     * toward the same 5-try / 60-second lockout as the PIN, so mashing digits gets nowhere.
     */
    private void grownUpCheck(final Runnable onOk) {
        final java.util.Random r = new java.util.Random();
        final int a = 25 + r.nextInt(75), b = 25 + r.nextInt(75);
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setHint("Answer");
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Grown-ups only")
                .setMessage("To reset the PIN, type the answer:\n\n" + a + " + " + b + " = ?")
                .setView(in)
                .setPositiveButton("OK", null)
                .setNegativeButton("Cancel", null)
                .create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            dlg.dismiss();
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            if (String.valueOf(a + b).equals(in.getText().toString().trim())) {
                onOk.run();
                return;
            }
            int att = p.getInt("pin_attempts", 0) + 1;
            if (att >= 5) {
                p.edit().putInt("pin_attempts", 0)
                        .putLong("pin_locked_until", System.currentTimeMillis() + 60_000).apply();
            } else {
                p.edit().putInt("pin_attempts", att).apply();
            }
            Toast.makeText(this, "That's not it", Toast.LENGTH_SHORT).show();
            goImmersive();
        }));
        dlg.show();
        goImmersive();
    }

    private void startPinResetCheck(Intent confirm) {
        // The system credential screen cannot open on top of a pinned/lock-task app, and it is
        // a Settings window the Guard would bounce: allow Settings only, for 2 minutes. The
        // pin comes back in onResume either way.
        pauseGuard(2 * 60_000L, true);
        applyKidLock(false);
        try {
            startActivityForResult(confirm, REQ_CONFIRM_RESET_PIN);
        } catch (Exception e) {
            Log.w(LOG_TAG, "credential prompt", e);
            applyKidLock(kidLockWanted());
            Toast.makeText(this, "Couldn't open the screen lock", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CONFIRM_RESET_PIN) return;
        // Put the kid lock back exactly the way the parent had it.
        applyKidLock(kidLockWanted());
        if (resultCode == RESULT_OK) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt("pin_attempts", 0)
                    .putLong("pin_locked_until", 0)
                    .apply();
            changePin();
        } else {
            Toast.makeText(this, "PIN not reset", Toast.LENGTH_SHORT).show();
        }
    }

    private void parentMenu() {
        final boolean owner = isDeviceOwner();
        final ArrayList<String> labels = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();
        if (pinIsDefault()) {
            labels.add("⚠️  PIN is still the default (0000) — change it!");
            actions.add(this::changePin);
        }
        labels.add("📱  Choose apps");             actions.add(this::pickApps);
        labels.add("✏️  Set child's name");        actions.add(this::setChildName);
        labels.add("⏱️  Daily time limit");        actions.add(this::setTimeLimit);
        labels.add(videosOn() ? "📺  Videos (YouTube Kids): ON — turn off" : "📺  Videos (YouTube Kids): OFF — turn on");
        actions.add(this::toggleVideos);
        if (videosOn()) {
            int vl = videoLimitMin();
            labels.add("📺  Videos per day: " + (vl == 0 ? "no limit" : vl + " min"));
            actions.add(this::setVideoLimit);
        }
        labels.add("📊  What they did (today)");   actions.add(this::showUsage);
        labels.add("🕐  This sitting's limit");     actions.add(this::setSittingLimit);
        labels.add("📈  This sitting (usage)");     actions.add(this::showSittingUsage);
        labels.add("🔊  Max volume: " + maxVolumePct() + "%");
        actions.add(this::setMaxVolume);
        final String crash = getSharedPreferences(PREFS, MODE_PRIVATE).getString("last_crash", null);
        if (crash != null) {
            labels.add(0, "⚠️  KidNest restarted after a problem — details");
            actions.add(0, () -> showLastCrash(crash));
        }
        labels.add(eyeComfortOn() ? "🌙  Eye comfort: OFF" : "🌙  Eye comfort: ON");
        actions.add(this::toggleEyeComfort);
        if (owner) {
            labels.add("🔒  Kid lock: ON (release tablet control to turn off)");
            actions.add(this::toggleKidLock);
        } else {
            labels.add(kidLockWanted() ? "🔓  Turn kid lock OFF" : "🔒  Turn kid lock ON");
            actions.add(this::toggleKidLock);
        }
        labels.add("🔑  Change PIN");
        actions.add(this::changePin);
        if (!guardEnabled()) {
            labels.add("🛡  Enable KidNest Guard (blocks Settings/Play)");
            actions.add(this::openAccessibilitySettings);
        }
        labels.add("⚙️  Open Android Settings");
        actions.add(() -> openSystemScreen(Settings.ACTION_SETTINGS));
        labels.add("🚪  Exit to normal screen");
        actions.add(this::exitToNormalScreen);
        if (owner) {
            labels.add("🧹  Release tablet control (to uninstall)");
            actions.add(this::confirmReleaseOwner);
        }
        new AlertDialog.Builder(this)
                .setTitle("Grown-up menu")
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
        goImmersive();
    }

    /** Confirm, then remove one app from the home screen. */
    private void confirmRemove(final String pkg, String label) {
        new AlertDialog.Builder(this)
                .setTitle("Remove " + label + "?")
                .setMessage("This takes it off the home screen. You can add it back any time.")
                .setPositiveButton("Remove", (d, w) -> {
                    Set<String> apps = new HashSet<>(savedApps());
                    apps.remove(pkg);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putStringSet(KEY_APPS, apps).apply();
                    showHome();
                })
                .setNegativeButton("Cancel", null)
                .show();
        goImmersive();
    }

    /** Let the parent tick which installed apps appear as tiles on the home screen. */
    private void pickApps() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris = pm.queryIntentActivities(main, 0);

        // De-duplicate by package, drop ourselves, sort by visible label.
        final ArrayList<String[]> apps = new ArrayList<>(); // [label, pkg]
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : ris) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
            apps.add(new String[]{ri.loadLabel(pm).toString(), pkg});
        }
        Collections.sort(apps, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                return a[0].compareToIgnoreCase(b[0]);
            }
        });

        final Set<String> chosen = new HashSet<>(savedApps());
        final ArrayList<Integer> shown = new ArrayList<>(); // indices into apps, after the filter

        final EditText search = new EditText(this);
        search.setHint("Search apps");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);

        final ListView list = new ListView(this);
        final TextView empty = new TextView(this);
        empty.setText("No apps match that search.");
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(16), dp(28), dp(16), dp(28));
        empty.setVisibility(View.GONE);

        final BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int pos) { return apps.get(shown.get(pos)); }
            @Override public long getItemId(int pos) { return shown.get(pos); }
            @Override public View getView(int pos, View reuse, ViewGroup parent) {
                CheckBox cb = (reuse instanceof CheckBox)
                        ? (CheckBox) reuse : new CheckBox(HomeActivity.this);
                String[] app = apps.get(shown.get(pos));
                cb.setText(app[0]);
                cb.setChecked(chosen.contains(app[1]));
                cb.setTextSize(18f);
                cb.setFocusable(false);
                cb.setClickable(false);
                cb.setPadding(dp(16), dp(12), dp(16), dp(12));
                return cb;
            }
        };

        list.setAdapter(adapter);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(4), dp(12), 0);
        box.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(380)));
        box.addView(empty, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setView(box)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();

        final Runnable refilter = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.US);
            shown.clear();
            for (int i = 0; i < apps.size(); i++) {
                String label = apps.get(i)[0].toLowerCase(Locale.US);
                String pkg = apps.get(i)[1].toLowerCase(Locale.US);
                if (q.isEmpty() || label.contains(q) || pkg.contains(q)) shown.add(i);
            }
            boolean none = shown.isEmpty();
            list.setVisibility(none ? View.GONE : View.VISIBLE);
            empty.setVisibility(none ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        };

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                refilter.run();
                if (list.getVisibility() == View.VISIBLE) list.setSelection(0);
            }
        });

        list.setOnItemClickListener((parent, view, pos, id) -> {
            int idx = shown.get(pos);
            String pkg = apps.get(idx)[1];
            if (!chosen.remove(pkg)) chosen.add(pkg);
            adapter.notifyDataSetChanged();
            setPickerTitle(dlg, chosen.size());
        });

        dlg.setOnShowListener(d -> {
            // The list must not dismiss the dialog on Save: the parent may want to keep
            // browsing after a wrong tap, so wire Save by hand.
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                dlg.dismiss();
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putStringSet(KEY_APPS, new HashSet<>(chosen)).apply();
                applyKidLock(kidLockWanted()); // newly chosen apps must be allowed under kid lock
                showHome(); // rebuild with the new tiles
            });
            // Room for the keyboard without squeezing the list off-screen.
            dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            refilter.run();
        });
        setPickerTitle(dlg, chosen.size());
        dlg.show();
        goImmersive();
    }

    private void setPickerTitle(AlertDialog dlg, int selected) {
        dlg.setTitle(selected == 0
                ? "Add apps to the home screen"
                : "Add apps to the home screen (" + selected + " selected)");
    }

    /** Let the parent type the child's name shown in the greeting. */
    private void setChildName() {
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        in.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CHILD_NAME, ""));
        in.setHint("Name");
        new AlertDialog.Builder(this)
                .setTitle("Child's name")
                .setMessage("Shown in the greeting, e.g. “Hi Kabir!”. Leave blank for “Hi there!”")
                .setView(in)
                .setPositiveButton("Save", (d, w) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_CHILD_NAME, in.getText().toString().trim()).apply();
                    showHome();
                })
                .setNegativeButton("Cancel", null)
                .show();
        goImmersive();
    }

    // ---- videos allowance ----
    //
    // A separate, smaller daily allowance just for Videos (YouTube Kids). While the child is
    // watching, KidNest is in the background and can't see the screen, so a timer brings
    // KidNest back to the front when the allowance runs out (allowed because KidNest Guard,
    // an accessibility service, is bound by the system) and hands over to play with a
    // friendly "bye-bye videos" screen instead of a hard stop. The Videos tile then sleeps
    // until tomorrow; every game stays open.

    private boolean videosDonePending;
    private View videosDoneView;

    private int videoLimitMin() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_VIDEO_LIMIT, 0);
    }

    private int videoSecondsToday() {
        int t = secs(dayKey(0), VIDEOS);
        if (VIDEOS.equals(curItem)) t += (int) ((SystemClock.elapsedRealtime() - curStartMs) / 1000);
        return t;
    }

    private boolean videosSleeping() {
        int lim = videoLimitMin();
        return lim > 0 && videoSecondsToday() >= lim * 60;
    }

    /**
     * While an outside app (YouTube Kids or a dock app) is in front, KidNest is paused and
     * can't see anything, so this timer fires when the first limit (daily, sitting or videos)
     * runs out and brings KidNest back to the front; onResume then shows the right screen.
     */
    private final Runnable awayCutoff = new Runnable() {
        @Override public void run() {
            if (!leftForApp || curItem == null) return;        // they already came back
            boolean videosDue = VIDEOS.equals(curItem) && videosSleeping();
            if (!videosDue && !isOverLimit() && !isOverSittingLimit()) {
                scheduleAwayCutoff();                           // a limit was raised meanwhile
                return;
            }
            try {
                startActivity(new Intent(HomeActivity.this, HomeActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        .putExtra("videos_done", videosDue));
            } catch (Exception ignored) { }
        }
    };

    private void scheduleAwayCutoff() {
        long left = Long.MAX_VALUE;
        int daily = effectiveLimitMin();
        if (daily > 0) left = Math.min(left, daily * 60_000L - usedTodaySeconds() * 1000L);
        int sitting = kidLockWanted() ? effectiveSittingLimitMin() : 0;
        if (sitting > 0) left = Math.min(left, sitting * 60_000L - sittingUsedSeconds() * 1000L);
        int vids = VIDEOS.equals(curItem) ? videoLimitMin() : 0;
        if (vids > 0) left = Math.min(left, vids * 60_000L - videoSecondsToday() * 1000L);
        handler.removeCallbacks(awayCutoff);
        if (left == Long.MAX_VALUE) return;
        handler.postDelayed(awayCutoff, Math.max(1000L, left));
    }

    // ---- Videos are opt-in: no tile, and YouTube Kids is not allowed, until a grown-up turns
    // them on. KidGuardService reads the same "videos_on" flag.
    private static final String KEY_VIDEOS_ON = "videos_on";

    private boolean videosOn() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_VIDEOS_ON, false);
    }

    private void toggleVideos() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean on = !videosOn();
        SharedPreferences.Editor ed = p.edit().putBoolean(KEY_VIDEOS_ON, on);
        // Turning videos on starts with a small daily allowance unless one is already set.
        if (on && p.getInt(KEY_VIDEO_LIMIT, 0) == 0) ed.putInt(KEY_VIDEO_LIMIT, 15);
        ed.apply();
        if (on && !isInstalled(YT_KIDS_PKG)) {
            Toast.makeText(this, "Videos on, but YouTube Kids isn't installed", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, on ? "Videos on: " + videoLimitMin() + " min a day (change in this menu)"
                    : "Videos off", Toast.LENGTH_LONG).show();
        }
        applyKidLock(isDeviceOwner() || kidLockWanted());   // refresh the kiosk's allowed apps
        showHome();
    }

    private void openVideos() {
        if (videosSleeping()) { showVideosDone(); return; }
        openApp(VIDEOS, YT_KIDS_PKG);
    }

    private void setVideoLimit() {
        final int[] choices = {0, 10, 15, 20, 30, 45, 60};
        final String[] labels = {"No limit", "10 minutes", "15 minutes", "20 minutes",
                "30 minutes", "45 minutes", "1 hour"};
        int cur = videoLimitMin(), sel = 0;
        for (int i = 0; i < choices.length; i++) if (choices[i] == cur) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("Videos per day (used today: " + fmtMins(videoSecondsToday()) + ")")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt(KEY_VIDEO_LIMIT, choices[which]).apply();
                    d.dismiss();
                    showHome();
                })
                .setNegativeButton("Cancel", null)
                .show();
        goImmersive();
    }

    /** "Bye-bye videos! Let's play!" — a sleepy TV and three big games, one tap away. */
    private void showVideosDone() {
        endSession();
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(new SkyView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(20), dp(50), dp(20), dp(50));

        TextView tv = new TextView(this);
        tv.setText("📺😴");
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 84);
        tv.setGravity(Gravity.CENTER);
        col.addView(tv);
        tv.animate().rotation(-6f).setDuration(900).withEndAction(() ->
                tv.animate().rotation(6f).setDuration(900).start()).start();

        TextView title = new TextView(this);
        title.setText("Bye-bye videos! 👋");
        title.setTextColor(Color.parseColor("#FF2B2150"));
        title.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(8), 0, 0);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("The TV is sleeping. Let's play!");
        sub.setTextColor(Color.parseColor("#FF5E5680"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(6), 0, dp(22));
        col.addView(sub);

        // Three games picked at random: big, one tap, straight into play.
        ArrayList<Tile> games = gameTiles();
        for (int i = games.size() - 1; i >= 0; i--) {
            if (VIDEOS.equals(games.get(i).label)) games.remove(i);
        }
        Collections.shuffle(games);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int tile = Math.min(dp(190), (Math.min(dm.widthPixels, dm.heightPixels) - dp(80)) / 3);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        tileCards.clear();
        for (int i = 0; i < Math.min(3, games.size()); i++) {
            View card = buildTileCard(games.get(i), tile);
            tileCards.add(card);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tile, tile);
            lp.setMargins(dp(8), dp(8), dp(8), dp(8));
            row.addView(card, lp);
        }
        col.addView(row);

        TextView home = new TextView(this);
        home.setText("🏠");
        home.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        home.setGravity(Gravity.CENTER);
        GradientDrawable hb = new GradientDrawable();
        hb.setShape(GradientDrawable.OVAL);
        hb.setColor(0xF2FFFFFF);
        home.setBackground(hb);
        home.setElevation(dp(5));
        home.setContentDescription("Go to home");
        home.setOnClickListener(v -> { buzz(15); playBlip(880, 80, 0.3); showHome(); });
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(72), dp(72));
        hlp.topMargin = dp(26);
        col.addView(home, hlp);

        wrap.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        videosDoneView = wrap;
        setScreen(wrap);
        animateTilesIn();
        // A sleepy little lullaby down, then a bright "let's play!" up.
        playMarimba(783.99, 0.35, 0);
        playMarimba(659.25, 0.35, 260);
        playMarimba(523.25, 0.35, 520);
        playMarimba(523.25, 0.45, 1100);
        playMarimba(783.99, 0.45, 1220);
        playMarimba(1046.5, 0.5, 1340);
    }

    // ---- daily time limit ----

    private final int[] LIMIT_CHOICES = {0, 20, 30, 45, 60, 90};   // minutes; 0 = off

    private void setTimeLimit() {
        final String[] labels = {"Off (no limit)", "20 minutes", "30 minutes", "45 minutes", "1 hour", "1.5 hours"};
        int cur = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_LIMIT, 0);
        int sel = 0;
        for (int i = 0; i < LIMIT_CHOICES.length; i++) if (LIMIT_CHOICES[i] == cur) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("Daily time limit")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt(KEY_LIMIT, LIMIT_CHOICES[which]).apply();
                    d.dismiss();
                    if (isOverLimit()) showLock(); else showHome();
                })
                .setNegativeButton("Cancel", null)
                .show();
        goImmersive();
    }

    /** Total seconds used today across everything, including any in-progress session. */
    private int usedTodaySeconds() {
        String today = dayKey(0);
        int t = 0;
        for (String n : getSharedPreferences(PREFS, MODE_PRIVATE)
                .getStringSet(KEY_NAMES, new HashSet<>())) {
            t += secs(today, n);
        }
        if (curItem != null) t += (int) ((SystemClock.elapsedRealtime() - curStartMs) / 1000);
        return t;
    }

    /** Effective limit for today = base limit + any "extra time" the parent granted today. */
    private int effectiveLimitMin() {
        int base = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_LIMIT, 0);
        if (base <= 0) return 0; // off
        int bonus = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("b:" + dayKey(0), 0);
        return base + bonus;
    }

    private boolean isOverLimit() {
        int lim = effectiveLimitMin();
        return lim > 0 && usedTodaySeconds() >= lim * 60;
    }

    /** Full-screen, gentle "all done for today" lock. */
    private void showLock() {
        endSession();
        if (lockView == null) lockView = buildLock();
        setScreen(lockView);
    }

    private View lockView;

    private View buildLock() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(0xFF141A3C);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        TextView moon = new TextView(this);
        moon.setText("🌙");
        moon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 90);
        moon.setGravity(Gravity.CENTER);
        col.addView(moon);

        TextView t1 = new TextView(this);
        t1.setText("All done for today!");
        t1.setTextColor(0xFFFFFFFF);
        t1.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        t1.setGravity(Gravity.CENTER);
        t1.setPadding(0, dp(16), 0, 0);
        col.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText("See you tomorrow ✨");
        t2.setTextColor(0xCCFFFFFF);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        t2.setGravity(Gravity.CENTER);
        t2.setPadding(0, dp(8), 0, 0);
        col.addView(t2);

        wrap.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // Hidden grown-up unlock in the top-left corner.
        View hotspot = new View(this);
        hotspot.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                gateRunnable = () -> askPin(this::lockMenu);
                handler.postDelayed(gateRunnable, 2500);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                if (gateRunnable != null) handler.removeCallbacks(gateRunnable);
            }
            return true;
        });
        wrap.addView(hotspot, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.TOP | Gravity.LEFT));
        return wrap;
    }

    private void lockMenu() {
        String[] items = {"Add 15 more minutes", "Turn off limit for today", "Open Android Settings"};
        new AlertDialog.Builder(this)
                .setTitle("Grown-up menu")
                .setItems(items, (d, which) -> {
                    SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
                    String bk = "b:" + dayKey(0);
                    if (which == 0) {
                        p.edit().putInt(bk, p.getInt(bk, 0) + 15).apply();
                        showHome();
                    } else if (which == 1) {
                        p.edit().putInt(bk, p.getInt(bk, 0) + 100000).apply(); // effectively off today
                        showHome();
                    } else {
                        openSystemScreen(Settings.ACTION_SETTINGS);
                    }
                })
                .show();
        goImmersive();
    }

    /** Private, on-device report: what was opened today and for how long. */
    private void showUsage() {
        String today = dayKey(0);
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        Set<String> names = p.getStringSet(KEY_NAMES, new HashSet<>());

        // Sort names by time spent today (most first).
        List<String> list = new ArrayList<>(names);
        Collections.sort(list, new Comparator<String>() {
            public int compare(String a, String b) {
                return Integer.compare(secs(today, b), secs(today, a));
            }
        });

        StringBuilder sb = new StringBuilder();
        int totalToday = 0;
        for (String name : list) {
            int s = secs(today, name);
            int o = p.getInt("o:" + today + ":" + name, 0);
            if (s == 0 && o == 0) continue;
            totalToday += s;
            sb.append("• ").append(name).append("  —  ")
              .append(fmtMins(s)).append("  ·  ").append(o)
              .append(o == 1 ? " time\n" : " times\n");
        }
        if (sb.length() == 0) sb.append("Nothing used yet today.\n");

        int week = 0;
        for (int d = 0; d < 7; d++) for (String name : names) week += secs(dayKey(d), name);

        String msg = "Today: " + fmtMins(totalToday) + " total\n\n" + sb
                + "\nLast 7 days: " + fmtMins(week) + " total"
                + "\n\nNote: this shows which activities were opened and for how long. "
                + "It can't see inside YouTube Kids — for the list of videos watched, open "
                + "YouTube Kids → parent settings → watch history.";

        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(msg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        int pad = dp(22);
        tv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("What they did")
                .setView(sv)
                .setPositiveButton("OK", null)
                .setNeutralButton("Clear history", (d, w) -> {
                    // Wipe only usage data; keep the PIN and the chosen apps.
                    SharedPreferences pp = getSharedPreferences(PREFS, MODE_PRIVATE);
                    SharedPreferences.Editor ed = pp.edit();
                    for (String k : new HashSet<>(pp.getAll().keySet())) {
                        if (k.startsWith("u:") || k.startsWith("o:") || k.equals(KEY_NAMES)) ed.remove(k);
                    }
                    ed.apply();
                })
                .show();
        goImmersive();
    }

    // ---- per-sitting limit + stats (Kid Space "duration allowed each time") ----

    private void checkSitting() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        long lastOff = p.getLong("last_screen_off", 0);
        long start = p.getLong("sitting_start", 0);
        long now = System.currentTimeMillis();
        // last_screen_off is a one-shot marker: it is cleared as soon as the screen is back on
        // (here or in screenWatch). Left set, every later onResume (Home on the break screen,
        // coming back from YouTube Kids) would see "off 15+ min ago" and wipe the sitting.
        boolean screenOn = ((android.os.PowerManager) getSystemService(Context.POWER_SERVICE))
                .isInteractive();
        SharedPreferences.Editor ed = p.edit();
        if (lastOff > 0 && screenOn) ed.remove("last_screen_off");
        else lastOff = 0;   // still dark: screenWatch decides at SCREEN_ON
        if (start == 0 || (lastOff > 0 && now - lastOff >= 15L * 60 * 1000)) {
            start = now;  // first launch, or the screen was off 15+ minutes: a fresh sitting
            ed.putLong("sitting_start", start);
        }
        ed.apply();
        sittingStart = start;
    }

    private String sittingPrefix() { return "ss:" + sittingStart + ":"; }

    private int sittingUsedSeconds() {
        int t = 0;
        for (String n : getSharedPreferences(PREFS, MODE_PRIVATE)
                .getStringSet(KEY_NAMES, new HashSet<>())) {
            t += getSharedPreferences(PREFS, MODE_PRIVATE).getInt(sittingPrefix() + n, 0);
        }
        if (curItem != null) t += (int) ((SystemClock.elapsedRealtime() - curStartMs) / 1000);
        return t;
    }

    /** Sitting limit in minutes, including any bonus the parent granted this sitting. */
    private int effectiveSittingLimitMin() {
        int base = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("sitting_limit_min", 0);
        if (base <= 0) return 0;
        return base + getSharedPreferences(PREFS, MODE_PRIVATE).getInt("sb:" + sittingStart, 0);
    }

    private boolean isOverSittingLimit() {
        if (!kidLockWanted()) return false;   // the limit is part of the kid mode
        int lim = effectiveSittingLimitMin();
        return lim > 0 && sittingUsedSeconds() >= lim * 60;
    }

    /** "Time for a break!" screen with a 30-second auto-exit countdown. */
    private void showBreak() {
        endSession();
        handler.removeCallbacks(breakTicker);
        breakCountdown = 30;
        if (breakView == null) breakView = buildBreak();
        setScreen(breakView);
        updateBreakLabel();
        goImmersive();
        handler.postDelayed(breakTicker, 1000);
    }

    private View buildBreak() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(0xFFF7B32B);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        TextView clock = new TextView(this);
        clock.setText("⏰");
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 90);
        clock.setGravity(Gravity.CENTER);
        col.addView(clock);

        TextView t1 = new TextView(this);
        t1.setText("Time for a break!");
        t1.setTextColor(0xFF3A2E5C);
        t1.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        t1.setGravity(Gravity.CENTER);
        t1.setPadding(0, dp(14), 0, 0);
        col.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText("Nice work — playtime for now is done.\nThe tablet takes a nap in");
        breakSubText = t2;
        t2.setTextColor(0xCC3A2E5C);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        t2.setGravity(Gravity.CENTER);
        t2.setPadding(0, dp(10), 0, 0);
        col.addView(t2);

        breakCountText = new TextView(this);
        breakCountText.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        breakCountText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 72);
        breakCountText.setTextColor(0xFF3A2E5C);
        breakCountText.setGravity(Gravity.CENTER);
        col.addView(breakCountText);

        wrap.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // Hidden grown-up escape in the top-left corner.
        View hotspot = new View(this);
        hotspot.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                gateRunnable = () -> askPin(this::breakMenu);
                handler.postDelayed(gateRunnable, 2500);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                if (gateRunnable != null) handler.removeCallbacks(gateRunnable);
            }
            return true;
        });
        wrap.addView(hotspot, new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.TOP | Gravity.LEFT));
        return wrap;
    }

    private void breakNap() {
        if (breakCountText != null) breakCountText.setText("💤");
        if (breakSubText != null) breakSubText.setText("Nice work! Time to rest your eyes.\nSee you after a nap!");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private TextView breakSubText;

    private void updateBreakLabel() {
        if (breakCountText != null) breakCountText.setText(String.valueOf(Math.max(breakCountdown, 0)));
    }

    private void breakMenu() {
        String[] items = {"Add 15 more minutes", "No more limits today", "Close KidNest now"};
        new AlertDialog.Builder(this)
                .setTitle("Grown-up menu")
                .setItems(items, (d, w) -> {
                    SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
                    if (w == 0) {
                        p.edit().putInt("sb:" + sittingStart,
                                p.getInt("sb:" + sittingStart, 0) + 15).apply();
                        handler.removeCallbacks(breakTicker);
                        showHome();
                    } else if (w == 1) {
                        p.edit().putInt("sb:" + sittingStart, 100000).apply(); // off for this sitting
                        handler.removeCallbacks(breakTicker);
                        showHome();
                    } else {
                        handler.removeCallbacks(breakTicker);
                        exitToNormalScreen();   // a grown-up chose this, behind the PIN
                    }
                })
                .show();
        goImmersive();
    }

    /** Parent sets the per-sitting ("each time") limit. */
    private void setSittingLimit() {
        final int[] choices = {0, 10, 15, 20, 30, 45, 60};
        final String[] labels = {"Off (no limit)", "10 minutes", "15 minutes", "20 minutes",
                "30 minutes", "45 minutes", "1 hour"};
        int cur = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("sitting_limit_min", 0);
        int sel = 0;
        for (int i = 0; i < choices.length; i++) if (choices[i] == cur) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("This sitting's time limit")
                .setMessage("Counts from when the child starts using the tablet (or after a 15+ "
                        + "minute break with the screen off). When it is reached, KidNest shows a "
                        + "break screen that stays until the next sitting.")
                .setSingleChoiceItems(labels, sel, (d, which) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("sitting_limit_min", choices[which]).apply();
                    d.dismiss();
                    if (isOverSittingLimit()) showBreak(); else showHome();
                })
                .setNegativeButton("Cancel", null)
                .show();
        goImmersive();
    }

    /** Per-sitting usage report (resets when a new sitting starts). */
    private void showSittingUsage() {
        String prefix = sittingPrefix();
        Set<String> names = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getStringSet(KEY_NAMES, new HashSet<>());
        List<String> list = new ArrayList<>(names);
        Collections.sort(list, (a, b) -> Integer.compare(
                getSharedPreferences(PREFS, MODE_PRIVATE).getInt(prefix + b, 0),
                getSharedPreferences(PREFS, MODE_PRIVATE).getInt(prefix + a, 0)));

        int total = 0;
        StringBuilder sb = new StringBuilder();
        for (String name : list) {
            int s = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(prefix + name, 0);
            if (s == 0) continue;
            total += s;
            sb.append("• ").append(name).append("  —  ").append(fmtMins(s)).append("\n");
        }
        if (sb.length() == 0) sb.append("Nothing used in this sitting yet.\n");
        long agoMin = sittingStart > 0 ? (System.currentTimeMillis() - sittingStart) / 60000 : 0;

        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText("This sitting: " + fmtMins(total) + " total\n(started " + agoMin
                + " min ago)\n\n" + sb + "\nThese numbers reset when a new sitting starts "
                + "(after 15+ minutes screen off or a reboot).");
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        int pad = dp(22);
        tv.setPadding(pad, pad, pad, pad);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle("This sitting")
                .setView(sv)
                .setPositiveButton("OK", null)
                .show();
        goImmersive();
    }

    // ---- eye comfort + ambient light ----

    private boolean eyeComfortOn() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("eye_comfort", false);
    }

    private void toggleEyeComfort() {
        boolean on = !eyeComfortOn();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("eye_comfort", on).apply();
        updateEyeOverlay();
        Toast.makeText(this, on ? "Eye comfort is on" : "Eye comfort is off",
                Toast.LENGTH_SHORT).show();
    }

    /** A warm, subtle overlay over everything while kid lock is on. Non-interactive. */
    private void updateEyeOverlay() {
        boolean on = kidLockWanted() && eyeComfortOn() && root != null;
        if (on && eyeOverlay == null) {
            eyeOverlay = new View(this);
            eyeOverlay.setBackgroundColor(0x1AFF9E40);
            root.addView(eyeOverlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (!on && eyeOverlay != null) {
            root.removeView(eyeOverlay);
            eyeOverlay = null;
        }
    }

    private void setupLightSensor() {
        android.hardware.SensorManager sm =
                (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm == null) return;
        teardownLightSensor();
        lightSensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT);
        if (lightSensor == null) return;
        boolean want = kidLockWanted() && getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean("light_remind", true);
        if (want) sm.registerListener(lightListener, lightSensor,
                android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
    }

    private void teardownLightSensor() {
        android.hardware.SensorManager sm =
                (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm != null && lightSensor != null) sm.unregisterListener(lightListener);
    }

    /** Friendly nudge when the room is dark (light sensor; on-device only). */
    private void showDarkReminder() {
        if (root == null || darkReminder != null) return;
        TextView t = new TextView(this);
        t.setText("💡 It's a bit dark — let's find some light!");
        t.setTextColor(Color.parseColor("#FF3A2E5C"));
        t.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setGravity(Gravity.CENTER);
        int pad = dp(26);
        t.setPadding(pad, dp(14), pad, dp(14));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(Color.parseColor("#F2FFFFFF"));
        pill.setCornerRadius(dp(40));
        t.setBackground(pill);
        t.setElevation(dp(8));
        darkReminder = t;
        root.addView(darkReminder, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        handler.postDelayed(() -> {
            if (darkReminder != null) {
                root.removeView(darkReminder);
                darkReminder = null;
            }
        }, 5000);
    }

    // ---- PIN management + guard helpers ----

    private void changePin() {
        changePin(false, null);
    }

    /** forced: the default PIN must be replaced; after runs once the new PIN is saved. */
    private void changePin(final boolean forced, final Runnable after) {
        final EditText n1 = new EditText(this);
        n1.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        n1.setHint("New PIN (4+ digits)");
        final EditText n2 = new EditText(this);
        n2.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        n2.setHint("Repeat new PIN");
        LinearLayout hold = new LinearLayout(this);
        hold.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        hold.setPadding(pad, 0, pad, 0);
        hold.addView(n1);
        hold.addView(n2);
        AlertDialog.Builder b0 = new AlertDialog.Builder(this)
                .setTitle(forced ? "Create your grown-up PIN" : "Change PIN")
                .setView(hold)
                .setPositiveButton("Save", (d, w) -> {
                    String a = n1.getText().toString();
                    String b = n2.getText().toString();
                    if (a.length() < 4 || !a.equals(b) || a.equals(DEFAULT_PIN)) {
                        new AlertDialog.Builder(this)
                                .setTitle("Check PIN")
                                .setMessage("The PIN must be at least 4 digits, both must match, "
                                        + "and it can't be 0000.")
                                .setPositiveButton("OK", (dd, ww) -> {
                                    if (forced) changePin(true, after);
                                }).show();
                        return;
                    }
                    setPin(a);
                    Toast.makeText(this, forced ? "PIN saved" : "PIN changed", Toast.LENGTH_SHORT).show();
                    if (after != null) after.run();
                })
                .setNegativeButton("Cancel", null);
        if (forced) {
            b0.setMessage("KidNest still uses the default PIN 0000. Pick your own "
                    + "(4+ digits) to open the grown-up settings.");
        }
        b0.show();
        goImmersive();
    }

    private boolean guardEnabled() {
        String s = Settings.Secure.getString(getContentResolver(),
                "enabled_accessibility_services");
        return s != null && s.contains(getPackageName());
    }

    private void openAccessibilitySettings() {
        pauseGuard(10 * 60_000L, false);
        applyKidLock(false);
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Exception e) {
            openSystemScreen(Settings.ACTION_SETTINGS);
        }
    }

    // ---- usage tracking (local only) ----

    private void startSession(String name) {
        endSession();
        curItem = name;
        curStartMs = SystemClock.elapsedRealtime();
        // remember the name + bump today's and this sitting's open counts
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        Set<String> names = new HashSet<>(p.getStringSet(KEY_NAMES, new HashSet<>()));
        names.add(name);
        String ok = "o:" + dayKey(0) + ":" + name;
        String okS = sittingPrefix() + name + ".o";
        p.edit().putStringSet(KEY_NAMES, names)
                .putInt(ok, p.getInt(ok, 0) + 1)
                .putInt(okS, p.getInt(okS, 0) + 1).apply();
    }

    /** Persist elapsed time so far to storage (survives the activity being destroyed). */
    private void bankSession() {
        if (curItem == null) return;
        int add = (int) ((SystemClock.elapsedRealtime() - curStartMs) / 1000);
        if (add > 0) {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            String uk = "u:" + dayKey(0) + ":" + curItem;
            String ukS = sittingPrefix() + curItem;
            p.edit()
                    .putInt(uk, p.getInt(uk, 0) + add)
                    .putInt(ukS, p.getInt(ukS, 0) + add).apply();
        }
        curStartMs = SystemClock.elapsedRealtime(); // reset so the remaining time isn't double-counted
    }

    private void endSession() {
        bankSession();
        curItem = null;
    }

    private int secs(String day, String name) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getInt("u:" + day + ":" + name, 0);
    }

    private String dayKey(int daysAgo) {
        long t = System.currentTimeMillis() - daysAgo * 86400000L;
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(t));
    }

    private String fmtMins(int seconds) {
        if (seconds < 60) return seconds + " sec";
        int m = seconds / 60;
        if (m < 60) return m + " min";
        return (m / 60) + " h " + (m % 60) + " min";
    }

    @SuppressWarnings("unchecked")
    private Set<String> savedApps() {
        return getSharedPreferences(PREFS, MODE_PRIVATE)
                .getStringSet(KEY_APPS, new TreeSet<>());
    }

    // ---- PIN storage: a salted PBKDF2 hash, never the digits themselves ----

    private static final String KEY_PIN_HASH = "pin_hash";
    private static final String KEY_PIN_SALT = "pin_salt";

    /** True while no grown-up PIN has been set (the default 0000 still opens the gate). */
    private boolean pinIsDefault() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        migratePlainPin(p);
        return p.getString(KEY_PIN_HASH, null) == null;
    }

    private boolean pinMatches(String pin) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        migratePlainPin(p);
        String hash = p.getString(KEY_PIN_HASH, null);
        if (hash == null) return DEFAULT_PIN.equals(pin);
        byte[] salt = android.util.Base64.decode(p.getString(KEY_PIN_SALT, ""), android.util.Base64.NO_WRAP);
        byte[] want = android.util.Base64.decode(hash, android.util.Base64.NO_WRAP);
        return java.security.MessageDigest.isEqual(want, pinHash(pin, salt));
    }

    private void setPin(String pin) {
        byte[] salt = new byte[16];
        new java.security.SecureRandom().nextBytes(salt);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_PIN_HASH, android.util.Base64.encodeToString(pinHash(pin, salt),
                        android.util.Base64.NO_WRAP))
                .putString(KEY_PIN_SALT, android.util.Base64.encodeToString(salt,
                        android.util.Base64.NO_WRAP))
                .remove(KEY_PIN)
                .apply();
    }

    /** Older versions stored the PIN in plain text: hash it once and drop the plain copy. */
    private void migratePlainPin(SharedPreferences p) {
        String plain = p.getString(KEY_PIN, null);
        if (plain == null) return;
        if (plain.equals(DEFAULT_PIN)) p.edit().remove(KEY_PIN).apply();
        else setPin(plain);
    }

    private static byte[] pinHash(String pin, byte[] salt) {
        try {
            javax.crypto.SecretKeyFactory f =
                    javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return f.generateSecret(new javax.crypto.spec.PBEKeySpec(
                    pin.toCharArray(), salt, 10_000, 256)).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PIN hashing unavailable", e);
        }
    }

    // ---------------------------------------------------------------- kid lock (kiosk)

    // Blocked while kid lock is on, so a child can't go offline or wreck the tablet even through
    // an allowed app. Literal keys are newer UserManager constants; older Androids ignore them.
    private static final String LOG_TAG = "KidNestLock";

    private static final String[] KID_LOCK_RESTRICTIONS = {
            UserManager.DISALLOW_CONFIG_WIFI,
            "no_change_wifi_state",   // UserManager.DISALLOW_CHANGE_WIFI_STATE (API 33): Wi-Fi on/off
            "no_airplane_mode",       // UserManager.DISALLOW_AIRPLANE_MODE (API 28)
            UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS,
            UserManager.DISALLOW_CONFIG_BLUETOOTH,
            UserManager.DISALLOW_CONFIG_TETHERING,
            UserManager.DISALLOW_ADD_USER,
            UserManager.DISALLOW_FACTORY_RESET,
            "no_safe_boot",           // UserManager.DISALLOW_SAFE_BOOT (API 23)
            "no_install_apps"};      // block app installs while locked (no public constant)

    private DevicePolicyManager dpm() {
        return (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    /** Kid lock needs KidNest to be device owner (one-time adb setup). */
    private boolean isDeviceOwner() {
        DevicePolicyManager d = dpm();
        return d != null && d.isDeviceOwnerApp(getPackageName());
    }

    private boolean kidLockWanted() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_KIOSK, true);
    }

    @SuppressWarnings("deprecation")
    private boolean inLockTask() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return false;
        if (Build.VERSION.SDK_INT >= 23) {
            return am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE;
        }
        return am.isInLockTaskMode();
    }

    /**
     * Turn the kid lock on or off.
     *
     * Normal install: an AccessibilityService (KidGuardService) watches for the notification
     * shade and Settings and immediately dismisses them. The pref is read by the service;
     * flipping it here is enough to activate or deactivate the guard.
     *
     * Device owner (optional adb setup): full kiosk - lock task limited to KidNest + chosen apps,
     * only the Home button working (no shade, Quick Settings, recents or power menu), and
     * network/reset settings blocked.
     */
    private void applyKidLock(boolean on) {
        updateEdgeGuards();
        boolean owner = isDeviceOwner();
        Log.i(LOG_TAG, "applyKidLock(on=" + on + ") owner=" + owner + " lockTask=" + inLockTask());
        if (!owner) {
            // Screen pinning blocks the notification shade and nav bar. The system shows a
            // one-time "app is pinned" confirmation dialog; while that pin is pending we
            // must NOT re-pin (dismissing the dialog cancels the pin, and re-pinning
            // re-shows it — an endless flash loop if the guard also reacts to the dialog).
            long pinPendingUntil = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getLong("pin_pending_until", 0);
            if (on && !inLockTask()) {
                long nowEr = SystemClock.elapsedRealtime();
                // After a reboot elapsedRealtime restarts near 0, so an old value would look
                // "pending" for days: anything further ahead than the 10 s window is stale.
                if (pinPendingUntil < nowEr || pinPendingUntil > nowEr + 10_000) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putLong("pin_pending_until", SystemClock.elapsedRealtime() + 10_000)
                            .apply();
                    try { startLockTask(); }
                    catch (Exception e) { Log.w(LOG_TAG, "startLockTask (pin)", e); }
                    // If the first attempt was silently dropped (activity not foreground
                    // yet), re-request a few times until the pin actually sticks.
                    pinRetries = 0;
                    handler.removeCallbacks(pinSelfHeal);
                    handler.postDelayed(pinSelfHeal, 1500);
                }
            } else if (!on && inLockTask()) {
                try { stopLockTask(); } catch (Exception ignored) { }
            }
            return;
        }
        DevicePolicyManager d = dpm();
        ComponentName admin = new ComponentName(this, KidAdmin.class);
        for (String r : KID_LOCK_RESTRICTIONS) {
            try {
                if (on) d.addUserRestriction(admin, r); else d.clearUserRestriction(admin, r);
            } catch (Exception e) { Log.w(LOG_TAG, "restriction " + r, e); }
        }
        if (Build.VERSION.SDK_INT >= 23) {
            try { d.setStatusBarDisabled(admin, on); }
            catch (Exception e) { Log.w(LOG_TAG, "setStatusBarDisabled", e); }
            try { d.setKeyguardDisabled(admin, on); }
            catch (Exception e) { Log.w(LOG_TAG, "setKeyguardDisabled", e); }
        }
        if (on) {
            Set<String> allowed = new HashSet<>(savedApps());
            allowed.add(getPackageName());
            if (videosOn()) allowed.add(YT_KIDS_PKG);
            else allowed.remove(YT_KIDS_PKG);   // even if it was ticked in "Choose apps"
            allowed.remove("com.android.settings"); // Settings never opens for the child
            try { d.setLockTaskPackages(admin, allowed.toArray(new String[0])); }
            catch (Exception e) { Log.w(LOG_TAG, "setLockTaskPackages", e); }
            if (Build.VERSION.SDK_INT >= 28) {
                try { d.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_HOME); }
                catch (Exception e) { Log.w(LOG_TAG, "setLockTaskFeatures", e); }
            }
            if (!inLockTask()) {
                try { startLockTask(); }
                catch (Exception e) { Log.w(LOG_TAG, "startLockTask (owner)", e); }
            }
            Log.i(LOG_TAG, "lock task now: " + inLockTask());
        } else if (inLockTask()) {
            try { stopLockTask(); } catch (Exception ignored) { }
        }
    }

    /** Grown-up is heading into system Settings: lift the kid lock until they come back. */
    private void openSystemScreen(String action) {
        pauseGuard(10 * 60_000L, false);   // the Guard would otherwise yank the parent back out
        applyKidLock(false);
        try {
            startActivity(new Intent(action));
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception ignored) { }
        }
    }

    /**
     * Tell KidNest Guard to stand aside for a while (wall-clock deadline; cleared as soon as
     * KidNest is back in front). settingsOnly: only a Settings window may stay (credential
     * check), the shade and everything else are still blocked.
     */
    private void pauseGuard(long ms, boolean settingsOnly) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putLong("guard_paused_until", System.currentTimeMillis() + ms)
                .putBoolean("guard_pause_settings_only", settingsOnly)
                .apply();
    }

    /** One-tap exit: open the home-app picker so the parent can switch back to the normal launcher. */
    private void exitToNormalScreen() {
        applyKidLock(false);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_KIOSK, false).apply();

        // Find another launcher and switch to it directly
        Intent homeIntent = new Intent(Intent.ACTION_MAIN);
        homeIntent.addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> launchers = getPackageManager().queryIntentActivities(homeIntent, 0);
        String myPkg = getPackageName();
        String targetPkg = null;
        for (ResolveInfo ri : launchers) {
            if (!ri.activityInfo.packageName.equals(myPkg)) {
                targetPkg = ri.activityInfo.packageName;
                break;
            }
        }
        if (targetPkg != null) {
            // Clear our default so the system doesn't force us back
            getPackageManager().clearPackagePreferredActivities(myPkg);
            Intent launch = getPackageManager().getLaunchIntentForPackage(targetPkg);
            if (launch == null) {
                launch = new Intent(Intent.ACTION_MAIN);
                launch.addCategory(Intent.CATEGORY_HOME);
                launch.setPackage(targetPkg);
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } else {
            try {
                startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
            } catch (Exception e) {
                try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Exception ignored) { }
            }
        }
    }

    private void toggleKidLock() {
        if (isDeviceOwner() && kidLockWanted()) {
            // Hard kiosk: "turn kid lock off" means releasing tablet control, which has
            // its own explicit confirmation flow.
            confirmReleaseOwner();
            return;
        }
        boolean on = !kidLockWanted();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_KIOSK, on).apply();
        applyKidLock(on);
        Toast.makeText(this, on ? "Kid lock is on" : "Kid lock is off", Toast.LENGTH_SHORT).show();
    }

    @SuppressWarnings("deprecation")
    private void confirmReleaseOwner() {
        new AlertDialog.Builder(this)
                .setTitle("Release tablet control?")
                .setMessage("This turns kid lock off and removes KidNest as device owner, so it "
                        + "can be uninstalled. To use kid lock again you'll need to repeat the "
                        + "computer setup.")
                .setPositiveButton("Release", (dlg, w) -> {
                    applyKidLock(false);
                    try { dpm().clearDeviceOwnerApp(getPackageName()); } catch (Exception ignored) { }
                    Toast.makeText(this, "KidNest no longer controls this tablet",
                            Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
        goImmersive();
    }

    // ---------------------------------------------------------------- volume cap

    private static final String VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String KEY_MAX_VOL = "max_volume_pct";

    private int maxVolumePct() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_MAX_VOL, 60);
    }

    /** Small ears: while kid mode is on, media volume (games, videos) never goes above the cap. */
    private void enforceVolumeCap() {
        if (!(kidLockWanted() || isDeviceOwner())) return;
        int pct = maxVolumePct();
        if (pct >= 100) return;
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            int cap = Math.max(1, Math.round(max * pct / 100f));
            if (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) > cap) {
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, cap, 0);
            }
        } catch (Exception e) {
            Log.w(LOG_TAG, "volume cap", e);   // e.g. Do Not Disturb refuses the change
        }
    }

    private void setMaxVolume() {
        final int[] opts = {40, 50, 60, 70, 80, 100};
        String[] labels = new String[opts.length];
        int cur = maxVolumePct();
        for (int i = 0; i < opts.length; i++) {
            labels[i] = (opts[i] == 100 ? "No cap (100%)" : opts[i] + "%") + (opts[i] == cur ? "  ✓" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("Max volume in kid mode")
                .setItems(labels, (d, w) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_MAX_VOL, opts[w]).apply();
                    enforceVolumeCap();
                })
                .show();
        goImmersive();
    }

    // ---------------------------------------------------------------- crash handling

    private static boolean crashHandlerSet;

    /**
     * A crash must never hand the child the system "keeps stopping" dialog (its App info button
     * opens Settings). Record it for the grown-up menu and end the process quietly: KidNest is
     * the home app, so Android starts it again straight away. A crash loop (two within 10 s)
     * falls back to the system handler so it can't flash forever.
     */
    private void installCrashHandler() {
        if (crashHandlerSet) return;
        crashHandlerSet = true;
        final Context app = getApplicationContext();
        final Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            boolean loop = false;
            try {
                Log.e(LOG_TAG, "crash", e);
                SharedPreferences p = app.getSharedPreferences(PREFS, MODE_PRIVATE);
                long now = System.currentTimeMillis();
                loop = now - p.getLong("last_crash_at", 0) < 10_000;
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 3000) trace = trace.substring(0, 3000);
                p.edit().putLong("last_crash_at", now)
                        .putString("last_crash", new Date(now) + "\n\n" + trace)
                        .commit();   // commit: the process is about to end
            } catch (Throwable ignored) { }
            if (loop && system != null) { system.uncaughtException(t, e); return; }
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(10);
        });
    }

    private void showLastCrash(String crash) {
        new AlertDialog.Builder(this)
                .setTitle("KidNest restarted after a problem")
                .setMessage(crash)
                .setPositiveButton("OK", null)
                .setNegativeButton("Clear", (d, w) -> getSharedPreferences(PREFS, MODE_PRIVATE)
                        .edit().remove("last_crash").apply())
                .show();
        goImmersive();
    }

    // ---------------------------------------------------------------- helpers

    /** Name for the greeting: the parent-set name, else null for a generic "Hi there!". */
    private String childName() {
        String n = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CHILD_NAME, "");
        return n.isEmpty() ? null : n;
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void launch(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) {
            if (!inLockTask()) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            startActivity(i);
        }
    }

    private void buzz(int ms) {
        if (vibrator == null || !vibrator.hasVibrator()) return;
        if (Build.VERSION.SDK_INT >= 26) {
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
        } else {
            vibrator.vibrate(ms);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Left inset for in-game tool strips so the floating Home button never covers a control. */
    private int homeInsetX() {
        return dp(14) + dp(70) + dp(10);
    }

    private float dpf(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private android.graphics.drawable.GradientDrawable roundRect(int color, int radius) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private static class Tile {
        final String glyph, label, color, colorLight, pkg;
        final Drawable icon;   // non-null for parent-added app tiles
        final Runnable action;
        Tile(String glyph, String label, String color, String colorLight, Runnable action) {
            this(glyph, null, label, color, colorLight, null, action);
        }
        Tile(Drawable icon, String label, String color, String colorLight, String pkg, Runnable action) {
            this(null, icon, label, color, colorLight, pkg, action);
        }
        private Tile(String glyph, Drawable icon, String label, String color,
                     String colorLight, String pkg, Runnable action) {
            this.glyph = glyph; this.icon = icon; this.label = label; this.color = color;
            this.colorLight = colorLight; this.pkg = pkg; this.action = action;
        }
    }

    /** Expanding rainbow rings under each finger; draws only, never takes the touch. */
    private class TouchRipples extends View {
        private final ArrayList<float[]> rings = new ArrayList<>(); // x, y, startMs, colour
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] colours = {0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4,
                0xFF6A4C93, 0xFF4CC9F0};
        private int next;

        TouchRipples(Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void add(float x, float y) {
            if (rings.size() > 12) rings.remove(0);
            rings.add(new float[]{x, y, SystemClock.uptimeMillis(), colours[next++ % colours.length]});
            postInvalidateOnAnimation();
        }

        @Override
        protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            for (int i = rings.size() - 1; i >= 0; i--) {
                float[] r = rings.get(i);
                float k = (now - r[2]) / 480f;
                if (k >= 1f) { rings.remove(i); continue; }
                float ease = 1f - (1f - k) * (1f - k);
                int col = (int) r[3];
                int a = (int) (230 * (1f - k));
                p.setStyle(Paint.Style.FILL);
                p.setColor(Color.argb((int) (a * 0.35f), 255, 255, 255));
                c.drawCircle(r[0], r[1], dpf(22) + dpf(30) * ease, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dpf(6) * (1f - k * 0.6f));
                p.setColor(Color.argb(a, Color.red(col), Color.green(col), Color.blue(col)));
                c.drawCircle(r[0], r[1], dpf(22) + dpf(48) * ease, p);
            }
            if (!rings.isEmpty()) postInvalidateOnAnimation();
        }
    }

    // ---------------------------------------------------------------- sky background

    /** A cheerful, gently ANIMATED daytime sky: drifting clouds, twinkling sparkles, pulsing sun. */
    private class SkyView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final long t0 = SystemClock.uptimeMillis();
        private boolean running;
        // clouds: startXfrac, yfrac, rfrac, driftFracPerSec
        private final float[][] clouds = {
                {0.10f, 0.19f, 0.055f, 0.010f},
                {0.55f, 0.32f, 0.045f, 0.016f},
                {0.05f, 0.45f, 0.040f, 0.013f},
                {0.75f, 0.52f, 0.035f, 0.009f}};
        // stars: xfrac, yfrac, sizeDp, twinkleSpeed, phase
        private final float[][] stars;
        // Scene set by the home layout: hill crest y, hill depth, sun radius + centre y.
        // -1 = not set yet (fall back to proportions of the view).
        private float hillTop = -1, hillDip, sunR = -1, sunY;

        void setScene(float hillTop, float hillDip, float sunR, float sunY) {
            this.hillTop = hillTop; this.hillDip = hillDip; this.sunR = sunR; this.sunY = sunY;
            invalidate();
        }

        private final Runnable frame = new Runnable() {
            @Override public void run() {
                if (!running) return;
                invalidate();
                postDelayed(this, 40);   // ~25 fps: smooth enough, easy on an old tablet
            }
        };

        SkyView(Context c) {
            super(c);
            Random rnd = new Random(7);
            stars = new float[16][];
            for (int i = 0; i < stars.length; i++) {
                stars[i] = new float[]{
                        rnd.nextFloat(), rnd.nextFloat() * 0.68f,
                        3 + rnd.nextInt(4),
                        0.6f + rnd.nextFloat() * 1.6f,
                        rnd.nextFloat() * 6.28f};
            }
        }

        private void start() { if (!running) { running = true; post(frame); } }
        private void stop() { running = false; removeCallbacks(frame); }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); start(); }
        @Override protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }
        @Override public void onWindowFocusChanged(boolean f) {
            super.onWindowFocusChanged(f);
            if (f) start(); else stop();   // pause when screen off / not in front (saves battery)
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            float time = (SystemClock.uptimeMillis() - t0) / 1000f;

            // Sky gradient: soft blue at the top easing into warm cream near the ground.
            p.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0xFF8FD2FF, 0xFFC9ECFF, 0xFFFFF7E8},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, p);
            p.setShader(null);

            // Sun with a soft halo, peeking in from the top-left corner beside the greeting
            // (the gear sits in the opposite corner, so they never collide).
            float baseR = sunR > 0 ? sunR : Math.min(w, h) * 0.058f;
            float sx = baseR * 1.05f, sy = sunR > 0 ? sunY : h * 0.08f;
            float sr = baseR * (1f + 0.04f * (float) Math.sin(time * 1.3));
            p.setShader(new RadialGradient(sx, sy, sr * 2.4f,
                    0x66FFF3B0, 0x00FFF3B0, Shader.TileMode.CLAMP));
            canvas.drawCircle(sx, sy, sr * 2.4f, p);
            p.setShader(null);
            p.setColor(0xFFFFD23F);
            p.setStrokeWidth(dp(5));
            p.setStrokeCap(Paint.Cap.ROUND);
            float spin = time * 0.25f; // radians
            for (int i = 0; i < 12; i++) {
                double a = Math.PI * 2 * i / 12 + spin;
                float r1 = sr * 1.25f, r2 = sr * 1.65f;
                canvas.drawLine(sx + (float) Math.cos(a) * r1, sy + (float) Math.sin(a) * r1,
                        sx + (float) Math.cos(a) * r2, sy + (float) Math.sin(a) * r2, p);
            }
            p.setColor(0xFFFFD23F);
            canvas.drawCircle(sx, sy, sr, p);
            p.setColor(0xFF8A5A00);
            canvas.drawCircle(sx - sr * 0.33f, sy - sr * 0.12f, dp(3), p);
            canvas.drawCircle(sx + sr * 0.33f, sy - sr * 0.12f, dp(3), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(3));
            RectF smile = new RectF(sx - sr * 0.4f, sy - sr * 0.1f, sx + sr * 0.4f, sy + sr * 0.45f);
            canvas.drawArc(smile, 20, 140, false, p);
            p.setStyle(Paint.Style.FILL);

            // Clouds drifting slowly left to right, wrapping around.
            for (float[] c : clouds) {
                float r = Math.min(w, h) * c[2];
                float cloudW = r * 4f;
                float span = w + cloudW;
                float x = (c[0] * w + time * c[3] * w) % span;
                if (x < 0) x += span;
                cloud(canvas, x - cloudW / 2f, h * c[1], r);
            }

            // Twinkling sparkles.
            for (float[] s : stars) {
                float a = 0.25f + 0.55f * (0.5f + 0.5f * (float) Math.sin(time * s[3] + s[4]));
                p.setColor(((int) (a * 255) << 24) | 0x00FFFFFF);
                sparkle(canvas, s[0] * w, s[1] * h, dp((int) s[2]));
            }

            // A paler hill behind for depth, rising on the right.
            float crest0 = hillTop > 0 ? hillTop : h * 0.80f;
            float dip0 = hillTop > 0 ? hillDip : h * 0.06f;
            p.setColor(0xFFBDEBB0);
            Path back = new Path();
            back.moveTo(0, h);
            back.lineTo(0, crest0 + dip0 * 0.6f);
            back.quadTo(w * 0.72f, crest0 - dip0 * 2.6f, w, crest0 - dip0 * 0.2f);
            back.lineTo(w, h);
            back.close();
            canvas.drawPath(back, p);

            // Soft green hill along the bottom to ground the scene (the app dock sits on it).
            p.setColor(0xFF8FD98A);
            Path hill = new Path();
            hill.moveTo(0, h);
            float crest = hillTop > 0 ? hillTop : h * 0.80f;
            float dip = hillTop > 0 ? hillDip : h * 0.06f;
            hill.lineTo(0, crest + dip);
            hill.quadTo(w * 0.5f, crest - dip, w, crest + dip);
            hill.lineTo(w, h);
            hill.close();
            canvas.drawPath(hill, p);
        }

        private void cloud(Canvas canvas, float cx, float cy, float r) {
            p.setColor(0xF5FFFFFF);
            canvas.drawCircle(cx, cy, r, p);
            canvas.drawCircle(cx + r, cy + r * 0.2f, r * 0.8f, p);
            canvas.drawCircle(cx - r, cy + r * 0.2f, r * 0.8f, p);
            canvas.drawCircle(cx + r * 0.4f, cy - r * 0.4f, r * 0.75f, p);
            RectF base = new RectF(cx - r * 1.9f, cy, cx + r * 1.9f, cy + r * 1.1f);
            canvas.drawRoundRect(base, r, r, p);
        }

        private void sparkle(Canvas canvas, float x, float y, float s) {
            Path star = new Path();
            star.moveTo(x, y - s);
            star.quadTo(x, y, x + s, y);
            star.quadTo(x, y, x, y + s);
            star.quadTo(x, y, x - s, y);
            star.quadTo(x, y, x, y - s);
            canvas.drawPath(star, p);
        }
    }

    // ---------------------------------------------------------------- Draw activity

    // Draw options (persisted so the kid's choices stick).
    private static final int[] DRAW_COLORS = {
            0xFFFF595E, 0xFFFF924C, 0xFFFFCA3A, 0xFF8AC926,
            0xFF1982C4, 0xFF6A4C93, 0xFFFF6B9D, 0xFF3A3A3A};
    private static final String[] PEN_EMOJI = {"🖊️", "✏️", "🖌️", "🌼"};
    private static final String[] PEN_NAMES = {"Marker", "Crayon", "Soft brush", "Flower stamp"};
    private static final int[] PEN_SIZE_DP = {10, 22, 40};

    private int drawColorIdx() {
        return Math.min(Math.max(getSharedPreferences(PREFS, MODE_PRIVATE).getInt("draw_color", 0), 0),
                DRAW_COLORS.length - 1);
    }

    private int drawPen() {
        return Math.min(Math.max(getSharedPreferences(PREFS, MODE_PRIVATE).getInt("draw_pen", 0), 0),
                PEN_EMOJI.length - 1);
    }

    private int drawSize() {
        return Math.min(Math.max(getSharedPreferences(PREFS, MODE_PRIVATE).getInt("draw_size", 1), 0), 2);
    }

    /**
     * Finger paint on a big cream canvas. A strip along the top picks the colour, the pen
     * (marker / waxy crayon / soft brush) and the stroke size; the broom clears the page.
     */
    private class PaintView extends FrameLayout {
        private ArrayList<Path> paths = new ArrayList<>();
        private ArrayList<Paint> paintsList = new ArrayList<>();
        // Undo/redo stacks; "cleared" holds a whole picture the 🧹 just wiped (one undo restores it).
        private final ArrayList<Path> redoPaths = new ArrayList<>();
        private final ArrayList<Paint> redoPaints = new ArrayList<>();
        private ArrayList<Path> clearedPaths;
        private ArrayList<Paint> clearedPaints;
        private Path current;
        private int drawPointer = -1;        // the one finger that draws; extra fingers are ignored
        // Older strokes are baked into a bitmap so a busy picture never slows the frame rate;
        // the newest KEEP_LIVE strokes stay as paths so undo still works on them.
        private static final int KEEP_LIVE = 30;
        private android.graphics.Bitmap baked, clearedBaked;
        private Canvas bakedCanvas;
        private boolean bakedAny, clearedBakedAny;
        private boolean stampArmed;
        private float lastStampX = -1e9f, lastStampY;
        private View canvasView;     // the child that actually paints the strokes
        private final ArrayList<View> swatches = new ArrayList<>();
        private final ArrayList<View> penChips = new ArrayList<>();
        private final ArrayList<View> sizeChips = new ArrayList<>();
        private int colorIdx;
        private int pen;
        private int sizeIdx;
        private final Context ctx;
        // Musical scribbling: a soft xylophone note every so often while the finger moves,
        // higher near the top of the page, lower near the bottom.
        private float noteTravel, noteLx, noteLy;
        private long lastNoteAt;

        private double noteForY(float y) {
            int h = Math.max(1, getHeight());
            int step = (int) ((1f - Math.max(0f, Math.min(1f, y / h))) * 9.99f);
            return penta(step) / 2;
        }

        private void scribbleNote(float x, float y, double vol) {
            long now = SystemClock.uptimeMillis();
            if (now - lastNoteAt < 90) return;
            lastNoteAt = now;
            playMarimba(noteForY(y), vol, 0);
        }

        PaintView(Context c) {
            super(c);
            ctx = c;
            setBackgroundColor(Color.parseColor("#FFFFFDF7"));
            colorIdx = drawColorIdx();
            pen = drawPen();
            sizeIdx = drawSize();

            // The canvas: full screen, touch = draw (or stamp, if the flower pen is picked).
            View canvas = new View(c) {
                @Override
                public boolean onTouchEvent(MotionEvent e) {
                    int act = e.getActionMasked();
                    if (act == MotionEvent.ACTION_POINTER_DOWN) return true;   // 2nd finger: ignore
                    if (act == MotionEvent.ACTION_POINTER_UP) {
                        if (e.getPointerId(e.getActionIndex()) == drawPointer) {
                            endStroke();               // the drawing finger lifted
                            invalidate();
                        }
                        return true;
                    }
                    int idx = act == MotionEvent.ACTION_DOWN ? 0 : e.findPointerIndex(drawPointer);
                    if (idx < 0) return true;
                    float x = e.getX(idx), y = e.getY(idx);
                    if (act == MotionEvent.ACTION_DOWN) {
                        drawPointer = e.getPointerId(0);
                        startNewStroke();
                        noteTravel = 0;
                        noteLx = x;
                        noteLy = y;
                        lastNoteAt = 0;
                        scribbleNote(x, y, 0.26);
                        if (pen == 3) {          // stamp: one bloom under the finger right away
                            stampArmed = true;
                            lastStampX = -1e9f;
                            stampAt(x, y);
                            buzz(8);
                        } else {
                            current = new Path();
                            current.moveTo(x, y);
                            paths.add(current);
                            paintsList.add(makeStrokePaint());
                            buzz(10);
                        }
                    } else if (act == MotionEvent.ACTION_MOVE
                            && (current != null || stampArmed)) {
                        noteTravel += (float) Math.hypot(x - noteLx, y - noteLy);
                        noteLx = x;
                        noteLy = y;
                        if (noteTravel > dpf(pen == 3 ? 30 : 64)) {
                            noteTravel = 0;
                            scribbleNote(x, y, 0.17);
                        }
                        if (pen == 3) {
                            float dx = x - lastStampX, dy = y - lastStampY;
                            float gap = dpf(30);
                            if (dx * dx + dy * dy > gap * gap) {
                                lastStampX = x;
                                lastStampY = y;
                                stampAt(x, y);
                            }
                        } else if (current != null) {
                            if (pen == 1) { // crayon: a little jitter makes it feel waxy
                                current.lineTo(x + (float) (Math.random() * 2 - 1) * dpf(3),
                                        y + (float) (Math.random() * 2 - 1) * dpf(3));
                            } else {
                                current.lineTo(x, y);
                            }
                        }
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        endStroke();
                    }
                    invalidate();
                    return true;
                }

                @Override
                protected void onSizeChanged(int w, int h, int ow, int oh) {
                    if (w <= 0 || h <= 0) return;
                    android.graphics.Bitmap old = baked;
                    baked = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
                    bakedCanvas = new Canvas(baked);
                    if (old != null) {
                        bakedCanvas.drawBitmap(old, 0, 0, null);
                        old.recycle();
                    }
                }

                @Override
                protected void onDraw(Canvas canvas) {
                    if (bakedAny && baked != null) canvas.drawBitmap(baked, 0, 0, null);
                    for (int i = 0; i < paths.size(); i++) {
                        canvas.drawPath(paths.get(i), paintsList.get(i));
                    }
                }
            };
            canvasView = canvas;
            addView(canvas, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            addDrawStrip();
        }

        /** Only the canvas child paints the strokes, so repaints must go to it (not the FrameLayout). */
        private void repaint() {
            if (canvasView != null) canvasView.invalidate();
        }

        /** The stroke's look: colour always; pen and size shape width, texture and opacity. */
        private Paint makeStrokePaint() {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(DRAW_COLORS[colorIdx]);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            float w = dpf(PEN_SIZE_DP[sizeIdx]);
            switch (pen) {
                case 1: // crayon: waxy, slightly rough, a touch see-through
                    p.setAlpha(210);
                    p.setStrokeWidth(w * 1.15f);
                    p.setPathEffect(new DashPathEffect(new float[]{dpf(3), dpf(1.2f)}, 0));
                    break;
                case 2: // soft brush: wide and translucent
                    p.setAlpha(160);
                    p.setStrokeWidth(w * 1.6f);
                    break;
                default: // marker: clean and opaque
                    p.setStrokeWidth(w);
                    break;
            }
            return p;
        }

        /** A flower pen: each drag distance stamps a "❀" in the chosen colour (fill path). */
        private void stampAt(float x, float y) {
            float size = dpf(PEN_SIZE_DP[sizeIdx]) * 1.9f;
            Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
            sp.setColor(DRAW_COLORS[colorIdx]);
            sp.setTextSize(size);
            Path p = new Path();
            sp.getTextPath("❀", 0, 1, x - size * 0.42f, y + size * 0.36f, p);
            paths.add(p);
            paintsList.add(sp);
        }

        /** A fresh stroke discards anything the undo/redo stacks remember. */
        private void startNewStroke() {
            redoPaths.clear();
            redoPaints.clear();
            if (clearedPaths != null) {
                clearedPaths.clear();
                clearedPaints.clear();
            }
            if (clearedBaked != null) {
                clearedBaked.recycle();
                clearedBaked = null;
                clearedBakedAny = false;
            }
        }

        private void endStroke() {
            current = null;
            stampArmed = false;
            drawPointer = -1;
            // Bake the oldest strokes into the bitmap (they leave the undo history).
            if (bakedCanvas == null) return;
            while (paths.size() > KEEP_LIVE) {
                bakedCanvas.drawPath(paths.remove(0), paintsList.remove(0));
                bakedAny = true;
            }
        }

        /** Undo: a wiped picture comes back first, then strokes one at a time. */
        private void undo() {
            if ((clearedPaths != null && !clearedPaths.isEmpty()) || clearedBakedAny) {
                ArrayList<Path> tp = paths;
                ArrayList<Paint> tq = paintsList;
                paths = clearedPaths;
                paintsList = clearedPaints;
                clearedPaths = tp;
                clearedPaints = tq;
                if (clearedBaked != null) {       // the wiped bitmap comes back too
                    android.graphics.Bitmap tb = baked;
                    baked = clearedBaked;
                    clearedBaked = tb;
                    bakedCanvas = new Canvas(baked);
                    boolean ta = bakedAny;
                    bakedAny = clearedBakedAny;
                    clearedBakedAny = ta;
                }
            } else if (!paths.isEmpty()) {
                int i = paths.size() - 1;
                redoPaths.add(paths.remove(i));
                redoPaints.add(paintsList.remove(i));
            }
            current = null;
            stampArmed = false;
            repaint();
            buzz(10);
            playSweep(600, 380, 110, 0.25, 0);
        }

        private void redo() {
            if (!redoPaths.isEmpty()) {
                paths.add(redoPaths.remove(redoPaths.size() - 1));
                paintsList.add(redoPaints.remove(redoPaints.size() - 1));
            }
            repaint();
            buzz(10);
            playSweep(380, 600, 110, 0.25, 0);
        }

        /** Top strip: colour swatches, pen chips, size dots, clear button. */
        private void addDrawStrip() {
            // Horizontal scroll so it also fits phone-width screens.
            HorizontalScrollView scroller = new HorizontalScrollView(ctx);
            scroller.setHorizontalScrollBarEnabled(false);

            LinearLayout strip = new LinearLayout(ctx);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable stripBg = new GradientDrawable();
            stripBg.setColor(0xFFF3EEE1);
            stripBg.setCornerRadius(dp(28));
            strip.setBackground(stripBg);
            int pad = dp(10);
            // Top padding clears the 40dp kid-lock edge-guard band (same as Music); the left
            // inset leaves the corner free for the floating Home button.
            strip.setPadding(homeInsetX(), dp(46), pad, pad);

            for (int i = 0; i < DRAW_COLORS.length; i++) {
                final int idx = i;
                View swatch = new View(ctx);
                swatch.setContentDescription("Colour " + (i + 1));
                int s = dp(54);   // toddler-finger sized: colours are the one control they pick
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(s, s);
                slp.rightMargin = dp(8);
                strip.addView(swatch, slp);
                swatch.setOnClickListener(v -> {
                    colorIdx = idx;
                    saveDrawChoice();
                    restyleSwatches();
                    buzz(12);
                    playMarimba(penta(idx), 0.4, 0);   // every colour has its own note
                    v.animate().scaleX(1.25f).scaleY(1.25f).setDuration(90).withEndAction(() ->
                            v.animate().scaleX(1f).scaleY(1f).setDuration(160)
                                    .setInterpolator(new OvershootInterpolator(3f)).start()).start();
                });
                swatches.add(swatch);
            }

            for (int i = 0; i < PEN_EMOJI.length; i++) {
                final int idx = i;
                TextView chip = new TextView(ctx);
                chip.setText(PEN_EMOJI[i]);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(12), dp(7), dp(12), dp(7));
                chip.setContentDescription(PEN_NAMES[i] + " pen");
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.rightMargin = dp(8);
                strip.addView(chip, clp);
                chip.setOnClickListener(v -> {
                    pen = idx;
                    saveDrawChoice();
                    restylePens();
                    buzz(12);
                    playBlip(700 + idx * 90, 60, 0.3);
                });
                penChips.add(chip);
            }

            int[] dotDp = {6, 14, 22};
            for (int i = 0; i < 3; i++) {
                final int idx = i;
                FrameLayout chip = new FrameLayout(ctx);
                chip.setContentDescription("Stroke size " + (i + 1));
                GradientDrawable chipBg = new GradientDrawable();
                chipBg.setShape(GradientDrawable.OVAL);
                chipBg.setColor(0x66FFFFFF);
                chip.setBackground(chipBg);
                View dot = new View(ctx);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(0xFF3A2E5C);
                dot.setBackground(dotBg);
                chip.addView(dot, new FrameLayout.LayoutParams(dp(dotDp[i]), dp(dotDp[i]),
                        Gravity.CENTER));
                int s = dp(44);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(s, s);
                clp.rightMargin = dp(8);
                strip.addView(chip, clp);
                chip.setOnClickListener(v -> {
                    sizeIdx = idx;
                    saveDrawChoice();
                    restyleSizes();
                    buzz(12);
                    playBlip(900 - idx * 180, 60, 0.3);   // small dot = high, big dot = low
                });
                sizeChips.add(chip);
            }

            // Undo / redo — the toddler's safety net (a cleared picture also comes back here).
            TextView undoChip = makeToolChip("↩️", "Undo stroke", v -> undo());
            LinearLayout.LayoutParams undoLp = new LinearLayout.LayoutParams(dp(44), dp(44));
            undoLp.rightMargin = dp(8);
            strip.addView(undoChip, undoLp);

            TextView redoChip = makeToolChip("↪️", "Redo stroke", v -> redo());
            LinearLayout.LayoutParams redoLp = new LinearLayout.LayoutParams(dp(44), dp(44));
            redoLp.rightMargin = dp(8);
            strip.addView(redoChip, redoLp);

            TextView clear = new TextView(ctx);
            clear.setText("🧹");
            clear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            clear.setGravity(Gravity.CENTER);
            clear.setPadding(dp(12), dp(7), dp(12), dp(7));
            clear.setContentDescription("Clear the drawing");
            int s = dp(52);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(s, s);
            strip.addView(clear, clp);
            clear.setOnClickListener(v -> {
                if (paths.isEmpty() && !bakedAny) {
                    buzz(8);
                    return;
                }
                // Move everything into the "cleared" stack so one undo brings it all back.
                clearedPaths = paths;
                clearedPaints = paintsList;
                if (baked != null) {
                    if (clearedBaked != null) clearedBaked.recycle();
                    clearedBaked = baked;
                    clearedBakedAny = bakedAny;
                    baked = android.graphics.Bitmap.createBitmap(baked.getWidth(), baked.getHeight(),
                            android.graphics.Bitmap.Config.ARGB_8888);
                    bakedCanvas = new Canvas(baked);
                    bakedAny = false;
                }
                paths = new ArrayList<>();
                paintsList = new ArrayList<>();
                redoPaths.clear();
                redoPaints.clear();
                current = null;
                stampArmed = false;
                repaint();
                buzz(25);
                playSweep(900, 250, 260, 0.3, 0);   // whoosh: the page is wiped
            });

            restyleSwatches();
            restylePens();
            restyleSizes();

            scroller.addView(strip);
            addView(scroller, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP));
        }

        private void restyleSwatches() {
            for (int i = 0; i < swatches.size(); i++) {
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(DRAW_COLORS[i]);
                bg.setStroke(dp(5), i == colorIdx ? 0xFFFFFFFF : 0x00FFFFFF);
                swatches.get(i).setBackground(bg);
                swatches.get(i).setElevation(i == colorIdx ? dp(5) : dp(2));
            }
        }

        private void restylePens() {
            for (int i = 0; i < penChips.size(); i++) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(i == pen ? 0xE6FFFFFF : 0x40FFFFFF);
                bg.setCornerRadius(dp(30));
                ((TextView) penChips.get(i)).setBackground(bg);
                penChips.get(i).setElevation(i == pen ? dp(5) : dp(2));
            }
        }

        private void restyleSizes() {
            for (int i = 0; i < sizeChips.size(); i++) {
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(i == sizeIdx ? 0xE6FFFFFF : 0x66FFFFFF);
                ((FrameLayout) sizeChips.get(i)).setBackground(bg);
                sizeChips.get(i).setElevation(i == sizeIdx ? dp(5) : dp(2));
            }
        }

        /** A soft white chip button (undo/redo) matching the pen/size chips. */
        private TextView makeToolChip(String glyph, String desc,
                                      android.view.View.OnClickListener action) {
            TextView chip = new TextView(ctx);
            chip.setText(glyph);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(12), dp(7), dp(12), dp(7));
            chip.setContentDescription(desc);
            GradientDrawable chipBg = new GradientDrawable();
            chipBg.setColor(0x66FFFFFF);
            chipBg.setCornerRadius(dp(30));
            chip.setBackground(chipBg);
            chip.setElevation(dp(2));
            chip.setOnClickListener(action);
            return chip;
        }

        private void saveDrawChoice() {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt("draw_color", colorIdx)
                    .putInt("draw_pen", pen)
                    .putInt("draw_size", sizeIdx)
                    .apply();
        }
    }

    // ---------------------------------------------------------------- Bubbles activity

    /**
     * A gentle bubble pool: bright bubbles keep drifting up from the bottom on their own,
     * and the child pops them by tapping or swiping across them — a burst of droplets, a
     * soft size-matched pop and a buzz. Tapping empty water releases a new bubble.
     * No timer, no scoring: pure sensory play for small hands.
     */
    private class BubbleView extends View {
        // Bubble: baseX, y, r, colorIdx, riseSpeed, wobblePhase, wobbleFreq, wobbleAmp
        private final ArrayList<float[]> bubbles = new ArrayList<>();
        // Particle: x, y, vx, vy, life, maxLife, colorIdx
        private final ArrayList<float[]> particles = new ArrayList<>();
        // Pop ring: x, y, r, alpha
        private final ArrayList<float[]> rings = new ArrayList<>();
        private final int[] palette = {
                0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4, 0xFF6A4C93, 0xFF4CC9F0};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint();
        private final Random rnd = new Random();
        private float[] justSpawned;
        private long lastSpawn;
        private boolean seeded;

        private static final int MAX_BUBBLES = 8;
        private static final long SPAWN_MS = 1300;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                long now = SystemClock.uptimeMillis();
                // Keep the pool lively: a fresh bubble drifts up from the bottom on its own.
                if (now - lastSpawn > SPAWN_MS && bubbles.size() < MAX_BUBBLES) {
                    spawnAmbient();
                    lastSpawn = now;
                }
                // Bubbles rise and sway; they leave by floating off the top (no mid-screen fade).
                for (int i = bubbles.size() - 1; i >= 0; i--) {
                    float[] b = bubbles.get(i);
                    b[1] -= b[4];
                    if (b[1] + b[2] < 0) bubbles.remove(i);
                }
                // Droplets fly out, fall a little, then fade.
                for (int i = particles.size() - 1; i >= 0; i--) {
                    float[] pt = particles.get(i);
                    pt[0] += pt[2];
                    pt[1] += pt[3];
                    pt[3] += dpf(0.25f);
                    pt[4] -= 1;
                    if (pt[4] <= 0) particles.remove(i);
                }
                // Pop rings expand and fade.
                for (int i = rings.size() - 1; i >= 0; i--) {
                    float[] r = rings.get(i);
                    r[2] += dpf(6f);
                    r[3] -= 16;
                    if (r[3] <= 0) rings.remove(i);
                }
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        BubbleView(Context c) {
            super(c);
            // No view background: onDraw paints the whole gradient (saves a full-screen fill).
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            // Underwater depth: deep navy at the top easing to a brighter blue below.
            bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                    0xFF0B132B, 0xFF1A3A5F, Shader.TileMode.CLAMP));
            if (!seeded && h > 0) {
                seeded = true;
                lastSpawn = SystemClock.uptimeMillis();
                // A few bubbles already afloat so the pool never opens empty.
                for (int i = 0; i < 3; i++) {
                    float r = dpf(28) + rnd.nextFloat() * dpf(36);
                    newBubble(r + rnd.nextFloat() * (w - 2 * r),
                            h * (0.30f + rnd.nextFloat() * 0.60f), r);
                }
            }
        }

        /** The sway x of a bubble: its base x plus a gentle side-to-side drift. */
        private float bubbleX(float[] b) {
            return b[0] + (float) Math.sin(SystemClock.uptimeMillis() / 1000.0 * b[6] + b[5]) * b[7];
        }

        private void newBubble(float baseX, float y, float r) {
            bubbles.add(new float[]{baseX, y, r, rnd.nextInt(palette.length),
                    dpf(1.6f) + rnd.nextFloat() * dpf(1.6f),   // rise speed (px per frame)
                    rnd.nextFloat() * 6.28f,                    // wobble phase
                    0.8f + rnd.nextFloat() * 1.2f,             // wobble speed (rad/s)
                    10f + rnd.nextFloat() * 14f});             // wobble amplitude (px)
        }

        /** A bubble drifting up from just below the bottom edge. */
        private void spawnAmbient() {
            int w = getWidth();
            if (w <= 0) return;
            float r = dpf(28) + rnd.nextFloat() * dpf(36);
            newBubble(r + rnd.nextFloat() * (w - 2 * r), getHeight() + r, r);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float[] hit = findBubble(e.getX(), e.getY());
                    if (hit != null) {
                        bubbles.remove(hit);
                        pop(hit);
                    } else {
                        newBubble(e.getX(), e.getY(), dpf(28) + rnd.nextFloat() * dpf(36));
                        justSpawned = bubbles.get(bubbles.size() - 1);
                        buzz(10);
                        playSweep(260, 620, 130, 0.3, 0);   // "bloop": a new bubble is born
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    // Swiping across the pool pops every bubble the finger touches.
                    float[] hit = findBubble(e.getX(), e.getY());
                    if (hit != null && hit != justSpawned) {
                        bubbles.remove(hit);
                        pop(hit);
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    justSpawned = null;
                    break;
            }
            return true;
        }

        /** The bubble under (x, y), if any; the hit area is a little generous for small fingers. */
        private float[] findBubble(float x, float y) {
            for (int i = bubbles.size() - 1; i >= 0; i--) {
                float[] b = bubbles.get(i);
                float dx = x - bubbleX(b), dy = y - b[1];
                float rr = b[2] + dpf(10);
                if (dx * dx + dy * dy <= rr * rr) return b;
            }
            return null;
        }

        /** Pop a bubble: an expanding ring, a spray of droplets, a size-matched pop and a buzz. */
        private void pop(float[] b) {
            roundDone();                             // forty pops and the bubbles are done
            float x = bubbleX(b), y = b[1], r = b[2];
            rings.add(new float[]{x, y, r * 0.5f, 220});
            int n = 12 + rnd.nextInt(7);
            for (int i = 0; i < n; i++) {
                double a = rnd.nextFloat() * Math.PI * 2;
                double sp = dpf(2f) + rnd.nextFloat() * dpf(5f);
                int life = 26 + rnd.nextInt(14);
                particles.add(new float[]{x, y,
                        (float) (Math.cos(a) * sp), (float) (Math.sin(a) * sp) - dpf(1.5f),
                        life, life, (int) b[3]});
            }
            buzz(r > dpf(48) ? 32 : 20);
            playPop(r);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bgPaint.getShader() != null) {
                canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
            } else {
                canvas.drawColor(0xFF0B132B);
            }
            long now = SystemClock.uptimeMillis();
            for (float[] b : bubbles) {
                int base = palette[(int) b[3]];
                float x = bubbleX(b);
                // A gentle size "breath" so bubbles feel alive.
                float r = b[2] * (1f + 0.05f * (float) Math.sin(now / 300.0 + b[5]));
                // Soap-bubble body: translucent centre, bright rim.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb((int) (235 * 0.32f), Color.red(base),
                        Color.green(base), Color.blue(base)));
                canvas.drawCircle(x, b[1], r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dpf(3));
                paint.setColor(Color.argb(235, Color.red(base), Color.green(base), Color.blue(base)));
                canvas.drawCircle(x, b[1], r, paint);
                // Little highlight, top-left.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(200, 255, 255, 255));
                canvas.drawCircle(x - r * 0.35f, b[1] - r * 0.35f, r * 0.18f, paint);
            }
            for (float[] pt : particles) {
                int base = palette[(int) pt[6]];
                int a = (int) Math.max(0, Math.min(255, pt[4] * 255f / pt[5]));
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.argb(a, Color.red(base), Color.green(base), Color.blue(base)));
                canvas.drawCircle(pt[0], pt[1], dpf(4), paint);
            }
            for (float[] r : rings) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dpf(2.5f));
                paint.setColor(Color.argb((int) Math.max(0, Math.min(255, r[3])), 255, 255, 255));
                canvas.drawCircle(r[0], r[1], r[2], paint);
            }
        }
    }

    // ---------------------------------------------------------------- sound engine
    //
    // Every in-app sound is synthesised in code (no audio files) and mixed into ONE always-open
    // streaming AudioTrack at the device's native rate. Opening a fresh AudioTrack per sound
    // (the old way) added a noticeable lag to every tap and ran out of tracks when a toddler
    // swiped through a dozen bubbles; a single mixer answers in a few milliseconds and lets any
    // number of sounds overlap. Cause → effect has to feel instant at this age, and on tablets
    // without a vibration motor (the Nexus 7 has none) sound is the main "you did it" signal.

    private static final class Voice {
        final float[] s;
        final float gain;
        int pos;
        Voice(float[] s, int delayFrames, float gain) {
            this.s = s; this.pos = -delayFrames; this.gain = gain;
        }
    }

    // Synthesis runs on its own thread: a one-second animal voice is ~50k samples of maths,
    // which on the Nexus 7's CPU stalled the UI thread for tens of ms per sound (games with
    // lots of sounds dropped to ~30 fps). Notes that repeat are cached at unit volume.
    private Handler synthHandler;
    private final java.util.HashMap<Long, float[]> noteCache = new java.util.HashMap<>();

    /** Run r on the synth thread; returns false if we are already on it (so: do the work). */
    private boolean offSynth(Runnable r) {
        if (synthHandler != null && Looper.myLooper() == synthHandler.getLooper()) return false;
        if (synthHandler == null) {
            android.os.HandlerThread t = new android.os.HandlerThread("KidNestSynth",
                    android.os.Process.THREAD_PRIORITY_AUDIO);
            t.start();
            synthHandler = new Handler(t.getLooper());
        }
        synthHandler.post(r);
        return true;
    }

    private float[] cachedNote(long key) {
        synchronized (noteCache) { return noteCache.get(key); }
    }

    private void cacheNote(long key, float[] s) {
        synchronized (noteCache) {
            if (noteCache.size() > 80) noteCache.clear();
            noteCache.put(key, s);
        }
    }

    private final Object mixLock = new Object();
    private final ArrayList<Voice> voices = new ArrayList<>();
    private Thread mixThread;
    private volatile boolean mixAlive;
    private int mixRate;

    private int sr() {
        if (mixRate == 0) {
            int r = 44100;
            try {
                android.media.AudioManager am =
                        (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
                String p = am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
                if (p != null) r = Integer.parseInt(p);
            } catch (Exception ignored) { }
            mixRate = r;
        }
        return mixRate;
    }

    /** Queue a mono float buffer (-1..1) for playback, optionally after a delay. */
    private void playSamples(float[] s, int delayMs) {
        playSamples(s, delayMs, 1f);
    }

    private void playSamples(float[] s, int delayMs, float gain) {
        if (s == null || s.length == 0) return;
        synchronized (mixLock) {
            if (voices.size() >= 24) voices.remove(0);   // never pile up under frantic tapping
            voices.add(new Voice(s, delayMs * sr() / 1000, gain));
            mixLock.notifyAll();
        }
        startMixer();
    }

    private void startMixer() {
        if (mixAlive) return;
        mixAlive = true;
        mixThread = new Thread(this::mixLoop, "KidNestMixer");
        mixThread.setPriority(Thread.MAX_PRIORITY);
        mixThread.start();
    }

    private void mixLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        final int rate = sr();
        final int chunk = 256;
        AudioTrack track;
        try {
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack.Builder b = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(min, chunk * 4 * 2));
            if (Build.VERSION.SDK_INT >= 26) {
                b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            track = b.build();
            // Keep only a few chunks queued: the smaller the queue, the sooner a tap is heard.
            if (Build.VERSION.SDK_INT >= 24) track.setBufferSizeInFrames(chunk * 4);
        } catch (Exception ex) {
            mixAlive = false;
            return;
        }
        short[] out = new short[chunk];
        float[] acc = new float[chunk];
        long idleSince = 0;
        boolean playing = false;
        try {
            while (mixAlive) {
                boolean any;
                synchronized (mixLock) {
                    any = !voices.isEmpty();
                    if (!any) {
                        if (playing && idleSince == 0) idleSince = SystemClock.uptimeMillis();
                        // Stay warm for a moment (taps come in bursts), then sleep until needed.
                        if (playing && SystemClock.uptimeMillis() - idleSince > 1500) {
                            track.pause();
                            track.flush();
                            playing = false;
                        }
                        if (!playing) {
                            try { mixLock.wait(); } catch (InterruptedException e) { break; }
                            continue;
                        }
                    } else {
                        idleSince = 0;
                    }
                    java.util.Arrays.fill(acc, 0f);
                    for (int v = voices.size() - 1; v >= 0; v--) {
                        Voice vo = voices.get(v);
                        for (int i = 0; i < chunk; i++) {
                            int p = vo.pos + i;
                            if (p >= 0 && p < vo.s.length) acc[i] += vo.s[p] * vo.gain;
                        }
                        vo.pos += chunk;
                        if (vo.pos >= vo.s.length) voices.remove(v);
                    }
                }
                for (int i = 0; i < chunk; i++) {
                    float x = acc[i];
                    // Soft clip so overlapping sounds get louder, never harsh.
                    float y = x / (1f + Math.abs(x) * 0.6f) * 1.25f;
                    if (y > 1f) y = 1f; else if (y < -1f) y = -1f;
                    out[i] = (short) (y * 32000);
                }
                if (!playing) {
                    track.play();
                    playing = true;
                }
                // Blocks: paces the loop to real time. A negative result means the track died
                // (audio server restart): leave, and the next sound builds a fresh one.
                if (track.write(out, 0, chunk) < 0) break;
            }
        } catch (Exception ignored) {
        } finally {
            try { track.release(); } catch (Exception ignored) { }
            mixAlive = false;
        }
    }

    private void stopMixer() {
        if (synthHandler != null) {
            synthHandler.getLooper().quitSafely();
            synthHandler = null;
        }
        mixAlive = false;
        synchronized (mixLock) {
            voices.clear();
            mixLock.notifyAll();
        }
    }

    /** Attack/decay envelope helper: short fade-in, power-curve fade-out. */
    private static float env(int i, int n, int attack, double decayPow) {
        double a = Math.min(1.0, i / (double) Math.max(1, attack));
        return (float) (a * Math.pow(1.0 - i / (double) n, decayPow));
    }

    /**
     * A short, soft "pop": a fast pitch drop with a quick decay. Bigger bubbles start
     * lower (a deep thud) and smaller ones higher (a pinched snap).
     */
    private void playPop(float radius) {
        if (offSynth(() -> playPop(radius))) return;
        float t = Math.max(0f, Math.min(1f, (radius - dpf(28)) / dpf(36))); // 0 small .. 1 big
        int rate = sr(), n = rate * 170 / 1000;
        float[] s = new float[n];
        double f0 = (640 - t * 400) + Math.random() * 40, f1 = 70 + (1 - t) * 40, ph = 0;
        for (int i = 0; i < n; i++) {
            double k = i / (double) n;
            ph += 2 * Math.PI * (f0 + (f1 - f0) * k * k) / rate;
            s[i] = (float) (Math.sin(ph) * 0.55 * Math.pow(1 - k, 1.7));
        }
        playSamples(s, 0);
    }

    /** A very short, soft sine "blip" (tap, chomp, chop). */
    private void playBlip(final double freq, final int ms, final double vol) {
        playBlipAt(freq, ms, vol, 0);
    }

    private void playBlipAt(double freq, int ms, double vol, int delayMs) {
        if (offSynth(() -> playBlipAt(freq, ms, vol, delayMs))) return;
        int rate = sr(), n = rate * ms / 1000;
        float[] s = new float[n];
        int attack = (int) (0.004 * rate);
        for (int i = 0; i < n; i++) {
            s[i] = (float) (Math.sin(2 * Math.PI * freq * i / rate) * vol * env(i, n, attack, 1.5));
        }
        playSamples(s, delayMs);
    }

    /**
     * A wooden xylophone / marimba note: bright strike that rings and fades. Sounds far
     * friendlier than a bare sine, and any run of them is musical — used for progress.
     */
    private void playMarimba(double freq, double vol, int delayMs) {
        long key = Math.round(freq * 100);                 // notes repeat: synthesise once
        float[] hit = cachedNote(key);
        if (hit != null) { playSamples(hit, delayMs, (float) vol); return; }
        if (offSynth(() -> playMarimba(freq, vol, delayMs))) return;
        int rate = sr(), n = rate * 420 / 1000;
        float[] s = new float[n];
        int attack = (int) (0.002 * rate);
        for (int i = 0; i < n; i++) {
            double t = i / (double) rate;
            double a = Math.min(1.0, i / (double) attack);
            double body = Math.sin(2 * Math.PI * freq * t) * Math.exp(-t * 7.5);
            double ring = 0.35 * Math.sin(2 * Math.PI * freq * 4.0 * t) * Math.exp(-t * 30);
            double knock = 0.25 * Math.sin(2 * Math.PI * freq * 10.0 * t) * Math.exp(-t * 90);
            s[i] = (float) ((body + ring + knock) * a);
        }
        cacheNote(key, s);
        playSamples(s, delayMs, (float) vol);
    }

    /** A pitch glide: rising = "whee / pick up", falling = "aww / put back", wobbly = boing. */
    private void playSweep(double f0, double f1, int ms, double vol, double wobbleHz) {
        if (offSynth(() -> playSweep(f0, f1, ms, vol, wobbleHz))) return;
        int rate = sr(), n = rate * ms / 1000;
        float[] s = new float[n];
        double ph = 0;
        int attack = (int) (0.006 * rate);
        for (int i = 0; i < n; i++) {
            double k = i / (double) n;
            double f = f0 * Math.pow(f1 / f0, k);
            if (wobbleHz > 0) f *= 1 + 0.08 * Math.sin(2 * Math.PI * wobbleHz * i / rate);
            ph += 2 * Math.PI * f / rate;
            s[i] = (float) ((Math.sin(ph) + 0.25 * Math.sin(2 * ph)) * vol * env(i, n, attack, 1.3));
        }
        playSamples(s, 0);
    }

    /** "Pick up": a quick happy rising chirp. */
    private void playPickUp() { playSweep(420, 760, 90, 0.35, 0); }

    /** "Put back": a soft falling whoop, gentle so a miss never feels like a failure. */
    private void playPutBack() { playSweep(520, 300, 160, 0.28, 0); }

    /**
     * A cartoon voice: a pitch contour (start → middle → end), a bit of breath noise, optional
     * tremolo (AM, for growls/croaks/oinks) and vibrato, and "brightness" (extra harmonics).
     * Enough to make recognisable woofs, meows, moos, ribbits and roars without audio files.
     */
    private void playVoice(double f0, double f1, double f2, int ms, double noise, double amHz,
                           double amDepth, double vibHz, double vibDepth, double bright,
                           double vol, int delayMs) {
        if (offSynth(() -> playVoice(f0, f1, f2, ms, noise, amHz, amDepth, vibHz, vibDepth,
                bright, vol, delayMs))) return;
        int rate = sr(), n = rate * ms / 1000;
        float[] s = new float[n];
        Random r = new Random();
        double ph = 0, lp = 0;
        int attack = (int) (0.012 * rate);
        for (int i = 0; i < n; i++) {
            double k = i / (double) n, t = i / (double) rate;
            double f = k < 0.5 ? f0 + (f1 - f0) * (k * 2) : f1 + (f2 - f1) * ((k - 0.5) * 2);
            if (vibHz > 0) f *= 1 + vibDepth * Math.sin(2 * Math.PI * vibHz * t);
            ph += 2 * Math.PI * f / rate;
            double w = Math.sin(ph) + bright * (0.5 * Math.sin(2 * ph) + 0.33 * Math.sin(3 * ph)
                    + 0.25 * Math.sin(4 * ph));
            w /= 1 + bright;
            lp += (r.nextDouble() * 2 - 1 - lp) * 0.25;           // soft breathy noise
            w = w * (1 - noise) + lp * noise * 2.2;
            if (amHz > 0) w *= 1 - amDepth * (0.5 + 0.5 * Math.sin(2 * Math.PI * amHz * t));
            double a = Math.min(1.0, i / (double) attack);
            double rel = k > 0.7 ? 1 - (k - 0.7) / 0.3 : 1;
            s[i] = (float) (w * a * rel * vol);
        }
        playSamples(s, delayMs);
    }

    /** Air rushing past: filtered noise that swells and fades; stronger = louder + brighter. */
    private void playWhoosh(double strength) {
        if (offSynth(() -> playWhoosh(strength))) return;
        int rate = sr(), n = rate * 380 / 1000;
        float[] s = new float[n];
        Random r = new Random();
        double lp = 0, lp2 = 0;
        double cut = 0.04 + 0.10 * Math.min(1, strength);
        for (int i = 0; i < n; i++) {
            double k = i / (double) n;
            double c = cut * (0.6 + 0.8 * Math.sin(Math.PI * k));
            lp += (r.nextDouble() * 2 - 1 - lp) * c;
            lp2 += (lp - lp2) * c;
            s[i] = (float) (lp2 * 3.2 * Math.sin(Math.PI * k) * (0.25 + 0.3 * Math.min(1, strength)));
        }
        playSamples(s, 0);
    }

    /** A springy boing. */
    private void playBoing() { playSweep(180, 420, 260, 0.4, 14); }

    /** "Nom nom": two chewy chomps — a low thump with a bite of noise. */
    private void playNom() {
        if (offSynth(this::playNom)) return;
        int rate = sr(), n = rate * 120 / 1000;
        Random r = new Random();
        for (int c = 0; c < 2; c++) {
            float[] s = new float[n];
            double ph = 0;
            for (int i = 0; i < n; i++) {
                double k = i / (double) n;
                ph += 2 * Math.PI * (240 - 140 * k) / rate;
                double noise = (r.nextDouble() * 2 - 1) * Math.exp(-k * 25) * 0.5;
                s[i] = (float) ((Math.sin(ph) * 0.7 + noise) * Math.pow(1 - k, 1.4) * 0.6);
            }
            playSamples(s, c * 170);
        }
    }

    /** A little giggle: quick bouncy notes up and down. */
    private void playGiggle() {
        double[] f = {880, 1046.5, 880, 1174.66, 987.77};
        for (int i = 0; i < f.length; i++) playBlipAt(f[i], 70, 0.28, i * 75);
    }

    /** A tiny rising three-note "you did it" chime. */
    private void playChime() {
        playMarimba(523.25, 0.5, 0);
        playMarimba(659.25, 0.5, 110);
        playMarimba(783.99, 0.55, 220);
    }

    /** The big one: a full rising arpeggio for finishing a whole round. */
    private void playFanfare() {
        double[] f = {523.25, 659.25, 783.99, 1046.5, 783.99, 1046.5};
        int[] at = {0, 110, 220, 330, 520, 640};
        for (int i = 0; i < f.length; i++) playMarimba(f[i], 0.5, at[i]);
    }

    // Major pentatonic from C5: any sequence sounds pleasant — used for progress runs.
    private static final double[] PENTA = {523.25, 587.33, 659.25, 783.99, 880.0,
            1046.5, 1174.66, 1318.51, 1567.98, 1760.0};

    private double penta(int step) {
        int n = PENTA.length;
        int s = Math.max(0, Math.min(n - 1, step));
        return PENTA[s];
    }

    // ---------------------------------------------------------------- Music activity

    // Tone options for the music pad. Persisted so the kid's choice survives restarts.
    private static final String[] TONE_EMOJI = {"🎹", "🎻", "🤖", "🎼"};
    private static final String[] TONE_NAMES = {"Soft", "Warm", "Robot", "Organ"};
    private static final String[] NOTE_NAMES =
            {"C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B"};
    private static final int PITCH_MIN = -7, PITCH_MAX = 7;

    private int musicTone() {
        return Math.min(Math.max(getSharedPreferences(PREFS, MODE_PRIVATE).getInt("music_tone", 0), 0),
                TONE_EMOJI.length - 1);
    }

    private int musicPitch() {
        return Math.min(PITCH_MAX, Math.max(PITCH_MIN,
                getSharedPreferences(PREFS, MODE_PRIVATE).getInt("music_pitch", 0)));
    }

    /**
     * A row of big colourful bars: tap one to play a pentatonic note. A strip along the
     * top lets a parent (or a clever kid) change the tone and the pitch — every change
     * is saved and previews itself with a low C so you hear exactly what you picked.
     */
    private class MusicView extends FrameLayout {
        private final int[] colors = {
                0xFFFF595E, 0xFFFF924C, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4, 0xFF6A4C93};
        // Pentatonic C D E G A C' - any combination sounds nice for random taps.
        private final double[] freqs = {261.63, 293.66, 329.63, 392.00, 440.00, 523.25};
        private final float[] glow = new float[6];
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable fade = new Runnable() {
            @Override public void run() {
                boolean alive = false;
                for (int i = 0; i < glow.length; i++) {
                    if (glow[i] > 0) { glow[i] = Math.max(0, glow[i] - 0.08f); alive = true; }
                }
                invalidate();
                if (alive) handler.postDelayed(this, 16);
            }
        };
        private final TextView[] toneChips = new TextView[TONE_EMOJI.length];
        private TextView pitchLabel;
        private int tone;
        private int pitch;
        private final Context ctx;

        MusicView(Context c) {
            super(c);
            ctx = c;
            setBackgroundColor(0xFF1B1035);
            tone = musicTone();
            pitch = musicPitch();

            // The bars: the whole screen below the strip, touch = play.
            View bars = new View(c) {
                // Bar under each finger (by pointer id): a new finger plays its bar, and a
                // finger SLIDING onto a new bar plays that one too — so a swipe is a glissando
                // and a whole hand is a chord. Both are what toddlers naturally do.
                private final android.util.SparseIntArray fingerCol = new android.util.SparseIntArray();

                private int colAt(float x) {
                    int col = (int) (x / (getWidth() / (float) freqs.length));
                    return Math.max(0, Math.min(freqs.length - 1, col));
                }

                private void hit(int col) {
                    glow[col] = 1f;
                    buzz(12);
                    playTone(freqs[col] * Math.pow(2, pitch / 12.0), tone);
                    handler.removeCallbacks(fade);
                    handler.post(fade);
                }

                @Override
                public boolean onTouchEvent(MotionEvent e) {
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
                        int i = e.getActionIndex();
                        int col = colAt(e.getX(i));
                        fingerCol.put(e.getPointerId(i), col);
                        hit(col);
                    } else if (a == MotionEvent.ACTION_MOVE) {
                        for (int i = 0; i < e.getPointerCount(); i++) {
                            int id = e.getPointerId(i);
                            int col = colAt(e.getX(i));
                            if (fingerCol.get(id, -1) != col) {
                                fingerCol.put(id, col);
                                hit(col);
                            }
                        }
                    } else if (a == MotionEvent.ACTION_POINTER_UP) {
                        fingerCol.delete(e.getPointerId(e.getActionIndex()));
                    } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                        fingerCol.clear();
                    }
                    return true;
                }

                @Override
                protected void onDraw(Canvas canvas) {
                    int w = getWidth(), h = getHeight();
                    if (w == 0 || h == 0) return;
                    float bw = w / (float) colors.length;
                    for (int i = 0; i < colors.length; i++) {
                        barPaint.setColor(colors[i]);
                        float top = h * (0.28f - 0.12f * glow[i]); // tapped bar grows a little
                        canvas.drawRoundRect(new RectF(i * bw + dp(6), top,
                                (i + 1) * bw - dp(6), h - dp(6)), dp(22), dp(22), barPaint);
                        if (glow[i] > 0) {
                            barPaint.setColor(Color.argb((int) (170 * glow[i]), 255, 255, 255));
                            canvas.drawRoundRect(new RectF(i * bw + dp(6), top,
                                    (i + 1) * bw - dp(6), h - dp(6)), dp(22), dp(22), barPaint);
                        }
                    }
                }
            };
            addView(bars, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            addControlStrip();
        }

        /** Top strip: four tone chips on the left, then pitch − note-name + on the right. */
        private void addControlStrip() {
            int pad = dp(10);
            // Horizontal scroll so it always fits, even on narrow screens.
            HorizontalScrollView scroller = new HorizontalScrollView(ctx);
            scroller.setHorizontalScrollBarEnabled(false);

            LinearLayout strip = new LinearLayout(ctx);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setGravity(Gravity.CENTER_VERTICAL);
            // Sits below the kid-lock edge guard band (40dp) when it is active; the left inset
            // leaves the corner free for the floating Home button.
            strip.setPadding(homeInsetX(), dp(46), pad, 0);

            for (int i = 0; i < TONE_EMOJI.length; i++) {
                final int idx = i;
                TextView chip = new TextView(ctx);
                chip.setText(TONE_EMOJI[i]);
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(9), dp(8), dp(9), dp(8));
                chip.setContentDescription(TONE_NAMES[i] + " tone");
                chip.setOnClickListener(v -> {
                    if (tone != idx) {
                        tone = idx;
                        saveMusicChoice();
                        restyleToneChips();
                        buzz(15);
                        playTone(freqs[0] * Math.pow(2, pitch / 12.0), tone); // preview
                    }
                });
                toneChips[i] = chip;
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.rightMargin = dp(8);
                strip.addView(chip, clp);
            }

            View spacer = new View(ctx);
            strip.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

            pitchLabel = new TextView(ctx);
            pitchLabel.setTextColor(0xE6FFFFFF);
            pitchLabel.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
            pitchLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            pitchLabel.setGravity(Gravity.CENTER);
            pitchLabel.setMinWidth(dp(48));
            pitchLabel.setContentDescription("Current pitch");
            strip.addView(pitchLabel, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            strip.addView(makePitchButton("−", v -> changePitch(-1)));
            strip.addView(makePitchButton("+", v -> changePitch(+1)));

            restyleToneChips();
            updatePitchLabel();

            scroller.addView(strip);
            addView(scroller, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP));
        }

        private View makePitchButton(String text, View.OnClickListener onClick) {
            int size = dp(48);
            TextView b = new TextView(ctx);
            b.setText(text);
            b.setTextColor(Color.WHITE);
            b.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
            b.setGravity(Gravity.CENTER);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x66FFFFFF);
            bg.setCornerRadius(dp(20));
            b.setBackground(bg);
            b.setElevation(dp(4));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(size, size);
            blp.leftMargin = dp(8);
            b.setLayoutParams(blp);
            b.setOnClickListener(onClick);
            return b;
        }

        private void restyleToneChips() {
            for (int i = 0; i < toneChips.length; i++) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(i == tone ? 0xE6FFFFFF : 0x40FFFFFF);
                bg.setCornerRadius(dp(30));
                toneChips[i].setBackground(bg);
                toneChips[i].setElevation(i == tone ? dp(6) : dp(2));
            }
        }

        private void updatePitchLabel() {
            int idx = ((pitch % 12) + 12) % 12;
            int octave = 4 + Math.floorDiv(pitch, 12);
            pitchLabel.setText(NOTE_NAMES[idx] + octave);
        }

        private void changePitch(int dir) {
            int p = pitch + dir;
            if (p < PITCH_MIN || p > PITCH_MAX) { buzz(30); return; }
            pitch = p;
            saveMusicChoice();
            updatePitchLabel();
            buzz(15);
            playTone(freqs[0] * Math.pow(2, pitch / 12.0), tone); // preview
        }

        private void saveMusicChoice() {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putInt("music_tone", tone)
                    .putInt("music_pitch", pitch)
                    .apply();
        }
    }

    /**
     * Synthesize a short, soft note into the shared mixer. No audio files needed.
     * Tones: 0 = soft (sine), 1 = warm (triangle), 2 = robot (mild square),
     * 3 = organ (fundamental + octave + 12th).
     */
    private void playTone(final double freq, final int tone) {
        long key = -(Math.round(freq * 100) * 10 + tone);  // negative: never clashes with marimba
        float[] hit = cachedNote(key);
        if (hit != null) { playSamples(hit, 0); return; }
        if (offSynth(() -> playTone(freq, tone))) return;
        int sr = sr();
        int ms = tone == 3 ? 600 : 500;
        int n = sr * ms / 1000;
        int release = Math.min(n / 3, (int) ((tone == 3 ? 0.25 : 0.15) * sr));
        float[] buf = new float[n];
        for (int i = 0; i < n; i++) {
            double t = i / (double) sr;
            double ph = 2 * Math.PI * freq * t;
            double w;
            switch (tone) {
                case 1: { // triangle: 4|x-1/2|-1
                    double p = freq * t;
                    p -= Math.floor(p);
                    w = (4 * Math.abs(p - 0.5) - 1) * 0.9;
                    break;
                }
                case 2: { // mild square: first three odd harmonics
                    w = (Math.sin(ph) + Math.sin(3 * ph) / 3 + Math.sin(5 * ph) / 5) * 0.45;
                    break;
                }
                case 3: { // organ: fundamental + octave + 12th
                    w = 0.55 * Math.sin(ph) + 0.30 * Math.sin(2 * ph) + 0.15 * Math.sin(3 * ph);
                    break;
                }
                default:   // soft sine
                    w = Math.sin(ph) * 0.9;
                    break;
            }
            // 10 ms attack, linear release over the tail.
            double env = Math.min(1.0, Math.min(i / (0.01 * sr), (n - i) / (double) release));
            buf[i] = (float) (w * env * 0.7);
        }
        cacheNote(key, buf);
        playSamples(buf, 0);
    }

    // ---------------------------------------------------------------- Trace activity

    /**
     * Trace, toddler edition: a fat "road" with a friend at one end and a treat at the other
     * (🐝 → 🌸, 🐶 → 🦴 …). Rubbing ANY part of the road colours it in — any order, any
     * direction, lifting the finger is fine — and the friend rides along under the finger.
     * Each tenth coloured plays the next note up the scale; at ~85% the rest fills itself in,
     * the treat pops and a fanfare plays. Shapes stay simple: lines, an arch, one wave, a
     * slide and a circle. Pre-writing practice without any way to "get it wrong".
     */
    private class TraceView extends View {
        private static final int N = 120;                 // samples along each road
        private static final float DONE_AT = 0.85f;       // fraction coloured that counts as done
        private final String[][] friends = {
                {"🐝", "🌸"}, {"🐒", "🍌"}, {"🐰", "🥕"}, {"🐟", "🐚"}, {"🚗", "🏠"}, {"🐶", "🦴"}};
        private final ArrayList<float[]> path = new ArrayList<>();
        private boolean[] covered = new boolean[N + 1];
        private final ArrayList<float[]> sparks = new ArrayList<>(); // x, y, vx, vy, life
        private final Paint roadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint emojiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint progPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path road = new Path();
        private final Path ink = new Path();
        private final Random rnd = new Random();
        private final int[] palette = {0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4, 0xFF6A4C93};
        private int shape, colorIdx, coveredCount, lastStep;
        private int friendAt;            // path index the friend is sitting on
        private float lastX = -1, lastY = -1;
        private long doneAt, lastMissAt, lastTouchAt;
        private float pulse;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                long now = SystemClock.uptimeMillis();
                pulse += 0.12f;
                for (int i = sparks.size() - 1; i >= 0; i--) {
                    float[] s = sparks.get(i);
                    s[0] += s[2];
                    s[1] += s[3];
                    s[3] += dpf(0.45f);
                    s[4] -= 1.2f;
                    if (s[4] <= 0) sparks.remove(i);
                }
                if (doneAt > 0 && now - doneAt > 1600) nextShape();
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        TraceView(Context c) {
            super(c);
            roadPaint.setStyle(Paint.Style.STROKE);
            roadPaint.setStrokeCap(Paint.Cap.ROUND);
            roadPaint.setStrokeJoin(Paint.Join.ROUND);
            roadPaint.setColor(0xFFEDE4D0);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setColor(0xB3FFFFFF);
            inkPaint.setStyle(Paint.Style.STROKE);
            inkPaint.setStrokeCap(Paint.Cap.ROUND);
            inkPaint.setStrokeJoin(Paint.Join.ROUND);
            dotPaint.setStyle(Paint.Style.FILL);
            emojiPaint.setTextAlign(Paint.Align.CENTER);
            progPaint.setTextAlign(Paint.Align.CENTER);
            progPaint.setTextSize(dp(30));
            colorIdx = rnd.nextInt(palette.length);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                    0xFFFFFDF6, 0xFFF5EBD8, Shader.TileMode.CLAMP));
            float width = Math.max(dpf(64), Math.min(w, h) * 0.10f);    // a fat road
            roadPaint.setStrokeWidth(width);
            inkPaint.setStrokeWidth(width);
            linePaint.setStrokeWidth(dpf(5));
            linePaint.setPathEffect(new DashPathEffect(new float[]{dpf(4), dpf(16)}, 0));
            buildPath(w, h);
        }

        /** Sample the current (simple) shape into N+1 evenly spaced points. */
        private void buildPath(int w, int h) {
            path.clear();
            road.reset();
            covered = new boolean[N + 1];
            coveredCount = 0;
            lastStep = 0;
            friendAt = 0;
            if (w == 0 || h == 0) return;
            float cx = w / 2f, cy = h * 0.56f;
            // Keep clear of the Home button (top-left) and the stars (top-right).
            float halfW = Math.min(w / 2f - dpf(90), Math.max(w, h) * 0.32f);
            float halfH = Math.min(h * 0.30f, h / 2f - dpf(140));
            float r = Math.min(halfW, halfH);
            for (int i = 0; i <= N; i++) {
                float t = i / (float) N;
                float x, y;
                switch (shape % 6) {
                    case 0:  // straight line, left to right
                        x = cx - halfW + 2 * halfW * t; y = cy; break;
                    case 1:  // straight line, top to bottom
                        x = cx; y = cy - halfH + 2 * halfH * t; break;
                    case 2:  // rainbow arch, left to right
                        x = cx - r * (float) Math.cos(Math.PI * t);
                        y = cy + r * 0.45f - r * (float) Math.sin(Math.PI * t); break;
                    case 3:  // one gentle wave
                        x = cx - halfW + 2 * halfW * t;
                        y = cy - (float) Math.sin(t * Math.PI * 2) * r * 0.35f; break;
                    case 4:  // a slide: down from top-left, levelling out
                        x = cx - halfW + 2 * halfW * t;
                        y = cy - halfH * 0.8f + halfH * 1.6f * (float) Math.sin(t * Math.PI / 2); break;
                    default: // a big circle, starting at the top
                        double a = -Math.PI / 2 + 2 * Math.PI * t;
                        x = cx + r * (float) Math.cos(a); y = cy + r * (float) Math.sin(a); break;
                }
                path.add(new float[]{x, y});
                if (i == 0) road.moveTo(x, y); else road.lineTo(x, y);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (doneAt > 0 || path.isEmpty()) return true;
            int a = e.getActionMasked();
            float x = e.getX(), y = e.getY();
            if (a == MotionEvent.ACTION_DOWN) {
                lastX = x;
                lastY = y;
                if (!paint(x, y) && SystemClock.uptimeMillis() - lastMissAt > 700) {
                    lastMissAt = SystemClock.uptimeMillis();
                    pulse = 0;                       // the road's hint dot pulses big
                    playBlip(660, 60, 0.2);          // "over here!"
                }
            } else if (a == MotionEvent.ACTION_MOVE) {
                if (lastX < 0) {            // finger held down through a new road: start here
                    lastX = x;
                    lastY = y;
                    paint(x, y);
                    return true;
                }
                // Fill in along the whole finger movement, so a fast swipe leaves no gaps.
                float dx = x - lastX, dy = y - lastY;
                int steps = Math.max(1, (int) (Math.hypot(dx, dy) / dpf(10)));
                for (int s = 1; s <= steps; s++) paint(lastX + dx * s / steps, lastY + dy * s / steps);
                lastX = x;
                lastY = y;
            }
            return true;
        }

        /** Colour every road sample near (x, y). Returns true if the finger is on the road. */
        private boolean paint(float x, float y) {
            float tol = roadPaint.getStrokeWidth() / 2f + dpf(40);   // very forgiving
            float tol2 = tol * tol;
            boolean onRoad = false;
            int nearest = -1;
            float nearestD = Float.MAX_VALUE;
            int fresh = 0;
            for (int i = 0; i <= N; i++) {
                float[] p = path.get(i);
                float d = (p[0] - x) * (p[0] - x) + (p[1] - y) * (p[1] - y);
                if (d <= tol2) {
                    onRoad = true;
                    if (d < nearestD) { nearestD = d; nearest = i; }
                    if (!covered[i]) { covered[i] = true; coveredCount++; fresh++; }
                }
            }
            if (nearest >= 0) friendAt = nearest;          // the friend rides under the finger
            if (fresh > 0) {
                lastTouchAt = SystemClock.uptimeMillis();
                if (rnd.nextInt(3) == 0) {
                    sparks.add(new float[]{x, y, (rnd.nextFloat() - 0.5f) * dpf(2f),
                            -rnd.nextFloat() * dpf(2f), 10 + rnd.nextFloat() * 8});
                }
                float frac = coveredCount / (float) (N + 1);
                int step = (int) (frac / DONE_AT * 8);      // 8 rising notes on the way to done
                if (step > lastStep && frac < DONE_AT) {
                    lastStep = step;
                    buzz(8);
                    playMarimba(penta(step), 0.4, 0);
                }
                if (frac >= DONE_AT) complete();
            }
            return onRoad;
        }

        private void complete() {
            java.util.Arrays.fill(covered, true);   // the last gaps fill themselves in
            coveredCount = N + 1;
            friendAt = N;
            doneAt = SystemClock.uptimeMillis();
            float[] end = path.get(N);
            for (int i = 0; i < 24; i++) {
                double a = rnd.nextDouble() * Math.PI * 2;
                float sp = dpf(2f) + rnd.nextFloat() * dpf(4f);
                sparks.add(new float[]{end[0], end[1],
                        (float) Math.cos(a) * sp, (float) Math.sin(a) * sp - dpf(1f),
                        34 + rnd.nextFloat() * 22});
            }
            playFanfare();
            buzz(25);
            roundDone();
        }

        private void nextShape() {
            shape++;
            colorIdx = (colorIdx + 1 + rnd.nextInt(palette.length - 1)) % palette.length;
            doneAt = 0;
            lastX = lastY = -1;
            buildPath(getWidth(), getHeight());
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
            if (path.size() < 2) return;
            long now = SystemClock.uptimeMillis();
            int col = palette[colorIdx];

            // The road, with a dotted centre line.
            c.drawPath(road, roadPaint);
            c.drawPath(road, linePaint);

            // Coloured-in stretches.
            ink.reset();
            boolean inRun = false;
            for (int i = 0; i <= N; i++) {
                float[] p = path.get(i);
                if (covered[i]) {
                    if (!inRun) { ink.moveTo(p[0], p[1]); inRun = true; }
                    else ink.lineTo(p[0], p[1]);
                } else {
                    inRun = false;
                }
            }
            inkPaint.setColor(col);
            c.drawPath(ink, inkPaint);

            // Three stars fill up with the colour: quiet progress for the grown-up watching.
            float frac = Math.min(1f, coveredCount / (float) (N + 1) / DONE_AT);
            for (int i = 0; i < 3; i++) {
                progPaint.setColor(frac >= (i + 1) / 3f - 0.001f ? col : 0x55A79478);
                c.drawText("★", getWidth() - dpf(150) + i * dpf(44), dpf(150), progPaint);
            }

            // Before any colouring (or after a quiet spell), a big pulsing dot says "start here".
            boolean idle = coveredCount == 0 || now - lastTouchAt > 2500;
            if (doneAt == 0 && idle) {
                int hint = 0;
                while (hint < N && covered[hint]) hint++;
                float[] p = path.get(hint);
                float pr = dpf(20) + dpf(6) * (float) Math.abs(Math.sin(pulse));
                dotPaint.setColor(Color.WHITE);
                c.drawCircle(p[0], p[1], pr + dpf(7), dotPaint);
                dotPaint.setColor(col);
                c.drawCircle(p[0], p[1], pr, dotPaint);
            }

            // The treat waits at the end of the road (and pops when the road is done).
            float[] end = path.get(N);
            float treat = dp(64);
            if (doneAt > 0) {
                float k = Math.min(1f, (now - doneAt) / 600f);
                treat *= 1f + (float) Math.sin(k * Math.PI) * 0.8f;
            } else {
                treat *= 1f + 0.06f * (float) Math.sin(now / 260.0);
            }
            emojiPaint.setTextSize(treat);
            String[] pair = friends[shape % friends.length];
            c.drawText(pair[1], end[0], end[1] + treat * 0.35f, emojiPaint);

            // The friend rides along under the finger (sits at the start until touched).
            float[] f = path.get(Math.max(0, Math.min(N, friendAt)));
            float hop = (float) Math.abs(Math.sin(now / 160.0)) * dpf(6);
            float fs = dp(60);
            emojiPaint.setTextSize(fs);
            if (!(doneAt > 0 && friendAt == N)) {
                c.drawText(pair[0], f[0], f[1] + fs * 0.35f - hop, emojiPaint);
            }

            for (float[] s : sparks) {
                int a = (int) Math.max(0, Math.min(255, s[4] * 7));
                dotPaint.setColor(Color.argb(a, Color.red(col), Color.green(col), Color.blue(col)));
                c.drawCircle(s[0], s[1], dpf(4), dotPaint);
            }
        }
    }

    // ---------------------------------------------------------------- Feed activity

    /**
     * Feed: drag fruit into the bear's mouth. Toddlers practise picking a target up, moving
     * it across the screen and letting go in the right place; the bear opens its mouth as a
     * fruit gets close, chomps and a fresh fruit appears. Endless, no score to lose.
     */
    private class FeedView extends View {
        private static final int HOME = 0, DRAG = 1, BACK = 2;
        private final ArrayList<float[]> items = new ArrayList<>();
        // item: x, y, homeX, homeY, bob, state, emoji
        private final ArrayList<float[]> sparks = new ArrayList<>(); // x, y, vx, vy, life
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint emoji = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random();
        private final String[] fruit = {"🍎", "🍌", "🍓", "🍇", "🍊"};
        private float bearX, bearY, bearR, mouthY, mouthR;
        private float mouthOpen, mouthTarget;
        private int dragIdx = -1;
        private float dragOffX, dragOffY;
        private long blinkAt, blinkUntil;
        private long chompAt, tickleAt;
        private float phase;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                long now = SystemClock.uptimeMillis();
                phase += 0.06f;
                mouthOpen += (mouthTarget - mouthOpen) * 0.18f;
                for (int i = 0; i < items.size(); i++) {
                    float[] it = items.get(i);
                    if (it[5] == HOME) {
                        it[1] = it[3] + dpf(3) * (float) Math.sin(phase + it[4]);
                    } else if (it[5] == BACK) {
                        it[0] += (it[2] - it[0]) * 0.22f;
                        it[1] += (it[3] - it[1]) * 0.22f;
                        if (Math.abs(it[0] - it[2]) < dpf(2) && Math.abs(it[1] - it[3]) < dpf(2)) {
                            it[0] = it[2];
                            it[1] = it[3];
                            it[5] = HOME;
                        }
                    }
                }
                for (int i = sparks.size() - 1; i >= 0; i--) {
                    float[] s = sparks.get(i);
                    s[0] += s[2];
                    s[1] += s[3];
                    s[3] += dpf(0.45f);
                    s[4] -= 1.5f;
                    if (s[4] <= 0) sparks.remove(i);
                }
                if (now > blinkAt + 2600 + rnd.nextInt(1800)) {
                    blinkAt = now;
                    blinkUntil = now + 130;
                }
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        FeedView(Context c) {
            super(c);
            emoji.setTextAlign(Paint.Align.CENTER);
            emoji.setTextSize(dp(56));
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                    0xFFFFF3E2, 0xFFFFE2C4, Shader.TileMode.CLAMP));
            bearR = Math.min(w * 0.30f, dpf(150));
            bearX = w / 2f;
            bearY = h * 0.32f;
            mouthY = bearY + bearR * 0.42f;
            mouthR = bearR * 0.42f;
            items.clear();
            for (int i = 0; i < 4; i++) {
                float hx = w * (0.16f + 0.226f * i) + (rnd.nextFloat() - 0.5f) * dpf(18);
                float hy = h - dpf(170) + (rnd.nextFloat() - 0.5f) * dpf(16);
                items.add(new float[]{hx, hy, hx, hy, rnd.nextFloat() * 6.28f,
                        HOME, rnd.nextInt(fruit.length)});
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float best = dpf(90);
                    dragIdx = -1;
                    for (int i = items.size() - 1; i >= 0; i--) {
                        float[] it = items.get(i);
                        float dx = it[0] - e.getX(), dy = it[1] - e.getY();
                        float d = (float) Math.sqrt(dx * dx + dy * dy);
                        if (d < best) {
                            best = d;
                            dragIdx = i;
                            dragOffX = it[0] - e.getX();
                            dragOffY = it[1] - e.getY();
                        }
                    }
                    if (dragIdx >= 0) {
                        items.get(dragIdx)[5] = DRAG;
                        buzz(8);
                        playPickUp();
                    } else {
                        // Poking the bear itself: it wiggles and giggles.
                        float dx = e.getX() - bearX, dy = e.getY() - bearY;
                        if (dx * dx + dy * dy < bearR * bearR * 1.1f
                                && SystemClock.uptimeMillis() - tickleAt > 500) {
                            tickleAt = SystemClock.uptimeMillis();
                            buzz(15);
                            playGiggle();
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (dragIdx >= 0) {
                        float[] it = items.get(dragIdx);
                        it[0] = e.getX() + dragOffX;
                        it[1] = e.getY() + dragOffY;
                        float dx = it[0] - bearX, dy = it[1] - mouthY;
                        float want = Math.sqrt(dx * dx + dy * dy) < dpf(200) ? 1f : 0f;
                        if (want > 0 && mouthTarget == 0) playSweep(330, 470, 240, 0.22, 7); // "aah!"
                        mouthTarget = want;
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    mouthTarget = 0;
                    if (dragIdx >= 0) {
                        float[] it = items.get(dragIdx);
                        float dx = it[0] - bearX, dy = it[1] - mouthY;
                        if (Math.sqrt(dx * dx + dy * dy) < mouthR * 2.1f) {
                            eat(dragIdx);
                        } else {
                            it[5] = BACK;
                            playPutBack();
                        }
                        dragIdx = -1;
                    }
                    break;
                }
            }
            invalidate();
            return true;
        }

        private void eat(int idx) {
            float[] it = items.get(idx);
            float mx = bearX, my = mouthY;
            for (int i = 0; i < 12; i++) {
                double a = rnd.nextDouble() * Math.PI * 2;
                float sp = dpf(1.5f) + rnd.nextFloat() * dpf(3f);
                sparks.add(new float[]{mx, my,
                        (float) Math.cos(a) * sp, (float) Math.sin(a) * sp, 26 + rnd.nextFloat() * 14});
            }
            chompAt = SystemClock.uptimeMillis();
            playNom();
            playMarimba(783.99, 0.35, 360);    // happy "mmm!" after the chew
            playMarimba(1046.5, 0.35, 460);
            buzz(18);
            roundDone();                       // the bear is full after a dozen fruits
            // The eaten fruit reappears at a fresh spot at the bottom after a moment.
            handler.postDelayed(() -> {
                // Pick a lane that no other fruit is using, so they never pile up.
                int slot = -1;
                for (int s = 0; s < 4; s++) {
                    float sx = getWidth() * (0.16f + 0.226f * s);
                    boolean taken = false;
                    for (float[] o : items) {
                        if (Math.abs(o[2] - sx) < dpf(50)) { taken = true; break; }
                    }
                    if (!taken) { slot = s; break; }
                }
                if (slot < 0) slot = rnd.nextInt(4);
                it[2] = getWidth() * (0.16f + 0.226f * slot) + (rnd.nextFloat() - 0.5f) * dpf(12);
                it[3] = getHeight() - dpf(150) + (rnd.nextFloat() - 0.5f) * dpf(24);
                it[0] = it[2];
                it[1] = it[3];
                it[5] = HOME;
                it[6] = rnd.nextInt(fruit.length);
                it[4] = rnd.nextFloat() * 6.28f;
                if (!items.contains(it)) items.add(it); // put it back on the table
                invalidate();
            }, 320);
            items.remove(idx);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

            long now = SystemClock.uptimeMillis();
            boolean blinking = now < blinkUntil;
            float chomp = now - chompAt < 180 ? (float) Math.sin((now - chompAt) / 180f * Math.PI) : 0;
            // Tickled: the whole bear wobbles side to side for a moment.
            int bearSave = c.save();
            if (now - tickleAt < 520) {
                float k = (now - tickleAt) / 520f;
                c.rotate((float) Math.sin(k * Math.PI * 5) * 7f * (1f - k), bearX, bearY + bearR);
                blinking = true;   // eyes squeeze shut while giggling
            }

            // ears
            paint.setColor(0xFFB9764A);
            c.drawCircle(bearX - bearR * 0.62f, bearY - bearR * 0.60f, bearR * 0.34f, paint);
            c.drawCircle(bearX + bearR * 0.62f, bearY - bearR * 0.60f, bearR * 0.34f, paint);
            paint.setColor(0xFFE8B491);
            c.drawCircle(bearX - bearR * 0.62f, bearY - bearR * 0.60f, bearR * 0.20f, paint);
            c.drawCircle(bearX + bearR * 0.62f, bearY - bearR * 0.60f, bearR * 0.20f, paint);

            // head
            paint.setColor(0xFFC98A5B);
            c.drawCircle(bearX, bearY + chomp * dpf(4), bearR, paint);

            // muzzle
            RectF muzzle = new RectF(bearX - bearR * 0.56f, bearY + bearR * 0.04f,
                    bearX + bearR * 0.56f, bearY + bearR * 0.80f);
            paint.setColor(0xFFF3DCC4);
            c.drawOval(muzzle, paint);

            // eyes (blink into a line)
            paint.setColor(0xFF3D2A1E);
            float eyeY = bearY - bearR * 0.22f;
            float eyeX = bearR * 0.34f;
            if (blinking) {
                paint.setStrokeWidth(dpf(5));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStyle(Paint.Style.STROKE);
                c.drawLine(bearX - eyeX - dpf(8), eyeY, bearX - eyeX + dpf(8), eyeY, paint);
                c.drawLine(bearX + eyeX - dpf(8), eyeY, bearX + eyeX + dpf(8), eyeY, paint);
                paint.setStyle(Paint.Style.FILL);
            } else {
                c.drawCircle(bearX - eyeX, eyeY, bearR * 0.075f, paint);
                c.drawCircle(bearX + eyeX, eyeY, bearR * 0.075f, paint);
            }

            // nose
            paint.setColor(0xFF5A3A28);
            c.drawCircle(bearX, bearY + bearR * 0.30f, bearR * 0.11f, paint);

            // mouth: a smiling line that opens into a hungry "O" as a fruit approaches
            float open = mouthOpen;
            float mw = bearR * 0.30f;
            float mh = bearR * (0.05f + 0.20f * open);
            RectF mouth = new RectF(bearX - mw, mouthY - mh, bearX + mw, mouthY + mh);
            paint.setColor(0xFF4A2A1E);
            if (open < 0.12f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dpf(6));
                paint.setStrokeCap(Paint.Cap.ROUND);
                RectF smile = new RectF(bearX - mw * 0.9f, mouthY - mh * 2f,
                        bearX + mw * 0.9f, mouthY + mh * 3f);
                c.drawArc(smile, 20, 140, false, paint);
                paint.setStyle(Paint.Style.FILL);
            } else {
                c.drawOval(mouth, paint);
                paint.setColor(0xFFD96C6C);
                c.drawOval(new RectF(bearX - mw * 0.6f, mouthY + mh * 0.15f,
                        bearX + mw * 0.6f, mouthY + mh * 0.95f), paint);
            }

            // cheeks
            paint.setColor(0x33FF7A7A);
            c.drawCircle(bearX - bearR * 0.66f, bearY + bearR * 0.20f, bearR * 0.13f, paint);
            c.drawCircle(bearX + bearR * 0.66f, bearY + bearR * 0.20f, bearR * 0.13f, paint);

            c.restoreToCount(bearSave);

            // fruit
            for (float[] it : items) {
                float size = it[5] == DRAG ? dp(92) : dp(76);   // big, easy-to-grab fruit
                emoji.setTextSize(size);
                if (it[5] == DRAG) {
                    paint.setColor(0x2A000000);
                    c.drawCircle(it[0], it[1] + dpf(8), dpf(46), paint);
                }
                c.drawText(fruit[(int) it[6]], it[0], it[1] + size * 0.36f, emoji);
            }

            for (float[] s : sparks) {
                int a = (int) Math.max(0, Math.min(255, s[4] * 7));
                paint.setColor(Color.argb(a, 255, 214, 90));
                c.drawCircle(s[0], s[1], dpf(3.5f), paint);
            }
        }
    }

    // ---------------------------------------------------------------- Stack activity

    /**
     * Stack: a block slides across the top; tap to drop it onto the tower. Landing near the
     * block below nudges it into place (forgiving "magnet"), a big miss makes it topple away
     * and you simply try again. Eight blocks and the tower celebrates. Aim + timing practice.
     */
    private class StackView extends View {
        private static final int MOVING = 0, FALLING = 1, TOPPLED = 2, DONE = 3;
        // block: centerX, topY, width, colour
        private final ArrayList<float[]> blocks = new ArrayList<>();
        private final ArrayList<float[]> sparks = new ArrayList<>(); // x, y, vx, vy, life, rgb
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hud = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint guideLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path guidePath = new Path();
        private final Random rnd = new Random();
        private final int[] palette = {0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4,
                0xFF6A4C93, 0xFF4CC9F0};
        private static final int MAX_BLOCKS = 8;
        private float blockW, blockH, baseY, mvW;
        private float mvX, mvY, mvVx, fallVy, toppleVx;
        private int mvColor;
        private int state = MOVING;
        private int streak;
        private long doneAt, perfectAt;
        private float perfectX;
        private float shake;
        private float phase;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                long now = SystemClock.uptimeMillis();
                phase += 0.05f;
                float dt = 0.016f;
                if (state == MOVING) {
                    mvX += mvVx * dt;
                    float minX = mvW / 2 + dpf(10), maxX = getWidth() - mvW / 2 - dpf(10);
                    if (mvX < minX) { mvX = minX; mvVx = Math.abs(mvVx); }
                    if (mvX > maxX) { mvX = maxX; mvVx = -Math.abs(mvVx); }
                } else if (state == FALLING) {
                    fallVy += dpf(5200) * dt;
                    mvY += fallVy * dt;
                    float targetY = blocks.get(blocks.size() - 1)[1] - blockH;
                    if (mvY >= targetY) {
                        mvY = targetY;
                        land();
                    }
                } else if (state == TOPPLED) {
                    fallVy += dpf(5200) * dt;
                    mvX += toppleVx * dt;
                    mvY += fallVy * dt;
                    if (mvY > getHeight() + blockH * 2) spawnMoving();
                }
                if (state == DONE && now - doneAt > 1500) reset();
                for (int i = sparks.size() - 1; i >= 0; i--) {
                    float[] s = sparks.get(i);
                    s[0] += s[2];
                    s[1] += s[3];
                    s[3] += dpf(0.5f);
                    s[4] -= 1.2f;
                    if (s[4] <= 0) sparks.remove(i);
                }
                if (shake > 0) shake *= 0.86f;
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        StackView(Context c) {
            super(c);
            hint.setTextAlign(Paint.Align.CENTER);
            hint.setTextSize(dp(17));
            hint.setColor(0x66000000);
            hud.setTextAlign(Paint.Align.RIGHT);
            hud.setTextSize(dp(24));
            hud.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
            hud.setColor(0xCC3A2E5C);
            guideLine.setStyle(Paint.Style.STROKE);
            guideLine.setStrokeWidth(dpf(3));
            guideLine.setStrokeCap(Paint.Cap.ROUND);
            guideLine.setPathEffect(new DashPathEffect(new float[]{dpf(7), dpf(9)}, 0));
            guideLine.setColor(0x664A3B63);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                    0xFFEFF8FF, 0xFFD9EEFF, Shader.TileMode.CLAMP));
            blockW = Math.min(w * 0.44f, dpf(220));
            baseY = h - dpf(130);
            // Every block, plus the one sliding above, must fit below the Home button (landscape).
            blockH = Math.min(dpf(54), (baseY - dpf(110) - dpf(72)) / (MAX_BLOCKS + 1f));
            reset();
        }

        private void reset() {
            blocks.clear();
            blocks.add(new float[]{getWidth() / 2f, baseY - blockH, blockW, 0});
            streak = 0;
            perfectAt = 0;
            spawnMoving();
        }

        /** Blocks get a little slimmer as the tower grows: gentle challenge, pyramid look. */
        private float widthForLevel(int level) {
            return Math.max(blockW * 0.62f, blockW * (float) Math.pow(0.94f, level));
        }

        private void spawnMoving() {
            state = MOVING;
            mvColor = 1 + rnd.nextInt(palette.length - 1);
            mvW = widthForLevel(blocks.size());
            mvY = blocks.get(blocks.size() - 1)[1] - blockH - dpf(110);
            mvX = dpf(30) + mvW / 2 + rnd.nextFloat() * Math.max(1, getWidth() - mvW - dpf(60));
            // Slow enough for toddler reflexes; creeps up a little as the tower grows.
            float speed = dpf(150) + blocks.size() * dpf(18);
            mvVx = rnd.nextBoolean() ? speed : -speed;
            fallVy = 0;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && state == MOVING) {
                state = FALLING;
                fallVy = dpf(900);
                buzz(10);
                playSweep(760, 420, 120, 0.25, 0);   // "wheee" as it drops
                invalidate();
            }
            return true;
        }

        private void land() {
            float[] top = blocks.get(blocks.size() - 1);
            float dx = mvX - top[0];
            if (Math.abs(dx) <= top[2] * 0.9f) {
                // Forgiving magnet: settle most of the way onto the block below.
                float nx = top[0] + dx * 0.18f;
                nx = Math.max(mvW / 2 + dpf(8),
                        Math.min(getWidth() - mvW / 2 - dpf(8), nx));
                float ny = top[1] - blockH;
                blocks.add(new float[]{nx, ny, mvW, mvColor});
                boolean perfect = Math.abs(dx) < dpf(14);
                shake = dpf(perfect ? 8 : 4);
                if (perfect) {
                    streak++;
                    perfectAt = SystemClock.uptimeMillis();
                    perfectX = nx;
                    burst(nx, ny, 0xFFFFD65A);
                    playChime();
                    buzz(20);
                    if (streak >= 2) playMarimba(penta(Math.min(9, 4 + streak)), 0.35, 330);
                } else {
                    dust(nx, ny);
                    // Each block lands one note higher: the tower plays a scale as it grows.
                    playBlip(150, 60, 0.45);                       // wooden "clunk"
                    playMarimba(penta(blocks.size() - 2), 0.45, 0);
                    buzz(15);
                }
                if (blocks.size() >= MAX_BLOCKS) {
                    state = DONE;
                    doneAt = SystemClock.uptimeMillis();
                    // the top of the finished tower erupts in colour
                    float[] t = blocks.get(blocks.size() - 1);
                    for (int i = 0; i < 5; i++) {
                        burst(t[0] + (rnd.nextFloat() - 0.5f) * t[2],
                                t[1] - rnd.nextFloat() * dpf(60),
                                palette[1 + rnd.nextInt(palette.length - 1)]);
                    }
                    playFanfare();
                    buzz(40);
                    roundDone();
                } else {
                    spawnMoving();
                }
            } else {
                // A real miss topples away; the tower stays, so trying again is safe.
                state = TOPPLED;
                streak = 0;
                toppleVx = dx > 0 ? dpf(700) : -dpf(700);
                fallVy = 0;
                shake = dpf(12);
                buzz(25);
                playBoing();   // a silly boing, not a "you failed" buzzer
            }
        }

        private void burst(float x, float y, int rgb) {
            for (int i = 0; i < 16; i++) {
                double a = rnd.nextDouble() * Math.PI * 2;
                float sp = dpf(1.5f) + rnd.nextFloat() * dpf(3.2f);
                sparks.add(new float[]{x, y,
                        (float) Math.cos(a) * sp, (float) Math.sin(a) * sp,
                        24 + rnd.nextFloat() * 16, rgb});
            }
        }

        /** A puff of grey dust under a normal landing. */
        private void dust(float x, float y) {
            for (int i = 0; i < 8; i++) {
                double a = Math.PI + (rnd.nextFloat() - 0.5f) * 1.6;
                float sp = dpf(0.8f) + rnd.nextFloat() * dpf(1.6f);
                sparks.add(new float[]{x + (rnd.nextFloat() - 0.5f) * mvW * 0.6f, y + blockH,
                        (float) Math.cos(a) * sp, -Math.abs((float) Math.sin(a)) * sp,
                        14 + rnd.nextFloat() * 10, 0xFFB7A98F});
            }
        }

        private void roundRect(Canvas c, float cx, float top, float w, float h, int color) {
            RectF r = new RectF(cx - w / 2, top, cx + w / 2, top + h);
            paint.setColor(color);
            c.drawRoundRect(r, dpf(14), dpf(14), paint);
            // soft top highlight + bottom shade
            RectF glossy = new RectF(r.left + dpf(6), r.top + dpf(5),
                    r.right - dpf(6), r.top + dpf(17));
            paint.setColor(0x40FFFFFF);
            c.drawRoundRect(glossy, dpf(8), dpf(8), paint);
            RectF shade = new RectF(r.left, r.bottom - dpf(9), r.right, r.bottom);
            paint.setColor(0x22000000);
            c.drawRoundRect(shade, dpf(8), dpf(8), paint);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

            // table platform
            float pw = Math.min(getWidth() * 0.94f, dpf(620));
            RectF table = new RectF(getWidth() / 2f - pw / 2, baseY + dpf(6),
                    getWidth() / 2f + pw / 2, baseY + dpf(30));
            paint.setColor(0xFFB9D6F0);
            c.drawRoundRect(table, dpf(16), dpf(16), paint);

            // drop guide: a quiet dashed line showing where the block will land
            if (state == MOVING) {
                float[] top = blocks.get(blocks.size() - 1);
                guidePath.reset();
                guidePath.moveTo(mvX, mvY + blockH + dpf(4));
                guidePath.lineTo(mvX, top[1] - dpf(4));
                c.drawPath(guidePath, guideLine);
            }

            // tower (with a little shake after a landing)
            float sx = (float) Math.sin(phase * 40) * shake;
            for (float[] b : blocks) {
                roundRect(c, b[0] + sx, b[1], b[2], blockH, palette[(int) b[3]]);
            }

            // the block being dropped / toppling
            roundRect(c, mvX, mvY, mvW, blockH, palette[mvColor]);

            for (float[] s : sparks) {
                int a = (int) Math.max(0, Math.min(255, s[4] * 7));
                paint.setColor(Color.argb(a, Color.red((int) s[5]),
                        Color.green((int) s[5]), Color.blue((int) s[5])));
                c.drawCircle(s[0], s[1], dpf(3.5f), paint);
            }

            // height counter, top-right (the Home button keeps the top-left)
            String hudText = (blocks.size() - 1) + " / " + (MAX_BLOCKS - 1);
            c.drawText(hudText, getWidth() - dpf(40), dpf(128), hud);

            if (state == MOVING && blocks.size() <= 1) {
                c.drawText("Tap to drop", getWidth() / 2f, dpf(64), hint);
            }

            // a perfect drop pops a word that floats up and fades
            if (perfectAt > 0) {
                long now = SystemClock.uptimeMillis();
                float k = (now - perfectAt) / 800f;
                if (k < 1f) {
                    paint.setTextAlign(Paint.Align.CENTER);
                    paint.setTextSize(dp(26) * (1f + 0.15f * k));
                    paint.setColor(Color.argb((int) ((1f - k) * 220), 184, 116, 10));
                    String word = streak >= 4 ? "AMAZING!" : streak >= 2 ? "GREAT!" : "PERFECT!";
                    c.drawText(word, perfectX, dpf(170) - dpf(50) * k, paint);
                } else {
                    perfectAt = 0;
                }
            }

            if (state == DONE) {
                float k = Math.min(1f, (SystemClock.uptimeMillis() - doneAt) / 260f);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setTextSize(dp(40) * (0.6f + 0.4f * k));
                paint.setColor(0xCC000000);
                c.drawText("🎉", getWidth() / 2f, dpf(120), paint);
            }
        }
    }

    // ---------------------------------------------------------------- Sort activity

    /**
     * Sort: drag each ball into the cup of its own colour. A wrong cup just bounces the ball
     * home — there is no failure state. Colour recognition + controlled drag practice; a full
     * set sparkles, chimes and deals a fresh, shuffled round.
     */
    private class SortView extends View {
        private static final int FREE = 0, PLACED = 1, HOME = 2; // HOME = returning bounce
        // ball: x, y, homeX, homeY, colour, state, cup
        private final ArrayList<float[]> balls = new ArrayList<>();
        private final ArrayList<float[]> sparks = new ArrayList<>(); // x, y, vx, vy, life, color
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random();
        private final int[] palette = {0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926,
                0xFF1982C4, 0xFF6A4C93, 0xFF4CC9F0};
        private int[] cupColors = {0, 1, 2};
        private float cupW, cupH, cupY, ballR;
        private int dragIdx = -1;
        private float dragOffX, dragOffY;
        private long doneAt;
        private float phase;
        private int hoverCup = -1;   // the cup the dragged ball is over (it lights up)

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                phase += 0.06f;
                for (float[] b : balls) {
                    if (b[5] == HOME) {
                        b[0] += (b[2] - b[0]) * 0.2f;
                        b[1] += (b[3] - b[1]) * 0.2f;
                        if (Math.abs(b[0] - b[2]) < dpf(2) && Math.abs(b[1] - b[3]) < dpf(2)) {
                            b[0] = b[2];
                            b[1] = b[3];
                            b[5] = FREE;
                        }
                    }
                }
                for (int i = sparks.size() - 1; i >= 0; i--) {
                    float[] s = sparks.get(i);
                    s[0] += s[2];
                    s[1] += s[3];
                    s[3] += dpf(0.5f);
                    s[4] -= 1.4f;
                    if (s[4] <= 0) sparks.remove(i);
                }
                if (doneAt > 0 && SystemClock.uptimeMillis() - doneAt > 1400) nextRound();
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        SortView(Context c) {
            super(c);
            hintPaint.setTextAlign(Paint.Align.CENTER);
            hintPaint.setTextSize(dp(17));
            hintPaint.setColor(0x66000000);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                    0xFFF6F2FF, 0xFFE5D9F5, Shader.TileMode.CLAMP));
            cupW = Math.min(w * 0.26f, dpf(150));
            cupH = dpf(104);
            cupY = h - dpf(150);
            ballR = dpf(42);
            nextRound();
        }

        private void nextRound() {
            doneAt = 0;
            sparks.clear();
            // Pick three different colours for the cups.
            int a = rnd.nextInt(palette.length);
            int b, c;
            do { b = rnd.nextInt(palette.length); } while (b == a);
            do { c = rnd.nextInt(palette.length); } while (c == a || c == b);
            cupColors = new int[]{a, b, c};
            // Balls get the same three colours in a shuffled order, resting at the top.
            ArrayList<Integer> shuffled = new ArrayList<>();
            shuffled.add(0); shuffled.add(1); shuffled.add(2);
            for (int i = shuffled.size() - 1; i > 0; i--) {
                int j = rnd.nextInt(i + 1);
                Integer tmp = shuffled.get(i);
                shuffled.set(i, shuffled.get(j));
                shuffled.set(j, tmp);
            }
            balls.clear();
            for (int i = 0; i < 3; i++) {
                float hx = getWidth() * (0.2f + 0.3f * i);
                float hy = getHeight() * 0.30f;
                balls.add(new float[]{hx, hy, hx, hy,
                        cupColors[shuffled.get(i)], FREE, -1});
            }
            invalidate();
        }

        private float cupX(int i) {
            return getWidth() * (0.2f + 0.3f * i);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (doneAt > 0) return true;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float best = dpf(70);
                    dragIdx = -1;
                    for (int i = balls.size() - 1; i >= 0; i--) {
                        float[] b = balls.get(i);
                        if (b[5] == PLACED) continue;
                        float dx = b[0] - e.getX(), dy = b[1] - e.getY();
                        float d = (float) Math.sqrt(dx * dx + dy * dy);
                        if (d < best) {
                            best = d;
                            dragIdx = i;
                            dragOffX = b[0] - e.getX();
                            dragOffY = b[1] - e.getY();
                        }
                    }
                    if (dragIdx >= 0) {
                        balls.get(dragIdx)[5] = FREE;
                        buzz(8);
                        playPickUp();
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (dragIdx >= 0) {
                        float[] b = balls.get(dragIdx);
                        b[0] = e.getX() + dragOffX;
                        b[1] = e.getY() + dragOffY;
                        int over = cupUnder(b);
                        if (over != hoverCup && over >= 0) playBlip(880, 40, 0.15); // "ding?"
                        hoverCup = over;
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (dragIdx >= 0) {
                        float[] b = balls.get(dragIdx);
                        int hit = cupUnder(b);
                        hoverCup = -1;
                        if (hit >= 0 && cupColors[hit] == (int) b[4]) {
                            b[5] = PLACED;
                            b[6] = hit;
                            b[0] = cupX(hit);
                            b[1] = cupY + cupH * 0.42f;
                            playMarimba(penta(1 + hit * 2), 0.5, 0);   // "plonk" into the cup
                            playMarimba(penta(3 + hit * 2), 0.4, 110);
                            buzz(14);
                            if (b[5] == PLACED) {
                                boolean all = true;
                                for (float[] o : balls) if (o[5] != PLACED) all = false;
                                if (all) win();
                            }
                        } else if (hit >= 0) {
                            // Wrong cup: a soft "uh-oh" and the ball hops home. Never a buzzer.
                            playBlipAt(440, 110, 0.3, 0);
                            playBlipAt(370, 150, 0.3, 130);
                            buzz(20);
                            b[5] = HOME;
                        } else {
                            b[5] = HOME; // dropped in the air: gently returns
                            playPutBack();
                        }
                        dragIdx = -1;
                    }
                    break;
                }
                default:
                    break;
            }
            invalidate();
            return true;
        }

        private void win() {
            doneAt = SystemClock.uptimeMillis();
            for (int i = 0; i < 3; i++) {
                for (int s = 0; s < 10; s++) {
                    double a = rnd.nextDouble() * Math.PI * 2;
                    float sp = dpf(1.5f) + rnd.nextFloat() * dpf(3f);
                    sparks.add(new float[]{cupX(i), cupY - dpf(20),
                            (float) Math.cos(a) * sp, (float) Math.sin(a) * sp - dpf(1.5f),
                            24 + rnd.nextFloat() * 14, palette[cupColors[i]]});
                }
            }
            playFanfare();
            buzz(25);
            roundDone();
        }

        /** Which cup (if any) a ball is over; generous so a near-miss still counts. */
        private int cupUnder(float[] b) {
            int hit = -1;
            for (int i = 0; i < 3; i++) {
                float dx = b[0] - cupX(i), dy = b[1] - (cupY + cupH * 0.4f);
                if (Math.sqrt(dx * dx + dy * dy) < cupW * 0.7f) hit = i;
            }
            return hit;
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

            // cups
            for (int i = 0; i < 3; i++) {
                int col = palette[cupColors[i]];
                float x = cupX(i);
                RectF body = new RectF(x - cupW / 2, cupY, x + cupW / 2, cupY + cupH);
                if (i == hoverCup) {   // glow halo under the cup the ball is hovering over
                    paint.setColor(0x80FFFFFF);
                    float g = dpf(10) + dpf(4) * (float) Math.sin(phase * 3);
                    c.drawRoundRect(new RectF(body.left - g, body.top - g, body.right + g,
                            body.bottom + g), dpf(32), dpf(32), paint);
                }
                paint.setColor(col);
                c.drawRoundRect(body, dpf(26), dpf(26), paint);
                // opening
                paint.setColor(0x66000000);
                c.drawOval(new RectF(x - cupW * 0.38f, cupY - dpf(8),
                        x + cupW * 0.38f, cupY + dpf(16)), paint);
                paint.setColor(0x59FFFFFF);
                c.drawOval(new RectF(x - cupW * 0.34f, cupY - dpf(5),
                        x + cupW * 0.34f, cupY + dpf(10)), paint);
            }

            // balls
            for (float[] b : balls) {
                int col = palette[(int) b[4]];
                float r = b[5] == PLACED ? ballR * 0.72f : ballR;
                if (b[5] != PLACED) {
                    paint.setColor(0x2A000000);
                    c.drawOval(new RectF(b[0] - r * 0.8f, b[1] + r * 0.82f,
                            b[0] + r * 0.8f, b[1] + r * 1.4f), paint);
                }
                paint.setColor(col);
                c.drawCircle(b[0], b[1], r, paint);
                paint.setColor(0x59FFFFFF);
                c.drawCircle(b[0] - r * 0.3f, b[1] - r * 0.35f, r * 0.32f, paint);
            }

            for (float[] s : sparks) {
                int a = (int) Math.max(0, Math.min(255, s[4] * 7));
                paint.setColor(Color.argb(a, Color.red((int) s[5]),
                        Color.green((int) s[5]), Color.blue((int) s[5])));
                c.drawCircle(s[0], s[1], dpf(3.5f), paint);
            }

            boolean anyPlaced = false;
            for (float[] b : balls) if (b[5] == PLACED) anyPlaced = true;
            if (!anyPlaced) {
                c.drawText("Match the colours", getWidth() / 2f, dpf(64), hintPaint);
            }
        }
    }

    // ---------------------------------------------------------------- Match activity

    /**
     * Match: face-down animal cards in pairs. It starts tiny (2 pairs = 4 big cards, right for
     * a 2-year-old) and adds a pair after each finished round, up to 6 pairs. Every animal has
     * its own note, so a pair also SOUNDS the same — memory by ear as well as by eye. Matches
     * stay open and bounce; misses turn back after a beat with a soft "hmm". No fail state.
     */
    private class MatchView extends View {
        private static final int MIN_PAIRS = 2, MAX_PAIRS = 6, MAX_CARDS = MAX_PAIRS * 2;
        private final String[] pool = {"🐶", "🐱", "🐰", "🦊", "🐸", "🐵", "🐷", "🐮", "🦁", "🐼"};
        private final int[] palette = {0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4,
                0xFF6A4C93, 0xFF4CC9F0};
        private final String[] faces = new String[MAX_PAIRS];   // this round's animals
        private final double[] voice = new double[MAX_PAIRS];   // ...and their notes
        private final int[] pairOf = new int[MAX_CARDS];
        private final boolean[] up = new boolean[MAX_CARDS];
        private final boolean[] solved = new boolean[MAX_CARDS];
        private final long[] upAt = new long[MAX_CARDS];
        private final long[] bounceAt = new long[MAX_CARDS];
        private final ArrayList<float[]> confetti = new ArrayList<>(); // x, y, vx, vy, life, color
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint emoji = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random();
        private int pairs = MIN_PAIRS, cards = MIN_PAIRS * 2, cols = 2, rows = 2;
        private float cardW, cardH, gap;
        private int first = -1;
        private int found;
        private boolean lock;
        private long doneAt;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                for (int i = confetti.size() - 1; i >= 0; i--) {
                    float[] s = confetti.get(i);
                    s[0] += s[2];
                    s[1] += s[3];
                    s[3] += dpf(0.25f);
                    s[4] -= 0.8f;
                    if (s[4] <= 0 || s[1] > getHeight()) confetti.remove(i);
                }
                if (doneAt > 0 && SystemClock.uptimeMillis() - doneAt > 2400) {
                    pairs = Math.min(MAX_PAIRS, pairs + 1);   // a little harder next time
                    newRound();
                }
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        MatchView(Context c) {
            super(c);
            emoji.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            bgPaint.setShader(new LinearGradient(0, 0, 0, h,
                    0xFFFFF0F4, 0xFFFFD9E4, Shader.TileMode.CLAMP));
            if (ow == 0) newRound(); else layoutCards();
        }

        /** Biggest cards that fit: try every column count, keep the one with the largest card. */
        private void layoutCards() {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            float availW = w - dpf(40), availH = h - dpf(150);   // clear of Home button / guards
            float best = 0;
            for (int c = 1; c <= cards; c++) {
                int r = (cards + c - 1) / c;
                float g = dpf(18);
                float cw = Math.min((availW - g * (c - 1)) / c,
                        ((availH - g * (r - 1)) / r) / 1.18f);
                if (cw > best + 0.5f) { best = cw; cols = c; rows = r; }
            }
            cardW = Math.min(best, dpf(230));
            cardH = cardW * 1.18f;
            gap = dpf(18);
        }

        private void newRound() {
            doneAt = 0;
            lock = false;
            first = -1;
            found = 0;
            confetti.clear();
            cards = pairs * 2;
            // Fresh animals each round, each with its own note from the pentatonic scale.
            ArrayList<Integer> pick = new ArrayList<>();
            for (int i = 0; i < pool.length; i++) pick.add(i);
            Collections.shuffle(pick, rnd);
            for (int p = 0; p < pairs; p++) {
                faces[p] = pool[pick.get(p)];
                voice[p] = penta(pick.get(p) % PENTA.length) / 2;
            }
            for (int i = 0; i < MAX_CARDS; i++) {
                pairOf[i] = i / 2;
                up[i] = false;
                solved[i] = false;
                upAt[i] = 0;
                bounceAt[i] = 0;
            }
            for (int i = cards - 1; i > 0; i--) {   // Fisher–Yates over the cards in play
                int j = rnd.nextInt(i + 1);
                int t = pairOf[i];
                pairOf[i] = pairOf[j];
                pairOf[j] = t;
            }
            layoutCards();
            invalidate();
        }

        private float cardX(int idx) {
            int row = idx / cols, col = idx % cols;
            int inRow = Math.min(cols, cards - row * cols);   // last row centred
            return getWidth() / 2f + (col - (inRow - 1) / 2f) * (cardW + gap);
        }

        private float cardY(int idx) {
            int row = idx / cols;
            float top = getHeight() * 0.5f + dpf(20) - (rows - 1) / 2f * (cardH + gap);
            return top + row * (cardH + gap);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
            if (doneAt > 0) return true;
            for (int idx = 0; idx < cards; idx++) {
                float dx = e.getX() - cardX(idx);
                float dy = e.getY() - cardY(idx);
                if (Math.abs(dx) < cardW / 2 + gap / 2 && Math.abs(dy) < cardH / 2 + gap / 2) {
                    tapCard(idx);
                    return true;
                }
            }
            return true;
        }

        private void tapCard(int idx) {
            if (lock || up[idx] || solved[idx]) {
                if (solved[idx]) {           // a found pair can be poked again for its sound
                    bounceAt[idx] = SystemClock.uptimeMillis();
                    playMarimba(voice[pairOf[idx]], 0.4, 0);
                }
                return;
            }
            buzz(10);
            up[idx] = true;
            upAt[idx] = SystemClock.uptimeMillis();
            playMarimba(voice[pairOf[idx]], 0.45, 0);   // the animal's own note
            if (first < 0) {
                first = idx;
                return;
            }
            int a = first, b = idx;
            first = -1;
            if (pairOf[a] == pairOf[b]) {
                solved[a] = solved[b] = true;
                found++;
                long now = SystemClock.uptimeMillis();
                bounceAt[a] = bounceAt[b] = now + 150;
                playMarimba(voice[pairOf[a]] * 2, 0.4, 180);   // the pair "answers" an octave up
                playChime();
                buzz(16);
                if (found >= pairs) winRound();
            } else {
                lock = true;
                playBlipAt(392, 120, 0.22, 380);   // soft "hmm-mm", then they flip back
                playBlipAt(330, 160, 0.22, 520);
                handler.postDelayed(() -> {
                    up[a] = false;
                    up[b] = false;
                    lock = false;
                    invalidate();
                }, 1000);
            }
        }

        private void winRound() {
            doneAt = SystemClock.uptimeMillis();
            for (int i = 0; i < 70; i++) {
                float x = rnd.nextFloat() * getWidth();
                confetti.add(new float[]{x, -dpf(20) - rnd.nextFloat() * dpf(120),
                        (rnd.nextFloat() - 0.5f) * dpf(2f), dpf(1.5f) + rnd.nextFloat() * dpf(2f),
                        60 + rnd.nextFloat() * 60, palette[rnd.nextInt(palette.length)]});
            }
            playFanfare();
            buzz(30);
            roundDone();
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
            long now = SystemClock.uptimeMillis();
            for (int idx = 0; idx < cards; idx++) {
                float cx = cardX(idx), cy = cardY(idx);
                float k = up[idx] || solved[idx]
                        ? (float) Math.min(1, (now - upAt[idx]) / 150f) : 1f;
                float bt = (now - bounceAt[idx]) / 380f;
                float bounce = bounceAt[idx] > 0 && bt >= 0 && bt < 1
                        ? (float) Math.sin(bt * Math.PI) * 0.12f : 0f;
                float w2 = cardW * k * (1f + bounce), h2 = cardH * (1f + (1f - k) * 0.3f) * (1f + bounce);
                RectF r = new RectF(cx - w2 / 2, cy - h2 / 2, cx + w2 / 2, cy + h2 / 2);
                paint.setColor(0x22000000);   // soft shadow
                c.drawRoundRect(new RectF(r.left, r.top + dpf(6), r.right, r.bottom + dpf(6)),
                        dpf(22) * k, dpf(22) * k, paint);
                if (solved[idx]) {
                    paint.setColor(0xFFB7EBC4);
                } else if (up[idx]) {
                    paint.setColor(0xFFFFFFFF);
                } else {
                    paint.setColor(0xFFEC407A);
                }
                c.drawRoundRect(r, dpf(22) * k, dpf(22) * k, paint);
                paint.setColor(solved[idx] ? 0x66FFFFFF : up[idx] ? 0x22FF407A : 0x33FFFFFF);
                RectF rim = new RectF(r.left + dpf(5) * k, r.top + dpf(5) * k,
                        r.right - dpf(5) * k, r.top + dpf(16) * k);
                c.drawRoundRect(rim, dpf(10) * k, dpf(10) * k, paint);
                if (up[idx] || solved[idx]) {
                    if (k > 0.6f) {
                        emoji.setTextSize(cardW * 0.56f * (1f + bounce));
                        c.drawText(faces[pairOf[idx]], cx, cy + cardW * 0.2f, emoji);
                    }
                } else {
                    emoji.setTextSize(cardW * 0.40f);
                    c.drawText("❓", cx, cy + cardW * 0.14f, emoji);
                }
            }
            for (float[] s : confetti) {
                int a = (int) Math.max(0, Math.min(255, s[4] * 4));
                paint.setColor(Color.argb(a, Color.red((int) s[5]),
                        Color.green((int) s[5]), Color.blue((int) s[5])));
                c.drawCircle(s[0], s[1], dpf(4.5f), paint);
            }
        }
    }

    // ---------------------------------------------------------------- Shapes (shape sorter)

    /**
     * Shapes: a toddler shape sorter. Three holes at the top, one chunky shape at the bottom;
     * drag it into the hole with the same outline. A wrong hole just shakes and the shape slides
     * home. Learning: shape matching (circle, square, triangle, star, heart). Six shapes, done.
     */
    private class ShapesView extends View {
        private final String[] NAMES = {"Circle", "Square", "Triangle", "Star", "Heart"};
        private final int[] COLORS = {0xFFFF595E, 0xFF1982C4, 0xFF8AC926, 0xFFFFCA3A, 0xFFFF7EB6};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hole = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final Random rnd = new Random();
        private final int[] holes = new int[3];
        private final ArrayList<float[]> sparks = new ArrayList<>(); // x, y, vx, vy, life, color
        private int piece, lastPiece = -1, pointer = -1, placedHole = -1;
        private float px, py, homeX, homeY, size, grabDx, grabDy, wiggle;
        private boolean placed;
        private long placedAt;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                if (pointer < 0 && !placed) {          // let go: glide home
                    px += (homeX - px) * 0.2f;
                    py += (homeY - py) * 0.2f;
                }
                wiggle *= 0.88f;
                stepSparks(sparks);
                if (placed && roundsLeft != 0 && SystemClock.uptimeMillis() - placedAt > 1400) newRound();
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        ShapesView(Context c) {
            super(c);
            hole.setColor(0x38000000);
            edge.setStyle(Paint.Style.STROKE);
            edge.setColor(0xCCFFFFFF);
            label.setTextAlign(Paint.Align.CENTER);
            label.setColor(0xFF5E5680);
            label.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            size = Math.min(w / 4.4f, (h - dpf(220)) / 2.4f);
            homeX = w / 2f;
            homeY = h - dpf(64) - size / 2f;
            edge.setStrokeWidth(dpf(4));
            label.setTextSize(dpf(16));
            if (ow == 0) newRound(); else { px = homeX; py = homeY; }
        }

        private float holeX(int i) { return getWidth() * (i + 1) / 4f; }
        private float holeY() { return dpf(128) + size * 0.6f; }

        private void newRound() {
            placed = false;
            placedHole = -1;
            ArrayList<Integer> all = new ArrayList<>();
            for (int i = 0; i < NAMES.length; i++) all.add(i);
            Collections.shuffle(all, rnd);
            for (int i = 0; i < 3; i++) holes[i] = all.get(i);
            int pick;
            do { pick = holes[rnd.nextInt(3)]; } while (pick == lastPiece);
            piece = lastPiece = pick;
            px = homeX;
            py = homeY + dpf(60);   // pops up from below
            pointer = -1;
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawColor(0xFFFFF4DE);
            for (int i = 0; i < 3; i++) {
                shapePath(path, holes[i], holeX(i), holeY(), size * 1.08f);
                c.drawPath(path, hole);
                c.drawText(NAMES[holes[i]], holeX(i), holeY() + size * 0.6f + dpf(22), label);
            }
            float x = placed ? holeX(placedHole) : px + wiggle * (float) Math.sin(SystemClock.uptimeMillis() / 28.0);
            float y = placed ? holeY() : py;
            float lift = (!placed && pointer >= 0) ? 1.08f : 1f;   // picked up: a little bigger
            shapePath(path, piece, x, y, size * lift);
            paint.setColor(COLORS[piece]);
            c.drawPath(path, paint);
            c.drawPath(path, edge);
            drawSparks(c, sparks, paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (placed) return true;
            int a = e.getActionMasked();
            switch (a) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (pointer >= 0) break;
                    int i = e.getActionIndex();
                    float x = e.getX(i), y = e.getY(i);
                    if (Math.hypot(x - px, y - py) < size * 0.8f) {   // generous grab
                        pointer = e.getPointerId(i);
                        grabDx = px - x;
                        grabDy = py - y;
                        playBlip(660, 50, 0.2);
                        buzz(10);
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (pointer < 0) break;
                    int i = e.findPointerIndex(pointer);
                    if (i < 0) break;
                    px = e.getX(i) + grabDx;
                    py = e.getY(i) + grabDy;
                    break;
                }
                case MotionEvent.ACTION_POINTER_UP:
                    if (e.getPointerId(e.getActionIndex()) != pointer) break;
                    // fall through: the dragging finger lifted
                case MotionEvent.ACTION_UP:
                    if (pointer < 0) break;
                    pointer = -1;
                    drop();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    pointer = -1;
                    break;
                default:
                    break;
            }
            return true;
        }

        private void drop() {
            for (int i = 0; i < 3; i++) {
                if (Math.hypot(px - holeX(i), py - holeY()) < size * 0.75f) {
                    if (holes[i] == piece) {
                        placed = true;
                        placedHole = i;
                        placedAt = SystemClock.uptimeMillis();
                        addBurst(sparks, holeX(i), holeY(), COLORS[piece], 24);
                        playMarimba(523.25, 0.4, 0);
                        playMarimba(659.25, 0.4, 110);
                        playMarimba(783.99, 0.4, 220);
                        buzz(25);
                        roundDone();
                    } else {
                        wiggle = dpf(14);
                        playBlipAt(392, 120, 0.22, 0);   // soft "hmm": try another hole
                        buzz(8);
                    }
                    return;
                }
            }
            playPutBack();   // dropped in the open: it slides home
        }
    }

    /** Outline of a sorter shape centred on (cx, cy), about s across. */
    private static void shapePath(Path p, int kind, float cx, float cy, float s) {
        p.reset();
        switch (kind) {
            case 0:
                p.addCircle(cx, cy, s * 0.5f, Path.Direction.CW);
                break;
            case 1:
                p.addRoundRect(new RectF(cx - s * 0.45f, cy - s * 0.45f, cx + s * 0.45f, cy + s * 0.45f),
                        s * 0.1f, s * 0.1f, Path.Direction.CW);
                break;
            case 2:
                p.moveTo(cx, cy - s * 0.5f);
                p.lineTo(cx + s * 0.52f, cy + s * 0.4f);
                p.lineTo(cx - s * 0.52f, cy + s * 0.4f);
                p.close();
                break;
            case 3:
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + i * Math.PI / 5;
                    float r = (i % 2 == 0) ? s * 0.54f : s * 0.23f;
                    float x = cx + (float) Math.cos(a) * r, y = cy + (float) Math.sin(a) * r;
                    if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                p.close();
                break;
            default:
                p.moveTo(cx, cy + s * 0.44f);
                p.cubicTo(cx - s * 0.78f, cy - s * 0.05f, cx - s * 0.36f, cy - s * 0.64f, cx, cy - s * 0.22f);
                p.cubicTo(cx + s * 0.36f, cy - s * 0.64f, cx + s * 0.78f, cy - s * 0.05f, cx, cy + s * 0.44f);
                p.close();
                break;
        }
    }

    // Shared little sparkle bursts for the new games: x, y, vx, vy, life, colour.
    private void addBurst(ArrayList<float[]> sparks, float x, float y, int color, int n) {
        Random r = new Random();
        for (int i = 0; i < n; i++) {
            double a = r.nextDouble() * Math.PI * 2;
            float sp = dpf(1.5f) + r.nextFloat() * dpf(3.5f);
            sparks.add(new float[]{x, y, (float) Math.cos(a) * sp, (float) Math.sin(a) * sp - dpf(1f),
                    26 + r.nextFloat() * 18, color});
        }
    }

    private void stepSparks(ArrayList<float[]> sparks) {
        for (int i = sparks.size() - 1; i >= 0; i--) {
            float[] s = sparks.get(i);
            s[0] += s[2];
            s[1] += s[3];
            s[3] += dpf(0.18f);
            s[4] -= 1f;
            if (s[4] <= 0) sparks.remove(i);
        }
    }

    private void drawSparks(Canvas c, ArrayList<float[]> sparks, Paint p) {
        for (float[] s : sparks) {
            p.setColor((int) s[5]);
            p.setAlpha((int) Math.min(255, s[4] * 8));
            c.drawCircle(s[0], s[1], dpf(5), p);
        }
        p.setAlpha(255);
    }

    // ---------------------------------------------------------------- Count (one, two, three)

    /**
     * Count: tap each thing once and it hops up wearing its number (1, 2, 3…) with a rising
     * note; when everything is counted, the big numeral and that many dots appear. One-to-one
     * counting (the first maths skill) and careful single taps. Five rounds: 1 up to 5 things.
     */
    private class CountView extends View {
        private final String[] ITEMS = {"🍎", "🍌", "🍓", "🥕", "🍊", "🐥", "⭐", "🎈"};
        private final int[] DOTS = {0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4, 0xFF6A4C93};
        private final Paint emoji = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint num = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fx = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random();
        private final ArrayList<float[]> things = new ArrayList<>(); // x, y, number (0 = not yet), tappedAt
        private final ArrayList<float[]> sparks = new ArrayList<>();
        private int round = -1, n, count, item = -1;
        private float r;
        private long doneAt, nopeAt;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                stepSparks(sparks);
                if (doneAt > 0 && roundsLeft != 0 && SystemClock.uptimeMillis() - doneAt > 2600) newRound();
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        CountView(Context c) {
            super(c);
            emoji.setTextAlign(Paint.Align.CENTER);
            num.setTextAlign(Paint.Align.CENTER);
            num.setColor(Color.WHITE);
            num.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
            big.setTextAlign(Paint.Align.CENTER);
            big.setColor(0xFF3A2E5C);
            big.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
            badge.setColor(0xFF7C4DFF);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (ow == 0) newRound(); else layoutThings();
        }

        private void newRound() {
            round++;
            n = Math.min(5, round + 1);
            count = 0;
            doneAt = 0;
            int pick;
            do { pick = rnd.nextInt(ITEMS.length); } while (pick == item);
            item = pick;
            things.clear();
            for (int i = 0; i < n; i++) things.add(new float[4]);
            layoutThings();
        }

        /** Spread the things over the play area: one row if they fit, otherwise two. */
        private void layoutThings() {
            int w = getWidth(), h = getHeight();
            if (w == 0 || things.isEmpty()) return;
            float top = dpf(190), bottom = h - dpf(70);
            int cols = n <= 3 || w > h ? n : 3;
            int rows = (n + cols - 1) / cols;
            float cellW = (w - dpf(40)) / cols, cellH = (bottom - top) / rows;
            r = Math.min(Math.min(cellW, cellH) * 0.36f, dpf(90));
            for (int i = 0; i < n; i++) {
                int row = i / cols, inRow = Math.min(cols, n - row * cols), col = i % cols;
                float rowW = inRow * cellW;
                float[] t = things.get(i);
                t[0] = (w - rowW) / 2f + cellW * (col + 0.5f) + (rnd.nextFloat() - 0.5f) * cellW * 0.15f;
                t[1] = top + cellH * (row + 0.5f) + (rnd.nextFloat() - 0.5f) * cellH * 0.15f;
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawColor(0xFFE8F6FF);
            long now = SystemClock.uptimeMillis();
            // The counted-so-far numeral at the top (big once the round is done).
            float bigSize = doneAt > 0 ? dpf(96) : dpf(64);
            big.setTextSize(bigSize);
            float by = dpf(56) + bigSize;
            if (count > 0) c.drawText(String.valueOf(count), getWidth() / 2f, by, big);
            if (doneAt > 0) {                          // ...and that many dots beside it
                float dr = dpf(12), gap = dpf(34);
                float x0 = getWidth() / 2f - (n - 1) * gap / 2f;
                for (int i = 0; i < n; i++) {
                    fx.setColor(DOTS[i % DOTS.length]);
                    c.drawCircle(x0 + i * gap, by + dpf(30), dr, fx);
                }
            }
            emoji.setTextSize(r * 1.5f);
            num.setTextSize(r * 0.5f);
            for (float[] t : things) {
                float hop = 0;
                if (t[2] > 0) {
                    long dt = now - (long) t[3];
                    if (dt < 400) hop = (float) Math.sin(dt / 400.0 * Math.PI) * r * 0.5f;
                }
                float wob = (t[2] == 0 && now - nopeAt > 0 && doneAt == 0)
                        ? (float) Math.sin(now / 300.0 + t[0]) * dpf(2) : 0;   // "tap me" sway
                c.drawText(ITEMS[item], t[0] + wob, t[1] - hop + r * 0.5f, emoji);
                if (t[2] > 0) {                        // its number, in a badge
                    float bx = t[0] + r * 0.7f, byy = t[1] - hop - r * 0.7f;
                    c.drawCircle(bx, byy, r * 0.38f, badge);
                    c.drawText(String.valueOf((int) t[2]), bx, byy + r * 0.18f, num);
                }
            }
            drawSparks(c, sparks, fx);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (doneAt > 0 || (a != MotionEvent.ACTION_DOWN && a != MotionEvent.ACTION_POINTER_DOWN)) return true;
            int i = e.getActionIndex();
            float x = e.getX(i), y = e.getY(i);
            float[] best = null;
            double bestD = r * 1.4;
            for (float[] t : things) {
                double d = Math.hypot(x - t[0], y - t[1]);
                if (d < bestD) { bestD = d; best = t; }
            }
            if (best == null) return true;
            long now = SystemClock.uptimeMillis();
            if (best[2] > 0) {                          // already counted: a gentle "that one's done"
                nopeAt = now;
                best[3] = now;
                playBlipAt(330, 90, 0.18, 0);
                return true;
            }
            count++;
            best[2] = count;
            best[3] = now;
            playMarimba(penta(2 + count), 0.45, 0);
            buzz(15);
            addBurst(sparks, best[0], best[1], DOTS[(count - 1) % DOTS.length], 12);
            if (count == n) {
                doneAt = now;
                playFanfare();
                buzz(30);
                roundDone();
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- Puzzle (first jigsaw)

    /**
     * Puzzle: a big animal picture cut into pieces (two halves, then four quarters). A faint
     * copy of the picture shows where everything goes; drag each piece onto its place and it
     * clicks in when close. Spatial thinking and controlled drag. Four pictures, then done.
     */
    private class PuzzleView extends View {
        private final String[][] PICS = {{"🐘", "Elephant"}, {"🦁", "Lion"}, {"🐢", "Turtle"},
                {"🦒", "Giraffe"}, {"🐳", "Whale"}, {"🐞", "Ladybug"}, {"🐧", "Penguin"}, {"🦋", "Butterfly"}};
        private final int[] BG = {0xFFFFD6A5, 0xFFCAFFBF, 0xFF9BF6FF, 0xFFBDB2FF, 0xFFFFC6FF, 0xFFFDFFB6};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fx = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random();
        private final ArrayList<float[]> sparks = new ArrayList<>();
        // each piece: col, row, x, y (centre now), trayX, trayY, placed (0/1)
        private final ArrayList<float[]> pieces = new ArrayList<>();
        private android.graphics.Bitmap pic;
        private int round = -1, cols, rows, picIdx = -1, bgColor, pointer = -1;
        private float[] drag;
        private float S, boardX, boardY, trayX, trayY, grabDx, grabDy;
        private long doneAt;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                for (float[] p : pieces) {             // loose pieces glide back to the tray
                    if (p != drag && p[6] == 0) {
                        p[2] += (p[4] - p[2]) * 0.2f;
                        p[3] += (p[5] - p[3]) * 0.2f;
                    }
                }
                stepSparks(sparks);
                if (doneAt > 0 && roundsLeft != 0 && SystemClock.uptimeMillis() - doneAt > 2400) newRound();
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        PuzzleView(Context c) {
            super(c);
            line.setStyle(Paint.Style.STROKE);
            line.setColor(0x66FFFFFF);
            label.setTextAlign(Paint.Align.CENTER);
            label.setColor(0xFF3A2E5C);
            label.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
            if (pic != null) { pic.recycle(); pic = null; }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w > h) {    // board on the left (clear of the Home button), tray on the right
                S = Math.min(h - dpf(130), (w - dpf(164)) / 2f);
                boardX = dpf(110);
                boardY = (h - S) / 2f;
                trayX = boardX + S + dpf(30);
                trayY = boardY;
            } else {        // board on top, tray underneath
                S = Math.min(w - dpf(48), (h - dpf(210)) / 2f);
                boardX = (w - S) / 2f;
                boardY = dpf(124);
                trayX = boardX;
                trayY = boardY + S + dpf(30);
            }
            line.setStrokeWidth(dpf(3));
            label.setTextSize(dpf(34));
            if (ow == 0) newRound(); else layoutPieces(true);
        }

        private void newRound() {
            round++;
            cols = 2;
            rows = round < 2 ? 1 : 2;      // halves first, then quarters
            doneAt = 0;
            int pick;
            do { pick = rnd.nextInt(PICS.length); } while (pick == picIdx);
            picIdx = pick;
            bgColor = BG[rnd.nextInt(BG.length)];
            int px = Math.max(1, Math.round(S));
            if (pic != null) pic.recycle();
            pic = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888);
            Canvas pc = new Canvas(pic);
            Paint bgp = new Paint(Paint.ANTI_ALIAS_FLAG);
            bgp.setColor(bgColor);
            pc.drawRoundRect(new RectF(0, 0, px, px), px * 0.08f, px * 0.08f, bgp);
            Paint ep = new Paint(Paint.ANTI_ALIAS_FLAG);
            ep.setTextAlign(Paint.Align.CENTER);
            ep.setTextSize(px * 0.72f);
            pc.drawText(PICS[picIdx][0], px / 2f, px / 2f + px * 0.25f, ep);
            pieces.clear();
            for (int r = 0; r < rows; r++)
                for (int c = 0; c < cols; c++) pieces.add(new float[]{c, r, 0, 0, 0, 0, 0});
            layoutPieces(false);
        }

        private float pw() { return S / cols; }
        private float ph() { return S / rows; }
        private float targetX(float[] p) { return boardX + (p[0] + 0.5f) * pw(); }
        private float targetY(float[] p) { return boardY + (p[1] + 0.5f) * ph(); }

        /** Shuffle the pieces over the tray's slots (never all in their own spots). */
        private void layoutPieces(boolean keep) {
            int n = pieces.size();
            ArrayList<Integer> slots = new ArrayList<>();
            for (int i = 0; i < n; i++) slots.add(i);
            do { Collections.shuffle(slots, rnd); } while (n > 1 && isIdentity(slots));
            for (int i = 0; i < n; i++) {
                float[] p = pieces.get(i);
                int s = slots.get(i);
                p[4] = trayX + (s % cols + 0.5f) * pw() + (rnd.nextFloat() - 0.5f) * dpf(12);
                p[5] = trayY + (s / cols + 0.5f) * ph() + (rnd.nextFloat() - 0.5f) * dpf(12);
                if (p[6] == 1) { p[2] = targetX(p); p[3] = targetY(p); }
                else if (!keep) { p[2] = p[4]; p[3] = p[5] + dpf(40); }   // slide up into the tray
                else { p[2] = p[4]; p[3] = p[5]; }
            }
        }

        private boolean isIdentity(ArrayList<Integer> l) {
            for (int i = 0; i < l.size(); i++) if (l.get(i) != i) return false;
            return true;
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            c.drawColor(0xFFF3EEFF);
            if (pic == null) return;
            RectF board = new RectF(boardX, boardY, boardX + S, boardY + S);
            paint.setAlpha(doneAt > 0 ? 255 : 70);   // faint guide picture: where things go
            c.drawBitmap(pic, null, board, paint);
            paint.setAlpha(255);
            if (doneAt == 0) {
                for (int i = 1; i < cols; i++) c.drawLine(boardX + i * pw(), boardY, boardX + i * pw(), boardY + S, line);
                for (int i = 1; i < rows; i++) c.drawLine(boardX, boardY + i * ph(), boardX + S, boardY + i * ph(), line);
                // placed pieces first, then loose ones, the dragged one on top
                for (float[] p : pieces) if (p[6] == 1) drawPiece(c, p, false);
                for (float[] p : pieces) if (p[6] == 0 && p != drag) drawPiece(c, p, true);
                if (drag != null) drawPiece(c, drag, true);
            } else {
                float pop = Math.min(1f, (SystemClock.uptimeMillis() - doneAt) / 300f);
                c.drawText(PICS[picIdx][1] + "!", boardX + S / 2f, boardY + S + dpf(20) + label.getTextSize() * pop, label);
            }
            drawSparks(c, sparks, fx);
        }

        private void drawPiece(Canvas c, float[] p, boolean loose) {
            float w = pw(), h = ph();
            int sx = Math.round(p[0] * pic.getWidth() / cols), sy = Math.round(p[1] * pic.getHeight() / rows);
            android.graphics.Rect src = new android.graphics.Rect(sx, sy,
                    sx + pic.getWidth() / cols, sy + pic.getHeight() / rows);
            RectF dst = new RectF(p[2] - w / 2, p[3] - h / 2, p[2] + w / 2, p[3] + h / 2);
            c.drawBitmap(pic, src, dst, paint);
            if (loose) {
                line.setColor(0xFFFFFFFF);
                c.drawRect(dst, line);
                line.setColor(0x66FFFFFF);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (doneAt > 0) return true;
            int a = e.getActionMasked();
            switch (a) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (pointer >= 0) break;
                    int i = e.getActionIndex();
                    float x = e.getX(i), y = e.getY(i);
                    for (int k = pieces.size() - 1; k >= 0; k--) {
                        float[] p = pieces.get(k);
                        if (p[6] == 0 && Math.abs(x - p[2]) < pw() * 0.6f && Math.abs(y - p[3]) < ph() * 0.6f) {
                            drag = p;
                            pointer = e.getPointerId(i);
                            grabDx = p[2] - x;
                            grabDy = p[3] - y;
                            playBlip(660, 50, 0.2);
                            buzz(10);
                            break;
                        }
                    }
                    break;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (drag == null) break;
                    int i = e.findPointerIndex(pointer);
                    if (i < 0) break;
                    drag[2] = e.getX(i) + grabDx;
                    drag[3] = e.getY(i) + grabDy;
                    break;
                }
                case MotionEvent.ACTION_POINTER_UP:
                    if (e.getPointerId(e.getActionIndex()) != pointer) break;
                    // fall through: the dragging finger lifted
                case MotionEvent.ACTION_UP:
                    if (drag != null) drop(drag);
                    drag = null;
                    pointer = -1;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    drag = null;
                    pointer = -1;
                    break;
                default:
                    break;
            }
            return true;
        }

        private void drop(float[] p) {
            float tx = targetX(p), ty = targetY(p);
            if (Math.hypot(p[2] - tx, p[3] - ty) < Math.min(pw(), ph()) * 0.45f) {
                p[6] = 1;
                p[2] = tx;
                p[3] = ty;
                playBlip(150, 60, 0.45);                  // wooden "click"
                playMarimba(penta(3 + placedCount()), 0.4, 0);
                buzz(18);
                if (placedCount() == pieces.size()) {
                    doneAt = SystemClock.uptimeMillis();
                    addBurst(sparks, boardX + S / 2f, boardY + S / 2f, 0xFFFFCA3A, 40);
                    playFanfare();
                    buzz(30);
                    roundDone();
                }
            } else {
                playPutBack();   // not there yet: back to the tray
            }
        }

        private int placedCount() {
            int k = 0;
            for (float[] p : pieces) if (p[6] == 1) k++;
            return k;
        }
    }

    // ---------------------------------------------------------------- Parade (twenty friends)

    /**
     * A twenty-friend sky-ride (finite on purpose: no endless feed). Drag anywhere and the parade of animal friends scrolls past; a flick
     * keeps gliding on momentum (that glide is the motor-skill practice). The further you go,
     * the more the sky changes — sunny meadow → bright sky → sunset → starry night → round
     * again — so scrolling feels like a journey. Every friend says its own animal sound as it
     * arrives (woof, meow, moo, ribbit, roar …); a tap makes it jump, spin and send up hearts.
     * Balloons drift between friends to pop, fast flicks whoosh and stretch the animals, and
     * every ten friends there's a confetti party. Scrolling back shows the same friends.
     */
    private class ParadeView extends View {
        private static final String[] FACES = {
                "🐶", "🐱", "🐰", "🦊", "🐼", "🐸", "🐵", "🐷", "🐨", "🦁",
                "🐯", "🐮", "🦄", "🐙", "🐢", "🦋", "🐳", "🦖", "🐝", "🦉"};
        private static final String[] NAMES = {
                "Pup", "Kitty", "Bunny", "Foxy", "Panda", "Froggy", "Cheeky", "Piggy",
                "Koala", "Leo", "Tiger", "Moo", "Sparkle", "Inky", "Shelly", "Flutter",
                "Splash", "Rex", "Buzz", "Hoot"};
        private static final int[] BODY = {
                0xFFFFC857, 0xFFF9A8C0, 0xFFB9E6A7, 0xFFFFA36C, 0xFFE3D6F2,
                0xFF9EE6C9, 0xFFF7B267, 0xFFF6A6C1, 0xFFBFD7EA, 0xFFFFD166,
                0xFFFFB4A2, 0xFFEAF4C8, 0xFFD8B4F8, 0xFFF2B5D4, 0xFFAED9E0,
                0xFFFFD6A5, 0xFFA8DADC, 0xFFC7E9B0, 0xFFFFE08A, 0xFFCDB4DB};
        private static final int[] BALLOON = {
                0xFFFF595E, 0xFFFFCA3A, 0xFF8AC926, 0xFF1982C4, 0xFF6A4C93, 0xFFFF7EB6};
        // Sky stages (top colour, bottom colour): meadow day, bright sky, sunset, night.
        private final int[][] SKY = {
                {0xFF9ED8FF, 0xFFD8F5C8}, {0xFF5BB6FF, 0xFFCDEBFF},
                {0xFFFF9E7A, 0xFFFFE0A3}, {0xFF1B1F4B, 0xFF4B3B7A}};
        private static final float FRIENDS_PER_STAGE = 7f;

        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint namePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hudText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cloudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ArrayList<float[]> sparkles = new ArrayList<>(); // x, y, vx, vy, life, rgb
        private final ArrayList<float[]> hearts = new ArrayList<>();   // x, y, vx, life
        private final java.util.HashMap<Integer, int[]> perms = new java.util.HashMap<>();
        private final HashSet<Integer> met = new HashSet<>();
        private final HashSet<Integer> popped = new HashSet<>();
        private final Random rnd = new Random();
        private final float[][] stars = new float[40][];
        private android.view.VelocityTracker tracker = android.view.VelocityTracker.obtain();

        private float slotH = 1f;
        private float homeScroll;
        private int shaderTop, shaderBottom, shaderH;
        private float scroll, vel, prevScroll, speed;
        private float downX, downY, downScroll, moved;
        private long downAt, popAt, trickAt, lastSound, lastWhoosh, partyAt;
        private boolean dragging;
        private int focus = Integer.MIN_VALUE;
        private int popSlot = Integer.MIN_VALUE;
        private int trickSlot = Integer.MIN_VALUE;
        private int metCount;

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!uiVisible) { handler.postDelayed(this, 400); return; }   // screen off / away
                if (!dragging) {              // momentum: a flick keeps the parade gliding
                    scroll += vel;
                    vel *= 0.95f;   // a flick glides ~3-4 friends: fast enough to thrill, slow enough to see
                    if (Math.abs(vel) < 0.06f) vel = 0;
                }
                float minScroll = homeScroll - slotH * 0.35f;   // soft stop above the first friend
                if (scroll < minScroll) {
                    scroll += (minScroll - scroll) * 0.25f;
                    vel = 0;
                }
                // ...and below the last one: the parade has twenty friends, then it ends.
                float maxScroll = homeScroll + (FACES.length - 1) * slotH + slotH * 0.35f;
                if (scroll > maxScroll) {
                    scroll += (maxScroll - scroll) * 0.25f;
                    vel = 0;
                }
                float d = scroll - prevScroll;
                prevScroll = scroll;
                speed += (d - speed) * 0.3f;
                // A fast ride whooshes (rate-limited so it never becomes a drone).
                long now = SystemClock.uptimeMillis();
                if (Math.abs(speed) > dpf(22) && now - lastWhoosh > 650) {
                    lastWhoosh = now;
                    playWhoosh(Math.abs(speed) / dpf(60));
                }
                trackFocus();
                for (int i = sparkles.size() - 1; i >= 0; i--) {
                    float[] s = sparkles.get(i);
                    s[0] += s[2];
                    s[1] += s[3];
                    s[3] += dpf(0.12f);
                    s[4] -= 0.9f;
                    if (s[4] <= 0) sparkles.remove(i);
                }
                for (int i = hearts.size() - 1; i >= 0; i--) {
                    float[] h = hearts.get(i);
                    h[0] += h[2];
                    h[1] -= dpf(2.2f);
                    h[3] -= 1f;
                    if (h[3] <= 0) hearts.remove(i);
                }
                invalidate();
                handler.postDelayed(this, 16);
            }
        };

        ParadeView(Context c) {
            super(c);
            face.setTextAlign(Paint.Align.CENTER);
            namePaint.setTextAlign(Paint.Align.CENTER);
            namePaint.setTypeface(Typeface.create("sans-serif-rounded", Typeface.BOLD));
            hudText.setTextAlign(Paint.Align.CENTER);
            hudText.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
            stringPaint.setStyle(Paint.Style.STROKE);
            stringPaint.setStrokeWidth(dpf(2));
            Random r = new Random(11);
            for (int i = 0; i < stars.length; i++) {
                stars[i] = new float[]{r.nextFloat(), r.nextFloat(), 2 + r.nextInt(3), r.nextFloat() * 6.28f};
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (tracker == null) tracker = android.view.VelocityTracker.obtain();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            handler.removeCallbacks(ticker);
            if (tracker != null) {
                tracker.recycle();
                tracker = null;
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            slotH = Math.max(dpf(300), h * 0.40f);   // ~2.5 friends on screen at once
            homeScroll = slotH / 2f - h / 2f;        // slot 0 sits in the middle of the screen
            if (ow == 0) {
                scroll = prevScroll = homeScroll;
                vel = 0;
                met.clear();
                metCount = 0;
                focus = Integer.MIN_VALUE;
                trackFocus();                        // greet the first friend on arrival
            }
        }

        // ------------------------------------------------------------ voices

        /** Each friend's own cartoon animal sound. */
        private void animalVoice(int idx, double v) {
            switch (idx) {
                case 0:  // dog: woof woof
                    playVoice(520, 420, 300, 110, 0.35, 0, 0, 0, 0, 0.9, v, 0);
                    playVoice(520, 420, 300, 110, 0.35, 0, 0, 0, 0, 0.9, v, 190);
                    break;
                case 1:  // cat: meow
                    playVoice(480, 820, 460, 480, 0.05, 0, 0, 6, 0.02, 0.7, v, 0);
                    break;
                case 2:  // bunny: squeak squeak
                case 8:  // koala
                    playVoice(1500, 1900, 1700, 70, 0.05, 0, 0, 0, 0, 0.2, v * 0.8, 0);
                    playVoice(1500, 2000, 1800, 70, 0.05, 0, 0, 0, 0, 0.2, v * 0.8, 120);
                    break;
                case 3:  // fox: yip yip
                    playVoice(900, 1100, 650, 90, 0.2, 0, 0, 0, 0, 0.8, v, 0);
                    playVoice(950, 1150, 700, 90, 0.2, 0, 0, 0, 0, 0.8, v, 150);
                    break;
                case 4:  // panda: mm-mm (sleepy hum)
                    playVoice(230, 250, 210, 200, 0.0, 0, 0, 5, 0.02, 0.3, v, 0);
                    playVoice(260, 280, 230, 260, 0.0, 0, 0, 5, 0.02, 0.3, v, 230);
                    break;
                case 5:  // frog: ribbit
                    playVoice(180, 260, 200, 110, 0.15, 32, 0.8, 0, 0, 0.9, v, 0);
                    playVoice(200, 300, 220, 150, 0.15, 32, 0.8, 0, 0, 0.9, v, 140);
                    break;
                case 6:  // monkey: ooh ooh aah!
                    playVoice(420, 520, 480, 130, 0.05, 0, 0, 0, 0, 0.6, v, 0);
                    playVoice(440, 540, 500, 130, 0.05, 0, 0, 0, 0, 0.6, v, 170);
                    playVoice(520, 950, 700, 260, 0.08, 0, 0, 7, 0.03, 0.8, v, 340);
                    break;
                case 7:  // pig: oink oink
                    playVoice(260, 220, 160, 150, 0.25, 45, 0.7, 0, 0, 1.0, v, 0);
                    playVoice(270, 230, 170, 150, 0.25, 45, 0.7, 0, 0, 1.0, v, 210);
                    break;
                case 9:  // lion: roar
                case 10: // tiger
                    playVoice(170, 210, 110, 750, 0.55, 26, 0.5, 0, 0, 1.0, v * 1.1, 0);
                    break;
                case 11: // cow: moooo
                    playVoice(190, 165, 175, 950, 0.04, 0, 0, 4, 0.02, 1.0, v, 0);
                    break;
                case 12: // unicorn: a sparkly magic run
                    for (int i = 0; i < 6; i++) playMarimba(penta(3 + i), v * 0.9, i * 70);
                    break;
                case 13: // octopus: bloop bloop bloop
                    for (int i = 0; i < 3; i++) playSweep(260 + i * 80, 620 + i * 120, 110, v, 0);
                    break;
                case 14: // turtle: a slow, sleepy boop... boop
                    playMarimba(262, v, 0);
                    playMarimba(196, v, 380);
                    break;
                case 15: // butterfly: tiny tinkly chimes
                    playMarimba(1567.98, v * 0.7, 0);
                    playMarimba(2093.0, v * 0.6, 110);
                    break;
                case 16: // whale: long sweeping song
                    playVoice(280, 620, 240, 1200, 0.02, 0, 0, 3, 0.03, 0.2, v, 0);
                    break;
                case 17: // dinosaur: big low ROAR
                    playVoice(120, 150, 70, 900, 0.6, 20, 0.5, 0, 0, 1.0, v * 1.2, 0);
                    break;
                case 18: // bee: bzzzz
                    playVoice(220, 240, 210, 650, 0.1, 0, 0, 13, 0.06, 1.0, v * 0.8, 0);
                    break;
                default: // owl: hoo hoo
                    playVoice(400, 380, 340, 220, 0.03, 0, 0, 0, 0, 0.1, v, 0);
                    playVoice(400, 380, 330, 320, 0.03, 0, 0, 0, 0, 0.1, v, 300);
                    break;
            }
        }

        // ------------------------------------------------------------ the parade

        /** The friend whose body sits nearest the middle of the screen is "the one you met". */
        private void trackFocus() {
            if (getHeight() == 0) return;
            int f = Math.round((scroll + getHeight() / 2f - slotH / 2f) / slotH);
            if (f == focus) return;
            focus = f;
            if (met.contains(f)) return;
            meet(f);
        }

        private void meet(int slot) {
            met.add(slot);
            metCount++;
            roundDone();                             // all twenty friends met: the parade ends
            popSlot = slot;
            popAt = SystemClock.uptimeMillis();
            int idx = faceIndex(slot);
            if (popAt - lastSound > 350) {           // don't machine-gun during a fast flick
                lastSound = popAt;
                animalVoice(idx, 0.4);
                buzz(8);
            }
            float cy = slot * slotH + slotH / 2 - scroll;
            int rgb = BODY[idx];
            for (int i = 0; i < 12; i++) {
                double a = rnd.nextDouble() * Math.PI * 2;
                float sp = dpf(1.2f) + rnd.nextFloat() * dpf(2.2f);
                sparkles.add(new float[]{
                        getWidth() / 2f + (float) Math.cos(a) * dpf(52),
                        cy + (float) Math.sin(a) * dpf(42),
                        (float) Math.cos(a) * sp, (float) Math.sin(a) * sp,
                        26 + rnd.nextFloat() * 22, rgb});
            }
            if (metCount > 1 && metCount % 10 == 0) party();
        }

        /** Every ten friends: confetti rains from the top with a fanfare. */
        private void party() {
            partyAt = SystemClock.uptimeMillis();
            for (int i = 0; i < 80; i++) {
                sparkles.add(new float[]{rnd.nextFloat() * getWidth(), -rnd.nextFloat() * dpf(80),
                        (rnd.nextFloat() - 0.5f) * dpf(2.5f), dpf(1f) + rnd.nextFloat() * dpf(3f),
                        70 + rnd.nextFloat() * 50, BALLOON[rnd.nextInt(BALLOON.length)]});
            }
            playFanfare();
            buzz(30);
        }

        /**
         * Deterministic cast: one fresh shuffle per pass over the twenty friends, so every lap
         * feels new but scrolling back up shows exactly the same characters in the same order.
         */
        private int faceIndex(int slot) {
            int n = FACES.length;
            int pass = Math.floorDiv(slot, n);
            int pos = Math.floorMod(slot, n);
            int[] perm = perms.get(pass);
            if (perm == null) {
                perm = new int[n];
                for (int i = 0; i < n; i++) perm[i] = i;
                Random r = new Random(pass * 7919L + 13L);
                for (int i = n - 1; i > 0; i--) {
                    int j = r.nextInt(i + 1);
                    int t = perm[i];
                    perm[i] = perm[j];
                    perm[j] = t;
                }
                if (perms.size() > 8) perms.clear();
                perms.put(pass, perm);
            }
            return perm[pos];
        }

        private float hash(int slot, float salt) {
            double v = Math.sin(slot * 12.9898 + salt * 78.233) * 43758.5453;
            return (float) (v - Math.floor(v));
        }

        /** Stable left/right sway, so nothing jumps around if the child scrolls back. */
        private float jitter(int slot) {
            return (hash(slot, 0) - 0.5f) * dpf(46);
        }

        /** Balloons float between friends on two slots out of three, alternating sides. */
        private boolean hasBalloon(int slot) {
            return slot > 0 && hash(slot, 3) < 0.66f && !popped.contains(slot);
        }

        private float[] balloonPos(int slot, long now) {
            boolean left = hash(slot, 5) < 0.5f;
            float x = getWidth() * (left ? 0.17f : 0.83f)
                    + (float) Math.sin(now * 0.0015 + slot) * dpf(10);
            float y = slot * slotH - scroll + (float) Math.sin(now * 0.002 + slot * 2) * dpf(8);
            return new float[]{x, y};
        }

        private int darken(int color, float f) {
            return Color.rgb((int) (Color.red(color) * f),
                    (int) (Color.green(color) * f), (int) (Color.blue(color) * f));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (tracker != null) tracker.addMovement(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = true;
                    vel = 0;
                    downX = e.getX();
                    downY = e.getY();
                    downScroll = scroll;
                    moved = 0;
                    downAt = SystemClock.uptimeMillis();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    scroll = downScroll + (downY - e.getY());
                    moved = Math.max(moved, Math.abs(e.getY() - downY));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    if (tracker != null) {
                        tracker.computeCurrentVelocity(1000);
                        float vy = tracker.getYVelocity();
                        vel = Math.max(-dpf(55), Math.min(dpf(55), -vy / 60f));
                    }
                    long dt = SystemClock.uptimeMillis() - downAt;
                    if (moved < dpf(14) && dt < 500) tapAt(downX, downY);
                    return true;
                default:
                    return true;
            }
        }

        /** A poke: pops a balloon if it hit one, otherwise the nearest friend does a trick. */
        private void tapAt(float x, float y) {
            long now = SystemClock.uptimeMillis();
            int near = Math.round((y + scroll) / slotH);
            for (int s = near - 1; s <= near + 1; s++) {
                if (!hasBalloon(s)) continue;
                float[] b = balloonPos(s, now);
                float br = balloonR();
                float dx = x - b[0], dy = y - b[1];
                if (dx * dx + dy * dy < (br + dpf(24)) * (br + dpf(24)) * 1.3f) {
                    popped.add(s);
                    if (popped.size() > 3000) popped.clear();
                    int col = BALLOON[(int) (hash(s, 7) * BALLOON.length)];
                    for (int i = 0; i < 18; i++) {
                        double a = rnd.nextDouble() * Math.PI * 2;
                        float sp = dpf(2f) + rnd.nextFloat() * dpf(4f);
                        sparkles.add(new float[]{b[0], b[1], (float) Math.cos(a) * sp,
                                (float) Math.sin(a) * sp, 26 + rnd.nextFloat() * 16, col});
                    }
                    playPop(dpf(60));
                    playMarimba(penta(4 + rnd.nextInt(5)), 0.3, 90);
                    buzz(20);
                    return;
                }
            }
            int slot = Math.round((y + scroll - slotH / 2f) / slotH);
            trickSlot = slot;
            trickAt = now;
            int idx = faceIndex(slot);
            animalVoice(idx, 0.55);
            buzz(14);
            float cy = slot * slotH + slotH / 2 - scroll;
            for (int i = 0; i < 5; i++) {
                hearts.add(new float[]{getWidth() / 2f + jitter(slot) + (rnd.nextFloat() - 0.5f) * dpf(120),
                        cy - dpf(30), (rnd.nextFloat() - 0.5f) * dpf(1.5f), 40 + rnd.nextFloat() * 20});
            }
        }

        private float balloonR() {
            return Math.min(dpf(42), slotH * 0.09f);
        }

        // ------------------------------------------------------------ drawing

        /** Sky colours for the current depth: blends smoothly from stage to stage. */
        private int[] skyNow() {
            float depth = Math.max(0f, (scroll - homeScroll) / slotH) / FRIENDS_PER_STAGE;
            int a = (int) Math.floor(depth) % SKY.length;
            int b = (a + 1) % SKY.length;
            float f = depth - (float) Math.floor(depth);
            f = f < 0.7f ? 0f : (f - 0.7f) / 0.3f;     // hold each stage, then blend into the next
            return new int[]{blend(SKY[a][0], SKY[b][0], f), blend(SKY[a][1], SKY[b][1], f),
                    Math.round((a == 3 ? 1 - f : 0) * 1000 + (b == 3 ? f : 0) * 1000)};
        }

        private int blend(int c1, int c2, float f) {
            return Color.rgb(Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f),
                    Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f),
                    Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f));
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            int w = getWidth(), h = getHeight();
            long now = SystemClock.uptimeMillis();
            int[] sky = skyNow();
            float night = sky[2] / 1000f;
            if (sky[0] != shaderTop || sky[1] != shaderBottom || h != shaderH) {  // only on change
                shaderTop = sky[0];
                shaderBottom = sky[1];
                shaderH = h;
                bg.setShader(new LinearGradient(0, 0, 0, h, sky[0], sky[1], Shader.TileMode.CLAMP));
            }
            c.drawRect(0, 0, w, h, bg);
            if (night > 0.01f) drawStars(c, w, h, now, night);
            drawClouds(c, w, h, night);

            int first = (int) Math.floor((scroll - slotH) / slotH);
            int last = first + (int) Math.ceil(h / slotH) + 2;
            for (int slot = first; slot <= last; slot++) {
                if (hasBalloon(slot)) drawBalloon(c, slot, now);
            }
            for (int slot = first; slot <= last; slot++) {
                float cy = slot * slotH + slotH / 2 - scroll;
                if (cy < -slotH * 0.8f || cy > h + slotH * 0.8f) continue;
                drawFriend(c, slot, cy, now, night);
            }

            for (float[] s : sparkles) {
                int a = (int) Math.max(0, Math.min(255, s[4] * 6));
                ink.setColor(Color.argb(a, Color.red((int) s[5]),
                        Color.green((int) s[5]), Color.blue((int) s[5])));
                c.drawCircle(s[0], s[1], dpf(4f), ink);
            }
            face.setTextSize(dpf(30));
            for (float[] hh : hearts) {
                face.setAlpha((int) Math.max(0, Math.min(255, hh[3] * 6)));
                c.drawText("❤️", hh[0], hh[1], face);
            }
            face.setAlpha(255);

            drawHud(c, w, now);
            drawHint(c, w, h, now);
        }

        private void drawStars(Canvas c, int w, int h, long now, float night) {
            for (float[] s : stars) {
                float y = ((s[1] * h - scroll * 0.15f) % h + h) % h;
                float tw = 0.5f + 0.5f * (float) Math.sin(now * 0.004 + s[3]);
                ink.setColor(Color.argb((int) (night * (120 + 135 * tw)), 255, 255, 230));
                c.drawCircle(s[0] * w, y, dpf(s[2]) * (0.7f + 0.3f * tw), ink);
            }
            // a friendly moon
            ink.setColor(Color.argb((int) (night * 255), 255, 244, 200));
            c.drawCircle(w * 0.82f, h * 0.16f, dpf(34), ink);
        }

        private void drawBalloon(Canvas c, int slot, long now) {
            float[] b = balloonPos(slot, now);
            if (b[1] < -dpf(120) || b[1] > getHeight() + dpf(120)) return;
            float br = balloonR();
            int col = BALLOON[(int) (hash(slot, 7) * BALLOON.length)];
            // string
            stringPaint.setColor(0x88FFFFFF);
            Path p = new Path();
            p.moveTo(b[0], b[1] + br * 1.2f);
            p.quadTo(b[0] + dpf(12), b[1] + br * 2.0f, b[0] - dpf(4), b[1] + br * 2.9f);
            c.drawPath(p, stringPaint);
            // knot + body + shine
            ink.setColor(darken(col, 0.8f));
            Path knot = new Path();
            knot.moveTo(b[0], b[1] + br * 1.08f);
            knot.lineTo(b[0] - dpf(7), b[1] + br * 1.3f);
            knot.lineTo(b[0] + dpf(7), b[1] + br * 1.3f);
            knot.close();
            c.drawPath(knot, ink);
            ink.setColor(col);
            c.drawOval(new RectF(b[0] - br, b[1] - br * 1.2f, b[0] + br, b[1] + br * 1.12f), ink);
            ink.setColor(0x66FFFFFF);
            c.drawOval(new RectF(b[0] - br * 0.55f, b[1] - br * 0.85f,
                    b[0] - br * 0.15f, b[1] - br * 0.25f), ink);
        }

        private void drawFriend(Canvas c, int slot, float cy, long now, float night) {
            int idx = faceIndex(slot);
            float r = Math.min(slotH * 0.165f, getWidth() * 0.20f);
            float cx = getWidth() / 2f + jitter(slot);
            float bob = (float) Math.sin(now * 0.003 + slot * 1.7) * dpf(4);

            float scale = 1f;
            if (slot == popSlot) {                   // friendly pop-in when first discovered
                float t = Math.min(1f, (now - popAt) / 300f);
                scale = 0.55f + 0.45f * t + (float) Math.sin(t * Math.PI) * 0.14f;
            }
            float jump = 0, spin = 0;
            if (slot == trickSlot) {                 // a poked friend jumps and spins
                float t = Math.min(1f, (now - trickAt) / 650f);
                jump = (float) Math.sin(t * Math.PI) * r * 0.7f;
                spin = t * 360f;
            }
            // Squash and stretch with the ride: a fast flick stretches everyone tall.
            float st = Math.min(0.28f, Math.abs(speed) / dpf(70));
            float sx = 1f - st * 0.5f, sy = 1f + st;

            float y = cy + bob - jump;
            float rr = r * scale;

            ink.setColor(night > 0.5f ? 0x33000000 : 0x22000000);   // shadow stays on the ground
            c.drawOval(new RectF(cx - rr * 0.9f, cy + bob + rr * 0.72f,
                    cx + rr * 0.9f, cy + bob + rr * 1.02f), ink);

            int save = c.save();
            c.scale(sx, sy, cx, y);
            if (spin != 0) c.rotate(spin, cx, y);
            ink.setColor(darken(BODY[idx], 0.78f));
            c.drawCircle(cx - rr * 0.38f, y + rr * 0.80f, rr * 0.17f, ink);
            c.drawCircle(cx + rr * 0.38f, y + rr * 0.80f, rr * 0.17f, ink);
            ink.setColor(BODY[idx]);
            c.drawCircle(cx, y, rr, ink);
            ink.setColor(0x2EFFFFFF);
            c.drawCircle(cx - rr * 0.22f, y - rr * 0.26f, rr * 0.62f, ink);
            face.setTextSize(rr * 1.02f);
            c.drawText(FACES[idx], cx, y + rr * 0.36f, face);
            c.restoreToCount(save);

            String name = NAMES[idx];
            namePaint.setTextSize(Math.max(dpf(14), rr * 0.30f));
            float tw = namePaint.measureText(name);
            float ph = rr * 0.52f, pw = tw + rr * 0.62f;
            RectF tag = new RectF(cx - pw / 2f, cy + bob + rr * 1.06f,
                    cx + pw / 2f, cy + bob + rr * 1.06f + ph);
            pill.setColor(0xE6FFFFFF);
            c.drawRoundRect(tag, ph / 2f, ph / 2f, pill);
            namePaint.setColor(0xFF4A3B63);
            Paint.FontMetrics nfm = namePaint.getFontMetrics();
            c.drawText(name, cx, tag.centerY() - (nfm.ascent + nfm.descent) / 2f, namePaint);
        }

        private void drawClouds(Canvas c, int w, int h, float night) {
            cloudPaint.setColor(Color.argb((int) (110 * (1f - night * 0.7f)), 255, 255, 255));
            float span = h + dpf(360);
            for (int i = 0; i < 5; i++) {            // slow parallax: the sky drifts, the crowd walks
                float y = ((i * span / 5f - scroll * 0.35f) % span + span) % span - dpf(180);
                float x = (i % 2 == 0) ? w * 0.24f : w * 0.76f;
                float s = dpf(46) + (i % 3) * dpf(14);
                c.drawCircle(x, y, s, cloudPaint);
                c.drawCircle(x + s * 0.85f, y + s * 0.2f, s * 0.72f, cloudPaint);
                c.drawCircle(x - s * 0.8f, y + s * 0.25f, s * 0.6f, cloudPaint);
            }
        }

        private void drawHud(Canvas c, int w, long now) {
            String label = "👋 " + metCount;
            float pop = 1f;
            if (partyAt > 0 && now - partyAt < 700) {
                pop += (float) Math.sin((now - partyAt) / 700f * Math.PI) * 0.5f;
                label = "🎉 " + metCount;
            }
            hudText.setTextSize(dpf(19) * pop);
            float tw = hudText.measureText(label);
            float ph = dpf(42) * pop, pw = tw + dpf(34);
            RectF r = new RectF(w - dpf(14) - pw, dpf(46), w - dpf(14), dpf(46) + ph);
            pill.setColor(0xF2FFFFFF);
            c.drawRoundRect(r, ph / 2f, ph / 2f, pill);
            hudText.setColor(0xFF4A3B63);
            Paint.FontMetrics fm = hudText.getFontMetrics();
            c.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, hudText);
        }

        /** A hand sliding upward invites the first drag; it fades once they start riding. */
        private void drawHint(Canvas c, int w, int h, long now) {
            float alpha = Math.max(0f, 1f - Math.abs(scroll - homeScroll) / dpf(120));
            if (alpha <= 0.02f) return;
            float k = (now % 1400) / 1400f;                 // 0..1 loop: slide up, fade
            float cy = h - dpf(60) - k * dpf(110);
            float a = alpha * (k < 0.8f ? 1f : (1f - k) / 0.2f);
            float cw = dpf(70), ch = dpf(70);
            pill.setColor(Color.argb((int) (a * 200), 255, 255, 255));
            c.drawRoundRect(new RectF(w / 2f - cw / 2f, cy - ch / 2f, w / 2f + cw / 2f, cy + ch / 2f),
                    ch / 2f, ch / 2f, pill);
            face.setAlpha((int) (a * 255));
            face.setTextSize(dpf(36));
            Paint.FontMetrics fm = face.getFontMetrics();
            c.drawText("👆", w / 2f, cy - (fm.ascent + fm.descent) / 2f, face);
            face.setAlpha(255);
        }
    }
}
