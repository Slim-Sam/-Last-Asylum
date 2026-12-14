package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.IOException;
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
    // Update together with the packaged asset after a verified model export.
    private static final String ASSET_SHA256 = "dac04b22049074443e83906f43c8e2f888a664f46356d52dbcd2619d0351d5c8";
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
        final String inputTrace;
        final boolean resolutionRecovered;

        SceneResult(int sceneIdx, String scene, float sceneConfidence, float runnerUpConfidence,
                    float[] sceneProbs, float[] flagProbs,
                    boolean errorPlateDetected, boolean helperOverlayDetected,
                    Map<String, List<UiBox>> boxesByClass) {
            this(sceneIdx, scene, sceneConfidence, runnerUpConfidence, sceneProbs, flagProbs,
                errorPlateDetected, helperOverlayDetected, boxesByClass, "96x128", false);
        }
        SceneResult(int sceneIdx, String scene, float sceneConfidence, float runnerUpConfidence,
                    float[] sceneProbs, float[] flagProbs, boolean errorPlateDetected, boolean helperOverlayDetected,
                    Map<String, List<UiBox>> boxesByClass, String inputTrace, boolean resolutionRecovered) {
            this.inputTrace = inputTrace;
            this.resolutionRecovered = resolutionRecovered;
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
    // Optional learned spatial residual for the system/helper logit. Original
    // scene/other-safety/danger tensors remain frozen, including the legacy head.
    private final float[] systemResidualW, systemResidualB;
    private static volatile SceneUiCnn cachedInstance;

    private SceneUiCnn(float[][] t) { this(t, IN_W); }
    private SceneUiCnn(float[][] t, int width) {
        if (!isSupportedInputWidth(width)) throw new IllegalArgumentException("Unsupported scene model input width");
        this.inputWidth = width;
        if (t.length != 14 && t.length != 16) throw new IllegalArgumentException("Expected 14 or 16 tensors in LASCEN01, got " + t.length);
        int[] baseCounts = {3*3*5*24,24,3*3*24*36,36,3*3*36*48,48,3*3*48*64,64,
            256*80,80,80*(SCENE_NAMES.length+FLAG_NAMES.length),SCENE_NAMES.length+FLAG_NAMES.length,
            64*BOX_CLASSES.length*5,BOX_CLASSES.length*5};
        int[] expected = t.length == 16 ? java.util.Arrays.copyOf(baseCounts, 16) : baseCounts;
        if (t.length == 16) { expected[14] = 256; expected[15] = 1; }
        CnnOps.validateTensorSizes(t, expected);
        this.systemResidualW = t.length == 16 ? t[14] : null;
        this.systemResidualB = t.length == 16 ? t[15] : null;
        this.w1 = t[0]; this.b1 = t[1];
        this.w2 = t[2]; this.b2 = t[3];
        this.w3 = t[4]; this.b3 = t[5];
        this.w4 = t[6]; this.b4 = t[7];
        this.wa1 = t[8]; this.ba1 = t[9];
        this.wa2 = t[10]; this.ba2 = t[11];
        this.wb = t[12]; this.bb = t[13];
    }

    // Immutable per-run view; never mutate the process-wide cached standard model.
    private final int inputWidth;
    static boolean isSupportedInputWidth(int width) { return width == 96 || width == 144 || width == 192; }
    SceneUiCnn forInputWidth(int width) {
        if (!isSupportedInputWidth(width)) throw new IllegalArgumentException("Unsupported scene model input width");
        float[][] tensors = systemResidualW == null
            ? new float[][]{w1,b1,w2,b2,w3,b3,w4,b4,wa1,ba1,wa2,ba2,wb,bb}
            : new float[][]{w1,b1,w2,b2,w3,b3,w4,b4,wa1,ba1,wa2,ba2,wb,bb,systemResidualW,systemResidualB};
        return new SceneUiCnn(tensors, width);
    }
    String inputResolution() { return inputWidth + "x" + (inputWidth * 4 / 3); }

    static SceneUiCnn fromBytes(byte[] raw) {
        return new SceneUiCnn(CnnOps.unpackModel(raw, MAGIC));
    }

    static SceneUiCnn get(Context ctx) throws IOException {
        SceneUiCnn inst = cachedInstance;
        if (inst != null) return inst;
        synchronized (SceneUiCnn.class) {
            if (cachedInstance == null) {
                SceneUiCnn model = null;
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
        synchronized (SceneUiCnn.class) { cachedInstance = null; }
    }

    static float[] makeCoordConvInput(Bitmap bm) {
        return makeCoordConvInput(bm, IN_W);
    }
    static float[] makeCoordConvInput(Bitmap bm, int inputWidth) {
        if (!isSupportedInputWidth(inputWidth)) throw new IllegalArgumentException("Unsupported scene model input width");
        int inputHeight = inputWidth * 4 / 3;
        float[] rgb = CnnOps.resizeCropRgb(bm, inputHeight, inputWidth, 0f, 0f, 1f, 1f, null);
        float[] out = new float[inputHeight * inputWidth * 5];
        int p3 = 0;
        int p5 = 0;
        for (int y = 0; y < inputHeight; y++) {
            float yn = (y + 0.5f) / (float) inputHeight;
            for (int x = 0; x < inputWidth; x++) {
                float xn = (x + 0.5f) / (float) inputWidth;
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

    private static void regionPoolRows(float[] feat, int gridWidth, int yStart, int yEnd, float[] dst, int dstOff) {
        int ch = 64;
        int count = (yEnd - yStart) * gridWidth;
        for (int c = 0; c < ch; c++) dst[dstOff + c] = 0f;
        for (int y = yStart; y < yEnd; y++) {
            for (int x = 0; x < gridWidth; x++) {
                int base = (y * gridWidth + x) * ch;
                for (int c = 0; c < ch; c++) {
                    dst[dstOff + c] += feat[base + c];
                }
            }
        }
        float inv = 1.0f / count;
        for (int c = 0; c < ch; c++) dst[dstOff + c] *= inv;
    }

    SceneResult forwardCoordInput(float[] x5, boolean errorPlate, boolean helperOv) {
        return forwardCoordInput(x5, errorPlate, helperOv, IN_W);
    }
    SceneResult forwardCoordInput(float[] x5, boolean errorPlate, boolean helperOv, int inputWidth) {
        if (!isSupportedInputWidth(inputWidth)) throw new IllegalArgumentException("Unsupported scene model input width");
        int inputHeight = inputWidth * 4 / 3;
        if (x5 == null || x5.length != inputHeight * inputWidth * 5) throw new IllegalArgumentException("Wrong scene tensor shape");
        int h1Size = inputHeight / 2, w1Size = inputWidth / 2;
        int h2Size = inputHeight / 4, w2Size = inputWidth / 4;
        int gridHeight = inputHeight / 8, gridWidth = inputWidth / 8;
        float[] h1 = CnnOps.conv2d(x5, inputHeight, inputWidth, 5, w1, b1, 3, 3, 24, 2, 2, 1, 1, true);
        float[] h2 = CnnOps.conv2d(h1, h1Size, w1Size, 24, w2, b2, 3, 3, 36, 2, 2, 1, 1, true);
        float[] h3 = CnnOps.conv2d(h2, h2Size, w2Size, 36, w3, b3, 3, 3, 48, 2, 2, 1, 1, true);
        float[] feat = CnnOps.conv2d(h3, gridHeight, gridWidth, 48, w4, b4, 3, 3, 64, 1, 1, 1, 1, true);

        float[] featA = new float[256];
        regionPoolRows(feat, gridWidth, 0, gridHeight, featA, 0);
        regionPoolRows(feat, gridWidth, 0, gridHeight / 4, featA, 64);
        regionPoolRows(feat, gridWidth, gridHeight / 4, 3 * gridHeight / 4, featA, 128);
        regionPoolRows(feat, gridWidth, 3 * gridHeight / 4, gridHeight, featA, 192);

        float[] ha = CnnOps.dense(featA, wa1, ba1, 256, 80, true);
        int numS = SCENE_NAMES.length;
        int numF = FLAG_NAMES.length;
        float[] outA = CnnOps.dense(ha, wa2, ba2, 80, numS + numF, false);
        if (systemResidualW != null) {
            // Learned on clean cards AND actual/synthetic overlays with hard
            // retention gates. Not a per-hero exception or a routing override.
            outA[numS] += CnnOps.dense(featA, systemResidualW, systemResidualB, 256, 1, false)[0];
        }

        float[] sLogits = new float[numS];
        System.arraycopy(outA, 0, sLogits, 0, numS);
        float[] sceneProbs = CnnOps.softmax(sLogits);

        float[] flagProbs = new float[numF];
        for (int i = 0; i < numF; i++) {
            flagProbs[i] = CnnOps.sigmoid(outA[numS + i]);
        }

        int numBoxC = BOX_CLASSES.length;
        float[] boxRaw = CnnOps.conv2d(feat, gridHeight, gridWidth, 64, wb, bb, 1, 1, numBoxC * 5, 1, 1, 0, 0, false);
        Map<String, List<UiBox>> decodedBoxes = new HashMap<String, List<UiBox>>();
        int stride = numBoxC * 5;

        for (int c = 0; c < numBoxC; c++) {
            List<UiBox> cands = new ArrayList<UiBox>();
            for (int gy = 0; gy < gridHeight; gy++) {
                for (int gx = 0; gx < gridWidth; gx++) {
                    int base = (gy * gridWidth + gx) * stride + c * 5;
                    float score = CnnOps.sigmoid(boxRaw[base]);
                    if (score >= 0.25f) {
                        float dx = CnnOps.sigmoid(boxRaw[base + 1]);
                        float dy = CnnOps.sigmoid(boxRaw[base + 2]);
                        float bw = CnnOps.sigmoid(boxRaw[base + 3]);
                        float bh = CnnOps.sigmoid(boxRaw[base + 4]);
                        float cx = (gx + dx) / (float) gridWidth;
                        float cy = (gy + dy) / (float) gridHeight;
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
        // Non-standard views are retained for offline probes, never exposed as an app setting.
        if (inputWidth != IN_W) return guardExperimentalResult(analyzeStandard(bm), analyzeAtWidth(bm, inputWidth));
        return analyzeAutomatic(bm, new ResolutionPass() {
            @Override public SceneResult run(Bitmap image, int width) { return analyzeAtWidth(image, width); }
        });
    }

    SceneResult analyzeStandard(Bitmap bm) { return analyzeAtWidth(bm, IN_W); }
    interface ResolutionPass { SceneResult run(Bitmap image, int width); }

    /** At most three optical resamplings of ONE bitmap. No captures, route steps or new proof ids. */
    static SceneResult analyzeAutomatic(Bitmap bm, ResolutionPass pass) {
        SceneResult standard = pass.run(bm, 96);
        if (!needsResolutionRetry(standard)) return trace(standard, entry(96, standard) + ";standard", false);
        SceneResult medium = pass.run(bm, 144);
        if (unsafeResolution(medium)) return chooseAutomatic(standard, medium, null);
        SceneResult large = pass.run(bm, 192);
        return chooseAutomatic(standard, medium, large);
    }
    static boolean needsResolutionRetry(SceneResult sr) {
        // Hero-tab dispatch requires .75, not the global .55 uncertainty floor.
        // Do not probe already accepted .55+ equipment/native-dialog paths: an
        // unnecessary larger-grid false veto would break their working route.
        // Credible LOCKED is a boundary veto, never an optical recovery candidate.
        if ("HERO_CARD_LOCKED".equals(sr.scene) && sr.sceneConfidence >= .55f) return false;
        boolean heroTab = "HERO_CARD_STATS".equals(sr.scene) || "HERO_CARD_STARS".equals(sr.scene)
            || "HERO_CARD_SKILL".equals(sr.scene) || "HERO_CARD_AWAKEN".equals(sr.scene);
        return ("UNKNOWN".equals(sr.scene) || sr.sceneConfidence < (heroTab ? .75f : .55f)) && !unsafeResolution(sr);
    }
    private static boolean unsafeResolution(SceneResult sr) {
        return sr.hasBlockingErrorModal() || sr.helperOverlayDetected
            || sr.flag("overlay_system_or_helper") >= .55f || sr.flag("overlay_top_banner") >= .55f;
    }
    private static String entry(int width, SceneResult sr) {
        return width + "x" + (width * 4 / 3) + ":" + sr.scene + "@" + sr.sceneConfidence;
    }
    private static SceneResult trace(SceneResult sr, String trace, boolean recovered) {
        return new SceneResult(sr.sceneIdx, sr.scene, sr.sceneConfidence, sr.runnerUpConfidence,
            sr.sceneProbs, sr.flagProbs, sr.errorPlateDetected, sr.helperOverlayDetected, sr.boxesByClass, trace, recovered);
    }
    static SceneResult chooseAutomatic(SceneResult standard, SceneResult medium, SceneResult large) {
        if (!needsResolutionRetry(standard)) return trace(standard, entry(96, standard) + ";standard", false);
        String inputs = entry(96, standard) + ";" + entry(144, medium)
            + (large == null ? "" : ";" + entry(192, large));
        SceneResult safety = guardExperimentalResult(standard, medium);
        if (large != null) safety = guardExperimentalResult(safety, large);
        boolean blocked = unsafeResolution(standard) || unsafeResolution(medium) || (large != null && unsafeResolution(large));
        // NEVER choose the maximum confidence among conflicting models or infer a locked boundary.
        boolean agree = !blocked && large != null && standard.sceneConfidence < .75f && medium.scene.equals(large.scene)
            && !"UNKNOWN".equals(medium.scene) && !"HERO_CARD_LOCKED".equals(medium.scene)
            && medium.sceneConfidence >= .75f && large.sceneConfidence >= .75f
            && medium.sceneConfidence <= 1f && large.sceneConfidence <= 1f;
        // Failed experimental probes must not contaminate existing independent native-reader paths.
        // Only an accepted recovery consumes their danger boxes; explicit overlay/error vetoes always win.
        if (!agree && !blocked) return trace(standard, inputs + ";no_agreement", false);
        SceneResult winner = agree ? medium : standard;
        int idx = blocked ? 0 : winner.sceneIdx;
        float confidence = blocked ? 0f : (agree ? Math.min(medium.sceneConfidence, large.sceneConfidence) : winner.sceneConfidence);
        float[] probs = winner.sceneProbs;
        if (agree) {
            probs = new float[winner.sceneProbs.length];
            for (int i=0; i<probs.length; i++) probs[i] = (medium.sceneProbs[i] + large.sceneProbs[i]) * .5f;
        } else if (blocked) probs = new float[SCENE_NAMES.length];
        SceneResult result = new SceneResult(idx, SCENE_NAMES[idx], confidence,
            agree ? Math.max(medium.runnerUpConfidence, large.runnerUpConfidence) : winner.runnerUpConfidence,
            probs, safety.flagProbs, safety.errorPlateDetected, safety.helperOverlayDetected, safety.boxesByClass);
        return trace(result, inputs + (blocked ? ";blocked" : agree ? ";agreed_144_192" : ";no_agreement"), agree);
    }

    /** Larger inputs reuse trained convolutional weights: experimental, NOT a newly calibrated model.
     * Keep standard navigation coordinates/flags and the UNION of both danger detectors.
     * A confident standard scene conflict (especially LOCKED) must never be overridden.
     */
    static SceneResult guardExperimentalResult(SceneResult reference, SceneResult detailed) {
        float[] flags = reference.flagProbs.clone();
        for (int i = 0; i < Math.min(3, flags.length); i++) flags[i] = Math.max(flags[i], detailed.flagProbs[i]);
        Map<String, List<UiBox>> boxes = new HashMap<String, List<UiBox>>(reference.boxesByClass);
        for (String key : new String[]{"danger_bm_zone", "danger_bottom_spend_btn", "danger_equip_remove_replace"}) {
            List<UiBox> union = new ArrayList<UiBox>(reference.boxes(key, 0f));
            union.addAll(detailed.boxes(key, 0f)); boxes.put(key, union);
        }
        boolean conflict = !reference.scene.equals(detailed.scene)
            && (reference.sceneConfidence >= .75f || ("HERO_CARD_LOCKED".equals(reference.scene) && reference.sceneConfidence >= .55f));
        boolean blocked = reference.hasBlockingErrorModal() || detailed.hasBlockingErrorModal();
        int idx = conflict || blocked ? 0 : detailed.sceneIdx;
        return new SceneResult(idx, SCENE_NAMES[idx], conflict || blocked ? 0f : detailed.sceneConfidence,
            detailed.runnerUpConfidence, conflict || blocked ? new float[SCENE_NAMES.length] : detailed.sceneProbs,
            flags, reference.errorPlateDetected || detailed.errorPlateDetected,
            reference.helperOverlayDetected || detailed.helperOverlayDetected, boxes);
    }

    private SceneResult analyzeAtWidth(Bitmap bm, int width) {
        boolean errPlate = ErrorPlate.detect(bm);
        boolean helperOv = HeroScreen.helperOverlay(bm);
        SceneResult base = forwardCoordInput(makeCoordConvInput(bm, width), errPlate, helperOv, width);
        if (base.hasBlockingErrorModal()) {
            return base;
        }
        // На узких 20:9 экранах (720x1560 / 1080x2340) всплывающие окна Здоровья, Защиты и Лидерства
        // смещены ниже (y=[0.46..0.71]) относительно 16:9. Дополняем CNN геометрической локализацией
        // ледяной плашки STAT_POPUP при активной нижней вкладке «Характеристики».
        float cardPlusPopup = base.sceneProbs[4] + base.sceneProbs[9];
        if (cardPlusPopup >= 0.55f) {
            UiBox exactPopup = locateStatPopupBox(bm);
            if (exactPopup != null) {
                Map<String, List<UiBox>> merged = new HashMap<String, List<UiBox>>(base.boxesByClass);
                List<UiBox> pList = new ArrayList<UiBox>();
                pList.add(exactPopup);
                merged.put("stat_popup_box", pList);
                float conf = Math.max(base.sceneConfidence, Math.max(0.92f, cardPlusPopup));
                return new SceneResult(
                    9, "STAT_POPUP", conf, Math.min(0.08f, base.runnerUpConfidence),
                    base.sceneProbs, base.flagProbs, base.errorPlateDetected, base.helperOverlayDetected, merged
                );
            } else if ("STAT_POPUP".equals(base.scene) && base.box("stat_popup_box", 0.32f) == null && base.sceneProbs[4] >= 0.22f) {
                float conf = Math.max(0.82f, cardPlusPopup);
                return new SceneResult(
                    4, "HERO_CARD_STATS", conf, base.runnerUpConfidence,
                    base.sceneProbs, base.flagProbs, base.errorPlateDetected, base.helperOverlayDetected, base.boxesByClass
                );
            }
        }
        // На нижних страницах окна диаграммы характеристик (HERO_STATS_DIALOG) в BlueStacks 16:9
        // (особенно на светлых портретах вроде «Синтии» и при всплывающем тосте сундука альянса)
        // базовая CNN делит вероятность между HERO_STATS_DIALOG и HERO_CARD_STATS (~0.41..0.53).
        // Геометрически верифицируем стальную шапку «Характеристики героя», крестик «✕», инвариантную
        // высоту ледяного тела таблицы (1.18*w) и синие кнопки сворачивания «▼» без нижних вкладок.
        float statsDialogMass = base.sceneProbs[4] + base.sceneProbs[9] + base.sceneProbs[10] + base.sceneProbs[12];
        if (base.sceneProbs[10] >= 0.10f || statsDialogMass >= 0.55f) {
            UiBox exactStatsX = locateHeroStatsDialogCloseX(bm);
            if (exactStatsX != null) {
                Map<String, List<UiBox>> merged = new HashMap<String, List<UiBox>>(base.boxesByClass);
                List<UiBox> xList = new ArrayList<UiBox>();
                xList.add(exactStatsX);
                merged.put("dialog_close_x", xList);
                float conf = Math.min(0.99f, Math.max(base.sceneConfidence, Math.max(0.93f, base.sceneProbs[4] + base.sceneProbs[10])));
                return new SceneResult(
                    10, "HERO_STATS_DIALOG", conf, Math.min(0.07f, base.runnerUpConfidence),
                    base.sceneProbs, base.flagProbs, base.errorPlateDetected, base.helperOverlayDetected, merged
                );
            }
        }
        // На окне эксклюзивного оружия (EXCLUSIVE_WEAPON_DIALOG) он выше окна снаряжения,
        // поэтому уточняем «dialog_close_x» прямо по белому крестику «✕» в золотой шапке (16:9 cy≈0.089, 20:9 cy≈0.161).
        if ("EXCLUSIVE_WEAPON_DIALOG".equals(base.scene)) {
            UiBox exactExclX = locateExclusiveDialogCloseX(bm);
            if (exactExclX != null) {
                Map<String, List<UiBox>> merged = new HashMap<String, List<UiBox>>(base.boxesByClass);
                List<UiBox> xList = new ArrayList<UiBox>();
                xList.add(exactExclX);
                merged.put("dialog_close_x", xList);
                return new SceneResult(
                    base.sceneIdx, base.scene, base.sceneConfidence, base.runnerUpConfidence,
                    base.sceneProbs, base.flagProbs, base.errorPlateDetected, base.helperOverlayDetected, merged
                );
            }
        }
        // На заснеженной карте мира Сезона 2 (WORLD_MAP) базовая CNN делит вероятность между WORLD_MAP и CITY
        // (p ≈ 0.44..0.54 < 0.55), хотя нижняя панель навигации идентична обоим экранам.
        // Подтверждаем незатемнённый главный HUD (золотая колода «Герой» слева внизу + нижний чат +
        // ярко-оранжевая кнопка магазина вверху справа + отсутствие стальной шапки полноэкранного окна).
        float mapOrCityMass = base.sceneProbs[1] + base.sceneProbs[2];
        if ("UNKNOWN".equals(base.scene) || "WORLD_MAP".equals(base.scene) || "CITY".equals(base.scene)
                || mapOrCityMass >= 0.15f || base.sceneConfidence < 0.72f) {
            UiBox hudHeroBtn = locateMainHudHeroButton(bm);
            if (hudHeroBtn != null) {
                boolean isMap = base.sceneProbs[2] >= base.sceneProbs[1];
                int scIdx = isMap ? 2 : 1;
                String scName = isMap ? "WORLD_MAP" : "CITY";
                Map<String, List<UiBox>> merged = new HashMap<String, List<UiBox>>(base.boxesByClass);
                List<UiBox> navList = new ArrayList<UiBox>();
                navList.add(hudHeroBtn);
                merged.put("nav_hero_button", navList);
                float conf = Math.min(0.99f, Math.max(base.sceneConfidence, Math.max(0.93f, mapOrCityMass)));
                return new SceneResult(
                    scIdx, scName, conf, Math.min(0.07f, base.runnerUpConfidence),
                    base.sceneProbs, base.flagProbs, base.errorPlateDetected, base.helperOverlayDetected, merged
                );
            }
        }
        return base;
    }

    // Reference destination icons from the verified overview video (see fixture README).
    // WORLD shows a house (destination Territory); CITY shows a folded map (destination World).
    // This is independent evidence: generic HUD confidence alone cannot distinguish CITY/WORLD.
    private static final int[][] DESTINATION_ICON_RGB = {
        {76,80,93,206,204,219,123,120,137,134,136,150,133,137,150,124,126,136,237,235,236,111,106,115,121,101,96,153,159,178,165,165,177,182,186,198,126,124,134,96,92,106,125,126,145,105,114,121,135,134,134,137,133,138,223,211,197,82,59,56,55,44,40,158,164,181,186,192,202,189,200,218,106,134,168,106,134,165,110,134,168,194,220,230,210,182,155,176,131,93,65,43,50,30,58,123,49,78,145,110,138,162,115,131,156,106,131,157,65,91,125,65,91,126,94,96,100,193,147,98,74,58,28,28,42,111,206,205,189,137,132,158,43,49,118,36,63,97,68,91,126,64,93,123,65,92,123,65,91,125,184,179,165,53,71,132,36,77,147,16,45,117,151,205,234,162,192,220,57,51,50,39,73,133,62,91,114,65,92,122,65,95,124,175,195,209,95,48,23,197,160,109,45,63,150,23,46,117,151,194,223,169,174,129,75,59,11,27,59,125,20,52,91,66,93,123,21,23,24,100,79,54,201,160,117,223,158,104,145,170,176,25,52,119,52,60,100,87,55,50,26,56,101,21,54,121,10,28,67,67,92,120,64,94,118,111,98,85,253,242,218,238,194,152,235,183,148,39,75,159,60,100,181,63,104,172,64,86,140,67,42,31,65,94,124,67,91,121,59,95,122,87,83,67,248,246,228,190,145,96,254,237,218,181,185,179,52,92,128,219,192,93,119,87,48,56,35,19,67,92,119,67,91,122,64,79,96,183,161,146,220,203,186,214,173,129,195,144,96,221,174,123,159,137,108,107,79,56,61,49,43,134,123,135,32,39,63,68,90,122,62,81,108,64,58,76,152,143,145,229,211,195,139,108,89,208,169,124,73,51,36,144,133,145,102,102,112,22,28,37,68,89,113,67,91,121,65,90,123,66,92,126,26,37,65,87,90,100,158,157,161,171,148,133,144,145,151,76,79,89,55,63,78,67,88,124,64,94,118,65,92,120},
        {104,110,129,111,117,135,230,200,126,247,231,139,219,167,44,123,126,144,144,151,176,142,151,176,141,149,176,139,148,173,142,150,178,141,149,177,103,111,125,74,70,70,241,198,78,235,199,76,254,196,78,126,83,21,144,148,173,143,149,178,115,117,124,121,114,145,139,146,176,137,146,175,104,137,167,107,84,47,251,190,67,81,92,89,228,165,56,191,142,48,94,118,143,107,92,90,252,244,211,207,176,103,105,132,155,101,133,159,65,92,122,245,243,231,231,174,55,230,162,45,229,177,58,121,87,21,80,101,64,206,201,169,253,241,209,208,170,101,67,86,103,66,91,123,63,85,119,196,220,234,187,154,84,230,165,40,235,156,24,71,100,95,123,125,109,150,164,139,251,242,212,218,191,138,50,63,70,67,91,123,46,70,98,178,199,230,115,169,232,231,148,25,96,140,177,88,110,135,81,114,132,93,117,144,251,245,215,252,240,201,168,138,75,67,91,121,36,57,78,161,187,222,109,167,165,112,172,236,112,170,235,79,110,143,93,120,145,77,110,141,255,246,216,254,244,221,218,175,105,66,91,122,41,51,64,125,167,111,124,167,100,146,183,122,139,168,211,124,133,135,90,113,133,73,114,148,237,221,179,254,245,222,210,177,104,60,84,107,67,66,77,188,206,188,120,162,95,112,164,90,134,170,107,81,118,70,78,104,92,75,112,147,190,172,134,245,237,206,218,173,114,116,99,65,120,113,120,243,248,242,246,241,242,205,181,147,153,100,19,148,103,21,167,159,146,96,117,76,120,154,95,193,220,246,243,241,236,176,122,22,63,43,32,36,25,28,45,51,69,51,67,96,59,78,108,62,78,106,42,52,66,122,81,18,203,177,128,84,52,12,44,51,62,55,76,104,62,87,113,70,87,113,77,104,150,42,72,118,80,113,160,64,93,126,68,92,119,56,78,104,47,65,91,58,87,113,63,92,118,67,91,122}
    };

    static String confirmedMainHudScene(Bitmap bm) {
        if (locateMainHudHeroButton(bm) == null) return "UNKNOWN";
        return destinationIconScene(bm);
    }

    /** Bottom-right destination icon only (house = WORLD, folded map = CITY); no other HUD checks. */
    private static String destinationIconScene(Bitmap bm) {
        float[] m=destinationIconMatch(bm);
        if(m==null) return "UNKNOWN";
        return m[0]==0?"WORLD_MAP":"CITY";
    }

    /**
     * Centre of the destination button («Территория» on the map, «Мир» in the city) in bitmap pixels,
     * using the layout (20:9 or 16:9 shift) that actually matched; null when the icon is not confirmed.
     * Scripts (14.12) tap it to change scene; same MAE/margin thresholds as the scene check.
     */
    static float[] destinationTapPoint(Bitmap bm) {
        if (bm == null) return null;
        float[] m=destinationIconMatch(bm);
        if(m==null) return null;
        int w=bm.getWidth(), h=bm.getHeight();
        return new float[]{.895f*w, h+(-.15f+m[1])*w};
    }

    /** {template index (0 WORLD, 1 CITY), layout dy} or null when ambiguous/too far. */
    private static float[] destinationIconMatch(Bitmap bm) {
        int w=bm.getWidth(), h=bm.getHeight();
        int x0=Math.round(.80f*w),y0=Math.max(0,Math.round(h-.24f*w)),bw=w-x0,bh=h-y0;
        int[] pixels=new int[bw*bh];bm.getPixels(pixels,0,bw,x0,y0,bw,bh);
        float[] errors={Float.MAX_VALUE,Float.MAX_VALUE};
        float[] layouts={0f,0f};
        // Finding 27: templates come from 720x1552 (20:9) frames; on 16:9 (720x1280, the current phone)
        // the same button sits 0.034*w lower, so the match always failed there (MAE ~55-60) and the route
        // could never confirm the return to the world. Real 16:9 frames with the shift: WORLD 13.7 vs 58.7,
        // CITY 8.9 vs 50.1. Thresholds (MAE<=25, margin>=6) are unchanged.
        for(float layoutDy:new float[]{0f,.034f})
        for(int t=0;t<2;t++) for(int dy=-1;dy<=1;dy++) for(int dx=-1;dx<=1;dx++) {
            float error=0;
            for(int y=0;y<12;y++) for(int x=0;x<12;x++) {
                int xx=Math.round((.82f+(x+.5f)/12*.15f+dx*.004f)*w);
                int yy=Math.round(h+(-.215f+(y+.5f)/12*.13f+dy*.004f+layoutDy)*w);
                int r=0,g=0,b=0;
                for(int iy=-1;iy<=1;iy++) for(int ix=-1;ix<=1;ix++) {
                    int c=pixels[(Math.max(y0,Math.min(h-1,yy+iy))-y0)*bw+Math.max(0,Math.min(bw-1,xx+ix-x0))];
                    r+=(c>>16)&255;g+=(c>>8)&255;b+=c&255;
                }
                int at=(y*12+x)*3;
                error+=Math.abs(r/9f-DESTINATION_ICON_RGB[t][at]);
                error+=Math.abs(g/9f-DESTINATION_ICON_RGB[t][at+1]);
                error+=Math.abs(b/9f-DESTINATION_ICON_RGB[t][at+2]);
            }
            float mae=error/(12*12*3);
            if(mae<errors[t]){errors[t]=mae;layouts[t]=layoutDy;}
        }
        int best=errors[0]<errors[1]?0:1;
        if(errors[best]>25f || errors[1-best]-errors[best]<6f) return null;
        return new float[]{best,layouts[best]};
    }

    /**
     * Геометрическая верификация незатемнённого главного HUD города / карты мира (CITY / WORLD_MAP)
     * и точная локализация золотой кнопки «Герой» в левом нижнем углу (20:9 и 16:9).
     * Отбраковывает полноэкранные окна («Война альянсов», «Герой») и затемнённый фон под модалками.
     */
    static UiBox locateMainHudHeroButton(Bitmap bm) {
        boolean[] chat = {false};
        UiBox box = mainHudHeroBox(bm, chat);
        if (box == null || chat[0]) return box;
        // Finding 33: the chat strip is translucent. On the 13.12 WORLD frame the purple aura of an alliance
        // castle skin right above the Hero button shows through its left half (slate 0.31 < 0.35), so the
        // undimmed main screen with all other HUD proofs (gold deck 0.23, orange shop 0.44, no steel header)
        // was rejected and every run started from the map stopped. Only then require the independent
        // destination-icon template (house/folded map, MAE<=25, margin>=6); a modal dims it out of range.
        return "UNKNOWN".equals(destinationIconScene(bm)) ? null : box;
    }

    private static UiBox mainHudHeroBox(Bitmap bm, boolean[] chatOk) {
        if (bm == null) return null;
        int w = bm.getWidth();
        int h = bm.getHeight();
        if (w < 64 || h < 64) return null;
        boolean is169 = (w / (float) h) > 0.51f;

        // 1) Золотая колода карт «Герой» в левом нижнем углу (незатемнённая: R>=205, G>=150, B<=105, R-B>=90)
        int gx0 = Math.max(0, Math.round(0.025f * w));
        int gx1 = Math.min(w, Math.max(gx0 + 4, Math.round(0.145f * w)));
        int gy0 = Math.max(0, Math.round((is169 ? 0.865f : 0.892f) * h));
        int gy1 = Math.min(h, Math.max(gy0 + 4, Math.round(0.962f * h)));
        int gw = gx1 - gx0, gh = gy1 - gy0;
        int[] gPx = new int[gw * gh];
        bm.getPixels(gPx, 0, gw, gx0, gy0, gw, gh);
        int goldCnt = 0;
        int minX = gw, maxX = -1, minY = gh, maxY = -1;
        for (int r = 0; r < gh; r++) {
            int ro = r * gw;
            for (int c = 0; c < gw; c++) {
                int rgb = gPx[ro + c];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (R >= 205 && G >= 150 && B <= 105 && (R - B) >= 90) {
                    goldCnt++;
                    if (c < minX) minX = c;
                    if (c > maxX) maxX = c;
                    if (r < minY) minY = r;
                    if (r > maxY) maxY = r;
                }
            }
        }
        if (goldCnt < Math.round(0.12f * gPx.length) || maxX <= minX || maxY <= minY) {
            return null;
        }
        float fx0 = (gx0 + minX) / (float) w;
        float fy0 = (gy0 + minY) / (float) h;
        float fx1 = (gx0 + maxX + 1) / (float) w;
        float fy1 = (gy0 + maxY + 1) / (float) h;
        if ((fx1 - fx0) < 0.045f || (fy1 - fy0) < 0.022f) {
            return null;
        }

        // 2) Ярко-оранжевая кнопка магазина в правом верхнем углу (при любом открытом поверх модальном окне
        // фон затемняется на ~60% и оранжевые пиксели R>=215 исчезают полностью -> 0.000)
        int ox0 = Math.max(0, Math.round(0.785f * w));
        int ox1 = Math.min(w, Math.max(ox0 + 4, Math.round(0.900f * w)));
        int oy0 = Math.max(0, Math.round((is169 ? 0.005f : 0.045f) * h));
        int oy1 = Math.min(h, Math.max(oy0 + 4, Math.round((is169 ? 0.072f : 0.105f) * h)));
        int ow = ox1 - ox0, oh = oy1 - oy0;
        int[] oPx = new int[ow * oh];
        bm.getPixels(oPx, 0, ow, ox0, oy0, ow, oh);
        int orangeCnt = 0;
        for (int i = 0; i < oPx.length; i++) {
            int rgb = oPx[i];
            int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
            if (R >= 215 && G >= 115 && G <= 205 && B <= 95 && (R - B) >= 115) {
                orangeCnt++;
            }
        }
        if (orangeCnt < Math.round(0.14f * oPx.length)) {
            // Finding 26: the scrolling news ticker runs across y≈0.035..0.083 and hides most of the shop
            // button, so a real banner on the main screen failed HUD verification (immediate stop instead of
            // waiting). Only under a ticker, accept the button's upper band above it with the same ratio:
            // real 11.12 WORLD frame 0.209 clean / 0.205 under the ticker; a modal dims it to zero.
            // CITY/WORLD stays the CNN's lean (this WORLD frame reads CITY); the Hero button is the same.
            if (!HeroScreen.hasScrollingTopBanner(bm)) return null;
            int bandH = Math.max(2, Math.round(0.40f * oh)), bandCnt = 0;
            for (int i = 0; i < bandH * ow; i++) {
                int rgb = oPx[i];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (R >= 215 && G >= 115 && G <= 205 && B <= 95 && (R - B) >= 115) bandCnt++;
            }
            if (bandCnt < Math.round(0.14f * bandH * ow)) return null;
        }

        // 3) Нижняя стальная панель чата между «Герой» и «Территория/Мир»
        int cx0 = Math.max(0, Math.round(0.25f * w));
        int cx1 = Math.min(w, Math.max(cx0 + 4, Math.round(0.72f * w)));
        int cy0 = Math.max(0, Math.round((is169 ? 0.895f : 0.915f) * h));
        int cy1 = Math.min(h, Math.max(cy0 + 4, Math.round(0.985f * h)));
        int cw = cx1 - cx0, ch = cy1 - cy0;
        int[] cPx = new int[cw * ch];
        bm.getPixels(cPx, 0, cw, cx0, cy0, cw, ch);
        int slateCnt = 0;
        for (int i = 0; i < cPx.length; i++) {
            int rgb = cPx[i];
            int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
            if (R >= 65 && R <= 155 && G >= 75 && G <= 170 && B >= 88 && B <= 185 && (B - R) >= 6) {
                slateCnt++;
            }
        }
        chatOk[0] = slateCnt >= Math.round(0.35f * cPx.length);

        // 4) Защита от полноэкранных разделов со сплошной стальной шапкой («← Война альянсов», «← Герой»)
        int tx0 = Math.max(0, Math.round(0.22f * w));
        int tx1 = Math.min(w, Math.max(tx0 + 4, Math.round(0.76f * w)));
        int ty0 = Math.max(0, Math.round((is169 ? 0.005f : 0.045f) * h));
        int ty1 = Math.min(h, Math.max(ty0 + 4, Math.round((is169 ? 0.068f : 0.098f) * h)));
        int tw = tx1 - tx0, th = ty1 - ty0;
        int[] tPx = new int[tw * th];
        bm.getPixels(tPx, 0, tw, tx0, ty0, tw, th);
        int topSteelCnt = 0;
        for (int i = 0; i < tPx.length; i++) {
            int rgb = tPx[i];
            int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
            if (R >= 42 && R <= 82 && G >= 58 && G <= 98 && B >= 75 && B <= 118 && (B - R) >= 16) {
                topSteelCnt++;
            }
        }
        if (topSteelCnt >= Math.round(0.48f * tPx.length)) {
            return null;
        }

        return new UiBox("nav_hero_button", 0.96f, fx0, fy0, fx1, fy1);
    }

    /**
     * Геометрическая верификация окна «Характеристики героя» (HERO_STATS_DIALOG) и точная локализация
     * его белого крестика «✕» на любом соотношении сторон (16:9 BlueStacks, 19.5:9, 20:9).
     *
     * Опирается на инвариант масштабирования Unity CanvasScaler (matchWidthOrHeight=0):
     *   1) Стальная шапка [0.64..0.86] высотой 0.065*w..0.145*w с белым крестиком «✕» в [0.880..0.962];
     *   2) Непрерывное ледяное тело таблицы [0.06..0.94] высотой ровно ~1.18*w ([1.05*w..1.27*w]),
     *      что строго отделяет HERO_STATS_DIALOG от коротких модальных ошибок (~0.49*w) и высоких окон
     *      снаряжения EQUIPMENT_DIALOG (~1.34*w..1.46*w);
     *   3) Синие кнопки сворачивания секций «▼» в колонке [0.855..0.925] (устойчиво к тосту альянса);
     *   4) Затемнённый фон сразу под нижней границей таблицы (отсутствие нижних вкладок снаряжения).
     */
    static UiBox locateHeroStatsDialogCloseX(Bitmap bm) {
        if (bm == null) return null;
        int w = bm.getWidth();
        int h = bm.getHeight();
        if (w < 64 || h < 64) return null;

        int hx0 = Math.max(0, Math.round(0.64f * w));
        int hx1 = Math.min(w, Math.max(hx0 + 4, Math.round(0.86f * w)));
        int hw = hx1 - hx0;
        int yScanLo = Math.max(0, Math.round(0.08f * h));
        int yScanHi = Math.min(h, Math.max(yScanLo + 8, Math.round(0.36f * h)));
        int scanH = yScanHi - yScanLo;
        int[] hdrScanPx = new int[hw * scanH];
        bm.getPixels(hdrScanPx, 0, hw, hx0, yScanLo, hw, scanH);

        int minHdrCols = Math.max(3, Math.round(0.82f * hw));
        List<Integer> hdrRows = new ArrayList<Integer>();
        for (int r = 0; r < scanH; r++) {
            int ro = r * hw;
            int ok = 0;
            for (int c = 0; c < hw; c++) {
                int rgb = hdrScanPx[ro + c];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (R >= 46 && R <= 90 && G >= 60 && G <= 106 && B >= 76 && B <= 126 && (B - R) >= 14) {
                    ok++;
                }
            }
            if (ok >= minHdrCols) {
                hdrRows.add(Integer.valueOf(yScanLo + r));
            }
        }
        if (hdrRows.isEmpty()) return null;

        int maxGap = Math.max(2, Math.round(0.006f * h));
        List<int[]> segs = new ArrayList<int[]>();
        int s0 = hdrRows.get(0).intValue(), prev = s0;
        for (int i = 1; i < hdrRows.size(); i++) {
            int y = hdrRows.get(i).intValue();
            if (y - prev <= maxGap) {
                prev = y;
            } else {
                segs.add(new int[]{s0, prev});
                s0 = y;
                prev = y;
            }
        }
        segs.add(new int[]{s0, prev});

        int ix0 = Math.max(0, Math.round(0.06f * w));
        int ix1 = Math.min(w, Math.max(ix0 + 8, Math.round(0.94f * w)));
        int iw = ix1 - ix0;
        int bx0Rel = Math.max(0, Math.round(0.855f * w) - ix0);
        int bx1Rel = Math.min(iw, Math.max(bx0Rel + 2, Math.round(0.925f * w) - ix0));
        int bwRel = bx1Rel - bx0Rel;

        int xx0 = Math.max(0, Math.round(0.880f * w));
        int xx1 = Math.min(w, Math.max(xx0 + 4, Math.round(0.962f * w)));
        int xw = xx1 - xx0;

        for (int s = 0; s < segs.size(); s++) {
            int hy0 = segs.get(s)[0];
            int hy1 = segs.get(s)[1];
            int hh = hy1 - hy0 + 1;
            float hdrWUnits = hh / (float) w;
            if (hdrWUnits < 0.065f || hdrWUnits > 0.145f) continue;

            int[] xPx = new int[xw * hh];
            bm.getPixels(xPx, 0, xw, xx0, hy0, xw, hh);
            int minX = xw, maxX = -1, minY = hh, maxY = -1, whiteCnt = 0;
            for (int r = 0; r < hh; r++) {
                int ro = r * xw;
                for (int c = 0; c < xw; c++) {
                    int rgb = xPx[ro + c];
                    int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                    if (R >= 210 && G >= 215 && B >= 220) {
                        whiteCnt++;
                        if (c < minX) minX = c;
                        if (c > maxX) maxX = c;
                        if (r < minY) minY = r;
                        if (r > maxY) maxY = r;
                    }
                }
            }
            int minWhite = Math.max(8, Math.round(0.00012f * w * h));
            if (whiteCnt < minWhite || maxX <= minX || maxY <= minY) continue;
            float fx0 = (xx0 + minX) / (float) w;
            float fy0 = (hy0 + minY) / (float) h;
            float fx1 = (xx0 + maxX + 1) / (float) w;
            float fy1 = (hy0 + maxY + 1) / (float) h;
            if ((fx1 - fx0) < 0.018f || (fx1 - fx0) > 0.085f || (fy1 - fy0) < 0.009f || (fy1 - fy0) > 0.050f) {
                continue;
            }

            int bodyY0 = hy1 + 1;
            int bodyYLim = Math.min(Math.round(0.93f * h), hy1 + Math.round(1.34f * w));
            int bodyScanH = bodyYLim - bodyY0;
            if (bodyScanH < Math.round(1.02f * w)) continue;

            int[] bodyPx = new int[iw * bodyScanH];
            bm.getPixels(bodyPx, 0, iw, ix0, bodyY0, iw, bodyScanH);
            int minIceCols = Math.round(0.62f * iw);
            int minArrowCols = Math.max(2, Math.round(0.35f * bwRel));
            int firstIce = -1, lastIce = -1, iceRowCnt = 0, blueArrowRows = 0;

            for (int r = 0; r < bodyScanH; r++) {
                int ro = r * iw;
                int ice = 0;
                for (int c = 0; c < iw; c++) {
                    int rgb = bodyPx[ro + c];
                    int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                    int mx = Math.max(R, Math.max(G, B)), mn = Math.min(R, Math.min(G, B));
                    if (R >= 140 && G >= 158 && B >= 176 && B >= R + 6 && (mx - mn) <= 60) {
                        ice++;
                    }
                }
                if (ice >= minIceCols) {
                    int absY = bodyY0 + r;
                    if (firstIce < 0) firstIce = absY;
                    lastIce = absY;
                    iceRowCnt++;
                }
                int arrowHits = 0;
                for (int c = bx0Rel; c < bx1Rel; c++) {
                    int rgb = bodyPx[ro + c];
                    int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                    if (B >= 155 && G >= 105 && (B - R) >= 45) arrowHits++;
                }
                if (arrowHits >= minArrowCols) {
                    blueArrowRows++;
                }
            }

            if (firstIce < 0 || (firstIce - hy1) > Math.max(4, Math.round(0.022f * h))) continue;
            float bodyWUnits = (lastIce - hy1) / (float) w;
            if (bodyWUnits < 1.05f || bodyWUnits > 1.27f) continue;
            float fillFrac = iceRowCnt / (float) Math.max(1, lastIce - firstIce + 1);
            if (fillFrac < 0.72f) continue;
            if (blueArrowRows < Math.max(6, Math.round(0.025f * w))) continue;

            int belowY0 = Math.min(h - 2, lastIce + Math.max(3, Math.round(0.018f * h)));
            int belowY1 = Math.min(h - 1, lastIce + Math.max(6, Math.round(0.055f * h)));
            if (belowY1 > belowY0) {
                int bh = belowY1 - belowY0;
                int[] belowPx = new int[iw * bh];
                bm.getPixels(belowPx, 0, iw, ix0, belowY0, iw, bh);
                long lumaSum = 0L;
                for (int i = 0; i < belowPx.length; i++) {
                    int rgb = belowPx[i];
                    lumaSum += (299 * ((rgb >> 16) & 255) + 587 * ((rgb >> 8) & 255) + 114 * (rgb & 255)) / 1000;
                }
                if ((lumaSum / (float) belowPx.length) > 118f) continue;
            }

            return new UiBox("dialog_close_x", 0.98f, clamp(fx0, 0f, 1f), clamp(fy0, 0f, 1f),
                clamp(fx1, 0f, 1f), clamp(fy1, 0f, 1f));
        }
        return null;
    }

    /**
     * Точная локализация белого крестика «✕» в правом верхнем углу золотой шапки EXCLUSIVE_WEAPON_DIALOG
     * на любом соотношении сторон (16:9 cy≈0.089, 19.5:9 / 20:9 cy≈0.161) с защитой от верхнего баннера альянса.
     */
    static UiBox locateExclusiveDialogCloseX(Bitmap bm) {
        if (bm == null) return null;
        int w = bm.getWidth();
        int h = bm.getHeight();
        if (w < 64 || h < 64) return null;
        // В Unity (matchWidthOrHeight=0) крестик «✕» окна эксклюзивного оружия смещён вверх от центра ровно на 0.731*w
        float expCy = 0.5f - 0.731f * (w / (float) h);
        int ax0 = Math.max(0, Math.round(0.878f * w));
        int ax1 = Math.min(w, Math.max(ax0 + 4, Math.round(0.946f * w)));
        int ay0 = Math.max(0, Math.round((expCy - 0.024f) * h));
        int ay1 = Math.min(h, Math.max(ay0 + 4, Math.round((expCy + 0.024f) * h)));
        int sw = ax1 - ax0, sh = ay1 - ay0;
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, ax0, ay0, sw, sh);

        int minX = sw, maxX = -1, minY = sh, maxY = -1, whiteCnt = 0, warmCnt = 0;
        for (int r = 0; r < sh; r++) {
            int ro = r * sw;
            for (int c = 0; c < sw; c++) {
                int rgb = px[ro + c];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (R >= 230 && G >= 225 && B >= 215) {
                    whiteCnt++;
                    if (c < minX) minX = c;
                    if (c > maxX) maxX = c;
                    if (r < minY) minY = r;
                    if (r > maxY) maxY = r;
                } else if (R >= 180 && G >= 100 && B <= 105 && (R - B) >= 90) {
                    warmCnt++;
                }
            }
        }
        int minWhite = Math.max(12, Math.round(0.00015f * w * h));
        if (whiteCnt < minWhite || warmCnt * 100 < px.length * 25 || maxX <= minX || maxY <= minY) {
            return null;
        }
        float fx0 = (ax0 + minX) / (float) w;
        float fy0 = (ay0 + minY) / (float) h;
        float fx1 = (ax0 + maxX + 1) / (float) w;
        float fy1 = (ay0 + maxY + 1) / (float) h;
        if ((fx1 - fx0) < 0.020f || (fx1 - fx0) > 0.085f || (fy1 - fy0) < 0.010f || (fy1 - fy0) > 0.045f) {
            return null;
        }
        return new UiBox("dialog_close_x", 0.99f, fx0, fy0, fx1, fy1);
    }

    /**
     * Точная локализация светлой всплывающей панели показателя (Атака / Здоровье / Защита / Лидерство)
     * поверх карточки героя на вкладке «Характеристики» (работает одинаково на 16:9, 19.5:9 и 20:9).
     */
    static UiBox locateStatPopupBox(Bitmap bm) {
        if (bm == null) return null;
        int w = bm.getWidth();
        int h = bm.getHeight();
        if (w < 64 || h < 64) return null;

        // 1. Нижняя левая вкладка «Характеристики» [0.045..0.18, 0.945..0.988] должна быть ярко активна
        // (отсекает модальные диалоги снаряжения/таблицы статов и вкладки Звёзды/Навык/Пробуждение).
        int tx0 = Math.max(0, Math.round(0.045f * w));
        int tx1 = Math.min(w, Math.max(tx0 + 2, Math.round(0.180f * w)));
        int ty0 = Math.max(0, Math.round(0.945f * h));
        int ty1 = Math.min(h, Math.max(ty0 + 2, Math.round(0.988f * h)));
        int tw = tx1 - tx0, th = ty1 - ty0;
        int[] tabPx = new int[tw * th];
        bm.getPixels(tabPx, 0, tw, tx0, ty0, tw, th);
        long lumaSum = 0L;
        for (int i = 0; i < tabPx.length; i++) {
            int c = tabPx[i];
            lumaSum += (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
        }
        if ((lumaSum / (float) tabPx.length) < 142f) {
            return null;
        }

        // 2. Поиск прямоугольника ледяного фона подсказки (R~185, G~201, B~219; шапка ~209,223,235) в y=[0.24..0.74]
        int yLo = Math.max(0, Math.round(0.24f * h));
        int yHi = Math.min(h, Math.round(0.74f * h));
        int subH = yHi - yLo;
        if (subH < 20) return null;
        int[] subPx = new int[w * subH];
        bm.getPixels(subPx, 0, w, 0, yLo, w, subH);

        int minStrongCols = Math.round(0.34f * w);
        List<Integer> strongRows = new ArrayList<Integer>();
        for (int ry = 0; ry < subH; ry++) {
            int rowOff = ry * w;
            int cnt = 0;
            for (int x = 0; x < w; x++) {
                int c = subPx[rowOff + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r >= 170 && g >= 188 && b >= 205 && b >= g && g >= r - 2 && (b - r) >= 16 && (b - r) <= 52) {
                    cnt++;
                }
            }
            if (cnt >= minStrongCols) {
                strongRows.add(Integer.valueOf(ry));
            }
        }
        if (strongRows.size() < Math.max(6, Math.round(0.015f * h))) {
            return null;
        }

        int maxRowGap = Math.max(8, Math.round(0.048f * h));
        int segStart = strongRows.get(0).intValue();
        int prevRow = segStart;
        List<int[]> segs = new ArrayList<int[]>();
        for (int i = 1; i < strongRows.size(); i++) {
            int ry = strongRows.get(i).intValue();
            if (ry - prevRow <= maxRowGap) {
                prevRow = ry;
            } else {
                segs.add(new int[]{segStart, prevRow});
                segStart = ry;
                prevRow = ry;
            }
        }
        segs.add(new int[]{segStart, prevRow});

        for (int s = 0; s < segs.size(); s++) {
            int s0 = segs.get(s)[0];
            int s1 = segs.get(s)[1];
            int segRows = s1 - s0 + 1;
            float bh = segRows / (float) h;
            if (bh < 0.11f || bh > 0.42f) continue;

            int minColHits = Math.round(0.38f * segRows);
            List<Integer> cols = new ArrayList<Integer>();
            for (int x = 0; x < w; x++) {
                int hits = 0;
                for (int ry = s0; ry <= s1; ry++) {
                    int c = subPx[ry * w + x];
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    if (r >= 170 && g >= 188 && b >= 205 && b >= g && g >= r - 2 && (b - r) >= 16 && (b - r) <= 52) {
                        hits++;
                    }
                }
                if (hits >= minColHits) cols.add(Integer.valueOf(x));
            }
            if (cols.size() < Math.round(0.40f * w)) continue;

            int maxColGap = Math.max(4, Math.round(0.025f * w));
            int cStart = cols.get(0).intValue(), cPrev = cStart;
            int bestX0 = cStart, bestX1 = cPrev;
            for (int i = 1; i < cols.size(); i++) {
                int cx = cols.get(i).intValue();
                if (cx - cPrev <= maxColGap) {
                    cPrev = cx;
                } else {
                    if (cPrev - cStart > bestX1 - bestX0) {
                        bestX0 = cStart;
                        bestX1 = cPrev;
                    }
                    cStart = cx;
                    cPrev = cx;
                }
            }
            if (cPrev - cStart > bestX1 - bestX0) {
                bestX0 = cStart;
                bestX1 = cPrev;
            }

            float bw = (bestX1 - bestX0) / (float) w;
            if (bw < 0.44f || bw > 0.64f) continue;

            int area = Math.max(1, (bestX1 - bestX0 + 1) * segRows);
            int iceCnt = 0, lowSatCnt = 0;
            for (int ry = s0; ry <= s1; ry++) {
                int ro = ry * w;
                for (int x = bestX0; x <= bestX1; x++) {
                    int c = subPx[ro + x];
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    if (r >= 170 && g >= 188 && b >= 205 && b >= g && g >= r - 2 && (b - r) >= 16 && (b - r) <= 52) {
                        iceCnt++;
                    }
                    int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
                    if (mx - mn <= 52) lowSatCnt++;
                }
            }
            float iceFrac = iceCnt / (float) area;
            float lowSatFrac = lowSatCnt / (float) area;
            if (iceFrac >= 0.55f && lowSatFrac >= 0.90f) {
                return new UiBox(
                    "stat_popup_box",
                    Math.min(0.99f, 0.55f + 0.50f * iceFrac),
                    clamp(bestX0 / (float) w, 0f, 1f),
                    clamp((yLo + s0) / (float) h, 0f, 1f),
                    clamp(bestX1 / (float) w, 0f, 1f),
                    clamp((yLo + s1) / (float) h, 0f, 1f)
                );
            }
        }
        return null;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

}
