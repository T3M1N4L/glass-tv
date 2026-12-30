package com.mihir.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.InputMethod;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.EditorInfo;

/**
 * Puts the TV to sleep, now or on a timer, and presses the arrows, OK, Back and Home and types for
 * the phone remote. Android only lets an accessibility service do that; this one is set up to
 * receive no events, see no windows and get no key presses.
 */
public final class Power extends AccessibilityService {
    static final int[] MINUTES = {0, 15, 30, 60, 90, 120};
    private static volatile Power running;

    @Override protected void onServiceConnected() { running = this; }

    @Override public boolean onUnbind(Intent i) { running = null; return super.onUnbind(i); }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }

    @Override public void onInterrupt() { }

    static boolean ready() { return running != null; }

    /** Presses a button on the TV, whatever app is showing. False if the service is off or can't. */
    static boolean press(String key) {
        Power p = running;
        if (p == null) return false;
        switch (key) {
            case "back": return p.performGlobalAction(GLOBAL_ACTION_BACK);
            case "home": return p.performGlobalAction(GLOBAL_ACTION_HOME);
            // The rest arrived in Android 13.
            case "up": return p.performGlobalAction(GLOBAL_ACTION_DPAD_UP);
            case "down": return p.performGlobalAction(GLOBAL_ACTION_DPAD_DOWN);
            case "left": return p.performGlobalAction(GLOBAL_ACTION_DPAD_LEFT);
            case "right": return p.performGlobalAction(GLOBAL_ACTION_DPAD_RIGHT);
            case "ok": return p.performGlobalAction(GLOBAL_ACTION_DPAD_CENTER);
            default: return false;
        }
    }

    // ---------------------------------------------------------------- typing

    /** The text box open on the TV: an id that changes with it, and whether it's for a password. Null if none is. */
    static String[] textBox() {
        InputMethod m = Build.VERSION.SDK_INT >= 33 && running != null ? running.getInputMethod() : null;
        EditorInfo e = m == null || !m.getCurrentInputStarted() ? null : m.getCurrentInputEditorInfo();
        if (e == null || m.getCurrentInputConnection() == null || e.inputType == InputType.TYPE_NULL) return null;
        // Android goes on naming the last box after it's left, but only an open one answers. Asks for none of its text.
        if (m.getCurrentInputConnection().getSurroundingText(0, 0, 0) == null) return null;
        int kind = e.inputType & InputType.TYPE_MASK_VARIATION, of = e.inputType & InputType.TYPE_MASK_CLASS;
        boolean secret = of == InputType.TYPE_CLASS_TEXT && (kind == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || kind == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || kind == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                || of == InputType.TYPE_CLASS_NUMBER && kind == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        return new String[]{e.packageName + "." + e.fieldId + "." + e.inputType, secret ? "secret" : "open"};
    }

    /**
     * Rubs out some characters, then types, then maybe presses Enter. False if there's nowhere to type.
     * Key presses arrive later than edits do, so one is only used when nothing has to follow it.
     *
     * @param rubOut in Java's chars, or -1 for one press of Backspace
     */
    static boolean type(int rubOut, String text, boolean enter) {
        if (textBox() == null) return false;
        InputMethod m = running.getInputMethod();
        InputMethod.AccessibilityInputConnection c = m.getCurrentInputConnection();
        if (rubOut == -1) tap(c, KeyEvent.KEYCODE_DEL);
        else if (rubOut > 0) c.deleteSurroundingText(Math.min(2000, rubOut), 0);
        if (!text.isEmpty()) c.commitText(text, 1, null);
        if (enter) {
            int does = m.getCurrentInputEditorInfo().imeOptions;
            int action = does & EditorInfo.IME_MASK_ACTION;
            if ((does & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0 || action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED) tap(c, KeyEvent.KEYCODE_ENTER);
            else c.performEditorAction(action);
        }
        return true;
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable SHOW_AGAIN = () -> keyboard(SHOW_MODE_AUTO);

    /** Someone is at a computer's keyboard: keeps the TV's own off the screen until a few seconds after they stop. */
    static void typingElsewhere() {
        MAIN.removeCallbacks(SHOW_AGAIN);
        MAIN.postDelayed(SHOW_AGAIN, 6000);
        keyboard(SHOW_MODE_HIDDEN);
    }

    private static void keyboard(int mode) {
        Power p = running;
        if (p != null && p.getSoftKeyboardController().getShowMode() != mode) p.getSoftKeyboardController().setShowMode(mode);
    }

    private static void tap(InputMethod.AccessibilityInputConnection c, int key) {
        long now = SystemClock.uptimeMillis();
        for (int a : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            c.sendKeyEvent(new KeyEvent(now, now, a, key, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE));
        }
    }

    /** False if the service hasn't been switched on. */
    static boolean sleep() {
        Power p = running;
        return p != null && p.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    // ---------------------------------------------------------------- timer

    private static final String PREFS = "power", AT = "sleep_at";

    static void setTimer(Context c, int minutes) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent p = PendingIntent.getBroadcast(c, 0, new Intent(c, Timer.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        alarms.cancel(p);
        long at = minutes == 0 ? 0 : System.currentTimeMillis() + minutes * 60_000L;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(AT, at).apply();
        if (at > 0) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
    }

    /** Whole minutes left, or 0 if it's off. */
    static int minutesLeft(Context c) {
        long left = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(AT, 0) - System.currentTimeMillis();
        return left <= 0 ? 0 : (int) ((left + 59_999) / 60_000);
    }

    /** The next step up from what's left, and off after the last. */
    static int nextStep(int left) {
        for (int m : MINUTES) if (m > left) return m;
        return 0;
    }

    public static final class Timer extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            setTimer(c, 0);
            sleep();
        }
    }
}
