package android.graphics;

import java.nio.ByteBuffer;

/** Just enough of Android's Bitmap for libglass to lock, with padded rows to prove that stride is minded. */
public final class Bitmap {
    public final int w, h, stride, format;
    public final ByteBuffer pixels;
    public int locks;

    public Bitmap(int w, int h, int format) {
        this.w = w; this.h = h; this.format = format;
        stride = w * 4 + 12;
        pixels = ByteBuffer.allocateDirect(stride * h);
    }

    public Bitmap(int[] argb, int w, int h) {
        this(w, h, 1);
        for (int i = 0; i < argb.length; i++) {
            int c = argb[i], at = i / w * stride + i % w * 4;
            for (int k = 0; k < 4; k++) pixels.put(at + k, (byte) (c >> (k == 3 ? 24 : 16 - 8 * k)));
        }
    }

    public int[] argb() {
        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int at = i / w * stride + i % w * 4;
            px[i] = (pixels.get(at + 3) & 255) << 24 | (pixels.get(at) & 255) << 16 | (pixels.get(at + 1) & 255) << 8 | pixels.get(at + 2) & 255;
        }
        return px;
    }
}
