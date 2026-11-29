package io.unifiedtv.preview;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.Locale;

/**
 * Home's drawing helpers that know nothing of Home's state: text, glass and cards, the notice, the team badge and the
 * utility pill's glyphs (rule 5: Home draws on the UI thread of a 2 GB TV, so nothing here allocates per frame). Its
 * paints, rect and path are shared with Home, which reuses them between these calls; gradients are made once per place
 * and colour and kept ({@link ShaderCache}); the three typefaces are made once.
 */
final class HomePaint {
    static final int WHITE = 0xFFFAFAFC, MUTED = 0xFFC8CCD5;
    static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL),
            MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL),
            LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);

    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint type = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    final RectF rect = new RectF();
    final Path glyph = new Path();
    /** Dock tiles' gradients, by place and colours (6 or 8 places), and the focused tile's halo and shadow. */
    final ShaderCache cards = new ShaderCache(16), halos = new ShaderCache(16);

    HomePaint() { outline.setStyle(Paint.Style.STROKE); outline.setStrokeWidth(2); }

    /**
     * A few gradients kept by what they were made from (up to five numbers and three colours), so a frame that draws the
     * same thing again draws it with the same shader instead of a new one. A fixed number of places, reused in turn, so
     * a moving thing (the row of titles rising) costs what it did before and nothing grows. A hit allocates nothing.
     * The UI thread only.
     */
    static final class ShaderCache {
        private final int size; private final float[] at; private final int[] colours; private final Shader[] kept;
        private int next;
        /** For tests: how many gradients were made (a seam: a second identical frame must not add to it). */
        int made;
        ShaderCache(int size) { this.size = size; at = new float[size * 5]; colours = new int[size * 3]; kept = new Shader[size]; }
        /** The kept gradient made from exactly these values, or null. */
        Shader find(float a, float b, float c, float d, float e, int x, int y, int z) {
            for (int i = 0; i < size; i++) {
                if (kept[i] == null) continue;
                int f = i * 5, k = i * 3;
                if (at[f] == a && at[f + 1] == b && at[f + 2] == c && at[f + 3] == d && at[f + 4] == e
                        && colours[k] == x && colours[k + 1] == y && colours[k + 2] == z) return kept[i];
            }
            return null;
        }
        /** Keeps a gradient just made from these values (in place of the oldest when full) and returns it. */
        Shader keep(float a, float b, float c, float d, float e, int x, int y, int z, Shader s) {
            int i = next; next = (next + 1) % size; made++;
            int f = i * 5, k = i * 3;
            at[f] = a; at[f + 1] = b; at[f + 2] = c; at[f + 3] = d; at[f + 4] = e; colours[k] = x; colours[k + 1] = y; colours[k + 2] = z;
            kept[i] = s; return s;
        }
        void clear() { java.util.Arrays.fill(kept, null); next = 0; }
    }

    // --- text, cards and glass

    void text(Canvas c, String s, float x, float y, int size, int color, boolean bold, Paint.Align align) {
        type.setShader(null); type.setColor(color);
        type.setTextSize(size);
        type.setTypeface(bold ? MEDIUM : size == 66 ? LIGHT : REGULAR);
        type.setTextAlign(align);
        type.setShadowLayer(3, 0, 1, 0x52000000);
        c.drawText(s, x, y, type);
        type.clearShadowLayer();
    }

    /** One neutral glass dock tile: a soft diagonal gradient, the same shader for the same place and colours. */
    void card(Canvas c, float x, float y, float right, float bottom, float radius, int start, int end) {
        rect.set(x, y, right, bottom);
        Shader s = cards.find(x, y, right, bottom, 0, start, end, 0);
        if (s == null) s = cards.keep(x, y, right, bottom, 0, start, end, 0, new LinearGradient(x, y, right, bottom, start, end, Shader.TileMode.CLAMP));
        paint.setShader(s);
        paint.setColor(Color.WHITE);
        c.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);
    }

    /** Frosted glass over the scene's own light ({@code key}: a light id or "neutral"; MaterialScene.glass). */
    void glass(Canvas c, float l, float t, float r, float b, float radius, String key, boolean opaque) {
        rect.set(l, t, r, b);
        MaterialScene.glass(c, rect, radius, key, opaque);
    }

    /**
     * The focused tile's soft halo in the app's own colour ({@code glow}, no alpha), and the shadow under it (spec 32.3).
     * Leaves the canvas lifted by 12 px for the tile, as before.
     */
    void halo(Canvas c, float mid, float cy, float s, int glow) {
        float r = 170 * s;
        Shader h = halos.find(mid, cy, r, 0, 0, glow, 0, 0);
        if (h == null) h = halos.keep(mid, cy, r, 0, 0, glow, 0, 0, new RadialGradient(mid, cy, r, new int[]{0x5A000000 | glow, 0x00000000 | glow}, null, Shader.TileMode.CLAMP));
        paint.setShader(h);
        c.drawCircle(mid, cy, r, paint); paint.setShader(null);
        c.save(); c.translate(mid, cy + 97 * s); c.scale(1, .27f);
        float d = 155 * s;
        Shader under = halos.find(d, 0, 0, 0, 1, 0, 0, 0);
        if (under == null) under = halos.keep(d, 0, 0, 0, 1, 0, 0, 0, new RadialGradient(0, 0, d, new int[]{0x68000000, 0x00000000}, null, Shader.TileMode.CLAMP));
        paint.setShader(under);
        c.drawCircle(0, 0, d, paint); c.restore(); paint.setShader(null); c.translate(0, -12 * s);
    }

    /** The shadow under a lifted poster in the row: always the same, so made once. */
    private Shader posterShadow;
    Shader posterShadow() {
        if (posterShadow == null) posterShadow = new RadialGradient(0, 0, 150, new int[]{0x70000000, 0x00000000}, null, Shader.TileMode.CLAMP);
        return posterShadow;
    }
    /** The illustrated gradient behind the neutral scene while its picture is away: made once per colour set. */
    private Shader neutral; private int neutralTop, neutralMiddle, neutralBottom;
    Shader neutralGradient(float w, float h, int top, int middle, int bottom) {
        if (neutral == null || neutralTop != top || neutralMiddle != middle || neutralBottom != bottom) {
            neutral = new LinearGradient(0, 0, w * .78f, h, new int[]{top, middle, bottom}, new float[]{0, .7f, 1}, Shader.TileMode.CLAMP);
            neutralTop = top; neutralMiddle = middle; neutralBottom = bottom;
        }
        return neutral;
    }

    /** A short notice under the header; a longer one wraps onto a second line at the space nearest its middle. */
    void notice(Canvas c, String s, String key, boolean opaque) {
        if (s.length() <= 65) {
            glass(c, 365, 230, 1555, 320, 24, key, opaque);
            text(c, s, 960, 287, 27, WHITE, false, Paint.Align.CENTER);
            return;
        }
        int cut = s.lastIndexOf(' ', s.length() / 2); if (cut < 0) cut = s.indexOf(' ', s.length() / 2); if (cut < 0) cut = s.length() / 2;
        String second = s.substring(cut).trim();
        glass(c, 300, 222, 1620, 352, 24, key, opaque);
        text(c, s.substring(0, cut).trim(), 960, 278, 27, WHITE, false, Paint.Align.CENTER);
        text(c, second.length() > 75 ? second.substring(0, 72) + "…" : second, 960, 322, 27, WHITE, false, Paint.Align.CENTER);
    }

    /** Owner exception to SET-053: the permanent "Alarms off on this TV" notice, top centre. */
    void alarmsOff(Canvas c) {
        type.setTextSize(24); type.setTypeface(MEDIUM);
        float w = type.measureText(AlarmWatch.OFF_NOTICE) + 70;
        rect.set(960 - w / 2, 70, 960 + w / 2, 132); paint.setShader(null); paint.setColor(0xE0402018); c.drawRoundRect(rect, 31, 31, paint);
        outline.setColor(0xCCFFC9A8); outline.setStrokeWidth(2); c.drawRoundRect(rect, 31, 31, outline);
        paint.setColor(0xFFFFB37A); c.drawCircle(960 - w / 2 + 28, 101, 7, paint);
        text(c, AlarmWatch.OFF_NOTICE, 960 + 12, 110, 24, WHITE, true, Paint.Align.CENTER);
    }

    /** The generated badge: a disc split into the team's two colours, its short name on top. Drawn here; nothing downloaded. */
    void badge(Canvas c, Fixtures.Team t, float cx, float cy) {
        paint.setShader(null); paint.setColor(t.primary); c.drawCircle(cx, cy, 34, paint);
        rect.set(cx - 34, cy - 34, cx + 34, cy + 34); paint.setColor(t.secondary); c.drawArc(rect, 0, 180, true, paint);
        outline.setColor(0x80FFFFFF); outline.setStrokeWidth(2); c.drawCircle(cx, cy, 34, outline);
        rect.set(cx - 30, cy - 15, cx + 30, cy + 15); paint.setColor(t.primary); c.drawRoundRect(rect, 10, 10, paint);
        text(c, t.shortName, cx, cy + 8, t.shortName.length() > 3 ? 18 : 22, Fixtures.ink(t.primary), true, Paint.Align.CENTER);
    }

    // --- the utility pill's glyphs (UX-UTILITY-01/02): monochrome, text-free

    void iconPaint(int alpha, boolean fill) {
        icon.setColor(WHITE); icon.setAlpha(alpha); icon.setStyle(fill ? Paint.Style.FILL : Paint.Style.STROKE);
        icon.setStrokeWidth(3); icon.setStrokeCap(Paint.Cap.ROUND); icon.setStrokeJoin(Paint.Join.ROUND);
        icon.setShadowLayer(1.5f, 0, 1, 0x80000000);   // a microscopic shadow keeps it legible on bright pictures
    }
    /** The focused pill icon's one restrained lens, with a crisp outline (stronger with high contrast); never a pulse. */
    void lens(Canvas c, float cx, boolean strong) {
        rect.set(cx - 38, 70, cx + 38, 138);
        paint.setShader(null); paint.setColor(0x3DFFFFFF); c.drawRoundRect(rect, 24, 24, paint);
        outline.setColor(strong ? 0xFFFFFFFF : 0xD9F4F1F2); outline.setStrokeWidth(strong ? 4 : 3); c.drawRoundRect(rect, 24, 24, outline); outline.setStrokeWidth(2);
    }
    /**
     * The VPN shield (UX-UTILITY-02): monochrome, with a subtle mark for each state. A check only while Android reports
     * a connected VPN; a slash when disconnected; a dot while checking; nothing inside when unknown. It never says
     * Live TV is protected. Whether Live TV opens is LiveTvProtection's rule (OD-26), not the shield.
     */
    void shield(Canvas c, float cx, float cy, HomeUtilities.Look look) {
        iconPaint(look.alpha, false);
        glyph.reset(); glyph.moveTo(cx, cy - 20); glyph.lineTo(cx + 16, cy - 14); glyph.lineTo(cx + 16, cy - 1);
        glyph.quadTo(cx + 15, cy + 14, cx, cy + 21); glyph.quadTo(cx - 15, cy + 14, cx - 16, cy - 1); glyph.lineTo(cx - 16, cy - 14); glyph.close();
        c.drawPath(glyph, icon);
        mark(c, cx, cy, look);
    }
    /** The pill's small marks, the same for every status icon: a tick, an "off" slash across the icon, or a dot. */
    void mark(Canvas c, float cx, float cy, HomeUtilities.Look look) {
        switch (look.mark) {
            case TICK: glyph.reset(); glyph.moveTo(cx - 7, cy); glyph.lineTo(cx - 2, cy + 6); glyph.lineTo(cx + 8, cy - 6); c.drawPath(glyph, icon); break;
            case OFF: iconPaint(Math.min(255, look.alpha + 60), false); c.drawLine(cx - 15, cy + 15, cx + 15, cy - 15, icon); break;
            case DOT: iconPaint(look.alpha, true); c.drawCircle(cx, cy, 3, icon); break;
            default: break;
        }
    }
    /**
     * AirPlay (spec 7.1): a screen with an upward triangle. One rule for the pill (HomeUtilities.airPlayLook): dim with a
     * slash until AirPin offers AirPlay, then bright. Owner design: while an iPhone is casting ({@code casting}, known only
     * from AirPin's playing media session), the glyph brightens to full white with a soft halo.
     */
    void airPlay(Canvas c, float cx, float cy, HomeUtilities.Look look, boolean casting, boolean ready) {
        if (casting && ready) { iconPaint(90, false); icon.setShadowLayer(14, 0, 0, 0x8CFFFFFF); airPlayShape(c, cx, cy, -1); }
        int alpha = casting && look.bright() ? 255 : look.alpha;
        iconPaint(alpha, false);
        airPlayShape(c, cx, cy, alpha);
        if (look.mark != HomeUtilities.Mark.NONE) mark(c, cx, cy - 2, look);
    }
    private void airPlayShape(Canvas c, float cx, float cy, int fillAlpha) {
        glyph.reset();   // the screen, open at the bottom where the triangle sits
        glyph.moveTo(cx - 9, cy + 11); glyph.lineTo(cx - 18, cy + 11); glyph.quadTo(cx - 21, cy + 11, cx - 21, cy + 8);
        glyph.lineTo(cx - 21, cy - 12); glyph.quadTo(cx - 21, cy - 15, cx - 18, cy - 15); glyph.lineTo(cx + 18, cy - 15);
        glyph.quadTo(cx + 21, cy - 15, cx + 21, cy - 12); glyph.lineTo(cx + 21, cy + 8); glyph.quadTo(cx + 21, cy + 11, cx + 18, cy + 11);
        glyph.lineTo(cx + 9, cy + 11); c.drawPath(glyph, icon);
        if (fillAlpha >= 0) iconPaint(fillAlpha, true); else { icon.setStyle(Paint.Style.FILL); }
        glyph.reset(); glyph.moveTo(cx, cy + 3); glyph.lineTo(cx + 11, cy + 17); glyph.lineTo(cx - 11, cy + 17); glyph.close();
        c.drawPath(glyph, icon);
    }
    /** Owner's TCL, 25 October 2026: not lit as if an assistant were ready when none is set up (UX-UTILITY-02). */
    void microphone(Canvas c, float cx, float cy, boolean configured) {
        iconPaint(configured ? 235 : 150, false);
        c.drawRoundRect(cx - 7, cy - 18, cx + 7, cy + 4, 7, 7, icon);
        rect.set(cx - 13, cy - 8, cx + 13, cy + 12); c.drawArc(rect, 0, 180, false, icon);
        c.drawLine(cx, cy + 12, cx, cy + 19, icon); c.drawLine(cx - 7, cy + 19, cx + 7, cy + 19, icon);
    }
    void gear(Canvas c, float cx, float cy) {
        iconPaint(235, false);
        c.drawCircle(cx, cy, 11, icon); c.drawCircle(cx, cy, 4.5f, icon);
        for (int i = 0; i < 8; i++) {
            double a = Math.PI * i / 4;
            c.drawLine(cx + (float) (Math.cos(a) * 13), cy + (float) (Math.sin(a) * 13), cx + (float) (Math.cos(a) * 18), cy + (float) (Math.sin(a) * 18), icon);
        }
    }
    /**
     * Owner request, 25 October 2026: the VPN's country as a small round flag beside the shield (NordCountry). The TV's
     * emoji font draws the flag, clipped to a circle; a TV without flag emoji shows the two-letter code instead. Never a
     * claim of protection.
     */
    private final Path flagClip = new Path(); private final Paint flagType = new Paint(Paint.ANTI_ALIAS_FLAG); private String flagFor; private boolean flagGlyph;
    private final Paint.FontMetrics flagMetrics = new Paint.FontMetrics();
    void flag(Canvas c, float x, float y, String iso) {
        String f = NordCountry.flag(iso); if (f == null) return;
        if (!iso.equals(flagFor)) { flagFor = iso; flagType.setTextSize(30); flagGlyph = flagType.hasGlyph(f); }
        float r = 10;
        if (flagGlyph) {
            flagClip.reset(); flagClip.addCircle(x, y, r, Path.Direction.CW);
            c.save(); c.clipPath(flagClip); flagType.setTextAlign(Paint.Align.CENTER); flagType.setTextSize(30); flagType.setColor(WHITE);
            Paint.FontMetrics m = flagMetrics; flagType.getFontMetrics(m); c.drawText(f, x, y - (m.ascent + m.descent) / 2, flagType); c.restore();
        } else {
            paint.setShader(null); paint.setColor(0xCC1B2333); c.drawCircle(x, y, r, paint);
            text(c, iso.toUpperCase(Locale.ROOT), x, y + 4, 11, WHITE, true, Paint.Align.CENTER);
        }
        outline.setColor(0xB3FFFFFF); outline.setStrokeWidth(1.5f); c.drawCircle(x, y, r, outline); outline.setStrokeWidth(2);
    }
}
