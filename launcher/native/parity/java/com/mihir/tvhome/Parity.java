package com.mihir.tvhome;

import android.graphics.Bitmap;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.function.Supplier;

/** Runs the Java that libglass replaced beside it, and compares the pictures, the time and the memory. */
final class Parity {
    static final int W = 1920, H = 1080, HW = W / 2, HH = H / 2;
    static boolean failed;

    static native long bytes(int which, long handle);

    interface Job { void run(); }

    public static void main(String[] args) {
        System.load(args[0]);
        int[] screen = stripes(), ready = screen.clone();
        Before.blacken(ready);
        Before.shade(ready, W, H);
        int[] half = Before.half(ready, W, H), soft = Before.blur(half, HW, HH, 24), soft3 = Before.blur(half, HW, HH, 3), soft5 = Before.blur(half, HW, HH, 5);
        long wall = Glass.pictureFrom(new Bitmap(half, HW, HH), 24), shot = Glass.pictureFrom(new Bitmap(half, HW, HH), 3);

        System.out.printf("%-34s %4s %7s %9s%n", "difference, in levels", "max", "mean", "over 2");
        Bitmap shown = new Bitmap(screen, W, H);
        long whole = Glass.picture(shown, 24);
        compare("wallpaper, blackened and shaded", ready, shown.argb(), 1);

        Lens dock = new Lens(1842, 230, 56, 2).withTileShadows(36, 38, 270, 154, 300, 6, 28, 6, 12);
        long dockN = Glass.lens(false, 1842, 230, 56, 2);
        Glass.tileShadows(dockN, 36, 38, 270, 154, 300, 6, 28, 6, 12);
        Lens panel = Lens.panel(464, 322, 52, 2);
        long panelN = Glass.lens(true, 464, 322, 52, 2);
        Lens chip = new Lens(200, 60, 30, 2);
        long chipN = Glass.lens(false, 200, 60, 30, 2);
        int dw = 1240, dh = 528;
        float stroke = 0.107f * 524;
        byte[] cover = digits(dw, dh);
        Bitmap mask = mask(cover, dw, dh);
        Lens clock = new Lens(dw, dh, cover, stroke, 2);
        long clockN = Glass.shapeLens(mask, stroke, 2);

        glass("dock", dock, dockN, wall, half, null, 39, 811, 1, 0, 0);
        glass("dock, from the wallpaper itself", dock, dockN, whole, half, null, 39, 811, 1, 0, 0);
        glass("dock, 0.4 of the way", dock, dockN, wall, Before.mix(half, soft, 0.4f), null, 39, 640, 1, 0, 0.4f);
        glass("dock, all the way", dock, dockN, wall, Before.mix(half, soft, 1), null, 39, 90, 1, 0, 1);
        glass("dock, partly off the screen", dock, dockN, wall, half, null, -301, 960, 1, 0, 0);
        glass("panel over a wallpaper", panel, panelN, wall, half, soft, 1300, 131, 0.72f, 1, 0);
        glass("panel over the screen", panel, panelN, shot, half, soft3, 1417, 60, 1, 1, 0);
        glass("panel, not softened", panel, panelN, shot, half, null, 200, 300, 1, 0, 0);
        glass("capsule", chip, chipN, wall, half, null, 1640, 53, 1, 0, 0);
        glass("clock", clock, clockN, wall, half, soft5, 340, 201, 1, 2, 0);
        for (int[] s : new int[][]{{60, 60, 14}, {61, 47, 8}, {120, 400, 60}, {90, 90, 0}, {33, 700, 16}, {1, 1, 0}, {5, 3, 1}}) {
            for (boolean p : new boolean[]{false, true}) {
                long n = Glass.lens(p, s[0], s[1], s[2], 2);
                glass((p ? "panel " : "clear ") + s[0] + "x" + s[1] + " radius " + s[2], p ? Lens.panel(s[0], s[1], s[2], 2) : new Lens(s[0], s[1], s[2], 2),
                        n, shot, half, p ? soft3 : null, 700, 201, 1, p ? 1 : 0, 0);
                Glass.freeLens(n);
            }
        }
        dimmed(soft, wall);

        System.out.printf("%n%-34s %9s %9s%n", "milliseconds, median of 25", "Java", "Rust");
        time("dock lens and shadows", () -> new Lens(1842, 230, 56, 2).withTileShadows(36, 38, 270, 154, 300, 6, 28, 6, 12), () -> {
            long l = Glass.lens(false, 1842, 230, 56, 2);
            Glass.tileShadows(l, 36, 38, 270, 154, 300, 6, 28, 6, 12);
            Glass.freeLens(l);
        });
        time("panel lens", () -> Lens.panel(464, 322, 52, 2), () -> Glass.freeLens(Glass.lens(true, 464, 322, 52, 2)));
        time("clock lens", () -> new Lens(dw, dh, cover, stroke, 2), () -> Glass.freeLens(Glass.shapeLens(mask, stroke, 2)));
        Bitmap again = new Bitmap(screen, W, H);
        time("wallpaper to picture", () -> {
            int[] px = screen.clone();
            Before.blacken(px); Before.shade(px, W, H);
            Before.blur(Before.half(px, W, H), HW, HH, 24);
        }, () -> Glass.freePicture(Glass.picture(again, 24)));
        Bitmap small = new Bitmap(half, HW, HH), out = new Bitmap(HW, HH, 1);
        time("screen to picture (blur 3)", () -> Before.blur(half, HW, HH, 3), () -> Glass.freePicture(Glass.pictureFrom(small, 3)));
        time("dimmed backdrop", () -> Before.dimmed(soft), () -> Glass.dimmed(wall, out, 0.6f));
        Bitmap dockOut = new Bitmap(1842, 230, 1), dockSmall = new Bitmap(921, 115, 1), panelOut = new Bitmap(464, 322, 1),
                chipOut = new Bitmap(200, 60, 1), clockOut = new Bitmap(dw, dh, 1);
        time("bake dock", () -> dock.bake(half, HW, HH, 39, 811, 1), () -> Glass.bake(dockN, wall, 39, 811, 1, 0, 0, dockOut));
        time("bake dock, 0.4 of the way", () -> dock.bake(Before.mix(half, soft, 0.4f), HW, HH, 39, 640, 1), () -> Glass.bake(dockN, wall, 39, 640, 1, 0, 0.4f, dockOut));
        time("bake dock at half size", () -> dock.bake(half, HW, HH, 39, 811, 1), () -> Glass.bake(dockN, wall, 39, 811, 1, 0, 0, dockSmall));
        time("bake panel over a wallpaper", () -> panel.bake(half, soft, HW, HH, 1300, 131, 0.72f), () -> Glass.bake(panelN, wall, 1300, 131, 0.72f, 1, 0, panelOut));
        time("bake panel over the screen", () -> panel.bake(half, soft3, HW, HH, 1417, 60, 1), () -> Glass.bake(panelN, shot, 1417, 60, 1, 1, 0, panelOut));
        time("bake capsule", () -> chip.bake(half, HW, HH, 1640, 53, 1), () -> Glass.bake(chipN, wall, 1640, 53, 1, 0, 0, chipOut));
        time("bake clock, with its blur", () -> clock.bake(half, Before.blur(half, HW, HH, 5), HW, HH, 340, 201, 1), () -> Glass.bake(clockN, wall, 340, 201, 1, 2, 0, clockOut));

        System.out.printf("%n%-34s %9s %9s%n", "kilobytes held", "Java", "Rust");
        held("dock lens", 14L * 1842 * 230, bytes(0, dockN));
        held("panel lens", 14L * 464 * 322, bytes(0, panelN));
        held("capsule lens", 14L * 200 * 60, bytes(0, chipN));
        held("clock lens", 14L * dw * dh, bytes(0, clockN));
        held("wallpaper picture", 8L * HW * HH, bytes(1, wall));
        held("screen picture", 8L * HW * HH, bytes(1, shot));

        refuse(chipN, wall);
        for (long l : new long[]{dockN, panelN, chipN, clockN}) Glass.freeLens(l);
        for (long p : new long[]{wall, shot, whole}) Glass.freePicture(p);
        System.out.println(failed ? "\nFAILED" : "\nAll within 2 levels, and all bad input refused.");
        System.exit(failed ? 1 : 0);
    }

    /** Bakes both ways, at full size and at half. */
    static void glass(String name, Lens lens, long lensN, long picture, int[] half, int[] soft, int left, int top, float dim, int mode, float travel) {
        int[] java = Before.premultiplied(lens.bake(half, soft, HW, HH, left, top, dim));
        Bitmap out = new Bitmap(lens.w, lens.h, 1);
        Glass.bake(lensN, picture, left, top, dim, mode, travel, out);
        compare(name, java, out.argb(), 2);
        if (lens.w % 2 != 0 || lens.h % 2 != 0) return;
        int w = lens.w / 2, h = lens.h / 2;
        int[] small = new int[w * h];
        for (int i = 0; i < small.length; i++) {
            int at = i / w * 2 * lens.w + i % w * 2, o = 0;
            for (int n = 24; n >= 0; n -= 8) o |= (java[at] >>> n & 255) + (java[at + 1] >>> n & 255) + (java[at + lens.w] >>> n & 255) + (java[at + lens.w + 1] >>> n & 255) + 2 >> 2 << n;
            small[i] = o;
        }
        Bitmap outSmall = new Bitmap(w, h, 1);
        Glass.bake(lensN, picture, left, top, dim, mode, travel, outSmall);
        compare("  at half size", small, outSmall.argb(), 2);
    }

    static void compare(String name, int[] a, int[] b, int allowed) {
        int max = 0, over = 0, where = 0;
        long sum = 0;
        for (int i = 0; i < a.length; i++) for (int n = 0; n < 32; n += 8) {
            int d = Math.abs((a[i] >>> n & 255) - (b[i] >>> n & 255));
            if (d > max) { max = d; where = i; }
            if (d > 2) over++;
            sum += d;
        }
        System.out.printf("%-34s %4d %7.3f %9d%s%n", name, max, sum / (4.0 * a.length), over, max > allowed ? "  at " + where + ": " + Integer.toHexString(a[where]) + " " + Integer.toHexString(b[where]) : "");
        failed |= max > allowed;
    }

    /** The noise differs, so this compares 8x8 averages, and that no pixel strays further than the noise can take it. */
    static void dimmed(int[] soft, long picture) {
        Bitmap out = new Bitmap(HW, HH, 1);
        Glass.dimmed(picture, out, 0.6f);
        int[] a = Before.dimmed(soft), b = out.argb();
        double most = 0, sum = 0;
        int far = 0, blocks = 0;
        for (int y = 0; y + 8 <= HH; y += 8) for (int x = 0; x + 8 <= HW; x += 8) for (int n = 0; n < 24; n += 8) {
            int da = 0, db = 0;
            for (int i = 0; i < 64; i++) {
                int at = (y + i / 8) * HW + x + i % 8, p = a[at] >> n & 255, q = b[at] >> n & 255;
                da += p; db += q; far = Math.max(far, Math.abs(p - q));
            }
            double d = Math.abs(da - db) / 64.0;
            most = Math.max(most, d); sum += d; blocks++;
        }
        System.out.printf("%-34s %4d %7.3f  (8x8 averages: at most %.2f apart)%n", "dimmed backdrop", far, sum / blocks, most);
        failed |= far > 4 || most > 2;
    }

    static void time(String name, Supplier<?> java, Job rust) { time(name, (Job) java::get, rust); }

    static void time(String name, Job java, Job rust) { System.out.printf("%-34s %9.3f %9.3f%n", name, median(java), median(rust)); }

    static double median(Job job) {
        double[] t = new double[25];
        for (int i = 0; i < 15; i++) job.run();
        for (int i = 0; i < t.length; i++) { long at = System.nanoTime(); job.run(); t[i] = (System.nanoTime() - at) / 1e6; }
        Arrays.sort(t);
        return t[t.length / 2];
    }

    static void held(String name, long java, long rust) { System.out.printf("%-34s %9.1f %9.1f%n", name, java / 1024.0, rust / 1024.0); }

    static void refuse(long lens, long picture) {
        Bitmap ok = new Bitmap(200, 60, 1), half = new Bitmap(HW, HH, 1), locked = new Bitmap(13, 13, 1), other = new Bitmap(200, 60, 4), tiny = new Bitmap(1, 1, 1);
        float nan = Float.NaN;
        Job[] bad = {
                () -> Glass.lens(false, 0, 60, 30, 2), () -> Glass.lens(false, 200, -1, 30, 2), () -> Glass.lens(false, 1 << 30, 1 << 30, 30, 2),
                () -> Glass.lens(false, 200, 60, nan, 2), () -> Glass.lens(true, 200, 60, 30, 0), () -> Glass.lens(true, 200, 60, -1, 2),
                () -> Glass.shapeLens(null, 20, 2), () -> Glass.shapeLens(locked, 20, 2), () -> Glass.shapeLens(other, 20, 2), () -> Glass.shapeLens(ok, nan, 2),
                () -> Glass.tileShadows(0, 0, 0, 10, 10, 12, 3, 2, 1, 3), () -> Glass.tileShadows(lens, 0, 0, 10, 10, 0, 3, 2, 1, 3),
                () -> Glass.tileShadows(lens, 0, 0, 10, 10, 12, 0, 2, 1, 3), () -> Glass.tileShadows(lens, 0, 0, 10, 10, 12, 3, 2, 1, 0),
                () -> Glass.freeLens(0), () -> Glass.freePicture(0),
                () -> Glass.picture(null, 24), () -> Glass.picture(tiny, 24), () -> Glass.picture(half, -1), () -> Glass.picture(other, 24), () -> Glass.picture(locked, 24),
                () -> Glass.pictureFrom(tiny, 3), () -> Glass.pictureFrom(half, 1000),
                () -> Glass.dimmed(0, half, 0.6f), () -> Glass.dimmed(picture, ok, 0.6f), () -> Glass.dimmed(picture, half, nan), () -> Glass.dimmed(picture, null, 0.6f),
                () -> Glass.bake(0, picture, 0, 0, 1, 0, 0, ok), () -> Glass.bake(lens, 0, 0, 0, 1, 0, 0, ok), () -> Glass.bake(lens, picture, 0, 0, 1, 0, 0, null),
                () -> Glass.bake(lens, picture, 0, 0, 1, 0, 0, half), () -> Glass.bake(lens, picture, 0, 0, 1, 3, 0, ok), () -> Glass.bake(lens, picture, 0, 0, 1, 0, 2, ok),
                () -> Glass.bake(lens, picture, 0, 0, nan, 0, 0, ok), () -> Glass.bake(lens, picture, Integer.MIN_VALUE, 0, 1, 0, 0, ok), () -> Glass.bake(lens, picture, 0, 0, 1, 0, 0, other),
        };
        for (int i = 0; i < bad.length; i++) {
            try { bad[i].run(); } catch (IllegalArgumentException e) { continue; }
            System.out.println("Bad input " + i + " was let through");
            failed = true;
        }
        for (Bitmap b : new Bitmap[]{ok, half, locked, other, tiny}) if (b.locks != 0) { System.out.println("A bitmap was left locked"); failed = true; }
        // Odd but allowed: far off the screen, and all the extremes at once.
        for (int at : new int[]{-16384, 16384}) for (int mode = 0; mode < 3; mode++) Glass.bake(lens, picture, at, at, 0, mode, 1, ok);
    }

    /** A dark flat background with sharp stripes, slanted colours and fine checks over it. */
    static int[] stripes() {
        int[] px = new int[W * H];
        for (int i = 0; i < px.length; i++) {
            int x = i % W, y = i / W, r, g, b;
            if (x / 240 % 4 == 3) { r = 7; g = 6; b = 8; }
            else if (y / 135 % 2 == 0) { boolean on = (x + y / 3) / 9 % 2 == 0; r = on ? 250 : 20; g = on ? 240 - y / 8 : 60; b = on ? 30 : 200; }
            else if (x / 480 % 2 == 0) { r = x * 255 / W; g = y * 255 / H; b = 255 - r; }
            else { int c = (x / 4 + y / 4) % 2 * 255; r = c; g = 255 - c; b = x % 64 * 4; }
            px[i] = 0xFF000000 | r << 16 | g << 8 | b;
        }
        return px;
    }

    /** Something like 10:28, in lines as thick as the clock's. */
    static byte[] digits(int w, int h) {
        BufferedImage b = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = b.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(56));
        Path2D p = new Path2D.Float();
        p.moveTo(40, 110); p.lineTo(130, 40); p.lineTo(130, 526);
        p.append(new java.awt.geom.Ellipse2D.Float(230, 30, 260, 468), false);
        p.moveTo(660, 160); p.curveTo(670, -20, 920, -10, 900, 170); p.curveTo(890, 270, 720, 380, 665, 498); p.lineTo(910, 498);
        p.append(new java.awt.geom.Ellipse2D.Float(985, 30, 215, 210), false);
        p.append(new java.awt.geom.Ellipse2D.Float(970, 240, 242, 258), false);
        g.draw(p);
        g.fill(new java.awt.geom.Ellipse2D.Float(542, 150, 66, 66));
        g.fill(new java.awt.geom.Ellipse2D.Float(542, 340, 66, 66));
        byte[] out = new byte[w * h];
        b.getRaster().getDataElements(0, 0, w, h, out);
        return out;
    }

    static Bitmap mask(byte[] cover, int w, int h) {
        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) px[i] = (cover[i] & 255) * 0x01010101;
        return new Bitmap(px, w, h);
    }
}
