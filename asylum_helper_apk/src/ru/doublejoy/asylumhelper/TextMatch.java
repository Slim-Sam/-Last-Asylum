package ru.doublejoy.asylumhelper;

import java.util.Locale;

/**
 * Подпись из закрытого списка игры по неточному чтению модели (16.12, Зал реликвий, Лаборатория, Ворон).
 * Модель RuTextOcrCnn на длинных русских подписях путает буквы («пеатчколдуна» вместо «Печать колдуна»), но
 * список возможных подписей известен из таблиц игры — берётся ближайшая по расстоянию Левенштейна, только если она
 * заметно ближе второй. Цифры в подписи («Отряд 2») обязаны совпасть точно: одна буква-цифра решает, какой это отряд.
 */
final class TextMatch {
    private TextMatch() {}

    /** Порог: доля правок от длины подписи, и насколько вторая подпись должна быть дальше лучшей. */
    static final float MAX_RATIO = 0.45f, MAX_RATIO_DIGIT = 0.6f, MIN_GAP = 0.12f;
    /** Выбор среди немногих подписей, оставленных порядком (галерея реликвий, сетка лаборатории). */
    static final float MAX_RATIO_CONTEXT = 0.65f;

    /** Буквы и цифры в нижнем регистре, ё → е; пробелы, знаки и стрелки отбрасываются. */
    static String norm(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c == 'ё') c = 'е';
            if ((c >= 'а' && c <= 'я') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    static String digitsOf(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) if (c >= '0' && c <= '9') sb.append(c);
        return sb.toString();
    }

    static int lev(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int c = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    /** Номер подписи из dict или −1 (не уверенно). */
    static int best(String read, String[] dict) { return best(read, dict, MAX_RATIO); }
    static int best(String read, String[] dict, float maxRatio) {
        String r = norm(read);
        if (r.length() < 2) return -1;
        String rd = digitsOf(r);
        // без цифр в подписи цифры чтения — путаница букв: «3ащита» → «защита», «ладерств0» → «ладерство»
        String rl = r.replace('3', 'з').replace('0', 'о').replace('4', 'ч').replaceAll("[0-9]", "");
        float b1 = Float.MAX_VALUE, b2 = Float.MAX_VALUE; int bi = -1; boolean biDigit = false;
        for (int i = 0; i < dict.length; i++) {
            String d = norm(dict[i]), dd = digitsOf(d);
            if (!dd.isEmpty() && !dd.equals(rd)) continue; // «Отряд 2» ≠ «Отряд 4»: цифра подписи должна совпасть точно
            float v = lev(dd.isEmpty() ? rl : r, d) / (float) Math.max(d.length(), 1);
            if (v < b1) { b2 = b1; b1 = v; bi = i; biDigit = !dd.isEmpty(); } else if (v < b2) b2 = v;
        }
        // совпавшая цифра («Отряд 2» ← «борид2») — сильная улика: букв можно прочитать хуже
        if (bi < 0 || b1 > (biDigit ? Math.max(maxRatio, MAX_RATIO_DIGIT) : maxRatio)) return -1;
        if (b2 - b1 < MIN_GAP) return -1;
        return bi;
    }

    /**
     * Чтение не противоречит подписи: цифры совпали или в чтении их нет вовсе (тонкую «1» в «Отряд 1» модель теряет —
     * «боряд», телефон 16.12; другая цифра — противоречие), отношение Левенштейна ≤ 0,8 (для выбора по месту в сетке).
     */
    static boolean plausible(String read, String name) {
        String r = norm(read), d = norm(name), rd = digitsOf(r);
        if (r.length() < 3 || !rd.isEmpty() && !rd.equals(digitsOf(d))) return false;
        return lev(r, d) / (float) Math.max(d.length(), 1) <= 0.8f;
    }

    /**
     * Сверка с частью словаря (номера cand): кандидатов ≤ 4 — порог {@link #MAX_RATIO_CONTEXT}, как у чтения по
     * соседям; больше — обычный {@link #best}. Номер в dict или −1.
     */
    static int bestOf(String read, String[] dict, java.util.List<Integer> cand) {
        if (cand.isEmpty()) return -1;
        String[] sub = new String[cand.size()];
        for (int i = 0; i < sub.length; i++) sub[i] = dict[cand.get(i)];
        int j = sub.length <= 4 ? best(read, sub, MAX_RATIO_CONTEXT) : best(read, sub);
        return j < 0 ? -1 : cand.get(j);
    }
}
