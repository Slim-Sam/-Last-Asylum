package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import java.util.Map;

/**
 * Обязательный экзамен для загруженных из GitHub весов (14.12) — до того, как Помощник начнёт ими пользоваться.
 *
 * Эталонные кадры лежат в APK (assets/model_checks: настоящие кадры игры 20:9 и 16:9 — город, карта мира, список
 * героев, карточки и навыки). Ответы зашиты здесь, в коде APK, а не приходят из сети: файл с GitHub не может
 * ослабить проверку. Встроенные сети проходят экзамен (тест test_model_updates.py), новая сеть должна ответить
 * на всё так же — иначе она отклоняется и остаётся прежняя. Класс без Android-зависимостей кроме Bitmap.
 */
final class ModelChecks {
    static final String SCENE = SceneUiCnn.ASSET_NAME, HERO = HeroIdCnn.ASSET_NAME, OCR = RuTextOcrCnn.ASSET_NAME;
    static final String[] MODELS = {SCENE, HERO, OCR};
    static final String ASSET_DIR = "model_checks";

    /** кадр, сцена, код героя по портрету карточки, имя героя по тексту (null — героя на кадре нет). */
    static final String[][] CASES = {
        {"city_209.jpg", "CITY", "UNKNOWN", null},
        {"world_209.jpg", "WORLD_MAP", "UNKNOWN", null},
        {"roster.jpg", "HERO_LIST", "UNKNOWN", null},
        {"city_169.jpg", "CITY", "UNKNOWN", null},
        {"world_169.jpg", "WORLD_MAP", "UNKNOWN", null},
        {"card_marlena.jpg", "HERO_CARD_STATS", "H01", "Марлена"},
        {"card_harper.jpg", "HERO_CARD_STATS", "H05", "Харпер"},
        {"card_cynthia.jpg", "HERO_CARD_STATS", "H06", "Синтия"},
        {"skill_kler.jpg", "HERO_CARD_SKILL", "H08", "Клэр"},
    };

    static boolean known(String model) {
        for (String m : MODELS) if (m.equals(model)) return true;
        return false;
    }

    /** Короткое имя для игрока. */
    static String title(String model) {
        if (SCENE.equals(model)) return "сеть экранов";
        if (HERO.equals(model)) return "сеть героев";
        if (OCR.equals(model)) return "сеть текста";
        return model;
    }

    /**
     * null — экзамен сдан; иначе причина отказа по-русски. frames: имя кадра → Bitmap (все из CASES).
     * Любое исключение (чужая архитектура, обрезанный файл, NaN) — отказ, а не падение.
     */
    static String check(String model, byte[] raw, Map<String, Bitmap> frames) {
        if (!known(model)) return "неизвестная сеть " + model;
        try {
            if (SCENE.equals(model)) {
                SceneUiCnn scene = SceneUiCnn.fromBytes(raw);
                for (String[] c : CASES) {
                    String got = scene.analyze(frame(frames, c[0])).scene;
                    if (!c[1].equals(got)) return "кадр " + c[0] + ": экран «" + got + "», нужно «" + c[1] + "»";
                }
            } else if (HERO.equals(model)) {
                HeroIdCnn hero = HeroIdCnn.fromBytes(raw);
                for (String[] c : CASES) {
                    HeroIdCnn.HeroMatch m = hero.identifyPersonalCard(frame(frames, c[0]));
                    String got = m == null ? "UNKNOWN" : m.code;
                    if (!c[2].equals(got)) return "кадр " + c[0] + ": герой " + got + ", нужно " + c[2];
                }
            } else {
                RuTextOcrCnn ocr = RuTextOcrCnn.fromBytes(raw);
                for (String[] c : CASES) {
                    RuTextOcrCnn.HeroNameRead r = ocr.readHeroName(frame(frames, c[0]));
                    String got = r == null ? null : r.matchedHeroRu;
                    if (c[3] == null ? got != null : !c[3].equals(got)) return "кадр " + c[0] + ": имя «" + got + "», нужно «" + c[3] + "»";
                }
            }
            return null;
        } catch (Throwable e) {
            return "сеть не разбирается или падает: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
        }
    }

    private static Bitmap frame(Map<String, Bitmap> frames, String name) {
        Bitmap b = frames.get(name);
        if (b == null) throw new IllegalStateException("нет эталонного кадра " + name);
        return b;
    }
}
