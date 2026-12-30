import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Turns a square Apple-style app icon into a 5:3 Apple TV tile: the icon's own background gradient is
 * carried out to both sides, and its rounded edge is left behind.
 *
 *   java tools/icons/WideIcon.java icon.png launcher/private/icons/<package>.png [margin]
 *
 * margin is the empty border around the icon as a share of its width: 0.098 for macOS icons.
 */
public class WideIcon {
    static final int W = 640, H = 384;

    public static void main(String[] a) throws Exception {
        BufferedImage in = ImageIO.read(new File(a[0])), out = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        double margin = a.length > 2 ? Double.parseDouble(a[2]) : 0;
        double left = in.getWidth() * margin, side = in.getWidth() - 2 * left;
        // Background colours down the icon, read where artwork never is: the middle of the top and
        // bottom, and just inside the left edge.
        double[][] spots = {{0.5, 0.06}, {0.06, 0.32}, {0.06, 0.5}, {0.06, 0.68}, {0.5, 0.95}};
        for (int y = 0; y < H; y++) {
            double v = (y + 0.5) / H;
            int i = 0;
            while (i < spots.length - 2 && v > spots[i + 1][1]) i++;
            double t = Math.max(0, Math.min(1, (v - spots[i][1]) / (spots[i + 1][1] - spots[i][1])));
            double[] p = sample(in, left + spots[i][0] * side, left + spots[i][1] * side, 6);
            double[] q = sample(in, left + spots[i + 1][0] * side, left + spots[i + 1][1] * side, 6);
            for (int x = 0; x < W; x++) {
                double u = (x + 0.5 - (W - H) / 2.0) / H;
                // 1 well inside the icon, 0 at its edge.
                double r = 0.2, ox = Math.max(0, Math.abs(u - 0.5) - (0.5 - r)), oy = Math.max(0, Math.abs(v - 0.5) - (0.5 - r));
                double depth = r - Math.hypot(ox, oy) + Math.min(0, 0);
                double k = Math.max(0, Math.min(1, (depth - 0.045) / 0.04));
                k = u <= 0 || u >= 1 ? 0 : k * k * (3 - 2 * k);
                double[] c = k > 0 ? sample(in, left + u * side, left + v * side, side / H / 2) : new double[3];
                int rgb = 0;
                for (int n = 0; n < 3; n++) rgb = rgb << 8 | (int) Math.round((p[n] + (q[n] - p[n]) * t) * (1 - k) + c[n] * k);
                out.setRGB(x, y, rgb);
            }
        }
        ImageIO.write(out, "png", new File(a[1]));
    }

    /** Average colour within reach pixels of a point. */
    static double[] sample(BufferedImage b, double cx, double cy, double reach) {
        int n = (int) Math.max(1, Math.round(reach));
        double[] s = new double[3];
        int count = 0;
        for (int y = (int) (cy - n); y <= cy + n; y++) for (int x = (int) (cx - n); x <= cx + n; x++) {
            int c = b.getRGB(Math.max(0, Math.min(b.getWidth() - 1, x)), Math.max(0, Math.min(b.getHeight() - 1, y)));
            s[0] += c >> 16 & 255; s[1] += c >> 8 & 255; s[2] += c & 255;
            count++;
        }
        for (int i = 0; i < 3; i++) s[i] /= count;
        return s;
    }
}
