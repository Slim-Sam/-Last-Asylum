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
 * Верифицированный локальный кэш героев и экипировки поверх сырого журнала EquipmentObservationStore.
 *
 * 1) Слот доспеха попадает сюда ТОЛЬКО после полного осмотра предмета в EQUIPMENT_DIALOG
 *    (вкладка «Улучшить» + окно «!» базовых характеристик + верхняя вкладка «Повысить» при наличии).
 *    Пропуск повторного открытия слота разрешается только при одновременном совпадении:
 *      - кода героя и ключа слота (tl / bl / tr / br),
 *      - нормализованного уровня предмета на бейдже слота (Lv.N),
 *      - косинусной близости (>= 0.994) перцептивного RGB-вектора внутренней иконки слота,
 *      - всех флагов полноты осмотра (upgradeComplete && baseStatsComplete && promoteComplete).
 *
 * 2) Быстрый пропуск карточки героя целиком (переход сразу к следующему «>») разрешается ТОЛЬКО если:
 *      - герой ранее прошёл ПОЛНЫЙ цикл осмотра до конца (inspection_complete == true),
 *      - текущий БМ карточки точно совпадает с сохранённым БМ героя,
 *      - состояние и иконка центрального слота эксклюзивного оружия совпадают,
 *      - все 4 слота доспехов (tl / bl / tr / br) совпадают с верифицированным кэшем.
 */
final class VerifiedEquipmentCache {
    static final float MIN_ICON_COSINE = 0.994f;
    static final float MIN_EMPTY_SLOT_COSINE = 0.990f;
    private static final int CACHE_SCHEMA = 3;
    private static final String[] SLOT_KEYS = {"tl", "bl", "tr", "br"};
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
        if (a == null || b == null || a.length != ICON_GRID * ICON_GRID * 3 || b.length != a.length) return 0f;
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            float x = a[i], y = b[i];
            if (Float.isNaN(x) || Float.isInfinite(x) || Float.isNaN(y) || Float.isInfinite(y)
                    || x < 0f || y < 0f || x > 1.00001f || y > 1.00001f) return 0f;
            dot += (double) x * y; normA += (double) x * x; normB += (double) y * y;
        }
        // Both vectors are L2-normalized RGB; allow for the cache's 5-decimal rounding.
        if (Math.abs(normA - 1.0) > 0.001 || Math.abs(normB - 1.0) > 0.001) return 0f;
        return (float) dot;
    }

    /**
     * Каноническая очистка уровня вещи с плашки «Lv.XX» на слоте:
     * отсекает префикс до последней точки/буквы v (чтобы «2.47» от «Lv.47» не превращалось в «247»)
     * и исправляет старый 3-значный артефакт вида «247»/«227» -> «47»/«27».
     */
    static String normalizeBadgeLevel(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String tail = raw;
        int sep = -1;
        for (int i = 0; i < tail.length(); i++) {
            char ch = tail.charAt(i);
            if (ch == '.' || ch == ',' || ch == 'v' || ch == 'V' || ch == 'у' || ch == 'У') {
                sep = i;
            }
        }
        if (sep >= 0 && sep + 1 < tail.length()) {
            tail = tail.substring(sep + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tail.length(); i++) {
            char ch = tail.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
        }
        String digits = sb.toString();
        if (digits.isEmpty() || digits.length() > 3) return "";
        try {
            int val = Integer.parseInt(digits);
            if (digits.length() == 3 && val > 100 && (digits.charAt(0) == '2' || digits.charAt(0) == '1')) {
                val = Integer.parseInt(digits.substring(1));
            }
            if (val < 0 || val > 100) return "";
            return Integer.toString(val);
        } catch (NumberFormatException e) {
            return "";
        }
    }

    private static float[] jsonToSig(org.json.JSONArray sigArr, int expectedLen) {
        if (sigArr == null || sigArr.length() != expectedLen) return null;
        float[] out = new float[expectedLen];
        for (int i = 0; i < expectedLen; i++) {
            Object value = sigArr.opt(i);
            if (!(value instanceof Number)) return null;
            out[i] = ((Number) value).floatValue();
            if (Float.isNaN(out[i]) || Float.isInfinite(out[i])) return null;
        }
        return out;
    }

    private static org.json.JSONArray sigToJson(float[] sig) throws JSONException {
        org.json.JSONArray arr = new org.json.JSONArray();
        if (sig != null) {
            for (int i = 0; i < sig.length; i++) {
                arr.put(Math.round(sig[i] * 100000.0) / 100000.0);
            }
        }
        return arr;
    }

    synchronized boolean maySkipSlot(String heroCode, String slotKey, float[] currentSig, String currentBadgeLevel) {
        String curLv = normalizeBadgeLevel(currentBadgeLevel);
        if (heroCode == null || slotKey == null || currentSig == null || curLv.isEmpty()) {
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
        String savedLv = normalizeBadgeLevel(entry.optString("badge_level", ""));
        if (savedLv.isEmpty() || !curLv.equals(savedLv)
                || !validSlotDetails(slotKey, savedLv, entry.optJSONObject("details"))) {
            return false;
        }
        float[] savedSig = jsonToSig(entry.optJSONArray("icon_sig"), currentSig.length);
        return savedSig != null && cosineSimilarity(savedSig, currentSig) >= MIN_ICON_COSINE;
    }

    /** Missing, partial or contradictory details cannot authorize skipping a slot or hero. */
    static boolean validSlotDetails(String slotKey, String badgeLevel, JSONObject details) {
        if (details == null || !details.optBoolean("table_verified", false)
                || !details.optBoolean("equipped", false)) return false;
        int level = details.optInt("level", -1);
        if (level < 0 || !badgeLevel.equals(Integer.toString(level))) return false;
        EquipmentTable.EquipEntry item = EquipmentTable.lookup(slotKey, details.optString("rarity", ""),
            level, details.optInt("stars", -1), details.optInt("star_stage", -1));
        if (item == null || !item.equipped) return false;
        JSONObject canonical = item.toSlotJson(badgeLevel, "dialog_table_verified");
        String[] fields = {"slot_key", "equipped", "base_id", "table_verified", "item_name", "item_name_ru",
            "rarity", "level", "max_level", "badge_level", "card_badge_level", "stars", "star_stage", "star_label",
            "bm", "card_base_atk", "card_base_hp", "card_base_def", "hero_bonus_atk_exact", "hero_bonus_hp_exact",
            "hero_bonus_def_exact", "base_stats_summary", "milestone_bonuses"};
        for (String field : fields) {
            Object expected = canonical.opt(field), actual = details.opt(field);
            if (expected == null || actual == null) return false;
            if (expected instanceof Number && actual instanceof Number) {
                if (Double.compare(((Number) expected).doubleValue(), ((Number) actual).doubleValue()) != 0) return false;
            } else if (expected instanceof org.json.JSONArray && actual instanceof org.json.JSONArray) {
                if (!expected.toString().equals(actual.toString())) return false;
            } else if (!expected.equals(actual)) return false;
        }
        return true;
    }

    synchronized JSONObject getVerifiedSlotDetails(
            String heroCode, String slotKey, float[] currentSig, String currentBadgeLevel) {
        if (!maySkipSlot(heroCode, slotKey, currentSig, currentBadgeLevel)) {
            return null;
        }
        JSONObject slots = rootJson.optJSONObject("slots");
        JSONObject entry = slots != null ? slots.optJSONObject(heroCode + ":" + slotKey) : null;
        JSONObject det = entry != null ? entry.optJSONObject("details") : null;
        if (det == null) return null;
        try {
            return new JSONObject(det.toString());
        } catch (JSONException e) {
            return null;
        }
    }

    /** Forget one slot (it contradicted the stat windows); the next read re-verifies it. */
    synchronized void dropSlot(String heroCode, String slotKey) throws IOException {
        if (heroCode == null || slotKey == null) return;
        JSONObject slots = rootJson.optJSONObject("slots");
        if (slots == null || !slots.has(heroCode + ":" + slotKey)) return;
        try {
            JSONObject nextRoot = new JSONObject(rootJson.toString());
            nextRoot.getJSONObject("slots").remove(heroCode + ":" + slotKey);
            saveAtomically(nextRoot);
            rootJson = nextRoot;
        } catch (JSONException e) {
            throw new IOException("Ошибка сериализации кэша экипировки", e);
        }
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
        String normLv = normalizeBadgeLevel(badgeLevel);
        if (heroCode == null || slotKey == null || iconSig == null || normLv.isEmpty()) {
            throw new IOException("Неполные ключи для записи кэша экипировки");
        }
        try {
            JSONObject nextRoot = new JSONObject(rootJson.toString());
            JSONObject slots = nextRoot.optJSONObject("slots");
            if (slots == null) {
                slots = new JSONObject();
                nextRoot.put("slots", slots);
            }
            JSONObject rec = new JSONObject();
            rec.put("hero_code", heroCode);
            rec.put("slot_key", slotKey);
            rec.put("badge_level", normLv);
            rec.put("icon_sig", sigToJson(iconSig));
            rec.put("observation_id", observationId == null ? "" : observationId);
            rec.put("upgrade_complete", upgradeComplete);
            rec.put("base_stats_complete", baseStatsComplete);
            rec.put("promote_complete", promoteComplete);
            rec.put("updated_ms", System.currentTimeMillis());
            if (verifiedDetails != null) {
                rec.put("details", new JSONObject(verifiedDetails.toString()));
            }
            slots.put(heroCode + ":" + slotKey, rec);
            saveAtomically(nextRoot);
            rootJson = nextRoot;
        } catch (JSONException e) {
            throw new IOException("Ошибка сериализации кэша экипировки", e);
        }
    }

    /**
     * Проверяет, можно ли сразу перейти к следующему герою («>») при открытии карточки:
     * герой должен быть ранее осмотрен ДО КОНЦА, его БМ обязан точно совпадать,
     * центральный слот эксклюзивного оружия должен совпадать, а все 4 слота доспехов
     * (tl, bl, tr, br) обязаны совпадать с локальной базой верифицированной экипировки.
     */
    synchronized boolean maySkipHero(
            String heroCode,
            String currentBm,
            boolean[] currentEquipped,
            float[][] currentSlotSigs,
            String[] currentBadgeLevels,
            boolean currentHasExclWeapon,
            float[] currentExclWeaponSig) {
        return maySkipHero(heroCode, currentBm, currentEquipped, currentSlotSigs, currentBadgeLevels,
            currentHasExclWeapon, currentExclWeaponSig, -1, false);
    }

    /** Число нижних вкладок в сохранённом осмотре: 4, если у героя была вкладка «Пробуждение»
     * (новые записи — awaken_tab.present, старые — прочитанный awaken_level), иначе 3. */
    static int savedHeroTabCount(JSONObject snapshot) {
        if (snapshot == null) return 3;
        JSONObject awk = snapshot.optJSONObject("awaken_tab");
        if (awk != null) return awk.optBoolean("present", false) ? 4 : 3;
        return snapshot.has("awaken_level") ? 4 : 3;
    }

    /**
     * UR-герой (urHero): вкладка «Пробуждение» и слот эксклюзивного оружия рано или поздно появятся у всех.
     * Слот уже сравнивается ниже; вкладка — здесь: если в прошлый раз вкладок было 3, а сейчас не ровно 3
     * (появилась 4-я или панель не прочитана) — героя не пропускаем, его осмотрят полностью. Вкладка была,
     * но уровень не прочитан — тоже полный осмотр. 4 вкладки не исчезают, поэтому при сохранённых 4
     * нечитаемая панель пропуску не мешает.
     */
    synchronized boolean maySkipHero(
            String heroCode,
            String currentBm,
            boolean[] currentEquipped,
            float[][] currentSlotSigs,
            String[] currentBadgeLevels,
            boolean currentHasExclWeapon,
            float[] currentExclWeaponSig,
            int currentTabCount,
            boolean urHero) {
        if (urHero) {
            JSONObject heroesRoot = rootJson.optJSONObject("heroes");
            JSONObject saved = heroesRoot == null ? null : heroesRoot.optJSONObject(heroCode == null ? "" : heroCode);
            JSONObject snap = saved == null ? null : saved.optJSONObject("hero_snapshot");
            if (snap == null) return false;
            int savedTabs = savedHeroTabCount(snap);
            if (savedTabs < 4 && currentTabCount != savedTabs) return false;
            JSONObject awk = snap.optJSONObject("awaken_tab");
            if (savedTabs == 4 && !snap.has("awaken_level")) return false;
            if (awk != null && !awk.optBoolean("level_read", true)) return false;
        }
        if (heroCode == null || heroCode.isEmpty() || currentBm == null || currentBm.trim().isEmpty()) {
            return false;
        }
        if (currentEquipped == null || currentSlotSigs == null || currentBadgeLevels == null
                || currentEquipped.length < 4 || currentSlotSigs.length < 4 || currentBadgeLevels.length < 4) {
            return false;
        }
        JSONObject heroes = rootJson.optJSONObject("heroes");
        if (heroes == null) return false;
        JSONObject h = heroes.optJSONObject(heroCode);
        if (h == null || !h.optBoolean("inspection_complete", false)) {
            return false;
        }
        if (!currentBm.trim().equals(h.optString("bm", "").trim())) {
            return false;
        }
        if (currentHasExclWeapon != h.optBoolean("has_exclusive_weapon", false)) {
            return false;
        }
        if (currentHasExclWeapon) {
            if (currentExclWeaponSig == null) return false;
            float[] savedExclSig = jsonToSig(h.optJSONArray("exclusive_weapon_sig"), currentExclWeaponSig.length);
            if (savedExclSig == null || cosineSimilarity(savedExclSig, currentExclWeaponSig) < MIN_ICON_COSINE) {
                return false;
            }
        }
        JSONObject slotStates = h.optJSONObject("slot_states");
        JSONObject snapshot = h.optJSONObject("hero_snapshot");
        JSONObject snapshotSlots = snapshot == null ? null : snapshot.optJSONObject("equipment_slots");
        if (slotStates == null || snapshotSlots == null) return false;
        for (int i = 0; i < 4; i++) {
            String slotKey = SLOT_KEYS[i];
            JSONObject st = slotStates.optJSONObject(slotKey);
            if (st == null) return false;
            boolean wasEquipped = st.optBoolean("equipped", true);
            if (currentEquipped[i] != wasEquipped) {
                return false;
            }
            JSONObject snapshotSlot = snapshotSlots.optJSONObject(slotKey);
            if (snapshotSlot == null || snapshotSlot.optBoolean("equipped", !currentEquipped[i]) != currentEquipped[i]) return false;
            if (currentEquipped[i]) {
                if (!maySkipSlot(heroCode, slotKey, currentSlotSigs[i], currentBadgeLevels[i])) return false;
                String level = normalizeBadgeLevel(currentBadgeLevels[i]);
                if (!validSlotDetails(slotKey, level, snapshotSlot)) return false;
                JSONObject slots = rootJson.optJSONObject("slots");
                JSONObject entry = slots == null ? null : slots.optJSONObject(heroCode + ":" + slotKey);
                JSONObject details = entry == null ? null : entry.optJSONObject("details");
                // A newer per-slot inspection must not authorize an older hero snapshot.
                if (details == null || !snapshotSlot.optString("rarity").equals(details.optString("rarity"))
                        || snapshotSlot.optInt("stars", -1) != details.optInt("stars", -1)
                        || snapshotSlot.optInt("star_stage", -1) != details.optInt("star_stage", -1)) return false;
            } else {
                if (currentSlotSigs[i] == null) return false;
                float[] savedEmptySig = jsonToSig(st.optJSONArray("icon_sig"), currentSlotSigs[i].length);
                if (savedEmptySig == null || cosineSimilarity(savedEmptySig, currentSlotSigs[i]) < MIN_EMPTY_SLOT_COSINE) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Записывает верифицированный эталон героя ТОЛЬКО после полного успешного осмотра всех его вкладок и слотов.
     */
    synchronized void putVerifiedHero(
            String heroCode,
            String bm,
            String level,
            boolean[] slotEquipped,
            float[][] slotSigs,
            String[] slotBadgeLevels,
            boolean hasExclWeapon,
            float[] exclWeaponSig,
            JSONObject completedHeroObs) throws IOException {
        if (heroCode == null || heroCode.isEmpty() || bm == null || bm.trim().isEmpty()
                || slotEquipped == null || slotSigs == null || slotBadgeLevels == null) {
            throw new IOException("Неполные данные для сохранения верифицированного героя");
        }
        try {
            JSONObject nextRoot = new JSONObject(rootJson.toString());
            JSONObject heroes = nextRoot.optJSONObject("heroes");
            if (heroes == null) {
                heroes = new JSONObject();
                nextRoot.put("heroes", heroes);
            }
            JSONObject slotStates = new JSONObject();
            for (int i = 0; i < 4; i++) {
                JSONObject st = new JSONObject();
                st.put("equipped", slotEquipped[i]);
                st.put("badge_level", normalizeBadgeLevel(slotBadgeLevels[i]));
                if (slotSigs[i] != null) {
                    st.put("icon_sig", sigToJson(slotSigs[i]));
                }
                slotStates.put(SLOT_KEYS[i], st);
            }
            JSONObject rec = new JSONObject();
            rec.put("hero_code", heroCode);
            rec.put("bm", bm.trim());
            rec.put("level", level == null ? "" : level.trim());
            rec.put("inspection_complete", true);
            rec.put("has_exclusive_weapon", hasExclWeapon);
            if (hasExclWeapon && exclWeaponSig != null) {
                rec.put("exclusive_weapon_sig", sigToJson(exclWeaponSig));
            }
            rec.put("slot_states", slotStates);
            rec.put("updated_ms", System.currentTimeMillis());
            if (completedHeroObs != null) {
                rec.put("hero_snapshot", new JSONObject(completedHeroObs.toString()));
            }
            heroes.put(heroCode, rec);
            saveAtomically(nextRoot);
            rootJson = nextRoot;
        } catch (JSONException e) {
            throw new IOException("Ошибка сериализации верифицированного героя", e);
        }
    }

    synchronized JSONObject getVerifiedHeroSnapshot(String heroCode) {
        if (heroCode == null || heroCode.isEmpty()) return null;
        JSONObject heroes = rootJson.optJSONObject("heroes");
        if (heroes == null) return null;
        JSONObject h = heroes.optJSONObject(heroCode);
        if (h == null) return null;
        JSONObject snap = h.optJSONObject("hero_snapshot");
        if (snap == null) return null;
        try {
            return new JSONObject(snap.toString());
        } catch (JSONException e) {
            return null;
        }
    }

    private void saveAtomically(JSONObject nextRoot) throws IOException {
        File tmp = new File(file.getParentFile(), ".eqcache-" + UUID.randomUUID() + ".tmp");
        byte[] raw = nextRoot.toString().getBytes(StandardCharsets.UTF_8);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(raw);
                fos.flush();
                fos.getFD().sync();
            }
            if (!tmp.renameTo(file)) throw new IOException("Не удалось атомарно обновить кэш экипировки");
        } finally {
            if (tmp.exists()) tmp.delete();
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
                    int sc = obj.optInt("schema", -1);
                    if (sc == CACHE_SCHEMA) return obj;
                    if (sc == 2) {
                        // При переходе со схемы 2 (v1.0.30, где прокрутка диаграммы пропускала средние секции)
                        // сохраняем верифицированные слоты доспехов, но сбрасываем снимки быстрого пропуска героев
                        JSONObject migrated = new JSONObject();
                        migrated.put("schema", CACHE_SCHEMA);
                        JSONObject oldSlots = obj.optJSONObject("slots");
                        migrated.put("slots", oldSlots != null ? oldSlots : new JSONObject());
                        return migrated;
                    }
                } finally {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
        JSONObject fresh = new JSONObject();
        try {
            fresh.put("schema", CACHE_SCHEMA);
            fresh.put("slots", new JSONObject());
        } catch (JSONException ignored) {
        }
        return fresh;
    }
}
