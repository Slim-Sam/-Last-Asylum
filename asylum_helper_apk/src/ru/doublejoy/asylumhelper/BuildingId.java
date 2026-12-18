package ru.doublejoy.asylumhelper;

import android.content.Context;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * «Какое здание перед нами» (15.12) — тремя способами сразу:
 *  1) координаты: карта города (BlueStacks 720x1280, отдаление до упора, «в угол»), камера по счёту свайпов;
 *  2) надпись: подпись под зданием (рамку даёт BuildingPlates), сеть 24x96 читает название целиком;
 *  3) картинка: вырезка вокруг точки 150 px (при высоте 1280; масштаб — worldScale) → 40x40, сеть узнаёт здание по виду.
 * Итог — здание карты с наибольшим log P(картинка) + log P(надпись) − d²/2σ². Здания, которые на карте в единственном
 * числе (Святилище, Арена…), уточняют положение камеры (cameraCorrection), после чего различаются даже одинаковые
 * (5 плавильных цехов). Обучение и проверка — scripts/vision_detector/building_id. Веса — building_id_cnn.bin (LABLDG01).
 */
final class BuildingId {
    static final String ASSET_NAME = "building_id_cnn.bin";
    static final String MAGIC = "LABLDG01";
    static final String ASSET_SHA256 = "374daadffd9ea1e9efb22eab81ea0cfa17036ccd02844fd42a78a9cd7f9203d0";
    static final int IMG = 40, WIN = 150, PH = 24, PW = 96, EMB = 96;
    static final float SIGMA = 45f, SIGMA_LOCATED = 30f, EMPTY_DIST = 100f;

    static final String[] CODES = {"none", "sanctuary", "walls", "infirmary", "falcon", "lab", "gear_ws", "alliance_hall", "farm", "sawmill", "antidote_ws", "herb_garden", "iron_ws", "residence", "tavern", "builder", "grain_store", "wood_store", "herb_store", "monument", "lord_statue", "merchant", "scout", "furnace", "stable", "watchtower", "relic_hall", "alliance_stable", "explorer_camp", "raven_ws", "epigraph_ws", "raven_nest", "secret_ops", "smelter", "weaving_ws", "training", "arena", "barracks", "soldier_shelter", "ruins", "squad"};
    static final String[] NAMES_RU = {"нет здания", "Святилище", "Стены", "Лазарет", "Соколиная башня", "Исследовательская лаборатория", "Мастерская снаряжения", "Зал альянса", "Ферма", "Лесопилка", "Мастерская противоядий", "Цветник", "Мастерская железного рудника", "Резиденция", "Таверна", "Хижина строителя", "Зерновой склад", "Древесный склад", "Травяной склад", "Монумент", "Статуя лорда", "Кочевой торговец", "Отряд разведки", "Пылающая печь", "Личная конюшня", "Сторожевая башня", "Зал реликвий", "Конюшня альянса", "Лагерь исследователя", "Мастерская ворона", "Мастерская эпиграфов", "Гнездо ворона", "Центр тайных операций", "Плавильный цех", "Ткацкая мастерская", "Полигон", "Арена", "Казарма", "Солдатский приют", "Руины (стройка)", "Отряд 1–3"};
    /** Номер в таблице Building (0 — не установлен). */
    static final int[] BUILDING_IDS = {0, 1001, 1002, 1004, 1006, 1007, 1008, 1010, 1016, 1017, 1027, 1019, 0, 5021, 5008, 5031, 5023, 5024, 5025, 5038, 5056, 5040, 5033, 0, 5051, 5049, 5039, 5052, 5002, 5034, 5035, 5036, 5029, 5042, 5043, 1020, 5010, 5006, 5055, 0, 5013};
    static final int NT = CODES.length;

    /** Карта BlueStacks: тип и центр каждого здания в координатах кадра city_r01_c01 обхода c664db28. */
    static final int[] MAP_T = {39, 14, 11, 11, 11, 11, 11, 18, 1, 16, 17, 8, 8, 8, 8, 13, 15, 22, 22, 22, 19, 9, 9, 9, 9, 9, 10, 10, 10, 10, 10, 21, 20, 2, 12, 12, 12, 12, 23, 25, 24, 26, 27, 28, 6, 32, 33, 33, 33, 33, 33, 34, 34, 34, 34, 34, 4, 35, 35, 35, 35, 7, 38, 37, 3, 3, 3, 3, 29, 31, 36, 37, 37, 37, 30, 5};
    static final int[] MAP_X = {421, 646, 335, 439, 329, 439, 335, 598, 866, 884, 1037, 866, 963, 884, 982, 720, 933, 482, 640, 756, 1012, 1209, 1160, 1276, 1221, 1324, 1373, 1263, 1361, 1257, 1349, 1117, 1166, 1404, 1989, 1904, 2074, 2160, 1983, 1739, 2466, 2393, 2893, 1483, 1739, 1977, 1233, 1141, 1239, 1141, 1060, 1337, 1440, 1343, 1550, 1459, 1245, 1751, 1635, 1855, 1751, 1501, 1715, 1904, 1904, 2020, 2013, 2111, 2180, 2472, 2222, 2405, 2649, 2173, 2685, 2893};
    static final int[] MAP_Y = {461, 510, 601, 638, 693, 735, 784, 674, 656, 455, 552, 272, 272, 345, 357, 857, 857, 943, 1010, 1059, 1010, 370, 443, 418, 516, 498, 620, 668, 723, 766, 815, 705, 955, 955, 760, 808, 796, 870, 918, 1052, 735, 961, 1028, 1271, 1405, 1265, 1380, 1460, 1496, 1576, 1515, 1448, 1521, 1582, 1582, 1637, 1722, 1710, 1771, 1771, 1832, 1905, 2045, 1941, 1600, 1533, 1661, 1600, 1135, 1295, 1466, 1600, 1454, 1783, 1173, 1283};

    private final float[][] img, plate;
    private static volatile BuildingId cached;

    private BuildingId(float[][] t) {
        int[] head = {3 * 3 * 3 * 24, 24, 3 * 3 * 24 * 40, 40, 3 * 3 * 40 * 64, 64, 3 * 3 * 64 * 96, 96, 288 * EMB, EMB, EMB * NT, NT};
        int[] all = new int[24];
        System.arraycopy(head, 0, all, 0, 12); System.arraycopy(head, 0, all, 12, 12);
        CnnOps.validateTensorSizes(t, all);
        img = Arrays.copyOfRange(t, 0, 12); plate = Arrays.copyOfRange(t, 12, 24);
    }

    static BuildingId fromBytes(byte[] raw) { return new BuildingId(CnnOps.unpackModel(raw, MAGIC)); }

    static BuildingId get(Context ctx) throws IOException {
        BuildingId m = cached;
        if (m != null) return m;
        synchronized (BuildingId.class) {
            if (cached == null) cached = fromBytes(CnnOps.readPinnedModel(ctx.getAssets().open(ASSET_NAME), ASSET_SHA256));
            return cached;
        }
    }

    private static float[] head(float[][] W, float[] x, int h, int w, boolean isPlate) {
        float[] a = CnnOps.conv2d(x, h, w, 3, W[0], W[1], 3, 3, 24, 2, 2, 1, 1, true);
        int h1 = (h + 1) / 2, w1 = (w + 1) / 2;
        float[] b = CnnOps.conv2d(a, h1, w1, 24, W[2], W[3], 3, 3, 40, 2, 2, 1, 1, true);
        int h2 = (h1 + 1) / 2, w2 = (w1 + 1) / 2;
        float[] c = CnnOps.conv2d(b, h2, w2, 40, W[4], W[5], 3, 3, 64, 2, 2, 1, 1, true);
        int h3 = (h2 + 1) / 2, w3 = (w2 + 1) / 2;
        float[] d = CnnOps.conv2d(c, h3, w3, 64, W[6], W[7], 3, 3, 96, 1, 1, 1, 1, true);
        float[] feat = new float[288];
        for (int ch = 0; ch < 96; ch++) feat[96 + ch] = Float.NEGATIVE_INFINITY;
        int nCen = 0;
        for (int yy = 0; yy < h3; yy++) for (int xx = 0; xx < w3; xx++) {
            boolean cen = isPlate ? yy == 1 : (yy >= 1 && yy < 4 && xx >= 1 && xx < 4);
            if (cen) nCen++;
            int base = (yy * w3 + xx) * 96;
            for (int ch = 0; ch < 96; ch++) {
                float v = d[base + ch];
                feat[ch] += v;
                if (v > feat[96 + ch]) feat[96 + ch] = v;
                if (cen) feat[192 + ch] += v;
            }
        }
        float invAll = 1f / (h3 * w3), invCen = 1f / Math.max(1, nCen);
        for (int ch = 0; ch < 96; ch++) { feat[ch] *= invAll; feat[192 + ch] *= invCen; }
        float[] e = CnnOps.dense(feat, W[8], W[9], 288, EMB, true);
        return CnnOps.softmax(CnnOps.dense(e, W[10], W[11], EMB, NT, false));
    }

    /** Вероятности типов по картинке вокруг точки (cx, cy) в пикселях кадра. */
    float[] imageProbs(int[] argb, int w, int h, float cx, float cy) {
        float side = WIN * worldScale(w, h);
        float[] x = CnnOps.resizeCropRgb(argb, w, h, IMG, IMG, (cx - side / 2) / w, (cy - side / 2) / h, (cx + side / 2) / w, (cy + side / 2) / h);
        return head(img, x, IMG, IMG, false);
    }

    /** Вероятности типов по подписи; рамка (x0..y1) — пиксели кадра, как у BuildingPlates.Target после пересчёта по ширине. */
    float[] plateProbs(int[] argb, int w, int h, float x0, float y0, float x1, float y1) {
        float k = w / 720f;
        float[] x = CnnOps.resizeCropRgb(argb, w, h, PH, PW, (x0 - 4 * k) / w, (y0 - 3 * k) / h, (x1 + 4 * k) / w, (y1 + 3 * k) / h);
        return head(plate, x, PH, PW, true);
    }

    /**
     * Масштаб отдалённого города относительно BlueStacks 720x1280 (15.12, телефон): игра масштабирует город по
     * высоте экрана. Совмещение кадров телефона 720x1560 с кадрами BlueStacks: 1560/1280 = 1,219 (измерено 1,218).
     * При 16:9 совпадает с прежним «ширина/720».
     */
    static float worldScale(int w, int h) { return Math.max(w, h) / 1280f; }

    /** Точка кадра (пиксели) → координаты карты BlueStacks при камере (camX, camY) в тех же единицах. */
    static float[] toMap(float sx, float sy, int w, int h, float camX, float camY) {
        float k = worldScale(w, h);
        return new float[]{camX + sx / k, camY + sy / k};
    }

    /** Нажатие собирает ресурс (готовый сбор) или уводит камеру — такие здания разведка не нажимает. */
    static final String[] NO_TAP = {"farm", "sawmill", "antidote_ws", "herb_garden", "iron_ws", "squad"};
    static final float NO_TAP_P = 0.3f;

    static boolean noTapType(String code) { for (String c : NO_TAP) if (c.equals(code)) return true; return false; }

    /** Сумма вероятностей «нельзя нажимать» по распределению p. */
    static float noTapProb(float[] p) {
        float s = 0;
        for (int i = 0; i < p.length && i < NT; i++) if (noTapType(CODES[i])) s += p[i];
        return s;
    }

    /**
     * Для подписей BuildingPlates (координаты кадра ширины 720): true — не нажимать. Достаточно ЛЮБОГО из двух
     * способов: надпись или картинка у точки касания дают ≥ 0,3 «производство/ворота». Ошибиться в сторону
     * «не нажать» безопасно; в сторону «нажать» — нет (15.12: нажатие собрало противоядия).
     */
    boolean[] noTap(int[] argb, int w, int h, List<BuildingPlates.Target> plates) { return noTap(argb, w, h, plates, null); }

    /** То же; types (если не null, длиной plates.size()) — тип здания по обоим способам вместе (0 — не узнано). */
    boolean[] noTap(int[] argb, int w, int h, List<BuildingPlates.Target> plates, int[] types) {
        boolean[] out = new boolean[plates.size()];
        float k = w / 720f;
        for (int i = 0; i < plates.size(); i++) {
            BuildingPlates.Target t = plates.get(i);
            float[] pp = plateProbs(argb, w, h, t.x0 * k, t.y0 * k, t.x1 * k, t.y1 * k);
            float[] pi = imageProbs(argb, w, h, t.tapX * k, t.tapY * k);
            out[i] = noTapProb(pp) >= NO_TAP_P || noTapProb(pi) >= NO_TAP_P;
            if (types != null) {
                float[] q = combine(pi, pp); int best = 0;
                for (int j = 1; j < q.length; j++) if (q[j] > q[best]) best = j;
                types[i] = q[best] >= 0.5f ? best : 0;
            }
        }
        return out;
    }

    static final class Match {
        final int instance;   // номер здания на карте, −1 — нет здания
        final int type;
        final double score;
        Match(int instance, int type, double score) { this.instance = instance; this.type = type; this.score = score; }
        String code() { return CODES[type]; }
        String nameRu() { return NAMES_RU[type]; }
    }

    /**
     * Сочетание трёх способов. pImg — картинка (обязательно), pPlate — надпись или null, (mapX, mapY) — точка на карте
     * (точка экрана в пикселях при ширине 720 + положение камеры), sigma — доверие к координатам (45; после самопривязки 30).
     */
    static Match identify(float[] pImg, float[] pPlate, float mapX, float mapY, float sigma) {
        double best = Math.log(pImg[0] + 1e-6) - 0.5 * (EMPTY_DIST / sigma) * (EMPTY_DIST / sigma) + (pPlate != null ? Math.log(pPlate[0] + 1e-3) : 0);
        int bi = -1;
        for (int k = 0; k < MAP_T.length; k++) {
            double dx = MAP_X[k] - mapX, dy = MAP_Y[k] - mapY, d = Math.sqrt(dx * dx + dy * dy);
            if (d >= 4 * sigma) continue;
            int t = MAP_T[k];
            double s = Math.log(pImg[t] + 1e-6) - 0.5 * (d / sigma) * (d / sigma) + (pPlate != null ? Math.log(pPlate[t] + 1e-3) : 0);
            if (s > best) { best = s; bi = k; }
        }
        return new Match(bi, bi < 0 ? 0 : MAP_T[bi], best);
    }

    /** Только координаты: ближайшее здание карты не дальше 90 px, иначе −1. */
    static int nearest(float mapX, float mapY) {
        int bi = -1; double bd = 90;
        for (int k = 0; k < MAP_T.length; k++) {
            double d = Math.hypot(MAP_X[k] - mapX, MAP_Y[k] - mapY);
            if (d < bd) { bd = d; bi = k; }
        }
        return bi;
    }

    /**
     * Самопривязка камеры: по уверенно узнанным зданиям, которые на карте в единственном числе, — медиана сдвигов
     * «где на карте» − «где по счёту свайпов». pts — точки экрана (при ширине 720), probs — P(картинка)·P(надпись).
     * Возвращает {dx, dy} или null, если опорных зданий нет.
     */
    static float[] cameraCorrection(List<float[]> pts, List<float[]> probs, float camX, float camY) {
        List<float[]> d = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) {
            float[] q = probs.get(i); int t = 0;
            for (int j = 1; j < q.length; j++) if (q[j] > q[t]) t = j;
            if (t == 0 || q[t] <= 0.9f) continue;
            int only = -1, cnt = 0;
            for (int k = 0; k < MAP_T.length; k++) if (MAP_T[k] == t) { only = k; cnt++; }
            if (cnt != 1) continue;
            d.add(new float[]{MAP_X[only] - (pts.get(i)[0] + camX), MAP_Y[only] - (pts.get(i)[1] + camY)});
        }
        if (d.isEmpty()) return null;
        float[] xs = new float[d.size()], ys = new float[d.size()];
        for (int i = 0; i < d.size(); i++) { xs[i] = d.get(i)[0]; ys[i] = d.get(i)[1]; }
        return new float[]{median(xs), median(ys)};
    }

    private static float median(float[] a) {
        Arrays.sort(a); int n = a.length;
        return n % 2 == 1 ? a[n / 2] : 0.5f * (a[n / 2 - 1] + a[n / 2]);
    }

    /** Произведение и нормировка двух распределений (надпись может отсутствовать). */
    static float[] combine(float[] pImg, float[] pPlate) {
        float[] q = pImg.clone(); float s = 0;
        for (int i = 0; i < q.length; i++) { if (pPlate != null) q[i] *= pPlate[i]; s += q[i]; }
        for (int i = 0; i < q.length; i++) q[i] /= Math.max(1e-12f, s);
        return q;
    }
}
