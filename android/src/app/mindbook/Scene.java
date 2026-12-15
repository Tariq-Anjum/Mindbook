package app.mindbook;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/** The built-in wallpaper, the same still lake at dusk as the computer page (ui/wallpaper.svg), drawn once. */
final class Scene {
    static Bitmap draw(int width, int height) {
        Bitmap bmp = Bitmap.createBitmap(Math.max(1, width), Math.max(1, height), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        float s = Math.max(width / 1600f, height / 900f);           // cover, like preserveAspectRatio="slice"
        c.translate((width - 1600 * s) / 2, (height - 900 * s) / 2);
        c.scale(s, s);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, 900, new int[]{0xFF152B4A, 0xFF2F5F8C, 0xFF7FAFD0, 0xFFC9DCE6}, new float[]{0, .45f, .7f, .78f}, Shader.TileMode.CLAMP));
        c.drawRect(0, -2000, 1600, 2900, p);
        p.setShader(new RadialGradient(1088, 558, 720, 0x8CFFE7C2, 0x00FFE7C2, Shader.TileMode.CLAMP));
        c.drawRect(0, -2000, 1600, 2900, p);
        ridge(c, p, 0xFF7C9FBF, 0xFF5F84A8, 360, new float[]{0, 560, 120, 470, 210, 510, 330, 400, 430, 470, 560, 380, 700, 480, 820, 420, 930, 470, 1060, 360, 1180, 450, 1300, 400, 1420, 470, 1600, 410});
        ridge(c, p, 0xFF3E6A90, 0xFF2A4C6E, 500, new float[]{0, 610, 150, 540, 260, 580, 420, 500, 560, 590, 700, 540, 860, 610, 1000, 520, 1130, 590, 1290, 530, 1450, 600, 1600, 560});
        p.setShader(new LinearGradient(0, 640, 0, 700, 0xFF9CC3DA, 0xFF3D7CA0, Shader.TileMode.CLAMP));
        c.drawRect(-2000, 640, 3600, 700, p);
        p.setShader(new LinearGradient(0, 650, 0, 900, 0xFF3C7A4E, 0xFF14361F, Shader.TileMode.CLAMP));
        Path near = new Path();
        near.moveTo(-2000, 700); near.lineTo(0, 700);
        near.cubicTo(200, 650, 380, 690, 520, 670); near.cubicTo(700, 640, 860, 700, 1040, 680); near.cubicTo(1220, 660, 1380, 690, 1600, 650);
        near.lineTo(3600, 650); near.lineTo(3600, 2900); near.lineTo(-2000, 2900); near.close();
        c.drawPath(near, p);
        return bmp;
    }

    private static void ridge(Canvas c, Paint p, int top, int bottom, float from, float[] xy) {
        p.setShader(new LinearGradient(0, from, 0, 900, top, bottom, Shader.TileMode.CLAMP));
        Path path = new Path();
        path.moveTo(-2000, xy[1]);
        for (int i = 0; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        path.lineTo(3600, xy[xy.length - 1]); path.lineTo(3600, 2900); path.lineTo(-2000, 2900); path.close();
        c.drawPath(path, p);
    }
}
