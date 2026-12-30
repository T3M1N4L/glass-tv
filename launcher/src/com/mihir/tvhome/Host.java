package com.mihir.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.widget.TextView;

/** What the resting screen needs from wherever it is shown: the home screen, or the screen saver. */
interface Host {
    Context context();
    Backdrop backdrop();
    Scene scene();
    Backdrop.Glass.Picture pane(int w, int h, float r, int x, int y);
    TextView body(String s);
    TextView footnote();
    Bitmap tileOf(String pkg);
    String labelOf(String pkg);
    void background(Runnable r);
    void onMain(Runnable r);
    int dp(float v);
    int screenW();
    int screenH();
}
