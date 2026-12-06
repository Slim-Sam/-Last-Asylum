package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Верифицированный локальный кэш экипировки поверх сырого журнала EquipmentObservationStore.
 * Запись попадает сюда ТОЛЬКО после реального полного осмотра предмета в EQUIPMENT_DIALOG
 * (вкладка «Улучшить» + окно «!» базовых характеристик + верхняя вкладка «Повысить» при наличии).
 * Пропуск повторного открытия слота разрешается только при одновременном совпадении:
 *   1) кода героя и ключа слота (tl / bl / tr / br),
 *   2) уровня предмета на бейдже слота (Lv.N),
 *   3) косинусной близости (>= 0.994) перцептивного RGB-вектора внутренней иконки слота,
 *   4) всех флагов полноты осмотра (upgradeComplete && baseStatsComplete && promoteComplete).
 */
final class VerifiedEquipmentCache {
    static final float MIN_ICON_COSINE = 0.994f;
    private static final int ICON_GRID = 4; // 4x4x3 = 48 floats
    private final File file;
    private JSONObject rootJson;

    VerifiedEquipmentCache(File filesDir) throws IOException {
        if (filesDir == null || (!filesDir.isDirectory() && !filesDir.mkdirs())) {
            throw new IOException("Каталог кэша экипировки недоступен");
        }
        this.file = new File(filesDir, "verified_equipment_cache.json");
        this.rootJson = loadOrCreate(this.file);
    }

    /** Вычисляет 48-мерный L2-нормированный вектор центральной области иконки слота (отступ 18% от рамки и бейджа). */
    static float[] computeSlotIconSignature(Bitmap bm, float x0, float y0, float x1, float y1) {
        float w = x1 - x0;
        float h = y1 - y0;
        float ix0 = x0 + 0.18f * w;
        float iy0 = y0 + 0.22f * h;
        float ix1 = x1 - 0.18f * w;
        float iy1 = y1 - 0.18f * h;
        float[] vec = CnnOps.resizeCropRgb(bm, ICON_GRID, ICON_GRID, ix0, iy0, ix1, iy1, null);
        CnnOps.l2Normalize(vec);
        return vec;
    }

    static float cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return 0f;
        float dot = 0f;
        for (int i = 0; i < a.length; i++) dot += a[i] * b[i];
        return dot;
    }

    synchronized boolean maySkipSlot(String heroCode, String slotKey, float[] currentSig, String currentBadgeLevel) {
        if (heroCode == null || slotKey == null || currentSig == null
                || currentBadgeLevel == null || currentBadgeLevel.isEmpty()) {
            return false;
        }
        JSONObject slots = rootJson.optJSONObject("slots");
        if (slots == null) return false;
        JSONObject entry = slots.optJSONObject(heroCode + ":" + slotKey);
        if (entry == null) return false;
        if (!entry.optBoolean("upgrade_complete", false)
                || !entry.optBoolean("base_stats_complete", false)
                || !entry.optBoolean("promote_complete", false)) {
            return false;
        }
        if (!currentBadgeLevel.equals(entry.optString("badge_level", ""))) {
            return false;
        }
        org.json.JSONArray sigArr = entry.optJSONArray("icon_sig");
        if (sigArr == null || sigArr.length() != currentSig.length) return false;
        float[] savedSig = new float[currentSig.length];
        for (int i = 0; i < savedSig.length; i++) {
            savedSig[i] = (float) sigArr.optDouble(i, 0.0);
        }
        return cosineSimilarity(savedSig, currentSig) >= MIN_ICON_COSINE;
    }

    synchronized void putVerifiedSlot(
            String heroCode,
            String slotKey,
            float[] iconSig,
            String badgeLevel,
            String observationId,
            JSONObject verifiedDetails,
            boolean upgradeComplete,
            boolean baseStatsComplete,
            boolean promoteComplete) throws IOException {
        if (heroCode == null || slotKey == null || iconSig == null || badgeLevel == null) {
            throw new IOException("Неполные ключи для записи кэша экипировки");
        }
        try {
            JSONObject slots = rootJson.optJSONObject("slots");
            if (slots == null) {
                slots = new JSONObject();
                rootJson.put("slots", slots);
            }
            org.json.JSONArray sigArr = new org.json.JSONArray();
            for (int i = 0; i < iconSig.length; i++) {
                sigArr.put(Math.round(iconSig[i] * 100000.0) / 100000.0);
            }
            JSONObject rec = new JSONObject();
            rec.put("hero_code", heroCode);
            rec.put("slot_key", slotKey);
            rec.put("badge_level", badgeLevel);
            rec.put("icon_sig", sigArr);
            rec.put("observation_id", observationId == null ? "" : observationId);
            rec.put("upgrade_complete", upgradeComplete);
            rec.put("base_stats_complete", baseStatsComplete);
            rec.put("promote_complete", promoteComplete);
            rec.put("updated_ms", System.currentTimeMillis());
            if (verifiedDetails != null) {
                rec.put("details", new JSONObject(verifiedDetails.toString()));
            }
            slots.put(heroCode + ":" + slotKey, rec);
            saveAtomically();
        } catch (JSONException e) {
            throw new IOException("Ошибка сериализации кэша экипировки", e);
        }
    }

    private void saveAtomically() throws IOException {
        File tmp = new File(file.getParentFile(), ".eqcache-" + UUID.randomUUID() + ".tmp");
        byte[] raw = rootJson.toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream fos = new FileOutputStream(tmp);
        try {
            fos.write(raw);
            fos.flush();
            fos.getFD().sync();
        } finally {
            fos.close();
        }
        if (!tmp.renameTo(file)) {
            tmp.delete();
            throw new IOException("Не удалось атомарно обновить кэш экипировки");
        }
    }

    private static JSONObject loadOrCreate(File f) {
        if (f.isFile()) {
            try {
                FileInputStream in = new FileInputStream(f);
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
                    JSONObject obj = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                    if (obj.optInt("schema", -1) == 1) return obj;
                } finally {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
        JSONObject fresh = new JSONObject();
        try {
            fresh.put("schema", 1);
            fresh.put("slots", new JSONObject());
        } catch (JSONException ignored) {
        }
        return fresh;
    }
}
