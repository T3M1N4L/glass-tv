package com.mihir.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Map;

/**
 * Small icons. Apple's own symbols if tools/apple-look.swift put them in the build; otherwise the
 * Framework7 icon font (MIT; see launcher/licenses). The few left over are drawn here on a 24 x 24 grid.
 */
final class Glyph extends View {
    enum Kind { GEAR, WIFI, BLUETOOTH, MOON, PICTURE, SUN, NEWS, BALL, FILM, CHIP, TIMER, SEARCH, RECENT, BELL, SLEEP, HIDE, LOCK, PEN, TRASH, OUTPUT, PHONE, INPUT, PLAY, PAUSE, NEXT, PREVIOUS, OPEN, MOVE, INFO, CALENDAR, DISK, ADJUST, LEFT, RIGHT, BARS }

    /** Names in the icon font. */
    private static final Map<Kind, String> FONT = new EnumMap<>(Kind.class);
    static {
        FONT.put(Kind.GEAR, "gear_alt_fill"); FONT.put(Kind.WIFI, "wifi"); FONT.put(Kind.MOON, "moon_fill"); FONT.put(Kind.PICTURE, "photo_fill");
        FONT.put(Kind.SUN, "cloud_sun_fill"); FONT.put(Kind.NEWS, "doc_text_fill"); FONT.put(Kind.BALL, "sportscourt_fill"); FONT.put(Kind.FILM, "film_fill");
        FONT.put(Kind.CHIP, "speedometer"); FONT.put(Kind.TIMER, "timer"); FONT.put(Kind.SEARCH, "search"); FONT.put(Kind.RECENT, "square_stack_3d_up_fill");
        FONT.put(Kind.BELL, "bell_fill"); FONT.put(Kind.SLEEP, "power"); FONT.put(Kind.HIDE, "eye_slash_fill"); FONT.put(Kind.LOCK, "lock_fill");
        FONT.put(Kind.PEN, "pencil"); FONT.put(Kind.TRASH, "trash_fill"); FONT.put(Kind.PHONE, "device_phone_portrait"); FONT.put(Kind.INPUT, "tv_fill");
        FONT.put(Kind.PLAY, "play_fill"); FONT.put(Kind.PAUSE, "pause_fill"); FONT.put(Kind.NEXT, "forward_fill"); FONT.put(Kind.PREVIOUS, "backward_fill");
        FONT.put(Kind.OPEN, "play_rectangle_fill"); FONT.put(Kind.MOVE, "move"); FONT.put(Kind.INFO, "info_circle_fill");
        FONT.put(Kind.CALENDAR, "calendar"); FONT.put(Kind.DISK, "archivebox_fill"); FONT.put(Kind.ADJUST, "slider_horizontal_3");
        FONT.put(Kind.LEFT, "arrow_left"); FONT.put(Kind.RIGHT, "arrow_right");
    }
    private static Typeface icons;
    private static final Map<Kind, Bitmap> APPLE = new EnumMap<>(Kind.class);   // shapes only, coloured as drawn

    private Kind kind;
    private final Paint type = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect bounds = new Rect();
    private boolean moving;   // BARS only
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();

    Glyph(Context c, Kind kind) {
        super(c);
        this.kind = kind;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.9f);
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        load(kind);
        setColor(Color.WHITE);
    }

    void setColor(int c) { line.setColor(c); fill.setColor(c); type.setColor(c); invalidate(); }

    void setKind(Kind k) { if (k != kind) { kind = k; load(k); invalidate(); } }

    /** Gets a symbol ready the first time it's wanted. */
    private void load(Kind k) {
        if (k == null || APPLE.containsKey(k)) return;
        APPLE.put(k, null);
        try (InputStream in = getContext().getAssets().open("symbols/" + k + ".png")) {
            Bitmap whole = BitmapFactory.decodeStream(in), shape = whole.extractAlpha();
            whole.recycle();
            shape.setHasMipMap(true);   // drawn well under full size
            APPLE.put(k, shape);
        } catch (IOException e) {   // not in this build: it comes from the icon font instead
            if (icons == null && FONT.containsKey(k)) icons = Typeface.createFromAsset(getContext().getAssets(), "fonts/ios_icons.ttf");
        }
    }

    void setMoving(boolean m) { if (m != moving) { moving = m; invalidate(); } }

    @Override
    protected void onDraw(Canvas c) {
        float s = Math.min(getWidth(), getHeight()) / 24f;
        c.translate((getWidth() - 24 * s) / 2, (getHeight() - 24 * s) / 2);
        c.scale(s, s);
        Bitmap apple = APPLE.get(kind);
        if (apple != null) {
            r.set(0, 0, 24, 24);
            c.drawBitmap(apple, null, r, type);
            return;
        }
        String name = FONT.get(kind);
        if (name != null) {
            c.scale(1 / s, 1 / s);   // type is drawn at its real size, for its hinting
            type.setTypeface(icons);
            type.setTextSize(25 * s);
            type.getTextBounds(name, 0, name.length(), bounds);
            c.drawText(name, 12 * s - bounds.exactCenterX(), 12 * s - bounds.exactCenterY(), type);
            return;
        }
        path.reset();
        switch (kind) {
            case BLUETOOTH:
                path.moveTo(7, 7.6f); path.lineTo(17, 16.4f); path.lineTo(12, 21); path.lineTo(12, 3);
                path.lineTo(17, 7.6f); path.lineTo(7, 16.4f);
                c.drawPath(path, line);
                break;
            case OUTPUT:
                for (int i = 0; i < 3; i++) {
                    float q = 3 + i * 3;
                    r.set(12 - q, 11 - q, 12 + q, 11 + q);
                    c.drawArc(r, 130, 280, false, line);
                }
                path.moveTo(12, 12.6f); path.lineTo(17.4f, 20.4f); path.lineTo(6.6f, 20.4f); path.close();
                c.drawPath(path, fill);
                break;
            case BARS:
                double t = moving ? System.nanoTime() / 1e9 : 0;
                for (int i = 0; i < 5; i++) {
                    float h = moving ? (float) (8 + 5.5 * Math.sin(t * (5.1 + i * 1.3) + i * 1.9)) : 3;
                    float x = 1.6f + i * 4.5f;
                    c.drawRoundRect(x, 12 - h * 0.75f, x + 2.4f, 12 + h * 0.75f, 1.2f, 1.2f, fill);
                }
                if (moving) postInvalidateDelayed(70);   // a dozen times a second is plenty for this
                break;
        }
    }
}
