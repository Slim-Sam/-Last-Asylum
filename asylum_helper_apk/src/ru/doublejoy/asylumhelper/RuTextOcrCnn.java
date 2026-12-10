package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Модуль 3: компактная CTC-нейросеть чтения русского текста, уровней, больших чисел и процентов (ru_ocr_cnn.bin, LAOCR_01).
 * Отказывается угадывать имя при перекрытии верхним игровым баннером и сверяет числовые статы с DigitOcr.
 */
final class RuTextOcrCnn {
    static final String ASSET_NAME = "ru_ocr_cnn.bin";
    static final String MAGIC = "LAOCR_01";
    // Update together with the packaged asset after a verified model export.
    private static final String ASSET_SHA256 = "3b3c8d7f31348a172061c04e7697912a8308fe99ba9e96f04e31c58170db7aed";
    static final int STRIP_H = 24;
    static final int STRIP_W = 128;
    static final int TIME_STEPS = 32;

    static final String CHARS =
        " " +
        "0123456789" +
        ".,%+-/:↑↓()" +
        "lvkmbusr" +
        "абвгдежзийклмнопрстуфхцчшщъыьэюя";
    static final int NUM_CLASSES = 1 + CHARS.length(); // 0 = <blank>

    static final class OcrLine {
        final String rawText;
        final float confidence;
        final int tValid;
        final float[] logits;

        OcrLine(String rawText, float confidence, int tValid, float[] logits) {
            this.rawText = rawText;
            this.confidence = confidence;
            this.tValid = tValid;
            this.logits = logits;
        }

        String digitsOnly() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < rawText.length(); i++) {
                char c = rawText.charAt(i);
                if (c >= '0' && c <= '9') sb.append(c);
            }
            return sb.toString();
        }
    }

    static final class HeroNameRead {
        final boolean occludedByBanner;
        final String rawText;
        final String matchedHeroRu;
        final int heroClassIdx;
        final float confidence;
        final float[] box;

        HeroNameRead(boolean occludedByBanner, String rawText, String matchedHeroRu,
                     int heroClassIdx, float confidence, float[] box) {
            this.occludedByBanner = occludedByBanner;
            this.rawText = rawText;
            this.matchedHeroRu = matchedHeroRu;
            this.heroClassIdx = heroClassIdx;
            this.confidence = confidence;
            this.box = box;
        }
    }

    static final class CardStatsRead {
        final String bm;
        final String level;
        final String attack;
        final String health;
        final String defense;
        final String leadership;
        final boolean crossCheckedOk;
        final Map<String, OcrLine> lines;

        CardStatsRead(String bm, String level, String attack, String health,
                      String defense, String leadership, boolean crossCheckedOk,
                      Map<String, OcrLine> lines) {
            this.bm = bm;
            this.level = level;
            this.attack = attack;
            this.health = health;
            this.defense = defense;
            this.leadership = leadership;
            this.crossCheckedOk = crossCheckedOk;
            this.lines = lines;
        }
    }

    private final float[] w1, b1, w2, b2, w3, b3, w4, b4, w5, b5, wHead, bHead;
    private static volatile RuTextOcrCnn cachedInstance;

    private RuTextOcrCnn(float[][] t) {
        CnnOps.validateTensorSizes(t, new int[]{3*3*3*24,24,3*3*24*40,40,3*3*40*64,64,3*3*64*80,80,1*3*80*80,80,80*NUM_CLASSES,NUM_CLASSES});
        this.w1 = t[0]; this.b1 = t[1];
        this.w2 = t[2]; this.b2 = t[3];
        this.w3 = t[4]; this.b3 = t[5];
        this.w4 = t[6]; this.b4 = t[7];
        this.w5 = t[8]; this.b5 = t[9];
        this.wHead = t[10]; this.bHead = t[11];
    }

    static RuTextOcrCnn fromBytes(byte[] raw) {
        return new RuTextOcrCnn(CnnOps.unpackModel(raw, MAGIC));
    }

    static RuTextOcrCnn get(Context ctx) throws IOException {
        RuTextOcrCnn inst = cachedInstance;
        if (inst != null) return inst;
        synchronized (RuTextOcrCnn.class) {
            if (cachedInstance == null) {
                cachedInstance = fromBytes(CnnOps.readPinnedModel(ctx.getAssets().open(ASSET_NAME), ASSET_SHA256));
            }
            return cachedInstance;
        }
    }

    static float[] prepareStrip(Bitmap bm, float x0, float y0, float x1, float y1, int[] outTValid) {
        float pw = Math.max(1f, (x1 - x0) * bm.getWidth());
        float ph = Math.max(1f, (y1 - y0) * bm.getHeight());
        int wScaled = Math.round(pw * STRIP_H / ph);
        wScaled = Math.max(12, Math.min(STRIP_W, wScaled));

        float[] sub = CnnOps.resizeCropRgb(bm, STRIP_H, wScaled, x0, y0, x1, y1, null);
        float[] canvas = new float[STRIP_H * STRIP_W * 3];
        for (int y = 0; y < STRIP_H; y++) {
            System.arraycopy(sub, y * wScaled * 3, canvas, y * STRIP_W * 3, wScaled * 3);
        }
        if (outTValid != null && outTValid.length > 0) {
            outTValid[0] = Math.min(TIME_STEPS, Math.max(3, (wScaled + 5) / 4));
        }
        return canvas;
    }

    OcrLine forwardStrip(float[] strip, int tValid) {
        float[] h1 = CnnOps.conv2d(strip, STRIP_H, STRIP_W, 3, w1, b1, 3, 3, 24, 2, 2, 1, 1, true); // 12x64x24
        float[] h2 = CnnOps.conv2d(h1, 12, 64, 24, w2, b2, 3, 3, 40, 2, 2, 1, 1, true);             // 6x32x40
        float[] h3 = CnnOps.conv2d(h2, 6, 32, 40, w3, b3, 3, 3, 64, 2, 1, 1, 1, true);              // 3x32x64
        float[] h4 = CnnOps.conv2d(h3, 3, 32, 64, w4, b4, 3, 3, 80, 3, 1, 0, 1, true);              // 1x32x80
        float[] h5 = CnnOps.conv2d(h4, 1, 32, 80, w5, b5, 1, 3, 80, 1, 1, 0, 1, true);              // 1x32x80
        float[] logits = CnnOps.conv2d(h5, 1, 32, 80, wHead, bHead, 1, 1, NUM_CLASSES, 1, 1, 0, 0, false);

        StringBuilder sb = new StringBuilder();
        float confSum = 0f;
        int confCount = 0;
        int prevId = 0;
        int steps = Math.min(TIME_STEPS, tValid);
        float[] rowProbs = new float[NUM_CLASSES];

        for (int t = 0; t < steps; t++) {
            System.arraycopy(logits, t * NUM_CLASSES, rowProbs, 0, NUM_CLASSES);
            CnnOps.softmaxInPlace(rowProbs);
            int bestId = 0;
            float bestP = -1f;
            for (int c = 0; c < NUM_CLASSES; c++) {
                if (rowProbs[c] > bestP) {
                    bestP = rowProbs[c];
                    bestId = c;
                }
            }
            if (bestId != 0 && bestId != prevId) {
                sb.append(CHARS.charAt(bestId - 1));
                confSum += bestP;
                confCount++;
            }
            prevId = bestId;
        }
        String text = sb.toString().trim();
        float conf = confCount > 0 ? (confSum / confCount) : 0f;
        return new OcrLine(text, conf, steps, logits);
    }

    OcrLine readBox(Bitmap bm, float x0, float y0, float x1, float y1) {
        int[] tv = new int[1];
        float[] strip = prepareStrip(bm, x0, y0, x1, y1, tv);
        return forwardStrip(strip, tv[0]);
    }

    /** Чтение тёмного текста на светлой плашке (всплывающие окна статов): инвертирует полярность кропа без аллокации Bitmap. */
    OcrLine readBoxInverted(Bitmap bm, float x0, float y0, float x1, float y1) {
        float pw = Math.max(1f, (x1 - x0) * bm.getWidth());
        float ph = Math.max(1f, (y1 - y0) * bm.getHeight());
        int wScaled = Math.round(pw * STRIP_H / ph);
        wScaled = Math.max(12, Math.min(STRIP_W, wScaled));

        float[] sub = CnnOps.resizeCropRgb(bm, STRIP_H, wScaled, x0, y0, x1, y1, null);
        for (int i = 0; i < sub.length; i++) {
            sub[i] = 1f - sub[i];
        }
        float[] canvas = new float[STRIP_H * STRIP_W * 3];
        for (int y = 0; y < STRIP_H; y++) {
            System.arraycopy(sub, y * wScaled * 3, canvas, y * STRIP_W * 3, wScaled * 3);
        }
        int tValid = Math.min(TIME_STEPS, Math.max(3, (wScaled + 5) / 4));
        return forwardStrip(canvas, tValid);
    }

    /**
     * Чтение чисто числовой правой колонки STAT_POPUP (инвертированная полярность, CTC-словарь ограничен
     * пустым символом, пробелом, запятой и цифрами 0..9, чтобы боковая тень перед одиночным «0» не давала «б0»).
     */
    OcrLine readDigitsInverted(Bitmap bm, float x0, float y0, float x1, float y1) {
        OcrLine base = readBoxInverted(bm, x0, y0, x1, y1);
        float[] logits = base.logits;
        int steps = Math.min(TIME_STEPS, base.tValid);
        float[] rowProbs = new float[NUM_CLASSES];
        StringBuilder sb = new StringBuilder();
        float confSum = 0f;
        int confCount = 0;
        int prevId = 0;

        for (int t = 0; t < steps; t++) {
            System.arraycopy(logits, t * NUM_CLASSES, rowProbs, 0, NUM_CLASSES);
            CnnOps.softmaxInPlace(rowProbs);
            int bestId = 0;
            float bestP = rowProbs[0];
            for (int c = 1; c < NUM_CLASSES; c++) {
                char ch = CHARS.charAt(c - 1);
                if (ch == ' ' || ch == ',' || (ch >= '0' && ch <= '9')) {
                    if (rowProbs[c] > bestP) {
                        bestP = rowProbs[c];
                        bestId = c;
                    }
                }
            }
            if (bestId != 0 && bestId != prevId) {
                char ch = CHARS.charAt(bestId - 1);
                if (ch >= '0' && ch <= '9') {
                    sb.append(ch);
                    confSum += bestP;
                    confCount++;
                }
            }
            prevId = bestId;
        }
        String digits = sb.toString();
        float conf = confCount > 0 ? (confSum / confCount) : 0f;
        return new OcrLine(digits, conf, steps, logits);
    }

    /**
     * Чтение правой колонки значения в окне «Характеристики героя» (HERO_STATS_DIALOG):
     * инвертированная полярность, CTC-словарь ограничен пробелом, цифрами 0..9 и знаками '.', ',', '%',
     * чтобы исключить подмену цифр кириллицей («б0», «з0») и чисто читать как целые статы, так и проценты (30.0%, 12.5%).
     */
    OcrLine readStatValueInverted(Bitmap bm, float x0, float y0, float x1, float y1) {
        OcrLine base = readBoxInverted(bm, x0, y0, x1, y1);
        float[] logits = base.logits;
        int steps = Math.min(TIME_STEPS, base.tValid);
        float[] rowProbs = new float[NUM_CLASSES];
        StringBuilder raw = new StringBuilder();
        float confSum = 0f;
        int confCount = 0;
        int prevId = 0;

        for (int t = 0; t < steps; t++) {
            System.arraycopy(logits, t * NUM_CLASSES, rowProbs, 0, NUM_CLASSES);
            CnnOps.softmaxInPlace(rowProbs);
            int bestId = 0;
            float bestP = rowProbs[0];
            for (int c = 1; c < NUM_CLASSES; c++) {
                char ch = CHARS.charAt(c - 1);
                if (ch == ' ' || ch == ',' || ch == '.' || ch == '%' || (ch >= '0' && ch <= '9')) {
                    if (rowProbs[c] > bestP) {
                        bestP = rowProbs[c];
                        bestId = c;
                    }
                }
            }
            if (bestId != 0 && bestId != prevId) {
                char ch = CHARS.charAt(bestId - 1);
                if (ch != ' ') {
                    raw.append(ch);
                    confSum += bestP;
                    confCount++;
                }
            }
            prevId = bestId;
        }
        String s = raw.toString();
        boolean hasPct = s.indexOf('%') >= 0;
        StringBuilder norm = new StringBuilder();
        if (hasPct) {
            // Процентное значение: оставляем цифры, одну десятичную точку перед последней группой и '%' в конце
            String digitsAndDots = s.replace('%', ' ').trim().replace(',', '.');
            int lastDot = digitsAndDots.lastIndexOf('.');
            for (int i = 0; i < digitsAndDots.length(); i++) {
                char ch = digitsAndDots.charAt(i);
                if (ch >= '0' && ch <= '9') norm.append(ch);
                else if (ch == '.' && i == lastDot && norm.length() > 0) norm.append('.');
            }
            if (norm.length() > 0) {
                if (norm.charAt(norm.length() - 1) == '.') norm.deleteCharAt(norm.length() - 1);
                norm.append('%');
            }
        } else {
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch >= '0' && ch <= '9') norm.append(ch);
            }
        }
        float conf = confCount > 0 ? (confSum / confCount) : 0f;
        return new OcrLine(norm.toString(), conf, steps, logits);
    }

    /** Проверка тёмного бегущего мирового баннера поверх шапки имени героя (#052, #055, #058, Кафа/Уильям). */
    /** Positive scrolling-banner text evidence. A dark card header alone is NOT
     * a banner (notably clean awakening cards). Keep legacy OCR veto separate. */
    static boolean hasScrollingTopBanner(Bitmap bm) {
        if(bm==null || !hasTopBannerOcclusion(bm))return false;
        int w=bm.getWidth(),h=bm.getHeight(),rows=0;
        int y0=Math.round(.03f*h),height=Math.round(.10f*h)-y0;
        int[] pixels=new int[w*height];bm.getPixels(pixels,0,w,0,y0,w,height);
        for(int y=0;y<height;y++) {
            int[] bands=new int[12];
            for(int x=0;x<w;x++) {
                int c=pixels[y*w+x],r=(c>>16)&255,g=(c>>8)&255,b=c&255;
                if(Math.min(r,Math.min(g,b))>=165 && Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))<=50)
                    bands[Math.min(11,x*12/w)]++;
            }
            int count=0,left=0,right=0;
            for(int k=0;k<12;k++)if(bands[k]>=Math.max(2,w/240)) {
                count++;if(k<3)left++;if(k>=9)right++;
            }
            if(count>=7 && left>0 && right>0)rows++;
        }
        return rows>=Math.max(2,h/500);
    }

    static boolean hasTopBannerOcclusion(Bitmap bm) {
        int w = bm.getWidth();
        int h = bm.getHeight();
        int y0 = (int) (0.015f * h);
        int y1 = (int) (0.125f * h);
        if (y1 <= y0 + 4) return false;
        int lx0 = (int) (0.15f * w), lw = Math.max(1, (int) (0.25f * w) - lx0);
        int rx0 = (int) (0.75f * w), rw = Math.max(1, (int) (0.85f * w) - rx0);
        int bh = y1 - y0;
        int[] lBuf = new int[lw * bh];
        int[] rBuf = new int[rw * bh];
        bm.getPixels(lBuf, 0, lw, lx0, y0, lw, bh);
        bm.getPixels(rBuf, 0, rw, rx0, y0, rw, bh);

        int darkRows = 0;
        for (int ry = 0; ry < bh; ry++) {
            float lSum = 0f;
            for (int x = 0; x < lw; x++) {
                int c = lBuf[ry * lw + x];
                lSum += (((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255)) / 3f;
            }
            float rSum = 0f;
            for (int x = 0; x < rw; x++) {
                int c = rBuf[ry * rw + x];
                rSum += (((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255)) / 3f;
            }
            if ((lSum / lw) < 84f && (rSum / rw) < 84f) darkRows++;
        }
        return darkRows >= Math.max(8, (int) (0.22f * bh));
    }

    /** Локализация цветной строки имени героя в шапке (UR золото / SSR фиолет / SR голубой). */
    static float[] locateHeroNameBox(Bitmap bm) {
        if (hasTopBannerOcclusion(bm)) return null;
        int w = bm.getWidth();
        int h = bm.getHeight();
        boolean is169 = (w / (float) h) > 0.51f;
        int x0 = (int) (0.22f * w), x1 = (int) (0.78f * w);
        int y0 = (int) ((is169 ? 0.008f : 0.018f) * h), y1 = (int) (0.115f * h);
        int sw = x1 - x0, sh = y1 - y0;
        if (sw <= 8 || sh <= 6) return null;

        int[] sub = new int[sw * sh];
        bm.getPixels(sub, 0, sw, x0, y0, sw, sh);
        int minRowPx = Math.max(5, (int) (0.013f * w));
        int minBandH = Math.max(3, (int) (0.0065f * h));
        // На вытянутых экранах (19.5:9 / 20:9, Android 16) для голубого SR-цвета пропускаем ледяную кромку y < 0.048
        int blueMinY = is169 ? 0 : Math.max(0, (int) (0.048f * h) - y0);

        int bestSy0 = Integer.MAX_VALUE, bestSy1 = 0, bestSx0 = 0, bestSx1 = 0;
        boolean found = false;

        for (int colorMode = 0; colorMode < 3; colorMode++) {
            int yStartMode = (colorMode == 2) ? blueMinY : 0;
            int start = -1;
            for (int y = yStartMode; y <= sh; y++) {
                int cnt = 0;
                if (y < sh) {
                    int rowOff = y * sw;
                    for (int x = 0; x < sw; x++) {
                        if (isRarityNameInk(sub[rowOff + x], colorMode)) cnt++;
                    }
                }
                boolean on = y < sh && cnt >= minRowPx;
                if (on && start < 0) {
                    start = y;
                } else if (!on && start >= 0) {
                    if (y - start >= minBandH) {
                        int minX = sw, maxX = -1;
                        for (int yy = start; yy < y; yy++) {
                            int ro = yy * sw;
                            for (int xx = 0; xx < sw; xx++) {
                                if (isRarityNameInk(sub[ro + xx], colorMode)) {
                                    if (xx < minX) minX = xx;
                                    if (xx > maxX) maxX = xx;
                                }
                            }
                        }
                        int candBh = y - start;
                        int candPadX = Math.max(3, (int) (0.48f * candBh));
                        float candFx0 = Math.max(0f, (x0 + minX - candPadX) / (float) w);
                        float candFx1 = Math.min(1f, (x0 + maxX + 1 + candPadX) / (float) w);
                        if (maxX - minX + 1 >= 4 && (candFx1 - candFx0) <= 0.44f && start < bestSy0) {
                            bestSy0 = start;
                            bestSy1 = y;
                            bestSx0 = minX;
                            bestSx1 = maxX + 1;
                            found = true;
                        }
                        break;
                    }
                    start = -1;
                }
            }
        }
        if (!found) return null;
        int bh = bestSy1 - bestSy0;
        int padY = Math.max(2, (int) (0.32f * bh));
        int padX = Math.max(3, (int) (0.48f * bh));
        float fx0 = Math.max(0f, (x0 + bestSx0 - padX) / (float) w);
        float fy0 = Math.max(0f, (y0 + bestSy0 - padY) / (float) h);
        float fx1 = Math.min(1f, (x0 + bestSx1 + padX) / (float) w);
        float fy1 = Math.min(1f, (y0 + bestSy1 + padY) / (float) h);
        if ((fx1 - fx0) > 0.44f) return null;
        return new float[]{fx0, fy0, fx1, fy1};
    }

    HeroNameRead readHeroName(Bitmap bm) {
        if (hasTopBannerOcclusion(bm)) {
            return new HeroNameRead(true, "", null, 0, 0f, null);
        }
        float[] box = locateHeroNameBox(bm);
        if (box == null) {
            return new HeroNameRead(false, "", null, 0, 0f, null);
        }
        OcrLine line = readBox(bm, box[0], box[1], box[2], box[3]);
        String matched = matchHeroLexicon(line.rawText, line.confidence);
        int clsIdx = matched != null ? HeroIdCnn.classIndexByRussianName(matched) : 0;
        return new HeroNameRead(false, line.rawText, matched, clsIdx, line.confidence, box);
    }

    static String matchHeroLexicon(String decoded, float conf) {
        if (decoded == null || decoded.isEmpty() || conf < 0.55f) return null;
        String dNorm = normalizeText(decoded);
        float bestSim = -1f;
        float secondSim = -1f;
        int bestDist = 999;
        String bestName = null;

        for (int i = 1; i < HeroIdCnn.HERO_NAMES_RU.length; i++) {
            String nm = HeroIdCnn.HERO_NAMES_RU[i];
            String nNorm = normalizeText(nm);
            int dist = editDistance(dNorm, nNorm);
            int maxLen = Math.max(Math.max(dNorm.length(), nNorm.length()), 1);
            float sim = 1f - (dist / (float) maxLen);
            if (sim > bestSim || (sim == bestSim && dist < bestDist)) {
                secondSim = bestSim;
                bestSim = sim;
                bestDist = dist;
                bestName = nm;
            } else if (sim > secondSim) {
                secondSim = sim;
            }
        }
        if (bestName == null) return null;
        String bnNorm = normalizeText(bestName);
        if (bestDist == 0 || (bnNorm.length() >= 4 && bestDist <= 1 && (bestSim - secondSim) >= 0.22f)) {
            return bestName;
        }
        return null;
    }

    /** Адаптивный поиск окон БМ, уровня (Lv.N) и 4 сводных параметров героя на любом разрешении. */
    static Map<String, float[]> locateCardStatBoxes(Bitmap bm) {
        int w = bm.getWidth();
        int h = bm.getHeight();
        boolean is169 = (w / (float) h) > 0.51f;
        Map<String, float[]> out = new HashMap<String, float[]>();

        // 1. БМ (золотые цифры рядом с голубым щитом-мечами, ниже слота эксклюзивного оружия: 16:9 y=[0.535..0.625], 20:9 y=[0.585..0.685])
        int yBm0 = (int) ((is169 ? 0.535f : 0.585f) * h);
        int yBm1 = (int) ((is169 ? 0.625f : 0.685f) * h);
        int bmBottom = (int) ((is169 ? 0.59f : 0.65f) * h);
        List<int[]> bmBands = rowBands(bm, 0, w, yBm0, yBm1, 0, 10, 8);
        for (int pass = 0; pass < 2 && !out.containsKey("bm"); pass++) {
            for (int i = 0; i < bmBands.size(); i++) {
                int ry0 = bmBands.get(i)[0], ry1 = bmBands.get(i)[1];
                int bandY0 = Math.max(0, ry0 - 4), bandY1 = Math.min(h, ry1 + 4);
                // Правая граница голубого щита-мечей слева от цифр БМ (отличает строку БМ от Lv.N и не режет 1-ю цифру на 20:9)
                int iconRightX = findBlueBmIconRight(bm, (int) (0.28f * w), (int) (0.415f * w), bandY0, bandY1);
                if (pass == 0 && iconRightX < 0) continue;
                int minDigitX = iconRightX > 0 ? (iconRightX + Math.max(2, w / 240)) : (int) ((is169 ? 0.402f : 0.370f) * w);

                List<int[]> cs = colClusters(bm, minDigitX, (int) (0.76f * w), bandY0, bandY1, 0, 2, 3);
                if (cs.isEmpty()) continue;
                int[] widths = new int[cs.size()];
                for (int k = 0; k < cs.size(); k++) widths[k] = cs.get(k)[1] - cs.get(k)[0];
                Arrays.sort(widths);
                int medW = Math.max(4, widths[widths.length / 2]);
                // The shield icon ends in a thin gold rim touching the search start.
                // Native 1080x2340 cards: rim ink 47-52 vs a digit "1" 548+ (template
                // read 4220370 as 24220370, CNN 1948524 as 71948524); 720: rim 18-29
                // vs digits 219+. Leading clusters far below the median ink are not digits.
                int[] inks = new int[cs.size()];
                List<Integer> digitLike = new ArrayList<Integer>();
                for (int k = 0; k < cs.size(); k++) {
                    int[] c = cs.get(k);
                    inks[k] = clusterInk(bm, c[0], c[1], bandY0, bandY1, 0);
                    if ((c[1] - c[0]) <= medW * 3 && c[1] > minDigitX) digitLike.add(inks[k]);
                }
                Collections.sort(digitLike);
                int medInk = digitLike.isEmpty() ? 0 : digitLike.get(digitLike.size() / 2);
                int firstX = -1, lastX = -1;
                for (int k = 0; k < cs.size(); k++) {
                    int[] c = cs.get(k);
                    if ((c[1] - c[0]) <= medW * 3 && c[1] > minDigitX) {
                        if (firstX < 0 && inks[k] * 4 < medInk) continue; // leading icon rim, not a digit
                        if (firstX < 0) firstX = c[0];
                        lastX = c[1];
                    }
                }
                if (firstX >= 0) {
                    int left = Math.max(minDigitX, firstX - 5);
                    int right = Math.min(w, lastX + 5);
                    if (right > left + 6) {
                        out.put("bm", new float[]{
                            left / (float) w, Math.max(0, ry0 - 5) / (float) h,
                            right / (float) w, Math.min(h, ry1 + 5) / (float) h
                        });
                        bmBottom = ry1;
                        break;
                    }
                }
            }
        }

        // 2. Lv.N (оранжево-золотая строка сразу под БМ)
        int lvY0 = bmBottom + (int) (0.012f * h);
        int lvY1 = Math.min(h, bmBottom + (int) (0.078f * h));
        int lvX0 = (int) (0.35f * w), lvX1 = (int) (0.65f * w);
        List<int[]> lvBands = rowBands(bm, lvX0, lvX1, lvY0, lvY1, 2, 4, 7);
        if (!lvBands.isEmpty()) {
            int ry0 = lvBands.get(0)[0], ry1 = lvBands.get(0)[1];
            List<int[]> cs = colClusters(bm, lvX0, lvX1, ry0, ry1, 2, 2, 3);
            if (!cs.isEmpty()) {
                // Padding follows display scale: a fixed 5px at 1080 tightly crops Lv.110
                // and changes the CNN strip aspect (real regression: 110 -> 1150).
                int pad = Math.max(3, Math.round(w * (5f / 360f)));
                int lx0 = Math.max(0, cs.get(0)[0] - pad);
                int lx1 = Math.min(w, cs.get(cs.size() - 1)[1] + pad);
                out.put("level", new float[]{
                    lx0 / (float) w, Math.max(0, ry0 - pad) / (float) h,
                    lx1 / (float) w, Math.min(h, ry1 + pad) / (float) h
                });
            }
        }

        // 3. 4 сводных стата (Атака, Здоровье, Защита, Лидерство)
        int stFrom = bmBottom + (int) (0.015f * h);
        int stTo = Math.min((int) (0.86f * h), stFrom + (int) (0.38f * h));
        List<int[]> stBands = rowBands(bm, 0, w, stFrom, stTo, 1, 8, Math.max(6, (int) (0.011f * h)));
        for (int bIdx = stBands.size() - 1; bIdx >= 0; bIdx--) {
            int ry0 = stBands.get(bIdx)[0], ry1 = stBands.get(bIdx)[1];
            if (ry1 > (int) (0.86f * h)) continue;
            List<int[]> cs = colClusters(bm, 0, w, ry0, ry1, 1, 2, 4);
            List<int[]> groups = new ArrayList<int[]>();
            for (int k = 0; k < cs.size(); k++) {
                int cx0 = cs.get(k)[0], cx1 = cs.get(k)[1];
                if (groups.isEmpty() || cx0 - groups.get(groups.size() - 1)[1] > (int) (0.035f * w)) {
                    groups.add(new int[]{cx0, cx1});
                } else {
                    groups.get(groups.size() - 1)[1] = cx1;
                }
            }
            if (groups.size() == 4) {
                String[] keys = {"attack", "health", "defense", "leadership"};
                for (int k = 0; k < 4; k++) {
                    int gx0 = groups.get(k)[0], gx1 = groups.get(k)[1];
                    List<int[]> subCs = colClusters(bm, gx0, gx1, ry0, ry1, 1, 2, 2);
                    int gx0Num = gx0;
                    if (subCs.size() >= 2 && (subCs.get(1)[0] - subCs.get(0)[1]) >= (int) (0.008f * w)) {
                        if ((subCs.get(0)[1] - subCs.get(0)[0]) >= (int) (0.018f * w)) {
                            // A comma can separate the first digit from the rest (38,450).
                            // Do not mistake a recognizable leading digit for a UI icon.
                            float[] prefixReject = {Float.MAX_VALUE};
                            String prefix = DigitOcr.read(bm,
                                Math.max(0, subCs.get(0)[0] - 1) / (float) w,
                                Math.max(0, ry0 - 2) / (float) h,
                                Math.min(w, subCs.get(0)[1] + 1) / (float) w,
                                Math.min(h, ry1 + 2) / (float) h, 1, prefixReject);
                            if (prefix.isEmpty() || prefixReject[0] > 22.5f) gx0Num = subCs.get(1)[0];
                        }
                    }
                    out.put(keys[k], new float[]{
                        Math.max(0, gx0Num - 4) / (float) w, Math.max(0, ry0 - 4) / (float) h,
                        Math.min(w, gx1 + 4) / (float) w, Math.min(h, ry1 + 4) / (float) h
                    });
                }
                break;
            }
        }
        return out;
    }

    CardStatsRead readCardStats(Bitmap bm) {
        Map<String, float[]> boxes = locateCardStatBoxes(bm);
        Map<String, OcrLine> lines = new HashMap<String, OcrLine>();
        String[] keys = {"bm", "level", "attack", "health", "defense", "leadership"};
        for (int i = 0; i < keys.length; i++) {
            String k = keys[i];
            float[] bx = boxes.get(k);
            if (bx != null) {
                lines.put(k, readBox(bm, bx[0], bx[1], bx[2], bx[3]));
            }
        }
        String bmVal = verifiedDigits(bm, boxes.get("bm"), lines.get("bm"), 0);
        String lvVal = lines.containsKey("level") ? lines.get("level").digitsOnly() : "";
        String atkVal = verifiedDigits(bm, boxes.get("attack"), lines.get("attack"), 1);
        String hpVal = verifiedDigits(bm, boxes.get("health"), lines.get("health"), 1);
        String defVal = verifiedDigits(bm, boxes.get("defense"), lines.get("defense"), 1);
        String leadVal = verifiedDigits(bm, boxes.get("leadership"), lines.get("leadership"), 1);
        boolean ok = !bmVal.isEmpty() && validHeroLevel(lvVal) && !atkVal.isEmpty()
            && !hpVal.isEmpty() && !defVal.isEmpty() && !leadVal.isEmpty()
            && isPlausibleHeroCardStats(bmVal, atkVal, hpVal, defVal, leadVal);
        return new CardStatsRead(bmVal, lvVal, atkVal, hpVal, defVal, leadVal, ok, lines);
    }

    /** null = uncertain (keep DB), empty = positively absent, digit = assignment. */
    String readCardSquad(Bitmap bm) { return observeCardSquad(bm).value; }

    static final class SquadRead {
        String value = null, reason = "unread";
        int width, height, y0, y1;
        int[] anchor, badge;
        DigitOcr.SingleRead digit;
        DigitOcr.Mask mask;
        org.json.JSONObject toJson() {
            org.json.JSONObject o=new org.json.JSONObject();
            try {
                o.put("status",value==null?"unknown":value.isEmpty()?"absent":"assigned");
                o.put("reason",reason); o.put("observed_ms",System.currentTimeMillis());
                if(value!=null) o.put("value",value);
                o.put("input_width",width); o.put("input_height",height);
                o.put("normalized_width",360); o.put("y0",y0); o.put("y1",y1);
                if(anchor!=null) o.put("anchor_dark_white_area",new org.json.JSONArray(anchor));
                if(badge!=null) o.put("badge_dark_white_area",new org.json.JSONArray(badge));
                if(digit!=null){o.put("candidate",digit.value);o.put("error",digit.error);
                    o.put("margin",digit.margin);o.put("glyph_count",digit.glyphCount);}
                o.put("max_error",DigitOcr.WHITE_REJECT); o.put("min_margin",6f);
                o.put("allowed_squads","1-4");
                o.put("candidate_policy","global_digit_veto_then_legal_margin");
                // Exact normalized binary OCR input: small and reproducible, no JPEG round-trip.
                if(mask!=null){org.json.JSONArray rows=new org.json.JSONArray();
                    for(int y=0;y<mask.h;y++){StringBuilder row=new StringBuilder();
                        for(int x=0;x<mask.w;x++)row.append(mask.get(x,y)?'1':'0');rows.put(row.toString());}
                    o.put("mask_rows",rows);}
            } catch(org.json.JSONException ignored) {}
            return o;
        }
    }

    SquadRead observeCardSquad(Bitmap bm) {
        SquadRead out=new SquadRead();
        out.width=bm.getWidth();out.height=bm.getHeight();
        Bitmap normalized=bm;
        if(bm.getWidth()!=360) normalized=Bitmap.createScaledBitmap(bm,360,
            Math.round(bm.getHeight()*360f/bm.getWidth()),true);
        try { observeNormalizedSquad(normalized,out); }
        finally { if(normalized!=bm)normalized.recycle(); }
        return out;
    }

    private void observeNormalizedSquad(Bitmap bm, SquadRead out) {
        out.reason="banner";
        if(hasTopBannerOcclusion(bm))return;
        float[] name=locateHeroNameBox(bm);
        out.reason="name_anchor_missing";
        if(name==null)return;
        int w=bm.getWidth(),h=bm.getHeight();
        float cy=(name[1]+name[3])*.5f;
        int y0=Math.max(0,Math.round(cy*h-.032f*w));
        int y1=Math.min(h,Math.round(cy*h+.032f*w));out.y0=y0;out.y1=y1;
        out.anchor=squadInkCounts(bm,.915f,.965f,y0,y1);
        out.reason="chart_anchor_missing";
        if(out.anchor[0]<out.anchor[2]*.35f || out.anchor[1]<out.anchor[2]*.06f)return;
        out.badge=squadInkCounts(bm,.805f,.865f,y0,y1);
        if(out.badge[0]<out.badge[2]*.12f && out.badge[1]==0){out.value="";out.reason="confirmed_absent";return;}
        out.reason="badge_anchor_uncertain";
        if(out.badge[0]<out.badge[2]*.40f || out.badge[1]<5)return;
        out.mask=DigitOcr.band(bm,.805f,y0/(float)h,.865f,y1/(float)h,1);
        out.digit=DigitOcr.readSquadWhite(out.mask);
        out.reason="glyph_ambiguous";
        // Same WHITE error ceiling as numeric OCR, PLUS a runner-up margin and
        // strict single-glyph/positive-anchor guards. No hero/squad-number special cases.
        if(!DigitOcr.isConfidentSquadDigit(out.digit)) {
            if(!out.digit.value.isEmpty() && !out.digit.value.matches("[1-4]"))
                out.reason="squad_out_of_range";
            return;
        }
        out.value=out.digit.value;out.reason="single_glyph_separated";
    }

    private static int[] squadInkCounts(Bitmap bm, float left, float right, int y0, int y1) {
        int x0 = Math.round(left*bm.getWidth()), x1 = Math.round(right*bm.getWidth());
        int[] p = new int[(x1-x0)*(y1-y0)];
        bm.getPixels(p,0,x1-x0,x0,y0,x1-x0,y1-y0);
        int dark=0,white=0;
        for (int c:p) {
            int r=(c>>16)&255,g=(c>>8)&255,b=c&255;
            if(r<65 && g<85 && b<105) dark++;
            if(r>=195 && g>=195 && b>=195 && Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))<40) white++;
        }
        return new int[]{dark,white,p.length};
    }

    // Catalogue-supported hero levels; never truncate a malformed OCR number.
    static boolean validHeroLevel(String value) {
        try { int n = Integer.parseInt(value); return value.matches("[1-9][0-9]{0,2}") && n <= 150; }
        catch (Exception e) { return false; }
    }

    private static boolean isPlausibleHeroCardStats(String bm, String atk, String hp, String def, String lead) {
        try {
            long bmV = Long.parseLong(bm);
            long atkV = Long.parseLong(atk);
            long hpV = Long.parseLong(hp);
            long defV = Long.parseLong(def);
            long leadV = Long.parseLong(lead);
            return bmV > Math.max(atkV, defV) && hpV > atkV && leadV >= 50L && leadV <= 9999L;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static int findBlueBmIconRight(Bitmap bm, int x0, int x1, int y0, int y1) {
        int ax0 = Math.max(0, x0), ax1 = Math.min(bm.getWidth(), x1);
        int ay0 = Math.max(0, y0), ay1 = Math.min(bm.getHeight(), y1);
        int sw = ax1 - ax0, sh = ay1 - ay0;
        if (sw <= 2 || sh <= 2) return -1;
        int[] buf = new int[sw * sh];
        bm.getPixels(buf, 0, sw, ax0, ay0, sw, sh);
        int rightCol = -1;
        for (int c = 0; c < sw; c++) {
            int blueCnt = 0;
            for (int r = 0; r < sh; r++) {
                int rgb = buf[r * sw + c];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (B >= 165 && G >= 115 && (B - R) >= 35) blueCnt++;
            }
            if (blueCnt >= 2) rightCol = ax0 + c;
        }
        return rightCol;
    }

    /** Upper template distance at which the gold BM template may stand alone.
     * Real 360 report frames and their 720 enlargements show the CNN adding a
     * leading "1" from the BM shield (2114729 -> 12114729) with confidence .92-.98,
     * while the template read the correct value at reject <= 23.6 in every case. */
    static final float GOLD_TEMPLATE_SOLO_REJECT = 25f;

    /** Cross-check of one summary number. Returns "" unless verified:
     * - both independent readers (CNN, template) return the same digits; or
     * - gold BM only: the template alone is confident (reject <= 25).
     * A CNN-only answer is never accepted, whatever its confidence: real frames
     * contained confident CNN reads with missing or extra digits. Empty makes
     * crossCheckedOk false, so the engine records a report-only stat-read error. */
    static String verifiedDigits(String cnnDigits, String templateDigits, float templateReject, int digitOcrMode) {
        String cnn = cnnDigits == null ? "" : cnnDigits;
        String template = templateDigits == null ? "" : templateDigits;
        if (!cnn.isEmpty() && cnn.equals(template)) return cnn;
        if (digitOcrMode == 0 && !template.isEmpty() && templateReject <= GOLD_TEMPLATE_SOLO_REJECT) return template;
        return "";
    }

    private static String verifiedDigits(Bitmap bm, float[] bx, OcrLine cnnLine, int digitOcrMode) {
        if (bx == null) return "";
        float[] rej = {Float.MAX_VALUE};
        String tmplDigits = DigitOcr.read(bm, bx[0], bx[1], bx[2], bx[3], digitOcrMode, rej);
        return verifiedDigits(cnnLine != null ? cnnLine.digitsOnly() : "", tmplDigits, rej[0], digitOcrMode);
    }

    private static boolean isRarityNameInk(int c, int mode) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        if (mode == 0) return r >= 160 && g >= 90 && r > g && (b * 10 < g * 9) && (r > b + 55);
        if (mode == 1) return r >= 130 && b >= 125 && (r * 10 > g * 13) && (b * 10 > g * 13);
        return b >= 160 && g >= 135 && (b > r + 35) && (g > r + 20);
    }

    private static boolean isStatInk(int c, int mode) {
        int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
        if (mode == 0) return r >= 200 && g >= 145 && b <= g - 55 && r >= g;
        if (mode == 2) return r >= 185 && g >= 115 && b <= 95 && r > g;
        int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
        return r >= 185 && g >= 185 && b >= 185 && (mx - mn) <= 45;
    }

    private static List<int[]> rowBands(Bitmap bm, int x0, int x1, int y0, int y1, int mode, int minInk, int minH) {
        List<int[]> out = new ArrayList<int[]>();
        int w = x1 - x0;
        if (w <= 0 || y1 <= y0) return out;
        int[] row = new int[w];
        int s = -1;
        int yStart = Math.max(0, y0), yEnd = Math.min(bm.getHeight(), y1);
        for (int y = yStart; y <= yEnd; y++) {
            int cnt = 0;
            if (y < yEnd) {
                bm.getPixels(row, 0, w, x0, y, w, 1);
                for (int x = 0; x < w; x += 2) {
                    if (isStatInk(row[x], mode)) cnt++;
                }
            }
            boolean on = y < yEnd && cnt >= minInk;
            if (on && s < 0) s = y;
            else if (!on && s >= 0) {
                if (y - s >= minH) out.add(new int[]{s, y});
                s = -1;
            }
        }
        return out;
    }

    private static int clusterInk(Bitmap bm, int x0, int x1, int y0, int y1, int mode) {
        int ax0 = Math.max(0, x0), ax1 = Math.min(bm.getWidth(), x1);
        int ay0 = Math.max(0, y0), ay1 = Math.min(bm.getHeight(), y1);
        int w = ax1 - ax0, h = ay1 - ay0;
        if (w <= 0 || h <= 0) return 0;
        int[] buf = new int[w * h];
        bm.getPixels(buf, 0, w, ax0, ay0, w, h);
        int n = 0;
        for (int c : buf) if (isStatInk(c, mode)) n++;
        return n;
    }

    private static List<int[]> colClusters(Bitmap bm, int x0, int x1, int y0, int y1, int mode, int minCol, int minW) {
        List<int[]> out = new ArrayList<int[]>();
        int w = Math.min(bm.getWidth(), x1) - Math.max(0, x0);
        int ax0 = Math.max(0, x0);
        int ay0 = Math.max(0, y0), bh = Math.min(bm.getHeight(), y1) - ay0;
        if (w <= 0 || bh <= 0) return out;
        int[] buf = new int[w * bh];
        bm.getPixels(buf, 0, w, ax0, ay0, w, bh);
        int s = -1;
        for (int x = 0; x <= w; x++) {
            int cnt = 0;
            if (x < w) {
                for (int y = 0; y < bh; y++) {
                    if (isStatInk(buf[y * w + x], mode)) cnt++;
                }
            }
            boolean on = x < w && cnt >= minCol;
            if (on && s < 0) s = x;
            else if (!on && s >= 0) {
                if (x - s >= minW) out.add(new int[]{ax0 + s, ax0 + x});
                s = -1;
            }
        }
        return out;
    }

    private static String normalizeText(String s) {
        String lower = s.trim().toLowerCase(Locale.ROOT).replace('ё', 'е');
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (CHARS.indexOf(c) >= 0) sb.append(c);
        }
        return sb.toString();
    }

    private static int editDistance(String a, String b) {
        int[] dp = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) dp[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] next = new int[b.length() + 1];
            next[0] = i;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= b.length(); j++) {
                int cost = ca == b.charAt(j - 1) ? 0 : 1;
                next[j] = Math.min(Math.min(dp[j] + 1, next[j - 1] + 1), dp[j - 1] + cost);
            }
            dp = next;
        }
        return dp[b.length()];
    }

}
