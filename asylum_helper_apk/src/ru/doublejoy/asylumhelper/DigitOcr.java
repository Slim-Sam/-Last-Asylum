package ru.doublejoy.asylumhelper;

/**
 * Шаблонное распознавание цифр (03.12.2026). Без ML Kit и внешних библиотек:
 * жёлтая строка БМ и белые числа статов пишутся одним шрифтом, поэтому хватает
 * нормированной сетки 8×12. Шаблоны сняты с записей игрока (720×1280, кадры
 * V6/039, V1/007, V5/001…) и перепроверены на 92 кадрах: ни одной ошибки,
 * максимальный отказ 32 (жёлтые) и 16 (белые) при порогах ниже.
 * Цвет цифр: БМ — тёплый жёлтый (около 224,192,96) с тёмной обводкой, статы — белые.
 */
final class DigitOcr {
    static final int GW = 8, GH = 12;
    private static final int COL_RUN_MIN = 2;    // столбец «чернильный», если в нём ≥ 2 чернильных пикселей
    private static final int GLYPH_MIN = 6;      // глиф, если чернил ≥ 6
    private static final float ASPECT_W = 1.55f; // шире медианы в 1,55 раза → склеенные цифры, режем по тонкому столбцу
    /** Отказ шаблона (сумма |разниц| по 97 признакам), выше которого ответ сомнителен. */
    static final float GOLD_REJECT = 45f, WHITE_REJECT = 25f;

    private DigitOcr() {}

    /** Чернильность пикселя: mode 0 — жёлтая строка БМ, 1 — белые цифры статов,
     *  2 — строго белые, 3 — тёмно-синие цифры БМ в строках списка замены (запрос 19.12). */
    private static boolean ink(int mode, int r, int g, int b) {
        if (mode == 0) return r >= 200 && g >= 145 && b <= g - 55 && r >= g;
        if (mode == 3) return r <= 140 && b >= r && (b - r) >= 10;
        // строго белое: «Lv.N» реликвий — светло-голубой фон SR (185,216,237) и сиреневый SSR не попадают
        if (mode == 2) return r >= 205 && g >= 205 && b >= 205 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 30;
        return r >= 185 && g >= 185 && b >= 185 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) <= 45;
    }

    /** Двоичная маска полосы экрана; p[x*h+y] — быстрый проход по столбцам. box — доли ширины/высоты экрана. */
    static final class Mask {
        final boolean[] p; final int w, h;
        Mask(int w, int h) { this.w = w; this.h = h; p = new boolean[w * h]; }
        boolean get(int x, int y) { return p[x * h + y]; }
    }

    static Mask band(android.graphics.Bitmap bm, float x0, float y0, float x1, float y1, int mode) {
        int X0 = Math.max(0, Math.round(x0 * bm.getWidth())), X1 = Math.min(bm.getWidth(), Math.round(x1 * bm.getWidth()));
        int Y0 = Math.max(0, Math.round(y0 * bm.getHeight())), Y1 = Math.min(bm.getHeight(), Math.round(y1 * bm.getHeight()));
        Mask m = new Mask(X1 - X0, Y1 - Y0);
        if (m.w <= 0 || m.h <= 0) return m;
        int[] buf = new int[m.w * m.h];
        bm.getPixels(buf, 0, m.w, X0, Y0, m.w, m.h);
        for (int x = 0; x < m.w; x++) for (int y = 0; y < m.h; y++) {
            int c = buf[y * m.w + x]; // getPixels возвращает строки, маска хранится по столбцам
            m.p[x * m.h + y] = ink(mode, (c >> 16) & 255, (c >> 8) & 255, c & 255);
        }
        return m;
    }

    static final class Glyph {
        final int x0, x1, y0, y1;
        Glyph(int x0, int x1, int y0, int y1) { this.x0 = x0; this.x1 = x1; this.y0 = y0; this.y1 = y1; }
        int h() { return y1 - y0; }
        int w() { return x1 - x0; }
    }

    private static int colInk(Mask m, int x) { int n = 0; for (int y = 0; y < m.h; y++) if (m.get(x, y)) n++; return n; }
    private static int colInk(Mask m, int x, int t, int b) { int n = 0; for (int y = t; y < b; y++) if (m.get(x, y)) n++; return n; }

    private static void addGlyph(java.util.ArrayList<Glyph> out, Mask m, int s, int e) {
        int t = m.h, b = 0, ink = 0;
        for (int x = s; x < e; x++) for (int y = 0; y < m.h; y++) if (m.get(x, y)) { ink++; if (y < t) t = y; if (y + 1 > b) b = y + 1; }
        if (ink >= GLYPH_MIN && b > t) out.add(new Glyph(s, e, t, b));
    }

    /** Столбцы с чернилами → глифы; цифры отсечены по медианной высоте (значок БМ и мусор уходят), склейки разрезаны. */
    static java.util.ArrayList<Glyph> digitGlyphs(Mask m) {
        java.util.ArrayList<Glyph> gs = new java.util.ArrayList<>();
        int s = -1;
        for (int x = 0; x <= m.w; x++) {
            boolean on = x < m.w && colInk(m, x) >= COL_RUN_MIN;
            if (on && s < 0) s = x;
            if (!on && s >= 0) { addGlyph(gs, m, s, x); s = -1; }
        }
        if (gs.isEmpty()) return gs;
        int n = gs.size();
        int[] hs = new int[n];
        for (int i = 0; i < n; i++) hs[i] = gs.get(i).h();
        java.util.Arrays.sort(hs);
        int hmed = hs[n / 2];
        java.util.ArrayList<Glyph> ds = new java.util.ArrayList<>();
        for (Glyph g : gs) if (g.h() >= hmed * 0.75f && g.h() <= hmed * 1.2f) ds.add(g);
        if (ds.isEmpty()) return ds;
        int[] ws = new int[ds.size()];
        for (int i = 0; i < ds.size(); i++) ws[i] = ds.get(i).w();
        java.util.Arrays.sort(ws);
        int wmed = ws[ws.length / 2];
        java.util.ArrayList<Glyph> out = new java.util.ArrayList<>();
        for (Glyph g : ds) {
            if (g.w() > wmed * ASPECT_W) { // «11», «44»…: режем по самым тонким столбцам
                int parts = Math.max(2, Math.min(8, Math.round((float) g.w() / wmed)));
                int half = Math.max(1, wmed / 3);
                int[] cuts = new int[parts + 1];
                cuts[0] = g.x0; cuts[parts] = g.x1;
                for (int k = 1; k < parts; k++) {
                    int c = g.x0 + k * g.w() / parts, best = -1, bestInk = Integer.MAX_VALUE;
                    for (int x = Math.max(g.x0 + 1, c - half); x <= Math.min(g.x1 - 1, c + half); x++) {
                        int v = colInk(m, x, g.y0, g.y1);
                        if (v < bestInk) { bestInk = v; best = x; }
                    }
                    cuts[k] = best > 0 ? best : c;
                }
                for (int k = 0; k < parts; k++) {
                    int a = cuts[k], b2 = cuts[k + 1];
                    if (b2 - a < 2) continue;
                    int ink = 0;
                    for (int x = a; x < b2; x++) ink += colInk(m, x, g.y0, g.y1);
                    if (ink >= GLYPH_MIN) out.add(new Glyph(a, b2, g.y0, g.y1));
                }
            } else out.add(g);
        }
        java.util.ArrayList<Glyph> fin = new java.util.ArrayList<>();
        for (Glyph g : out) if (g.h() >= hmed * 0.75f) fin.add(g);
        return fin;
    }

    /** Признаки глифа: 8×12 доля чернил по клеткам + отношение сторон (последний элемент). */
    static float[] feat(Mask m, Glyph g) {
        float[] f = new float[GW * GH + 1];
        int w = g.w(), h = g.h();
        for (int j = 0; j < GH; j++) for (int i = 0; i < GW; i++) {
            int ya = j * h / GH, yb = Math.max(j * h / GH + 1, (j + 1) * h / GH);
            int xa = i * w / GW, xb = Math.max(i * w / GW + 1, (i + 1) * w / GW);
            int ink = 0, tot = 0;
            for (int y = ya; y < yb; y++) for (int x = xa; x < xb; x++) { tot++; if (m.get(g.x0 + x, g.y0 + y)) ink++; }
            f[j * GW + i] = tot == 0 ? 0f : (float) ink / tot;
        }
        f[GW * GH] = h == 0 ? 0f : (float) w / h;
        return f;
    }

    static float dist(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]);
        return s;
    }

    /** Читает полосу цифр: строка цифр и (если передан rejectOut) максимальный отказ шаблона. */
    static String read(android.graphics.Bitmap bm, float x0, float y0, float x1, float y1, int mode, float[] rejectOut) {
        Mask m = band(bm, x0, y0, x1, y1, mode);
        java.util.ArrayList<Glyph> gs = digitGlyphs(m);
        StringBuilder sb = new StringBuilder();
        float worst = 0;
        float[][] T = mode == 0 ? Tmpl.GOLD : Tmpl.WHITE;
        for (Glyph g : gs) {
            float[] f = feat(m, g);
            float best = Float.MAX_VALUE; int bd = 0;
            for (int d = 0; d < 10; d++) {
                float v = dist(f, T[d]);
                if (v < best) { best = v; bd = d; }
            }
            sb.append((char) ('0' + bd));
            if (best > worst) worst = best;
        }
        if (rejectOut != null && rejectOut.length > 0) rejectOut[0] = worst;
        return sb.toString();
    }

    /** A badge is ONE glyph, not an arbitrary digit string. Keep runner-up distance
     * so a larger absolute allowance cannot accept ambiguous 2/3/7 shapes. */
    static final class SingleRead {
        final String value;
        final float error, margin;
        final int glyphCount;
        SingleRead(String value, float error, float margin, int glyphCount) {
            this.value=value; this.error=error; this.margin=margin; this.glyphCount=glyphCount;
        }
    }

    static SingleRead readSingleWhite(Mask mask) {
        java.util.ArrayList<Glyph> gs = digitGlyphs(mask);
        if (gs.size()!=1) return new SingleRead("", 999f, 0f, gs.size());
        Glyph g=gs.get(0);
        if (g.h()<6 || g.w()<2 || g.w()>(g.h()*1.1f))
            return new SingleRead("", 999f, 0f, gs.size());
        float[] f=feat(mask,g);
        float best=Float.MAX_VALUE, second=Float.MAX_VALUE;
        int digit=-1;
        for(int d=0;d<10;d++) {
            float v=dist(f,Tmpl.WHITE[d]);
            if(v<best){second=best;best=v;digit=d;}
            else if(v<second) second=v;
        }
        return new SingleRead(Integer.toString(digit),best,second-best,1);
    }

    /** The game has at most FOUR squads. An impossible digit is a veto, never
     * remapped to the nearest legal one. Only the runner-up margin is computed
     * within the legal domain: a real 2 must not compete with an impossible 7. */
    static SingleRead readSquadWhite(Mask mask) {
        SingleRead global=readSingleWhite(mask);
        if(!global.value.matches("[1-4]")) return global;
        Glyph glyph=digitGlyphs(mask).get(0);
        float[] feature=feat(mask,glyph);
        int winner=Integer.parseInt(global.value);
        float second=Float.MAX_VALUE;
        for(int d=1;d<=4;d++) if(d!=winner)
            second=Math.min(second,dist(feature,Tmpl.WHITE[d]));
        return new SingleRead(global.value,global.error,second-global.error,global.glyphCount);
    }

    static boolean isConfidentSquadDigit(SingleRead read) {
        return read!=null && read.glyphCount==1 && read.value.matches("[1-4]")
            && read.error<=WHITE_REJECT && read.margin>=6f;
    }

    // ---------- шаблоны: сетка 8×12 построчно, последним — аспект w/h ----------
    static final class Tmpl {
        static final float[][] GOLD = {
            new float[]{
                0.00f, 0.22f, 0.77f, 0.85f, 0.91f, 0.80f, 0.36f, 0.00f, 0.08f, 0.84f, 0.99f, 1.00f, 1.00f, 1.00f, 0.95f, 0.23f, 0.43f, 0.99f, 0.99f, 1.00f, 0.99f, 1.00f, 1.00f, 0.63f, 0.91f, 0.99f, 1.00f, 0.26f, 0.07f, 0.90f, 1.00f, 0.83f, 0.96f, 0.99f, 0.99f, 0.01f, 0.00f, 0.82f, 1.00f, 0.89f, 0.98f, 1.00f, 0.99f, 0.01f, 0.00f, 0.82f, 1.00f, 0.98f, 1.00f, 1.00f, 0.99f, 0.01f, 0.00f, 0.82f, 1.00f, 0.95f, 0.99f, 1.00f, 0.99f, 0.01f, 0.00f, 0.82f, 1.00f, 0.92f, 0.98f, 1.00f, 1.00f, 0.19f, 0.05f, 0.87f, 1.00f, 0.84f, 0.56f, 1.00f, 1.00f, 0.87f, 0.78f, 1.00f, 1.00f, 0.76f, 0.22f, 0.99f, 0.98f, 1.00f, 1.00f, 1.00f, 1.00f, 0.35f, 0.00f, 0.37f, 0.85f, 1.00f, 1.00f, 0.93f, 0.46f, 0.05f, 0.750f
            },
            new float[]{
                0.04f, 0.21f, 0.61f, 0.61f, 0.71f, 0.86f, 0.94f, 0.71f, 0.71f, 0.99f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.98f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.45f, 0.46f, 0.38f, 0.48f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.22f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.30f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.37f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.43f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.43f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.41f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.37f, 1.00f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.20f, 1.00f, 1.00f, 1.00f, 0.97f, 0.500f
            },
            new float[]{
                0.01f, 0.82f, 0.98f, 0.99f, 0.99f, 0.98f, 0.47f, 0.00f, 0.06f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.45f, 0.08f, 0.99f, 1.00f, 0.96f, 1.00f, 1.00f, 1.00f, 0.68f, 0.00f, 0.00f, 0.00f, 0.00f, 0.19f, 1.00f, 1.00f, 0.71f, 0.00f, 0.00f, 0.00f, 0.00f, 0.24f, 1.00f, 1.00f, 0.69f, 0.00f, 0.00f, 0.00f, 0.00f, 0.75f, 1.00f, 1.00f, 0.50f, 0.00f, 0.00f, 0.00f, 0.53f, 1.00f, 1.00f, 1.00f, 0.13f, 0.00f, 0.01f, 0.55f, 1.00f, 1.00f, 0.89f, 0.17f, 0.00f, 0.03f, 0.82f, 1.00f, 1.00f, 0.93f, 0.18f, 0.00f, 0.00f, 0.59f, 1.00f, 1.00f, 1.00f, 0.75f, 0.50f, 0.50f, 0.40f, 0.93f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 1.00f, 0.99f, 0.91f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.98f, 0.730f
            },
            new float[]{
                0.35f, 0.85f, 0.89f, 0.97f, 0.85f, 0.85f, 0.55f, 0.03f, 0.44f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.45f, 0.42f, 0.82f, 0.55f, 0.62f, 1.00f, 1.00f, 1.00f, 0.82f, 0.00f, 0.00f, 0.00f, 0.00f, 0.50f, 1.00f, 1.00f, 0.94f, 0.00f, 0.18f, 0.35f, 0.35f, 0.92f, 1.00f, 1.00f, 0.67f, 0.00f, 0.50f, 1.00f, 1.00f, 1.00f, 1.00f, 0.97f, 0.19f, 0.00f, 0.50f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.43f, 0.00f, 0.04f, 0.38f, 0.38f, 0.82f, 1.00f, 1.00f, 0.96f, 0.00f, 0.00f, 0.00f, 0.00f, 0.43f, 1.00f, 1.00f, 1.00f, 0.50f, 0.50f, 0.50f, 0.51f, 0.99f, 1.00f, 1.00f, 0.96f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.77f, 0.86f, 1.00f, 1.00f, 1.00f, 1.00f, 0.92f, 0.54f, 0.10f, 0.660f
            },
            new float[]{
                0.00f, 0.00f, 0.00f, 0.16f, 0.80f, 0.94f, 0.81f, 0.04f, 0.00f, 0.00f, 0.00f, 0.70f, 1.00f, 1.00f, 0.99f, 0.07f, 0.00f, 0.00f, 0.21f, 0.97f, 1.00f, 1.00f, 1.00f, 0.06f, 0.00f, 0.02f, 0.77f, 1.00f, 0.98f, 1.00f, 1.00f, 0.06f, 0.00f, 0.34f, 0.99f, 0.83f, 0.67f, 1.00f, 1.00f, 0.06f, 0.01f, 0.80f, 0.99f, 0.31f, 0.48f, 1.00f, 1.00f, 0.06f, 0.47f, 1.00f, 0.87f, 0.08f, 0.51f, 1.00f, 1.00f, 0.11f, 0.98f, 1.00f, 1.00f, 0.86f, 0.98f, 1.00f, 1.00f, 0.72f, 0.94f, 0.97f, 0.97f, 0.97f, 1.00f, 1.00f, 1.00f, 0.87f, 0.68f, 0.89f, 0.89f, 0.89f, 0.95f, 0.99f, 1.00f, 0.74f, 0.00f, 0.00f, 0.00f, 0.00f, 0.58f, 0.96f, 0.96f, 0.06f, 0.00f, 0.00f, 0.00f, 0.00f, 0.42f, 0.90f, 0.90f, 0.08f, 0.770f
            },
            new float[]{
                0.16f, 0.83f, 0.93f, 0.97f, 0.98f, 0.98f, 0.96f, 0.45f, 0.47f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.63f, 0.48f, 1.00f, 0.99f, 0.98f, 0.72f, 0.69f, 0.72f, 0.44f, 0.48f, 0.99f, 0.99f, 0.41f, 0.01f, 0.01f, 0.01f, 0.00f, 0.82f, 0.99f, 1.00f, 0.65f, 0.40f, 0.02f, 0.01f, 0.01f, 0.93f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.98f, 0.34f, 0.96f, 0.99f, 0.99f, 0.99f, 0.99f, 1.00f, 1.00f, 0.91f, 0.06f, 0.00f, 0.00f, 0.01f, 0.74f, 1.00f, 1.00f, 0.99f, 0.01f, 0.00f, 0.00f, 0.00f, 0.50f, 1.00f, 1.00f, 0.99f, 0.63f, 0.51f, 0.51f, 0.68f, 1.00f, 1.00f, 0.99f, 0.98f, 0.96f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.99f, 0.51f, 0.79f, 0.99f, 0.98f, 0.98f, 0.98f, 0.67f, 0.39f, 0.03f, 0.640f
            },
            new float[]{
                0.00f, 0.00f, 0.00f, 0.36f, 0.80f, 0.85f, 0.59f, 0.00f, 0.00f, 0.04f, 0.69f, 0.93f, 1.00f, 1.00f, 0.69f, 0.00f, 0.00f, 0.59f, 1.00f, 1.00f, 1.00f, 1.00f, 0.54f, 0.00f, 0.13f, 0.99f, 1.00f, 0.75f, 0.14f, 0.00f, 0.00f, 0.00f, 0.52f, 1.00f, 1.00f, 0.54f, 0.39f, 0.35f, 0.21f, 0.00f, 0.80f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.96f, 0.26f, 0.95f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.70f, 0.94f, 1.00f, 1.00f, 0.14f, 0.03f, 0.85f, 1.00f, 0.94f, 0.94f, 1.00f, 1.00f, 0.00f, 0.00f, 0.63f, 1.00f, 0.94f, 0.64f, 1.00f, 1.00f, 0.66f, 0.51f, 0.99f, 1.00f, 0.73f, 0.25f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.52f, 0.00f, 0.39f, 0.87f, 1.00f, 1.00f, 1.00f, 0.58f, 0.03f, 0.760f
            },
            new float[]{
                0.55f, 0.93f, 0.96f, 0.98f, 0.99f, 0.99f, 0.99f, 0.75f, 0.96f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.81f, 1.00f, 0.98f, 0.98f, 0.98f, 1.00f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.03f, 1.00f, 1.00f, 0.86f, 0.00f, 0.00f, 0.00f, 0.00f, 0.52f, 1.00f, 1.00f, 0.65f, 0.00f, 0.00f, 0.00f, 0.03f, 0.95f, 1.00f, 1.00f, 0.22f, 0.00f, 0.00f, 0.00f, 0.48f, 1.00f, 1.00f, 0.84f, 0.00f, 0.00f, 0.00f, 0.00f, 0.96f, 1.00f, 1.00f, 0.41f, 0.00f, 0.00f, 0.00f, 0.29f, 1.00f, 1.00f, 0.89f, 0.00f, 0.00f, 0.00f, 0.00f, 0.68f, 1.00f, 1.00f, 0.55f, 0.00f, 0.00f, 0.00f, 0.01f, 0.99f, 1.00f, 1.00f, 0.30f, 0.00f, 0.00f, 0.00f, 0.45f, 1.00f, 1.00f, 0.81f, 0.00f, 0.00f, 0.00f, 0.680f
            },
            new float[]{
                0.00f, 0.27f, 0.65f, 0.88f, 0.97f, 0.71f, 0.41f, 0.02f, 0.16f, 0.85f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.41f, 0.51f, 1.00f, 1.00f, 0.74f, 0.64f, 0.99f, 1.00f, 0.76f, 0.56f, 1.00f, 1.00f, 0.00f, 0.00f, 0.78f, 1.00f, 0.87f, 0.50f, 1.00f, 1.00f, 0.32f, 0.18f, 0.91f, 1.00f, 0.69f, 0.10f, 0.87f, 1.00f, 1.00f, 1.00f, 1.00f, 0.93f, 0.21f, 0.24f, 0.84f, 1.00f, 1.00f, 1.00f, 1.00f, 0.94f, 0.29f, 0.72f, 1.00f, 1.00f, 0.60f, 0.46f, 0.93f, 1.00f, 0.78f, 0.95f, 1.00f, 0.93f, 0.00f, 0.00f, 0.56f, 1.00f, 0.98f, 0.97f, 1.00f, 1.00f, 0.55f, 0.50f, 0.91f, 1.00f, 0.94f, 0.74f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.85f, 0.15f, 0.59f, 0.96f, 0.99f, 0.99f, 1.00f, 0.71f, 0.19f, 0.730f
            },
            new float[]{
                0.00f, 0.29f, 0.81f, 0.87f, 0.95f, 0.84f, 0.44f, 0.00f, 0.16f, 0.92f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.28f, 0.66f, 1.00f, 1.00f, 0.74f, 0.71f, 1.00f, 1.00f, 0.70f, 0.99f, 1.00f, 0.95f, 0.00f, 0.00f, 0.75f, 1.00f, 0.89f, 1.00f, 1.00f, 0.86f, 0.00f, 0.00f, 0.72f, 1.00f, 0.96f, 0.98f, 1.00f, 1.00f, 0.58f, 0.46f, 0.93f, 1.00f, 0.94f, 0.50f, 1.00f, 1.00f, 0.99f, 0.98f, 1.00f, 1.00f, 0.91f, 0.01f, 0.55f, 0.80f, 0.81f, 0.79f, 1.00f, 1.00f, 0.89f, 0.00f, 0.00f, 0.00f, 0.00f, 0.33f, 0.98f, 1.00f, 0.68f, 0.00f, 0.17f, 0.54f, 0.98f, 1.00f, 1.00f, 1.00f, 0.38f, 0.00f, 0.36f, 1.00f, 1.00f, 1.00f, 1.00f, 0.79f, 0.06f, 0.00f, 0.35f, 1.00f, 1.00f, 0.79f, 0.41f, 0.03f, 0.00f, 0.740f
            }
        };
        static final float[][] WHITE = {
            new float[]{
                0.00f, 0.00f, 0.52f, 1.00f, 1.00f, 0.94f, 0.13f, 0.00f, 0.01f, 0.65f, 1.00f, 1.00f, 1.00f, 1.00f, 0.88f, 0.09f, 0.38f, 0.98f, 0.99f, 0.60f, 0.50f, 0.81f, 1.00f, 0.57f, 0.71f, 1.00f, 0.81f, 0.00f, 0.00f, 0.20f, 1.00f, 0.73f, 0.87f, 1.00f, 0.53f, 0.00f, 0.00f, 0.07f, 0.99f, 0.96f, 0.95f, 1.00f, 0.47f, 0.00f, 0.00f, 0.06f, 0.98f, 1.00f, 0.98f, 1.00f, 0.47f, 0.00f, 0.00f, 0.05f, 0.98f, 1.00f, 0.93f, 1.00f, 0.47f, 0.00f, 0.00f, 0.06f, 0.99f, 0.99f, 0.80f, 1.00f, 0.63f, 0.00f, 0.00f, 0.08f, 1.00f, 0.85f, 0.68f, 1.00f, 0.95f, 0.03f, 0.00f, 0.43f, 1.00f, 0.66f, 0.10f, 0.94f, 1.00f, 0.94f, 0.87f, 1.00f, 1.00f, 0.37f, 0.00f, 0.25f, 0.84f, 1.00f, 1.00f, 0.97f, 0.53f, 0.06f, 0.720f
            },
            new float[]{
                0.00f, 0.00f, 0.08f, 0.09f, 0.41f, 0.98f, 1.00f, 0.79f, 0.64f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.91f, 0.99f, 1.00f, 1.00f, 0.84f, 0.99f, 1.00f, 1.00f, 0.94f, 0.00f, 0.00f, 0.00f, 0.00f, 0.12f, 1.00f, 1.00f, 0.96f, 0.00f, 0.00f, 0.00f, 0.00f, 0.03f, 1.00f, 1.00f, 0.94f, 0.00f, 0.00f, 0.00f, 0.00f, 0.03f, 1.00f, 1.00f, 0.94f, 0.00f, 0.00f, 0.00f, 0.00f, 0.03f, 1.00f, 1.00f, 0.94f, 0.00f, 0.00f, 0.00f, 0.00f, 0.04f, 1.00f, 1.00f, 0.94f, 0.00f, 0.00f, 0.00f, 0.00f, 0.04f, 1.00f, 1.00f, 0.95f, 0.00f, 0.00f, 0.00f, 0.00f, 0.04f, 1.00f, 1.00f, 0.95f, 0.00f, 0.00f, 0.00f, 0.00f, 0.03f, 1.00f, 1.00f, 0.94f, 0.00f, 0.00f, 0.00f, 0.00f, 0.02f, 0.98f, 1.00f, 0.89f, 0.470f
            },
            new float[]{
                0.00f, 0.58f, 1.00f, 1.00f, 1.00f, 0.99f, 0.14f, 0.00f, 0.10f, 0.98f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.28f, 0.06f, 0.49f, 0.50f, 0.48f, 0.52f, 0.91f, 1.00f, 0.74f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.48f, 1.00f, 0.86f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.61f, 1.00f, 0.82f, 0.00f, 0.00f, 0.00f, 0.00f, 0.14f, 0.98f, 1.00f, 0.46f, 0.00f, 0.00f, 0.00f, 0.04f, 0.98f, 1.00f, 0.94f, 0.01f, 0.00f, 0.00f, 0.09f, 0.82f, 1.00f, 0.90f, 0.22f, 0.00f, 0.00f, 0.21f, 0.95f, 1.00f, 0.72f, 0.04f, 0.00f, 0.00f, 0.17f, 0.99f, 1.00f, 0.91f, 0.00f, 0.00f, 0.00f, 0.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.92f, 0.78f, 0.80f, 0.75f, 0.94f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.91f, 0.680f
            },
            new float[]{
                0.01f, 0.78f, 1.00f, 1.00f, 1.00f, 0.80f, 0.00f, 0.00f, 0.14f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.92f, 0.16f, 0.06f, 0.50f, 0.27f, 0.33f, 0.53f, 1.00f, 1.00f, 0.54f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.95f, 1.00f, 0.58f, 0.00f, 0.00f, 0.00f, 0.00f, 0.21f, 0.99f, 1.00f, 0.52f, 0.00f, 0.22f, 0.72f, 0.97f, 1.00f, 1.00f, 0.73f, 0.00f, 0.00f, 0.24f, 1.00f, 1.00f, 1.00f, 1.00f, 0.74f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.48f, 0.98f, 1.00f, 0.67f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.76f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.01f, 0.92f, 1.00f, 1.00f, 0.68f, 0.66f, 0.50f, 0.55f, 0.95f, 1.00f, 1.00f, 0.58f, 0.79f, 1.00f, 1.00f, 1.00f, 1.00f, 0.92f, 0.51f, 0.00f, 0.650f
            },
            new float[]{
                0.00f, 0.00f, 0.00f, 0.00f, 0.81f, 1.00f, 0.98f, 0.07f, 0.00f, 0.00f, 0.00f, 0.24f, 1.00f, 1.00f, 0.99f, 0.11f, 0.00f, 0.00f, 0.03f, 0.85f, 1.00f, 1.00f, 1.00f, 0.12f, 0.00f, 0.00f, 0.40f, 1.00f, 0.73f, 1.00f, 1.00f, 0.12f, 0.00f, 0.12f, 0.95f, 0.74f, 0.04f, 0.99f, 1.00f, 0.12f, 0.01f, 0.75f, 0.98f, 0.20f, 0.03f, 0.99f, 1.00f, 0.11f, 0.45f, 1.00f, 0.63f, 0.00f, 0.03f, 0.99f, 1.00f, 0.12f, 0.91f, 1.00f, 0.65f, 0.50f, 0.53f, 1.00f, 1.00f, 0.59f, 0.98f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.47f, 0.64f, 0.64f, 0.64f, 0.88f, 1.00f, 1.00f, 0.85f, 0.00f, 0.00f, 0.00f, 0.00f, 0.04f, 0.99f, 1.00f, 0.17f, 0.00f, 0.00f, 0.00f, 0.00f, 0.02f, 0.94f, 0.97f, 0.10f, 0.750f
            },
            new float[]{
                0.00f, 0.55f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.25f, 0.01f, 0.92f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.30f, 0.03f, 1.00f, 1.00f, 0.72f, 0.50f, 0.50f, 0.50f, 0.15f, 0.06f, 1.00f, 1.00f, 0.08f, 0.00f, 0.00f, 0.00f, 0.00f, 0.39f, 1.00f, 0.99f, 0.07f, 0.00f, 0.00f, 0.00f, 0.00f, 0.83f, 1.00f, 1.00f, 1.00f, 1.00f, 0.99f, 0.60f, 0.05f, 0.94f, 0.99f, 0.96f, 0.97f, 1.00f, 1.00f, 1.00f, 0.65f, 0.00f, 0.00f, 0.00f, 0.00f, 0.02f, 0.89f, 1.00f, 0.98f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.54f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.02f, 0.89f, 1.00f, 0.93f, 0.72f, 0.65f, 0.50f, 0.65f, 0.99f, 1.00f, 1.00f, 0.47f, 0.98f, 1.00f, 1.00f, 1.00f, 1.00f, 0.90f, 0.42f, 0.00f, 0.640f
            },
            new float[]{
                0.00f, 0.00f, 0.00f, 0.00f, 0.61f, 1.00f, 0.61f, 0.00f, 0.00f, 0.00f, 0.40f, 0.98f, 1.00f, 1.00f, 0.64f, 0.00f, 0.00f, 0.52f, 1.00f, 1.00f, 0.75f, 0.50f, 0.31f, 0.00f, 0.15f, 0.99f, 1.00f, 0.36f, 0.00f, 0.00f, 0.00f, 0.00f, 0.52f, 1.00f, 0.74f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.94f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.90f, 0.22f, 1.00f, 1.00f, 1.00f, 0.54f, 0.40f, 0.95f, 1.00f, 0.70f, 1.00f, 1.00f, 0.52f, 0.00f, 0.00f, 0.17f, 0.98f, 0.99f, 1.00f, 1.00f, 0.25f, 0.00f, 0.00f, 0.00f, 0.95f, 1.00f, 0.93f, 1.00f, 0.51f, 0.00f, 0.00f, 0.13f, 1.00f, 0.98f, 0.36f, 1.00f, 1.00f, 0.57f, 0.50f, 0.94f, 1.00f, 0.65f, 0.00f, 0.45f, 0.90f, 1.00f, 1.00f, 1.00f, 0.71f, 0.07f, 0.710f
            },
            new float[]{
                0.88f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.97f, 0.99f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 1.00f, 0.50f, 0.50f, 0.50f, 0.50f, 0.50f, 0.80f, 1.00f, 1.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.67f, 1.00f, 0.87f, 0.00f, 0.00f, 0.00f, 0.00f, 0.07f, 0.99f, 1.00f, 0.43f, 0.00f, 0.00f, 0.00f, 0.00f, 0.48f, 1.00f, 0.95f, 0.02f, 0.00f, 0.00f, 0.00f, 0.05f, 0.91f, 1.00f, 0.55f, 0.00f, 0.00f, 0.00f, 0.00f, 0.41f, 1.00f, 0.99f, 0.11f, 0.00f, 0.00f, 0.00f, 0.00f, 0.86f, 1.00f, 0.66f, 0.00f, 0.00f, 0.00f, 0.00f, 0.30f, 1.00f, 1.00f, 0.19f, 0.00f, 0.00f, 0.00f, 0.00f, 0.75f, 1.00f, 0.71f, 0.00f, 0.00f, 0.00f, 0.00f, 0.21f, 1.00f, 1.00f, 0.27f, 0.00f, 0.00f, 0.00f, 0.670f
            },
            new float[]{
                0.00f, 0.07f, 0.78f, 1.00f, 1.00f, 1.00f, 0.32f, 0.01f, 0.11f, 0.73f, 1.00f, 0.97f, 0.95f, 1.00f, 0.95f, 0.24f, 0.48f, 1.00f, 0.84f, 0.17f, 0.00f, 0.55f, 1.00f, 0.70f, 0.61f, 1.00f, 0.56f, 0.00f, 0.00f, 0.17f, 0.98f, 0.71f, 0.34f, 0.98f, 0.81f, 0.05f, 0.03f, 0.36f, 1.00f, 0.63f, 0.01f, 0.56f, 1.00f, 0.99f, 0.95f, 1.00f, 0.90f, 0.11f, 0.02f, 0.47f, 1.00f, 0.96f, 0.95f, 1.00f, 0.79f, 0.07f, 0.47f, 0.96f, 0.80f, 0.15f, 0.01f, 0.52f, 1.00f, 0.61f, 0.83f, 1.00f, 0.26f, 0.00f, 0.00f, 0.02f, 0.84f, 0.99f, 0.99f, 1.00f, 0.46f, 0.00f, 0.00f, 0.14f, 0.88f, 1.00f, 0.50f, 1.00f, 0.99f, 0.59f, 0.57f, 0.82f, 1.00f, 0.72f, 0.05f, 0.46f, 0.86f, 0.95f, 0.97f, 0.95f, 0.72f, 0.13f, 0.720f
            },
            new float[]{
                0.00f, 0.00f, 0.84f, 1.00f, 1.00f, 0.86f, 0.00f, 0.00f, 0.07f, 0.81f, 1.00f, 1.00f, 1.00f, 1.00f, 0.91f, 0.12f, 0.71f, 1.00f, 0.86f, 0.33f, 0.20f, 0.74f, 1.00f, 0.61f, 0.98f, 1.00f, 0.32f, 0.00f, 0.00f, 0.20f, 1.00f, 0.81f, 1.00f, 1.00f, 0.26f, 0.00f, 0.00f, 0.07f, 1.00f, 1.00f, 0.89f, 1.00f, 0.61f, 0.00f, 0.00f, 0.33f, 1.00f, 1.00f, 0.29f, 1.00f, 1.00f, 0.89f, 0.70f, 1.00f, 1.00f, 0.99f, 0.00f, 0.39f, 0.89f, 0.99f, 0.85f, 0.73f, 1.00f, 0.83f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.46f, 1.00f, 0.63f, 0.00f, 0.00f, 0.00f, 0.00f, 0.43f, 0.98f, 1.00f, 0.33f, 0.00f, 0.23f, 0.90f, 1.00f, 1.00f, 1.00f, 0.70f, 0.01f, 0.00f, 0.33f, 1.00f, 0.95f, 0.79f, 0.41f, 0.00f, 0.00f, 0.720f
            }
        };
    }
}
