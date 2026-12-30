package com.mihir.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.security.SecureRandom;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Glass ways to enter things: a number pad for the PIN, and a field that brings up the TV's keyboard. */
final class Pads {
    private Pads() { }

    interface Typed { void done(String s); }

    // ---------------------------------------------------------------- numbers

    /** Asks for four digits. The listener returns an error to show for another try, or null when satisfied. */
    interface Digits { String entered(String pin); }

    static Panel pin(MainActivity home, String title, Digits then, Runnable onClosed) {
        Panel p = new Panel(home);
        int k = home.dp(62), g = home.dp(10), w = 3 * k + 2 * g;
        Panel.Piece top = p.piece(0, 0, w, home.dp(76), home.dp(26));
        TextView name = home.caption(title), dots = home.headline();
        name.setTextColor(0xD9FFFFFF);
        name.setGravity(Gravity.CENTER);
        dots.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP), dp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        np.setMargins(home.dp(8), home.dp(12), home.dp(8), 0);
        dp.bottomMargin = home.dp(8);
        top.view.addView(name, np);
        top.view.addView(dots, dp);
        StringBuilder pin = new StringBuilder();
        Runnable show = () -> {
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 4; i++) s.append(i > 0 ? "  " : "").append(i < pin.length() ? "●" : "○");
            dots.setText(s);
        };
        show.run();
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "✕", "0", "⌫"};
        View[] line = null;
        View first = null;
        for (int i = 0; i < keys.length; i++) {
            if (i % 3 == 0) line = new View[3];
            String key = keys[i];
            Panel.Piece b = p.piece(i % 3 * (k + g), home.dp(86) + i / 3 * (k + g), k, k, k / 2f);
            TextView t = home.headline();
            t.setText(key);
            t.setGravity(Gravity.CENTER);
            b.view.addView(t, new FrameLayout.LayoutParams(-1, -1));
            b.button(i == 9 ? "Cancel" : i == 11 ? "Delete" : key, on -> t.setTextColor(on ? 0xFF1C1C1E : Color.WHITE), i == 9, () -> {
                if (key.equals("⌫")) { if (pin.length() > 0) pin.setLength(pin.length() - 1); }
                else if (Character.isDigit(key.charAt(0)) && pin.length() < 4) pin.append(key);
                show.run();
                if (pin.length() < 4) return;
                String error = then.entered(pin.toString());
                if (error == null) return;
                name.setText(error);
                pin.setLength(0);
                show.run();
            });
            line[i % 3] = b.view;
            if (i == 4) first = b.view;
            if (i % 3 == 2) p.line(line);
        }
        p.open((home.screenW() - p.width()) / 2, (home.screenH() - p.height()) / 2, first, onClosed);
        return p;
    }

    // ---------------------------------------------------------------- PIN storage

    private static final String PREFS = "lock";

    static boolean hasPin(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains("hash"); }

    static void setPin(Context c, String pin) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String s = Base64.encodeToString(salt, Base64.NO_WRAP);
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("salt", s).putString("hash", hash(pin, salt))
                .putInt("misses", 0).putLong("until", 0).apply();
    }

    /** Null if right, else what to tell the person. Five misses in a row bring a wait. */
    static String checkPin(Context c, String pin) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long wait = p.getLong("until", 0) - System.currentTimeMillis();
        if (wait > 0) return "Try again in " + (wait / 1000 + 1) + " s";
        if (hash(pin, Base64.decode(p.getString("salt", ""), Base64.NO_WRAP)).equals(p.getString("hash", ""))) {
            p.edit().putInt("misses", 0).apply();
            return null;
        }
        int misses = p.getInt("misses", 0) + 1;
        p.edit().putInt("misses", misses % 5).putLong("until", misses >= 5 ? System.currentTimeMillis() + 30_000 : 0).apply();
        return misses >= 5 ? "Try again in 30 s" : "Wrong PIN";
    }

    private static String hash(String pin, byte[] salt) {
        try {
            return Base64.encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(new PBEKeySpec(pin.toCharArray(), salt, 4000, 256)).getEncoded(), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- text

    /** A text field in a capsule of glass. The TV's own keyboard, voice typing and all, does the rest. */
    static final class Field {
        final Panel panel;
        final EditText edit;
        final int width, height;

        /** @param typed told of every change, @param done what the keyboard's action key does */
        Field(MainActivity home, String start, String hint, int action, Typed typed, Runnable done) {
            panel = new Panel(home);
            panel.usesKeyboard();
            width = home.dp(840);
            height = home.dp(54);
            Panel.Piece p = panel.piece(0, 0, width, height, height / 2f);
            edit = new EditText(home);
            home.style(edit);
            edit.setBackground(null);
            edit.setSingleLine(true);
            edit.setHint(hint);
            edit.setHintTextColor(0x80FFFFFF);
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
            edit.setImeOptions(action | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});
            edit.setText(start);
            edit.setSelection(edit.length());
            edit.setDefaultFocusHighlightEnabled(false);
            edit.setContentDescription(hint);
            edit.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
                @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
                @Override public void afterTextChanged(Editable e) { typed.done(text()); }
            });
            edit.setOnEditorActionListener((v, id, e) -> {
                if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
                keyboard(false);
                done.run();
                return true;
            });
            edit.setOnClickListener(v -> keyboard(true));
            // Down always leaves the field, wherever the cursor is.
            edit.setOnKeyListener((v, key, e) -> {
                if (key != KeyEvent.KEYCODE_DPAD_DOWN) return false;
                View next = e.getAction() == KeyEvent.ACTION_DOWN ? v.focusSearch(View.FOCUS_DOWN) : null;
                if (next != null) next.requestFocus();
                return true;
            });
            edit.setOnFocusChangeListener((v, has) -> { if (!has) keyboard(false); });
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-1, -1);
            fp.setMargins(home.dp(24), 0, home.dp(24), 0);
            p.view.addView(edit, fp);
            panel.line(edit);
        }

        String text() { return edit.getText().toString().trim(); }

        void keyboard(boolean up) {
            InputMethodManager m = (InputMethodManager) edit.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (up) m.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT); else m.hideSoftInputFromWindow(edit.getWindowToken(), 0);
        }
    }
}
