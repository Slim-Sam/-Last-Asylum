package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Модуль 1: единая CoordConv FCN-модель распознавания сцены, флагов безопасности/оверлеев
 * и плавающих координат элементов интерфейса и опасных зон (scene_ui_cnn.bin, LASCEN01).
 */
final class SceneUiCnn {
    static final String ASSET_NAME = "scene_ui_cnn.bin";
    static final String MAGIC = "LASCEN01";
    static final int IN_H = 128;
    static final int IN_W = 96;
    static final int GRID_H = 16;
    static final int GRID_W = 12;

    static final String[] SCENE_NAMES = {
        "UNKNOWN",
        "CITY",
        "WORLD_MAP",
        "HERO_LIST",
        "HERO_CARD_STATS",
        "HERO_CARD_LOCKED",
        "HERO_CARD_STARS",
        "HERO_CARD_SKILL",
        "HERO_CARD_AWAKEN",
        "STAT_POPUP",
        "HERO_STATS_DIALOG",
        "EQUIPMENT_DIALOG",
        "EXCLUSIVE_WEAPON_DIALOG"
    };

    static final String[] FLAG_NAMES = {
        "overlay_system_or_helper",
        "overlay_error_modal",
        "overlay_top_banner",
        "list_all_tab_active",
        "equip_inner_stats_open",
        "equip_promote_tab_active"
    };

    static final String[] BOX_CLASSES = {
        "nav_hero_button",
        "list_all_tab",
        "stats_chart_button",
        "dialog_close_x",
        "equip_base_info_btn",
        "equip_upper_upgrade_tab",
        "equip_upper_promote_tab",
        "exclusive_weapon_slot",
        "equip_slot",
        "stat_clickbox",
        "stat_popup_box",
        "danger_bm_zone",
        "danger_bottom_spend_btn",
        "danger_equip_remove_replace"
    };

    static final class UiBox {
        final String name;
        final float score;
        final float x0, y0, x1, y1;
        final float cx, cy;

        UiBox(String name, float score, float x0, float y0, float x1, float y1) {
            this.name = name;
            this.score = score;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.cx = 0.5f * (x0 + x1);
            this.cy = 0.5f * (y0 + y1);
        }

        boolean contains(float x, float y, float pad) {
            return x >= x0 - pad && x <= x1 + pad && y >= y0 - pad && y <= y1 + pad;
        }
    }

    static final class SceneResult {
        final int sceneIdx;
        final String scene;
        final float sceneConfidence;
        final float runnerUpConfidence;
        final float[] sceneProbs;
        final float[] flagProbs;
        final boolean errorPlateDetected;
        final boolean helperOverlayDetected;
        final Map<String, List<UiBox>> boxesByClass;

        SceneResult(int sceneIdx, String scene, float sceneConfidence, float runnerUpConfidence,
                    float[] sceneProbs, float[] flagProbs,
                    boolean errorPlateDetected, boolean helperOverlayDetected,
                    Map<String, List<UiBox>> boxesByClass) {
            this.sceneIdx = sceneIdx;
            this.scene = scene;
            this.sceneConfidence = sceneConfidence;
            this.runnerUpConfidence = runnerUpConfidence;
            this.sceneProbs = sceneProbs;
            this.flagProbs = flagProbs;
            this.errorPlateDetected = errorPlateDetected;
            this.helperOverlayDetected = helperOverlayDetected;
            this.boxesByClass = boxesByClass;
        }

        float flag(String name) {
            for (int i = 0; i < FLAG_NAMES.length; i++) {
                if (FLAG_NAMES[i].equals(name)) return flagProbs[i];
            }
            return 0f;
        }

        boolean hasBlockingErrorModal() {
            return errorPlateDetected || flag("overlay_error_modal") >= 0.55f;
        }

        UiBox box(String name, float minScore) {
            List<UiBox> list = boxesByClass.get(name);
            if (list == null || list.isEmpty()) return null;
            UiBox top = list.get(0);
            return top.score >= minScore ? top : null;
        }

        List<UiBox> boxes(String name, float minScore) {
            List<UiBox> list = boxesByClass.get(name);
            if (list == null || list.isEmpty()) return Collections.emptyList();
            List<UiBox> out = new ArrayList<UiBox>();
            for (int i = 0; i < list.size(); i++) {
                UiBox b = list.get(i);
                if (b.score >= minScore) out.add(b);
            }
            return out;
        }

        /** Жёсткая проверка безопасности: ни один тап не имеет права попасть в БМ или кнопки траты/замены! */
        boolean isTapInsideDangerZone(float tapX, float tapY) {
            String[] dangerKeys = {"danger_bm_zone", "danger_bottom_spend_btn", "danger_equip_remove_replace"};
            for (int k = 0; k < dangerKeys.length; k++) {
                List<UiBox> list = boxes(dangerKeys[k], 0.30f);
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).contains(tapX, tapY, 0.012f)) return true;
                }
            }
            return false;
        }
    }

    private final float[] w1, b1, w2, b2, w3, b3, w4, b4, wa1, ba1, wa2, ba2, wb, bb;
    private static volatile SceneUiCnn cachedInstance;

    private SceneUiCnn(float[][] t) {
        if (t.length != 14) throw new IllegalArgumentException("Expected 14 tensors in LASCEN01, got " + t.length);
        this.w1 = t[0]; this.b1 = t[1];
        this.w2 = t[2]; this.b2 = t[3];
        this.w3 = t[4]; this.b3 = t[5];
        this.w4 = t[6]; this.b4 = t[7];
        this.wa1 = t[8]; this.ba1 = t[9];
        this.wa2 = t[10]; this.ba2 = t[11];
        this.wb = t[12]; this.bb = t[13];
    }

    static SceneUiCnn fromBytes(byte[] raw) {
        return new SceneUiCnn(CnnOps.unpackModel(raw, MAGIC));
    }

    static SceneUiCnn get(Context ctx) throws IOException {
        SceneUiCnn inst = cachedInstance;
        if (inst != null) return inst;
        synchronized (SceneUiCnn.class) {
            if (cachedInstance == null) {
                cachedInstance = fromBytes(readAllBytes(ctx.getAssets().open(ASSET_NAME)));
            }
            return cachedInstance;
        }
    }

    static float[] makeCoordConvInput(Bitmap bm) {
        float[] rgb = CnnOps.resizeCropRgb(bm, IN_H, IN_W, 0f, 0f, 1f, 1f, null);
        float[] out = new float[IN_H * IN_W * 5];
        int p3 = 0;
        int p5 = 0;
        for (int y = 0; y < IN_H; y++) {
            float yn = (y + 0.5f) / (float) IN_H;
            for (int x = 0; x < IN_W; x++) {
                float xn = (x + 0.5f) / (float) IN_W;
                out[p5] = rgb[p3];
                out[p5 + 1] = rgb[p3 + 1];
                out[p5 + 2] = rgb[p3 + 2];
                out[p5 + 3] = yn;
                out[p5 + 4] = xn;
                p3 += 3;
                p5 += 5;
            }
        }
        return out;
    }

    private static void regionPoolRows(float[] feat, int yStart, int yEnd, float[] dst, int dstOff) {
        int ch = 64;
        int count = (yEnd - yStart) * GRID_W;
        for (int c = 0; c < ch; c++) dst[dstOff + c] = 0f;
        for (int y = yStart; y < yEnd; y++) {
            for (int x = 0; x < GRID_W; x++) {
                int base = (y * GRID_W + x) * ch;
                for (int c = 0; c < ch; c++) {
                    dst[dstOff + c] += feat[base + c];
                }
            }
        }
        float inv = 1.0f / count;
        for (int c = 0; c < ch; c++) dst[dstOff + c] *= inv;
    }

    SceneResult forwardCoordInput(float[] x5, boolean errorPlate, boolean helperOv) {
        float[] h1 = CnnOps.conv2d(x5, IN_H, IN_W, 5, w1, b1, 3, 3, 24, 2, 2, 1, 1, true);   // 64x48x24
        float[] h2 = CnnOps.conv2d(h1, 64, 48, 24, w2, b2, 3, 3, 36, 2, 2, 1, 1, true);      // 32x24x36
        float[] h3 = CnnOps.conv2d(h2, 32, 24, 36, w3, b3, 3, 3, 48, 2, 2, 1, 1, true);      // 16x12x48
        float[] feat = CnnOps.conv2d(h3, 16, 12, 48, w4, b4, 3, 3, 64, 1, 1, 1, 1, true);    // 16x12x64

        float[] featA = new float[256];
        regionPoolRows(feat, 0, 16, featA, 0);
        regionPoolRows(feat, 0, 4, featA, 64);
        regionPoolRows(feat, 4, 12, featA, 128);
        regionPoolRows(feat, 12, 16, featA, 192);

        float[] ha = CnnOps.dense(featA, wa1, ba1, 256, 80, true);
        int numS = SCENE_NAMES.length;
        int numF = FLAG_NAMES.length;
        float[] outA = CnnOps.dense(ha, wa2, ba2, 80, numS + numF, false);

        float[] sLogits = new float[numS];
        System.arraycopy(outA, 0, sLogits, 0, numS);
        float[] sceneProbs = CnnOps.softmax(sLogits);

        float[] flagProbs = new float[numF];
        for (int i = 0; i < numF; i++) {
            flagProbs[i] = CnnOps.sigmoid(outA[numS + i]);
        }

        int numBoxC = BOX_CLASSES.length;
        float[] boxRaw = CnnOps.conv2d(feat, GRID_H, GRID_W, 64, wb, bb, 1, 1, numBoxC * 5, 1, 1, 0, 0, false);
        Map<String, List<UiBox>> decodedBoxes = new HashMap<String, List<UiBox>>();
        int stride = numBoxC * 5;

        for (int c = 0; c < numBoxC; c++) {
            List<UiBox> cands = new ArrayList<UiBox>();
            for (int gy = 0; gy < GRID_H; gy++) {
                for (int gx = 0; gx < GRID_W; gx++) {
                    int base = (gy * GRID_W + gx) * stride + c * 5;
                    float score = CnnOps.sigmoid(boxRaw[base]);
                    if (score >= 0.25f) {
                        float dx = CnnOps.sigmoid(boxRaw[base + 1]);
                        float dy = CnnOps.sigmoid(boxRaw[base + 2]);
                        float bw = CnnOps.sigmoid(boxRaw[base + 3]);
                        float bh = CnnOps.sigmoid(boxRaw[base + 4]);
                        float cx = (gx + dx) / (float) GRID_W;
                        float cy = (gy + dy) / (float) GRID_H;
                        float x0 = clamp(cx - 0.5f * bw, 0f, 1f);
                        float y0 = clamp(cy - 0.5f * bh, 0f, 1f);
                        float x1 = clamp(cx + 0.5f * bw, 0f, 1f);
                        float y1 = clamp(cy + 0.5f * bh, 0f, 1f);
                        cands.add(new UiBox(BOX_CLASSES[c], score, x0, y0, x1, y1));
                    }
                }
            }
            Collections.sort(cands, new Comparator<UiBox>() {
                @Override
                public int compare(UiBox a, UiBox b) {
                    return Float.compare(b.score, a.score);
                }
            });
            List<UiBox> kept = new ArrayList<UiBox>();
            for (int i = 0; i < cands.size(); i++) {
                UiBox cand = cands.get(i);
                boolean ov = false;
                for (int j = 0; j < kept.size(); j++) {
                    UiBox prev = kept.get(j);
                    float ix = Math.max(0f, Math.min(cand.x1, prev.x1) - Math.max(cand.x0, prev.x0));
                    float iy = Math.max(0f, Math.min(cand.y1, prev.y1) - Math.max(cand.y0, prev.y0));
                    float inter = ix * iy;
                    float union = (cand.x1 - cand.x0) * (cand.y1 - cand.y0)
                        + (prev.x1 - prev.x0) * (prev.y1 - prev.y0) - inter + 1e-6f;
                    if (inter / union >= 0.30f) {
                        ov = true;
                        break;
                    }
                }
                if (!ov) kept.add(cand);
            }
            decodedBoxes.put(BOX_CLASSES[c], kept);
        }

        int bestIdx = 0;
        float bestVal = -1f;
        float secondVal = -1f;
        for (int i = 0; i < numS; i++) {
            float v = sceneProbs[i];
            if (v > bestVal) {
                secondVal = bestVal;
                bestVal = v;
                bestIdx = i;
            } else if (v > secondVal) {
                secondVal = v;
            }
        }
        boolean isKnownModalDialog = (bestIdx == 10 || bestIdx == 11 || bestIdx == 12)
            && bestVal >= 0.55f && flagProbs[1] < 0.55f;
        boolean effectiveErrPlate = errorPlate && !isKnownModalDialog;
        if (effectiveErrPlate || flagProbs[1] >= 0.55f) {
            bestIdx = 0;
        }
        return new SceneResult(
            bestIdx,
            SCENE_NAMES[bestIdx],
            bestVal,
            Math.max(0f, secondVal),
            sceneProbs,
            flagProbs,
            effectiveErrPlate,
            helperOv,
            decodedBoxes
        );
    }

    SceneResult analyze(Bitmap bm) {
        boolean errPlate = ErrorPlate.detect(bm);
        boolean helperOv = HeroScreen.helperOverlay(bm);
        return forwardCoordInput(makeCoordConvInput(bm), errPlate, helperOv);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }
}
