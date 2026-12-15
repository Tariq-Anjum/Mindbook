package app.mindbook;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

/**
 * Frosted glass over the still wallpaper, from LiQuiD (liquid/src/local/foyer/Glass.java): the picture is blurred once
 * into a small copy and each pane paints its own part of it, so glass costs nothing while idle and works on Android 9.
 * Only on chrome (dock, shelf, composer); never on rows that scroll.
 */
final class Glass extends Drawable {
    static final class Backdrop {
        private static final int W = 135, H = 240, SPREAD = 5, READABLE = 108, INK = 16; // portrait phone
        final Bitmap sharp, soft;
        final float tint;

        Backdrop(Bitmap sharp) {
            this.sharp = sharp;
            Bitmap exact = Bitmap.createScaledBitmap(sharp, W, H, true);
            int[] px = new int[W * H];
            exact.getPixels(px, 0, W, 0, 0, W, H);
            exact.recycle();
            blur(px, W, H, SPREAD);
            int most = 0;
            for (int v : px) most = Math.max(most, ((v >> 16 & 255) * 54 + (v >> 8 & 255) * 183 + (v & 255) * 19) >> 8);
            tint = Math.max(.30f, most + 20 <= READABLE ? 0 : (most + 20 - READABLE) / (float) (most + 20 - INK));
            soft = Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888);
        }

        static void blur(int[] px, int w, int h, int spread) {
            int[] other = new int[px.length];
            for (int pass = 0; pass < 3; pass++) { turn(px, other, w, h, spread); turn(other, px, h, w, spread); }
        }

        private static void turn(int[] in, int[] out, int w, int h, int spread) {
            int count = spread * 2 + 1;
            for (int y = 0; y < h; y++) {
                int r = 0, g = 0, b = 0;
                for (int x = -spread; x <= spread; x++) { int p = in[y * w + Math.max(0, Math.min(w - 1, x))]; r += p >> 16 & 255; g += p >> 8 & 255; b += p & 255; }
                for (int x = 0; x < w; x++) {
                    out[x * h + y] = 0xff000000 | r / count << 16 | g / count << 8 | b / count;
                    int add = in[y * w + Math.min(w - 1, x + spread + 1)], cut = in[y * w + Math.max(0, x - spread)];
                    r += (add >> 16 & 255) - (cut >> 16 & 255); g += (add >> 8 & 255) - (cut >> 8 & 255); b += (add & 255) - (cut & 255);
                }
            }
        }
    }

    static Backdrop backdrop;
    static boolean black; // OLED look: solid black with a faint edge

    private final View view;
    private final float radius, unit, extra;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF box = new RectF();

    private Glass(View view, int radiusDp, float extra) {
        this.view = view; this.extra = extra;
        unit = view.getResources().getDisplayMetrics().density; radius = radiusDp * unit;
    }

    /** extra: more ink under panes that hold text. */
    static void dress(View view, int radiusDp, float extra) {
        view.setBackground(new Glass(view, radiusDp, extra));
        view.setElevation(10 * view.getResources().getDisplayMetrics().density);
    }

    static int ink(float a) { return Math.round(Math.min(1, a) * 255) << 24 | 0x0b1020; }

    @Override public void draw(Canvas canvas) {
        float w = getBounds().width(), h = getBounds().height();
        if (black || backdrop == null) { fill(canvas, null, black ? 0xf5000000 : ink(.85f)); rim(canvas, null, 0x2effffff, 1); return; }
        float left = 0, top = 0;
        View root = view;
        while (root.getParent() instanceof ViewGroup) { left += root.getLeft() + root.getTranslationX(); top += root.getTop() + root.getTranslationY(); root = (View) root.getParent(); }
        fill(canvas, picture(backdrop.soft, root, left, top, 1), 0xff000000);
        BitmapShader bent = picture(backdrop.sharp, root, left, top, 1.12f); // the rim bends in what lies just outside
        rim(canvas, bent, 0x50000000, 9);
        rim(canvas, bent, 0x78000000, 4);
        fill(canvas, null, ink(Math.max(.08f, backdrop.tint + extra)));
        fill(canvas, new LinearGradient(0, 0, 0, h, new int[]{0x2effffff, 0x0cffffff, 0x14ffffff}, new float[]{0, .45f, 1}, Shader.TileMode.CLAMP), 0xff000000);
        rim(canvas, new LinearGradient(0, 0, w, h, new int[]{0xb3ffffff, 0x30ffffff, 0x24ffffff, 0x80ffffff}, new float[]{0, .35f, .65f, 1}, Shader.TileMode.CLAMP), 0xff000000, 1);
    }

    private BitmapShader picture(Bitmap bmp, View root, float left, float top, float zoom) {
        BitmapShader s = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(root.getWidth() / (float) bmp.getWidth(), root.getHeight() / (float) bmp.getHeight());
        m.postTranslate(-left, -top);
        m.postScale(1 / zoom, 1 / zoom, getBounds().width() / 2f, getBounds().height() / 2f);
        s.setLocalMatrix(m);
        return s;
    }

    private void fill(Canvas c, Shader s, int color) {
        paint.setStyle(Paint.Style.FILL); paint.setShader(s); paint.setColor(color);
        box.set(getBounds());
        c.drawRoundRect(box, radius, radius, paint);
    }

    private void rim(Canvas c, Shader s, int color, float width) {
        float half = width * unit / 2;
        paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(half * 2); paint.setShader(s); paint.setColor(color);
        box.set(getBounds()); box.inset(half, half);
        c.drawRoundRect(box, radius - half, radius - half, paint);
    }

    @Override public void getOutline(Outline o) { o.setRoundRect(getBounds(), radius); o.setAlpha(.6f); }
    @Override public void setAlpha(int a) { }
    @Override public void setColorFilter(ColorFilter f) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
