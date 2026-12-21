package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.List;

/**
 * Чтение кадров для переодевания (запрос 19.12): список героев, карточка с четырьмя слотами,
 * диалог экипировки с кнопками «Удалить/Заменить» и список замены со строками «Заменить».
 *
 * Отдельный читатель, ничего не нажимающий. Геометрия кнопок и строк берётся из цветовых меток
 * самих кнопок (красная «Удалить», синие «Заменить»), а не из догадок о макете: раскладка
 * подтверждена кадрами записей 07.12 (720×1280, «Заменить» → список → одна строка → карточка).
 * Сомнительное чтение — null/UNKNOWN, а не «похоже»: исполнитель обязан остановиться.
 */
final class GearScreenReader {
    private GearScreenReader() {}

    /** Наблюдение одного кадра. Все координаты кнопок — нормированные центры. */
    static final class Obs {
        String scene = "UNKNOWN";
        // список героев
        List<HeroIdCnn.GridDetection> grid;
        boolean allTabActive;
        SceneUiCnn.UiBox navHero;          // кнопка «Герой» на городском HUD
        SceneUiCnn.UiBox listAllTab;       // вкладка «Все»
        SceneUiCnn.UiBox dialogCloseX;     // крестик закрытия диалога
        // карточка героя
        String heroName = "";
        int heroClassIdx;
        float heroNameConf;
        boolean portraitOk;
        int portraitClassIdx;
        float portraitConf;
        boolean statsTab;
        boolean cardTabsSeen;
        float[][] slotBoxes;    // 4 нормированных бокса слотов (порядок SLOT_KEYS)
        HeroGearRotationPlan.Item[] slots; // 4 состояния слотов
        // диалог экипировки
        boolean dialogOpen;
        EquipmentTable.EquipEntry dialogEntry; // verifyOpenDialog (null — не подтверждён)
        float[] deleteBtn;      // центр «Удалить»
        float[] replaceBtn;     // центр «Заменить»
        // список замены
        boolean listOpen;
        HeroGearRotationPlan.Item listCurrent;   // вещь текущего блока (или EMPTY)
        boolean listCurrentRead;
        float[] listDeleteBtn;  // «Удалить» у текущего блока
        Row[] rows;
        // безопасность
        boolean errorPlate;
        String note = "";       // почему наблюдение неполное

        static final class Row {
            float[] btn;        // центр «Заменить» строки
            HeroGearRotationPlan.Item item; // прочитанные признаки строки
            boolean itemOk;     // редкость+уровень+БМ прочитаны
            String note = "";   // почему строка не подтверждена
        }
    }

    // ------------------------------------------------------------------ цветовые метки кнопок

    /** Красная кнопка «Удалить» / синяя «Заменить»: пиксельные кластеры, а не фиксированный прямоугольник. */
    private static final class Box {
        final float x0, y0, x1, y1;
        final int px;
        Box(float x0, float y0, float x1, float y1, int px) {
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1; this.px = px;
        }
        float cx() { return 0.5f * (x0 + x1); }
        float cy() { return 0.5f * (y0 + y1); }
    }

    private interface PixelMatch {
        boolean ok(int r, int g, int b);
    }

    private static final PixelMatch RED = new PixelMatch() {
        @Override public boolean ok(int r, int g, int b) {
            return r > 165 && r - b > 65 && r - g > 55 && g < 140;
        }
    };
    private static final PixelMatch BLUE = new PixelMatch() {
        @Override public boolean ok(int r, int g, int b) {
            return b > 145 && b - r > 55 && b - g > 35 && r < 130;
        }
    };

    /** Кластеры цвета внутри нормированной области; minPx отсекает надписи и иконки. */
    private static List<Box> colorBoxes(Bitmap bm, PixelMatch match,
                                        float rx0, float ry0, float rx1, float ry1, int minPx) {
        int W = bm.getWidth(), H = bm.getHeight();
        int x0 = Math.max(0, Math.round(rx0 * W)), x1 = Math.min(W, Math.round(rx1 * W));
        int y0 = Math.max(0, Math.round(ry0 * H)), y1 = Math.min(H, Math.round(ry1 * H));
        int w = x1 - x0, h = y1 - y0;
        if (w <= 4 || h <= 4) return new ArrayList<Box>();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, x0, y0, w, h);
        boolean[] mask = new boolean[w * h];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            mask[i] = match.ok((c >> 16) & 255, (c >> 8) & 255, c & 255);
        }
        boolean[] seen = new boolean[w * h];
        List<Box> out = new ArrayList<Box>();
        int[] stack = new int[w * h];
        for (int start = 0; start < mask.length; start++) {
            if (!mask[start] || seen[start]) continue;
            int sp = 0;
            stack[sp++] = start;
            seen[start] = true;
            int minX = w, maxX = 0, minY = h, maxY = 0, count = 0;
            while (sp > 0) {
                int idx = stack[--sp];
                int x = idx % w, y = idx / w;
                count++;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
                if (x > 0 && mask[idx - 1] && !seen[idx - 1]) { seen[idx - 1] = true; stack[sp++] = idx - 1; }
                if (x + 1 < w && mask[idx + 1] && !seen[idx + 1]) { seen[idx + 1] = true; stack[sp++] = idx + 1; }
                if (y > 0 && mask[idx - w] && !seen[idx - w]) { seen[idx - w] = true; stack[sp++] = idx - w; }
                if (y + 1 < h && mask[idx + w] && !seen[idx + w]) { seen[idx + w] = true; stack[sp++] = idx + w; }
            }
            if (count >= minPx && maxX - minX >= 20 && maxY - minY >= 10) {
                out.add(new Box((x0 + minX) / (float) W, (y0 + minY) / (float) H,
                    (x0 + maxX + 1) / (float) W, (y0 + maxY + 1) / (float) H, count));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ основное чтение

    /**
     * Прочитать кадр. slotHint — ключ слота, для которого открыт диалог/список (null — не нужен);
     * needGrid — читать сетку портретов списка героев; needCard — читать карточку (имя, портрет, слоты).
     */
    static Obs read(Bitmap bm, SceneUiCnn sceneCnn, HeroIdCnn heroCnn, RuTextOcrCnn ocr,
                    String slotHint, boolean needGrid, boolean needCard) {
        Obs o = new Obs();
        if (bm == null || bm.getWidth() < 540) {
            o.note = "кадр непригоден";
            return o;
        }
        SceneUiCnn.SceneResult sr = null;
        try {
            sr = sceneCnn != null ? sceneCnn.analyze(bm) : null;
        } catch (Throwable ignored) {}
        o.scene = sr != null ? sr.scene : SceneUiCnn.confirmedMainHudScene(bm);
        o.errorPlate = sr != null && sr.hasBlockingErrorModal();
        if (sr != null) {
            o.navHero = sr.box("nav_hero_button", 0.30f);
            o.listAllTab = sr.box("list_all_tab", 0.25f);
            o.dialogCloseX = sr.box("dialog_close_x", 0.30f);
        }

        // 1) Список замены: синие «Заменить» строк ниже текущего блока — самая сильная метка.
        // Регион и фильтр размера отсекают «Получить снаряжение» (ниже y=0.76) и синие иконки
        // предметов на карточке позади диалога (ширина кластера строки 120–260 px, пропорция ≈2.8).
        List<Box> rowBtns = new ArrayList<Box>();
        for (Box c : colorBoxes(bm, BLUE, 0.62f, 0.335f, 0.97f, 0.76f, 700)) {
            int wpx = Math.round((c.x1 - c.x0) * bm.getWidth());
            int hpx = Math.round((c.y1 - c.y0) * bm.getHeight());
            if (wpx >= 120 && wpx <= 260 && hpx >= 35 && hpx <= 100) rowBtns.add(c);
        }
        if (!rowBtns.isEmpty()) {
            o.scene = "GEAR_LIST";
            o.listOpen = true;
            readList(bm, o, rowBtns, slotHint);
            return o;
        }

        // 2) Диалог экипировки: красная «Удалить» и под ней синяя «Заменить» в правом верхнем углу.
        List<Box> reds = colorBoxes(bm, RED, 0.58f, 0.10f, 0.98f, 0.34f, 500);
        List<Box> blues = colorBoxes(bm, BLUE, 0.58f, 0.12f, 0.98f, 0.34f, 500);
        Box del = null, rep = null;
        for (Box r : reds) {
            for (Box b : blues) {
                if (b.y0 >= r.y0 - 0.01f && b.y0 <= r.y1 + 0.06f && Math.abs(b.cx() - r.cx()) < 0.10f) {
                    if (del == null || r.px > del.px) { del = r; rep = b; }
                }
            }
        }
        if (del != null && rep != null) {
            o.scene = "GEAR_DIALOG";
            o.dialogOpen = true;
            o.deleteBtn = new float[]{del.cx(), del.cy()};
            o.replaceBtn = new float[]{rep.cx(), rep.cy()};
            if (slotHint != null) {
                try {
                    o.dialogEntry = EquipmentTable.verifyOpenDialog(bm, slotHint);
                } catch (Throwable ignored) {}
            }
            return o;
        }

        // 3) Обычные сцены нейрообхода (город, список, карточка).
        if ("HERO_LIST".equals(o.scene)) {
            boolean active = sr != null && sr.flag("list_all_tab_active") >= 0.52f;
            if (!active) active = isAllTabBright(bm, o.listAllTab);
            o.allTabActive = active;
            if (needGrid && heroCnn != null) {
                try {
                    o.grid = heroCnn.scanHeroListGrid(bm, 0.78f);
                } catch (Throwable e) {
                    o.grid = new ArrayList<HeroIdCnn.GridDetection>();
                    o.note = "сетка портретов не прочитана: " + e;
                }
            }
        } else if (o.scene != null && o.scene.startsWith("HERO_CARD")) {
            o.statsTab = "HERO_CARD_STATS".equals(o.scene);
            if (needCard) readCard(bm, o, ocr, heroCnn, sr);
        }
        return o;
    }

    /** Карточка: имя, портрет, четыре слота. Сомнительный слот — UNKNOWN, не пустой. */
    private static void readCard(Bitmap bm, Obs o, RuTextOcrCnn ocr, HeroIdCnn heroCnn,
                                 SceneUiCnn.SceneResult sr) {
        try {
            if (ocr != null) {
                RuTextOcrCnn.HeroNameRead nr = ocr.readHeroName(bm);
                if (nr != null) {
                    o.heroName = nr.matchedHeroRu != null ? nr.matchedHeroRu : "";
                    o.heroClassIdx = nr.heroClassIdx;
                    o.heroNameConf = nr.confidence;
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (heroCnn != null) {
                HeroIdCnn.HeroMatch m = heroCnn.identifyPersonalCard(bm);
                if (m != null) {
                    o.portraitClassIdx = m.classIdx;
                    o.portraitOk = m.classIdx > 0 && m.confidence >= 0.70f;
                    o.portraitConf = m.confidence;
                    if (m.classIdx > 0 && o.heroClassIdx <= 0) o.heroClassIdx = m.classIdx;
                }
            }
        } catch (Throwable ignored) {}
        boolean banner = sr != null && sr.flag("overlay_top_banner") >= 0.45f;
        try {
            o.slotBoxes = EquipmentTable.refineFourSlotSquares(bm);
            o.slots = new HeroGearRotationPlan.Item[4];
            for (int i = 0; i < 4; i++) {
                String key = HeroGearRotationPlan.SLOT_KEYS[i];
                EquipmentTable.IconRead ir = EquipmentTable.analyzeSlotIcon(bm, i, o.slotBoxes[i], banner);
                if (ir.definitelyEmpty) {
                    o.slots[i] = HeroGearRotationPlan.Item.emptySlot(key);
                } else if (ir.equipped && ir.confident && ir.primary != null && ir.primary.bm > 0) {
                    EquipmentTable.EquipEntry e = ir.primary;
                    o.slots[i] = HeroGearRotationPlan.fromScreen(key, e.rarity, e.level,
                        e.stars, e.stage, e.bm, e.itemNameRu);
                } else {
                    o.slots[i] = HeroGearRotationPlan.Item.unknownSlot(key);
                }
            }
        } catch (Throwable e) {
            o.slots = null;
            o.note = "слоты не прочитаны: " + e;
        }
    }

    /** Список замены: текущий блок + строки с кнопками. Строка без редкости/уровня/БМ — itemOk=false. */
    private static void readList(Bitmap bm, Obs o, List<Box> rowBtns, String slotHint) {
        int slotIdx = slotHint != null ? HeroGearRotationPlan.slotIndex(slotHint) : -1;
        // Текущий блок списка (кадры 07.12): иконка и БМ по центру вверху, без кнопок;
        // координаты измерены по кадру key_v3_list (720×1280): иконка 258–395 px, БМ 420–455 px.
        List<Box> reds = colorBoxes(bm, RED, 0.58f, 0.15f, 0.98f, 0.30f, 500);
        Box del = null;
        for (Box r : reds) if (del == null || r.px > del.px) del = r;
        {
            if (del != null) o.listDeleteBtn = new float[]{del.cx(), del.cy()};
            // Измерено по кадру key_v3_list: иконка 295–435 × 258–395, бейдж «Lv.10» 334–390 ×
            // 270–293, БМ 285–430 × 420–455 px. Один бокс под rarity+бейдж: readBadgeLevelClean
            // ждёт бейдж в верхних 6,5–19,5 % бокса — бокс начинается у верха иконки (258) и
            // заканчивается ниже бейджа (443), полосы редкости (30–68 %) попадают в иконку.
            float[] icon = {0.403f, 0.200f, 0.611f, 0.346f};
            float[] bmBox = {0.375f, 0.322f, 0.625f, 0.364f};
            try {
                float[] rejLv = new float[1], rejBm = new float[1];
                String rarity = EquipmentTable.classifyIconRarity(bm, icon, false);
                String lvStr = EquipmentTable.readBadgeLevelClean(bm, icon, false, rejLv);
                String bmStr = DigitOcr.read(bm, bmBox[0], bmBox[1], bmBox[2], bmBox[3], 0, rejBm);
                long bmVal = parseLong(bmStr);
                int lv = parseInt(lvStr);
                if ("EMPTY".equals(rarity) && lv < 0) {
                    o.listCurrent = HeroGearRotationPlan.Item.emptySlot(slotHint != null ? slotHint : "");
                    o.listCurrentRead = true;
                } else if (!"EMPTY".equals(rarity) && !"UNKNOWN".equals(rarity)
                        && lv > 0 && bmVal > 0 && rejLv[0] <= 25f && rejBm[0] <= 45f) {
                    o.listCurrent = HeroGearRotationPlan.fromScreen(slotHint != null ? slotHint : "",
                        rarity, lv, -1, -1, bmVal, "");
                    o.listCurrentRead = true;
                } else {
                    o.note = "текущий предмет списка не прочитан (редкость " + rarity
                        + ", уровень «" + lvStr + "» rej=" + rejLv[0]
                        + ", БМ " + bmVal + " rej=" + rejBm[0] + ")";
                }
            } catch (Throwable e) {
                o.note = "текущий блок: " + e;
            }
        }

        // Строки: порядок сверху вниз, бокс иконки/БМ — относительно найденной кнопки.
        java.util.Collections.sort(rowBtns, new java.util.Comparator<Box>() {
            @Override public int compare(Box a, Box b) {
                return Float.compare(a.y0, b.y0);
            }
        });
        if (rowBtns.size() > 4) {
            o.note = "найдено кнопок строк: " + rowBtns.size() + " (в окне их 4) — лишние отброшены";
            rowBtns = rowBtns.subList(0, 4);
        } else if (rowBtns.size() < 4) {
            o.note = "найдено кнопок строк: " + rowBtns.size() + " (ожидалось 4)";
        }
        o.rows = new Obs.Row[rowBtns.size()];
        int W = bm.getWidth(), H = bm.getHeight();
        for (int i = 0; i < rowBtns.size(); i++) {
            Box btn = rowBtns.get(i);
            Obs.Row row = new Obs.Row();
            row.btn = new float[]{btn.cx(), btn.cy()};
            row.itemOk = false;
            row.item = HeroGearRotationPlan.Item.unknownSlot(slotHint != null ? slotHint : "");
            if (slotIdx >= 0) {
                // Измерено по кадру: иконка строки x75–175, бейдж «Lv.N» — x106–144, y = верх
                // кнопки +6…+15 px, БМ — под названием. Один бокс под rarity+бейдж (верх бокса =
                // верх кнопки, высота 80 px — бейдж в верхних 6,5–19,5 %, полосы редкости в
                // иконке), БМ — отдельно золотом (mode 0). Звёзды не читаются (stars=-1):
                // featuresMatch их не сравнивает, опознание — редкость + уровень + БМ.
                // Высота бокса 100 px: регион бейджа (6,5–19,5 %) должен покрыть и «Lv.N»,
                // и точку — без точки readBadgeLevelClean берёт «v» как третью цифру и отказывает.
                // БМ — тёмно-синие цифры (mode 3), эмблема слева от текста (x ≤ 227 px) вне бокса.
                float[] icon = {0.104f, Math.max(0f, btn.y0), 0.243f, Math.min(1f, btn.y0 + 0.0781f)};
                float[] bmBox = {0.318f, Math.max(0f, btn.y0 + 0.047f), 0.465f, Math.min(1f, btn.y0 + 0.067f)};
                try {
                    float[] rejLv = new float[1], rejBm = new float[1];
                    String rarity = EquipmentTable.classifyIconRarity(bm, icon, false);
                    String lvStr = EquipmentTable.readBadgeLevelClean(bm, icon, false, rejLv);
                    String bmStr = DigitOcr.read(bm, bmBox[0], bmBox[1], bmBox[2], bmBox[3], 3, rejBm);
                    long bmVal = parseLong(bmStr);
                    int lv = parseInt(lvStr);
                    if (!"UNKNOWN".equals(rarity) && !"EMPTY".equals(rarity) && lv > 0
                            && bmVal > 0 && rejLv[0] <= 25f && rejBm[0] <= 45f) {
                        row.item = HeroGearRotationPlan.fromScreen(slotHint, rarity, lv,
                            -1, -1, bmVal, "");
                        row.itemOk = true;
                    } else {
                        row.note = "редкость/уровень/БМ строки не подтверждены (редкость " + rarity
                            + ", уровень «" + lvStr + "» rej=" + rejLv[0]
                            + ", БМ " + bmVal + " rej=" + rejBm[0] + ")";
                    }
                } catch (Throwable e) {
                    row.note = "строка " + (i + 1) + ": " + e;
                }
            } else {
                row.note = "неизвестен слот списка";
            }
            o.rows[i] = row;
        }
    }

    /** Вкладка «Все» списка героев: светлый фон (правило обхода героев). */
    private static boolean isAllTabBright(Bitmap bm, SceneUiCnn.UiBox tabBox) {
        float x0 = tabBox != null ? tabBox.x0 : 0.04f;
        float y0 = tabBox != null ? tabBox.y0 : 0.07f;
        float x1 = tabBox != null ? tabBox.x1 : 0.24f;
        float y1 = tabBox != null ? tabBox.y1 : 0.12f;
        int ax0 = Math.max(0, Math.round(x0 * bm.getWidth()));
        int ay0 = Math.max(0, Math.round(y0 * bm.getHeight()));
        int sw = Math.max(1, Math.min(bm.getWidth(), Math.round(x1 * bm.getWidth())) - ax0);
        int sh = Math.max(1, Math.min(bm.getHeight(), Math.round(y1 * bm.getHeight())) - ay0);
        int[] buf = new int[sw * sh];
        bm.getPixels(buf, 0, sw, ax0, ay0, sw, sh);
        int bright = 0;
        for (int i = 0; i < buf.length; i++) {
            int c = buf[i];
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            if (r >= 175 && g >= 165 && b >= 145) bright++;
        }
        return bright * 100 >= buf.length * 28;
    }

    private static long parseLong(String digits) {
        if (digits == null || digits.isEmpty()) return 0;
        StringBuilder sb = new StringBuilder();
        for (char c : digits.toCharArray()) if (c >= '0' && c <= '9') sb.append(c);
        if (sb.length() == 0) return 0;
        try {
            return Long.parseLong(sb.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int parseInt(String s) {
        long v = parseLong(s);
        return v > 0 && v < Integer.MAX_VALUE ? (int) v : -1;
    }
}
