package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Модуль 2: компактная свёрточная нейросеть идентификации всех 31 героев (hero_id_cnn.bin, LAHERO01).
 * Одинаково работает по портретам в сетке списка героев (4 колонки) и по 2.5D-персонажу на личной карточке
 * на любых соотношениях сторон (16:9 BlueStacks 720x1280/360x640 и 19.5:9 телефон 720x1552/720x1560/1080x2340).
 */
final class HeroIdCnn {
    static final String ASSET_NAME = "hero_id_cnn.bin";
    static final String MAGIC = "LAHERO01";
    // Update together with the packaged asset after a verified model export.
    private static final String ASSET_SHA256 = "50272f0f96e54334980f0cdcdba6c60611c247499c32ee777070bfb958ccb600";
    static final int INPUT_SIDE = 40;
    static final int EMBED_DIM = 96;
    static final int NUM_CLASSES = 32; // 0 = UNKNOWN/NON_HERO, 1..31 = H01..H31

    static final String[] HERO_CODES = {
        "UNKNOWN",
        "H01", "H02", "H03", "H04", "H05", "H06", "H07", "H08", "H09", "H10",
        "H11", "H12", "H13", "H14", "H15", "H16", "H17", "H18", "H19", "H20",
        "H21", "H22", "H23", "H24", "H25", "H26", "H27", "H28", "H29", "H30",
        "H31"
    };

    static final int[] HERO_IDS = {
        0,
        30006, 50001, 10007, 50003, 50002, 50006, 50011, 30003, 50007, 50004,
        50012, 50010, 30001, 10008, 20006, 30007, 40010, 30005, 30011, 50005,
        50008, 10006, 10005, 20009, 40001, 40002, 20005, 30004, 30010, 50009,
        50013
    };

    static final String[] HERO_NAMES_RU = {
        "UNKNOWN",
        "Марлена", "Даскал", "Артур", "Зоя", "Харпер",
        "Синтия", "Анни", "Клэр", "Красная Леди", "Шэдоу",
        "Джокер", "Ульфрид", "Белла", "Люциус", "Гриффит",
        "Хастар", "Эш", "Бестар", "Робин", "Луи",
        "Белл", "Селия", "Кессо", "Сивир", "Дюран",
        "Уильям", "Стеллар", "Гренвальд", "Кафа", "Билли",
        "Николь"
    };

    // Catalog identities, not contiguous rarity blocks. Kler is the observed UR promotion.
    static final String[] HERO_RARITIES = {
        "", "UR", "UR", "UR", "UR", "UR", "UR", "UR",
        "UR", "UR", "UR", "UR", "UR", "SSR", "SSR", "SSR",
        "SSR", "SSR", "SSR", "SR", "UR", "UR", "SSR", "SSR",
        "SSR", "SR", "SR", "SSR", "SSR", "SR", "UR", "UR"
    };

    static final float[] GRID_COLS_X0 = {0.0470f, 0.2831f, 0.5207f, 0.7569f};
    static final float GRID_BOX_W = 0.2003f;
    static final float GRID_H_OVER_W = 0.2251f;

    static final class HeroMatch {
        final int classIdx;
        final int heroId;
        final String code;
        final String nameRu;
        final String rarity;
        final float confidence;
        final float runnerUpConfidence;
        final float margin;
        final float personalDomainProb;
        final float lockedProb;
        final float[] probs;
        final float[] embedding;

        HeroMatch(int classIdx, float confidence, float runnerUpConfidence,
                  float personalDomainProb, float lockedProb, float[] probs, float[] embedding) {
            this.classIdx = classIdx;
            this.heroId = HERO_IDS[classIdx];
            this.code = HERO_CODES[classIdx];
            this.nameRu = HERO_NAMES_RU[classIdx];
            this.rarity = HERO_RARITIES[classIdx];
            this.confidence = confidence;
            this.runnerUpConfidence = runnerUpConfidence;
            this.margin = confidence - runnerUpConfidence;
            this.personalDomainProb = personalDomainProb;
            this.lockedProb = lockedProb;
            this.probs = probs;
            this.embedding = embedding;
        }

        boolean isKnownHero(float minConf, float minMargin) {
            return classIdx > 0 && confidence >= minConf && margin >= minMargin;
        }
    }

    static final class GridDetection {
        final int col;
        final float x0, y0, x1, y1;
        final float tapX, tapY;
        final HeroMatch match;

        GridDetection(int col, float x0, float y0, float x1, float y1, HeroMatch match) {
            this.col = col;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.tapX = 0.5f * (x0 + x1);
            this.tapY = 0.5f * (y0 + y1);
            this.match = match;
        }
    }

    private final float[] w1, b1, w2, b2, w3, b3, w4, b4, wd1, bd1, wd2, bd2;
    private static volatile HeroIdCnn cachedInstance;

    private HeroIdCnn(float[][] t) {
        CnnOps.validateTensorSizes(t, new int[]{3*3*3*24,24,3*3*24*40,40,3*3*40*64,64,3*3*64*96,96,288*EMBED_DIM,EMBED_DIM,EMBED_DIM*34,34});
        this.w1 = t[0]; this.b1 = t[1];
        this.w2 = t[2]; this.b2 = t[3];
        this.w3 = t[4]; this.b3 = t[5];
        this.w4 = t[6]; this.b4 = t[7];
        this.wd1 = t[8]; this.bd1 = t[9];
        this.wd2 = t[10]; this.bd2 = t[11];
    }

    static HeroIdCnn fromBytes(byte[] raw) {
        return new HeroIdCnn(CnnOps.unpackModel(raw, MAGIC));
    }

    static HeroIdCnn get(Context ctx) throws IOException {
        HeroIdCnn inst = cachedInstance;
        if (inst != null) return inst;
        synchronized (HeroIdCnn.class) {
            if (cachedInstance == null) {
                HeroIdCnn model = null;
                byte[] updated = CnnOps.overrideModel(ASSET_NAME);
                if (updated != null) {
                    try { model = fromBytes(updated); }
                    catch (RuntimeException e) { CnnOps.rejectOverride(ASSET_NAME); }
                }
                if (model == null) model = fromBytes(CnnOps.readPinnedModel(ctx.getAssets().open(ASSET_NAME), ASSET_SHA256));
                cachedInstance = model;
            }
            return cachedInstance;
        }
    }

    /** После установки/отката обновлённых весов следующий запуск возьмёт новую сеть; идущий обход держит свою. */
    static void dropCache() {
        synchronized (HeroIdCnn.class) { cachedInstance = null; }
    }

    static int classIndexByRussianName(String nameRu) {
        if (nameRu == null) return 0;
        String norm = nameRu.trim().toLowerCase(java.util.Locale.ROOT).replace('ё', 'е');
        for (int i = 1; i < HERO_NAMES_RU.length; i++) {
            String cand = HERO_NAMES_RU[i].toLowerCase(java.util.Locale.ROOT).replace('ё', 'е');
            if (cand.equals(norm)) return i;
        }
        return 0;
    }

    /** Масштабируемое от высоты окно 2.5D-персонажа на личной карточке (одинаково точно на 16:9 и 19.5:9). */
    static float[] personalPortraitBox(int w, int h) {
        float halfW = Math.min(0.45f, (0.2585f * h / Math.max(1f, (float) w)) * 0.5f);
        return new float[]{0.5f - halfW, 0.095f, 0.5f + halfW, 0.372f};
    }

    HeroMatch forwardPatch(float[] rgb40) {
        float[] h1 = CnnOps.conv2d(rgb40, 40, 40, 3, w1, b1, 3, 3, 24, 2, 2, 1, 1, true);   // 20x20x24
        float[] h2 = CnnOps.conv2d(h1, 20, 20, 24, w2, b2, 3, 3, 40, 2, 2, 1, 1, true);     // 10x10x40
        float[] h3 = CnnOps.conv2d(h2, 10, 10, 40, w3, b3, 3, 3, 64, 2, 2, 1, 1, true);     // 5x5x64
        float[] h4 = CnnOps.conv2d(h3, 5, 5, 64, w4, b4, 3, 3, 96, 1, 1, 1, 1, true);       // 5x5x96

        float[] feat = new float[288];
        for (int c = 0; c < 96; c++) feat[96 + c] = Float.NEGATIVE_INFINITY;

        for (int y = 0; y < 5; y++) {
            for (int x = 0; x < 5; x++) {
                int base = (y * 5 + x) * 96;
                boolean inCenter = (y >= 1 && y < 4 && x >= 1 && x < 4);
                for (int c = 0; c < 96; c++) {
                    float v = h4[base + c];
                    feat[c] += v;
                    if (v > feat[96 + c]) feat[96 + c] = v;
                    if (inCenter) feat[192 + c] += v;
                }
            }
        }
        float inv25 = 1.0f / 25.0f;
        float inv9 = 1.0f / 9.0f;
        for (int c = 0; c < 96; c++) {
            feat[c] *= inv25;
            feat[192 + c] *= inv9;
        }

        float[] d1 = CnnOps.dense(feat, wd1, bd1, 288, EMBED_DIM, true);
        float[] out = CnnOps.dense(d1, wd2, bd2, EMBED_DIM, 34, false);

        float[] logits = new float[NUM_CLASSES];
        System.arraycopy(out, 0, logits, 0, NUM_CLASSES);
        float[] probs = CnnOps.softmax(logits);
        float pPers = CnnOps.sigmoid(out[32]);
        float pLock = CnnOps.sigmoid(out[33]);

        int bestIdx = 0;
        float bestVal = -1f;
        float secondVal = -1f;
        for (int i = 0; i < NUM_CLASSES; i++) {
            float v = probs[i];
            if (v > bestVal) {
                secondVal = bestVal;
                bestVal = v;
                bestIdx = i;
            } else if (v > secondVal) {
                secondVal = v;
            }
        }
        return new HeroMatch(bestIdx, bestVal, Math.max(0f, secondVal), pPers, pLock, probs, d1);
    }

    HeroMatch identifyPersonalCard(Bitmap bm) {
        float[] box = personalPortraitBox(bm.getWidth(), bm.getHeight());
        float[] patch = CnnOps.resizeCropRgb(bm, INPUT_SIDE, INPUT_SIDE, box[0], box[1], box[2], box[3], null);
        return forwardPatch(patch);
    }

    List<GridDetection> scanHeroListGrid(Bitmap bm, float minConf) {
        int W = bm.getWidth();
        int H = bm.getHeight();
        float boxH = GRID_H_OVER_W * ((float) W / Math.max(1f, (float) H));
        float strideY = 0.014f;
        float yMin = 0.135f;
        float yMax = Math.min(0.88f, 0.92f - boxH);
        float[] dxs = {-0.006f, 0.0f, 0.006f};

        List<GridDetection> hits = new ArrayList<GridDetection>();
        float[] patchBuf = new float[INPUT_SIDE * INPUT_SIDE * 3];

        for (int col = 0; col < GRID_COLS_X0.length; col++) {
            float cx0Base = GRID_COLS_X0[col];
            for (int d = 0; d < dxs.length; d++) {
                float x0 = Math.max(0f, cx0Base + dxs[d]);
                float x1 = Math.min(1f, x0 + GRID_BOX_W);
                for (float y0 = yMin; y0 <= yMax + 1e-6f; y0 += strideY) {
                    CnnOps.resizeCropRgb(bm, INPUT_SIDE, INPUT_SIDE, x0, y0, x1, y0 + boxH, patchBuf);
                    HeroMatch m = forwardPatch(patchBuf);
                    if (m.classIdx > 0 && m.confidence >= minConf && m.personalDomainProb < 0.70f) {
                        hits.add(new GridDetection(col, x0, y0, x1, y0 + boxH, m));
                    }
                }
            }
        }

        Collections.sort(hits, new Comparator<GridDetection>() {
            @Override
            public int compare(GridDetection a, GridDetection b) {
                return Float.compare(b.match.confidence, a.match.confidence);
            }
        });

        List<GridDetection> kept = new ArrayList<GridDetection>();
        for (int i = 0; i < hits.size(); i++) {
            GridDetection cand = hits.get(i);
            boolean overlap = false;
            for (int j = 0; j < kept.size(); j++) {
                GridDetection prev = kept.get(j);
                float ix = Math.max(0f, Math.min(cand.x1, prev.x1) - Math.max(cand.x0, prev.x0));
                float iy = Math.max(0f, Math.min(cand.y1, prev.y1) - Math.max(cand.y0, prev.y0));
                float inter = ix * iy;
                float union = (cand.x1 - cand.x0) * (cand.y1 - cand.y0)
                    + (prev.x1 - prev.x0) * (prev.y1 - prev.y0) - inter + 1e-6f;
                if (inter / union > 0.28f) {
                    overlap = true;
                    break;
                }
            }
            if (!overlap) kept.add(cand);
        }

        Collections.sort(kept, new Comparator<GridDetection>() {
            @Override
            public int compare(GridDetection a, GridDetection b) {
                int rowCmp = Float.compare(a.y0, b.y0);
                if (Math.abs(a.y0 - b.y0) > boxH * 0.45f) return rowCmp;
                return a.col - b.col;
            }
        });
        return kept;
    }

}
