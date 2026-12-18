package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

/** Детектор модальной плашки игры («Уведомление», «Отключено при входе [1019]», ошибки, обновления):
 *  большое светлое нейтральное тело с оранжевой кнопкой внутри, остальной экран затемнён.
 *  Замер по снимку 720×1280 (04.12): тело (192,202,211) x 32..688 ≈ 91%W, y 424..790 ≈ 27%H;
 *  кнопка «Подтвердить» (219,169,77) x 226..492 ≈ 37%W, центр 0.50W; фон затемнён (73,77,91).
 *  Проверка порогов: 1 позитив ловится, 22 негатива (карточки героев 720×1560 и другие экраны) — 0 ложных;
 *  светлый тост самого Помощника не триггерит (в нём нет оранжевой кнопки внутри полосы).
 *  Запрос 49: ЛЮБАЯ такая плашка = немедленный стоп активности Помощника (запись, обход).
 *  Детектор только СИГНАЛИЗИРУЕТ — ничего не нажимает: «Подтвердить» игрок закрывает сам. */
final class ErrorPlate {
    private ErrorPlate() {}

    /** Светлое нейтральное тело плашки: все каналы высоки, разброс мал (тело 192/202/211). */
    private static boolean light(int r, int g, int b) {
        int mn = Math.min(r, Math.min(g, b)), mx = Math.max(r, Math.max(g, b));
        return r >= 165 && g >= 170 && b >= 175 && mx - mn <= 40;
    }

    /** Оранжевая кнопка в теле плашки (замер 219/169/77; золотые кнопки игры на тёмном фоне отсечёт полоса тела). */
    private static boolean orange(int r, int g, int b) {
        return r >= 190 && g >= 120 && g <= 205 && b <= 115 && r - b >= 80;
    }

    static boolean detect(Bitmap b) {
        if (b == null) return false;
        int W = b.getWidth(), H = b.getHeight();
        if (W < 200 || H < 200) return false;
        int step = Math.max(1, H / 160);
        int half = Math.max(1, W / 2);          // число сэмплов в полстроки
        int[] buf = new int[W];
        // 1. Самый длинный прогон строк, где светлая полоса тянется ≥62% ширины (допуск разрыва 2 шага).
        int runY0 = -1, runY1 = -1, lastQ = -10, bestLen = 0, bestY0 = 0, bestY1 = 0;
        for (int y = 0; y < H; y += step) {
            b.getPixels(buf, 0, W, 0, y, W, 1);
            int cnt = 0, x0 = -1, x1 = -1;
            for (int x = 0; x < W; x += 2) {
                int c = buf[x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, bl = c & 255;
                if (light(r, g, bl)) {
                    cnt++;
                    if (x0 < 0) x0 = x;
                    x1 = x;
                }
            }
            boolean q = cnt >= half / 2 && x0 >= 0 && x1 - x0 >= Math.round(0.62f * W);
            if (q) {
                if (runY0 < 0 || y - lastQ > 2 * step) {
                    if (runY0 >= 0 && runY1 - runY0 > bestLen) { bestLen = runY1 - runY0; bestY0 = runY0; bestY1 = runY1; }
                    runY0 = y;
                }
                runY1 = y;
                lastQ = y;
            }
        }
        if (runY0 < 0) return false;
        if (runY1 - runY0 > bestLen) { bestLen = runY1 - runY0; bestY0 = runY0; bestY1 = runY1; }
        if (bestLen < Math.round(0.10f * H)) return false;   // тело плашки ≥10%H (замер: 27%)
        // 2. Оранжевая кнопка внутри тела: ряды с оранжевым ≥8% сэмплов, ширина 12–70%W, центр в средней трети.
        int oRows = 0, ox0 = -1, ox1 = -1, oy0 = -1, oy1 = -1;
        int oNeed = Math.max(2, Math.round(0.02f * H / step));
        for (int y = bestY0; y <= Math.min(bestY1 + step, H - 1); y += step) {
            b.getPixels(buf, 0, W, 0, y, W, 1);
            int cnt = 0, a = -1, z = -1;
            for (int x = 0; x < W; x += 2) {
                int c = buf[x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, bl = c & 255;
                if (orange(r, g, bl)) {
                    cnt++;
                    if (a < 0) a = x;
                    z = x;
                }
            }
            if (cnt >= Math.max(1, Math.round(0.08f * half))) {
                oRows++;
                if (ox0 < 0) ox0 = a;
                ox1 = z;
                if (oy0 < 0) oy0 = y;
                oy1 = y;
            }
        }
        if (oRows < oNeed) return false;
        int bw = ox1 - ox0, cx = ox0 + ox1, bh = oy1 - oy0;
        return bw >= Math.round(0.12f * W) && bw <= Math.round(0.70f * W)
                && bh >= Math.round(0.02f * H)
                && cx >= Math.round(0.50f * W) && cx <= Math.round(1.50f * W);
    }
}
