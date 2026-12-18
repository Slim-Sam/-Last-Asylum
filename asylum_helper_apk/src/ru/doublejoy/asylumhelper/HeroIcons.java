package ru.doublejoy.asylumhelper;

/**
 * Портреты героев для страницы Помощника (assets/hero_icons/NN[_jx|_sj].webp).
 * NN — номер портрета игры pic_card4_NN (не номер класса HeroIdCnn!).
 * _jx — облик после 40-го уровня пробуждения, _sj — облик после возвышения до UR.
 * Строгий белый список: страница не может запросить произвольный файл из assets.
 */
final class HeroIcons {
    private HeroIcons() {}

    /** Лимит на один файл: портреты 76×76 занимают 2–5 КБ. */
    static final int MAX_BYTES = 16 * 1024;

    private static final String[] JX = {"09", "10", "19", "20", "21", "22"};
    private static final String[] SJ = {"04", "14"};

    /** Путь в assets или null, если ключ не из белого списка. */
    static String assetPath(String key) {
        if (key == null || key.length() < 2 || key.length() > 5) return null;
        String no = key.substring(0, 2);
        if (no.charAt(0) < '0' || no.charAt(0) > '3' || no.charAt(1) < '0' || no.charAt(1) > '9') return null;
        int n = (no.charAt(0) - '0') * 10 + (no.charAt(1) - '0');
        if (n < 1 || n > 31) return null;
        String suffix = key.substring(2);
        if (suffix.isEmpty()) return "hero_icons/" + no + ".webp";
        if ("_jx".equals(suffix) && contains(JX, no)) return "hero_icons/" + key + ".webp";
        if ("_sj".equals(suffix) && contains(SJ, no)) return "hero_icons/" + key + ".webp";
        return null;
    }

    /** Файл похож на WebP и не превышает лимит. */
    static boolean isSafeWebp(byte[] b) {
        return b != null && b.length >= 12 && b.length <= MAX_BYTES
            && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
            && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
    }

    private static boolean contains(String[] arr, String v) {
        for (String s : arr) if (s.equals(v)) return true;
        return false;
    }
}
