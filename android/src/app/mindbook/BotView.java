package app.mindbook;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;

/**
 * A bot's face, drawn in code and moving by its state: resting (floats and blinks), working (eyes scan, antenna
 * flashes, thinking dots), needs you (hops with a "!"), paused (eyes shut, z z). Each kind carries its tool: radar,
 * gear, broom, magnifier or sparkle. Stops moving when the phone's animations are turned off.
 */
public final class BotView extends View {
    private String kind = "custom", state = "idle";
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final boolean still;

    public BotView(Context c) {
        super(c);
        still = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void set(String kind, String state) {
        this.kind = kind == null ? "custom" : kind;
        this.state = state == null ? "idle" : state;
        invalidate();
    }

    private int[] colours() {
        switch (kind) {
            case "watcher": return new int[]{0xFF22D3EE, 0xFF0E7490};
            case "keeper": return new int[]{0xFFA78BFA, 0xFF6D28D9};
            case "tidy": return new int[]{0xFF34D399, 0xFF047857};
            case "scout": return new int[]{0xFFFB923C, 0xFFC2410C};
            case "updater": return new int[]{0xFFFACC15, 0xFFA16207};
            default: return new int[]{0xFFF472B6, 0xFFBE185D};
        }
    }

    private void fill(int c) { p.setStyle(Paint.Style.FILL); p.setColor(c); }
    private void line(int c, float w) { p.setStyle(Paint.Style.STROKE); p.setColor(c); p.setStrokeWidth(w); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND); }
    private static float wave(double t, double period) { return (float) Math.sin(t / period * 2 * Math.PI); }

    @Override protected void onDraw(Canvas c) {
        double t = still ? 0 : SystemClock.uptimeMillis() / 1000.0;
        boolean working = state.equals("working"), needs = state.equals("needs"), paused = state.equals("paused");
        int[] col = colours();
        int body = col[0], deep = col[1];
        if (paused) { body = mix(body, 0xFF9AA3AF, .6f); deep = mix(deep, 0xFF6B7280, .6f); }
        float s = Math.min(getWidth() / 120f, getHeight() / 124f);
        c.save();
        c.translate((getWidth() - 120 * s) / 2, (getHeight() - 124 * s) / 2);
        c.scale(s, s);
        double speed = working ? 1.6 : paused ? 6 : 3.2;
        float lift = needs ? (float) Math.max(0, Math.sin(t * Math.PI)) * -9 : wave(t, speed) * -5;
        // shadow
        fill(0x2E000000);
        float sh = 1 + lift / 30f;
        r.set(60 - 26 * sh, 114, 60 + 26 * sh, 122);
        c.drawOval(r, p);
        c.save();
        c.translate(0, lift);
        // antenna and bulb
        line(deep, 3); c.drawLine(60, 30, 60, 18, p);
        float glow = working ? .5f + .5f * wave(t, .6) : .7f + .3f * wave(t, 2.4);
        fill(needs ? 0xFFF59E0B : working ? 0xFFFFFFFF : body); p.setAlpha((int) (255 * glow)); c.drawCircle(60, 15, 5, p); p.setAlpha(255);
        // head, visor
        fill(body); r.set(30, 30, 90, 74); c.drawRoundRect(r, 16, 16, p);
        line(deep, 2); c.drawRoundRect(r, 16, 16, p);
        fill(0xFF0B1220); r.set(37, 40, 83, 64); c.drawRoundRect(r, 10, 10, p);
        // eyes
        if (paused) {
            line(0xFFE6FBFF, 3); c.drawLine(45, 53, 54, 53, p); c.drawLine(66, 53, 75, 53, p);
        } else {
            float dx = working ? 5 * wave(t, 1.1) : 0;
            double blink = (t % 4.5) / 4.5;
            float h = (!working && blink > .93 && blink < .97) ? 2 : 12;
            fill(needs ? 0xFFFFE8A3 : 0xFFE6FBFF);
            r.set(45 + dx, 52 - h / 2, 54 + dx, 52 + h / 2); c.drawRoundRect(r, 4.5f, 4.5f, p);
            r.set(66 + dx, 52 - h / 2, 75 + dx, 52 + h / 2); c.drawRoundRect(r, 4.5f, 4.5f, p);
        }
        // body, arms, chest light
        fill(body); r.set(40, 76, 80, 102); c.drawRoundRect(r, 10, 10, p);
        line(deep, 2); c.drawRoundRect(r, 10, 10, p);
        line(deep, 5);
        path.reset(); path.moveTo(40, 82); path.quadTo(28, 88, 30, 98); c.drawPath(path, p);
        c.save();
        if (working) c.rotate(-14 - 14 * wave(t, .8), 80, 82);
        path.reset(); path.moveTo(80, 82); path.quadTo(92, 88, 90, 98); c.drawPath(path, p);
        c.restore();
        fill(0xD9FFFFFF); c.drawCircle(60, 89, 4, p);
        tool(c, t, body, deep, working, paused);
        c.restore();
        // paused: z z drifting up; needs: a bouncing "!"; working: thinking dots
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        if (paused) {
            for (int i = 0; i < 2; i++) {
                double k = ((t + i * 1.4) % 3) / 3;
                fill(0xFF94A3B8); p.setAlpha((int) (255 * Math.sin(k * Math.PI))); p.setTextSize(12 - i * 2);
                c.drawText("z", 88 + i * 8 + (float) k * 6, 30 - i * 10 - (float) k * 10, p);
            }
            p.setAlpha(255);
        }
        if (needs) {
            float b = (float) Math.abs(Math.sin(t * Math.PI)) * -6;
            fill(0xFFF59E0B); c.drawCircle(96, 26 + b, 11, p);
            fill(0xFFFFFFFF); p.setTextSize(15); c.drawText("!", 96, 31 + b, p);
        }
        if (working) {
            for (int i = 0; i < 3; i++) {
                fill(body); p.setAlpha((int) (255 * (.5 + .5 * wave(t - i * .2, 1.2))));
                c.drawCircle(48 + i * 12, (i == 1 ? 4 : 6) - 3 * Math.max(0, wave(t - i * .2, 1.2)), 2.6f, p);
            }
            p.setAlpha(255);
        }
        c.restore();
        if (!still && isShown()) postInvalidateOnAnimation();
    }

    /** The kind's tool. */
    private void tool(Canvas c, double t, int body, int deep, boolean working, boolean paused) {
        double run = paused ? 0 : t;
        switch (kind) {
            case "watcher": {
                line(deep, 3); c.drawLine(30, 40, 20, 30, p);
                fill(body); p.setAlpha(140);
                path.reset(); path.moveTo(22, 12); path.arcTo(new RectF(4, 12, 40, 48), 270, -90); path.lineTo(22, 12); path.close();
                c.drawPath(path, p); p.setAlpha(255);
                c.save(); c.rotate((float) (run * (working ? 300 : 130) % 360), 18, 26);
                line(0xFFFFFFFF, 2); c.drawLine(18, 26, 6, 14, p); c.restore();
                break;
            }
            case "keeper": {
                c.save(); c.rotate((float) (run * (working ? 300 : 60) % 360), 60, 86);
                fill(deep); c.drawCircle(60, 86, 7, p);
                line(0xFFFFFFFF, 3);
                for (int i = 0; i < 8; i++) { c.save(); c.rotate(i * 45, 60, 86); c.drawLine(60, 75, 60, 78, p); c.restore(); }
                c.restore();
                break;
            }
            case "tidy": {
                c.save(); c.rotate((float) (-14 * Math.max(0, Math.sin(run * Math.PI / .8))), 96, 58);
                line(deep, 3); c.drawLine(96, 58, 112, 104, p);
                fill(0xFFFBBF24); path.reset(); path.moveTo(104, 100); path.lineTo(118, 96); path.lineTo(122, 110); path.lineTo(108, 114); path.close(); c.drawPath(path, p);
                c.restore();
                for (int i = 0; i < 3 && !paused; i++) {
                    double k = ((t + i * .3) % 1.6) / 1.6;
                    fill(0xFFCBD5E1); p.setAlpha((int) (230 * Math.sin(k * Math.PI)));
                    c.drawCircle(100 + i * 6 + (float) k * 8, 112 - (float) k * 8, 2 - i * .3f, p);
                }
                p.setAlpha(255);
                break;
            }
            case "scout": {
                float px = (float) (-4 * Math.max(0, Math.sin(run * Math.PI / 3.6))), py = px * .75f;
                fill(0x99E0F2FE); c.drawCircle(98 + px, 70 + py, 9, p);
                line(deep, 3); c.drawCircle(98 + px, 70 + py, 9, p); c.drawLine(104 + px, 77 + py, 112 + px, 86 + py, p);
                for (int i = 0; i < 2 && !paused; i++) {
                    double k = ((t + i * .5) % 2) / 2;
                    line(body, 2.5f); p.setAlpha((int) (255 * Math.sin(k * Math.PI)));
                    float rr = 10 + i * 7 + (float) k * 4;
                    c.drawArc(new RectF(60 - rr, 15 - rr - (float) k * 4, 60 + rr, 15 + rr - (float) k * 4), 225, 90, false, p);
                }
                p.setAlpha(255);
                break;
            }
            case "updater": {
                float up = (float) (-3 * Math.max(0, Math.sin(run * Math.PI / (working ? .6 : 1.4))));
                fill(0x99E0F2FE); c.drawCircle(98, 76, 13, p);
                line(deep, 3); c.drawLine(98, 86 + up, 98, 66 + up, p);
                c.drawLine(91, 73 + up, 98, 66 + up, p); c.drawLine(105, 73 + up, 98, 66 + up, p);
                break;
            }
            default: {
                float k = paused ? 1 : .8f + .2f * wave(t, 2.2);
                c.save(); c.scale(k, k, 100, 32); c.rotate((float) (run * 20 % 360), 100, 32);
                fill(0xFFFDE68A); path.reset(); path.moveTo(100, 22); path.lineTo(103, 29); path.lineTo(110, 32); path.lineTo(103, 35);
                path.lineTo(100, 42); path.lineTo(97, 35); path.lineTo(90, 32); path.lineTo(97, 29); path.close(); c.drawPath(path, p);
                c.restore();
            }
        }
    }

    private static int mix(int a, int b, float k) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * k) << 16) | ((int) (ag + (bg - ag) * k) << 8) | (int) (ab + (bb - ab) * k);
    }
}
