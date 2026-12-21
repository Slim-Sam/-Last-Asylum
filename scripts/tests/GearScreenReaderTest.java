package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Запрос 19.12 — GearScreenReader на НАСТОЯЩИХ кадрах записи 07.12 (720×1280):
 * диалог «Экипировать снаряжение» (кнопки «Удалить/Заменить», подтверждённая вещь
 * verifyOpenDialog) и список замены (текущий блок + четыре строки с редкостью/уровнем/БМ).
 * Прогон: scripts/test_gear_screen_reader.py (заглушки + json.jar, без устройства).
 */
public class GearScreenReaderTest {

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static Bitmap load(File f) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            int w = in.readInt(), h = in.readInt();
            int[] p = new int[w * h];
            for (int i = 0; i < p.length; i++) {
                p[i] = 0xff000000 | in.readUnsignedByte() << 16
                    | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            }
            return new Bitmap(w, h, p);
        }
    }

    private static void near(float got, float want, float tol, String what) {
        check(Math.abs(got - want) <= tol,
            what + ": ожидалось ≈" + want + ", получено " + got);
    }

    public static void main(String[] args) throws Exception {
        org.json.JSONObject manifest = new org.json.JSONObject(new String(
            Files.readAllBytes(new File(args[0]).toPath()), StandardCharsets.UTF_8));
        File raw = new File(args[1]);

        // ============================================================ диалог
        Bitmap dialog = load(new File(raw, "gear_dialog.raw"));
        GearScreenReader.Obs d = GearScreenReader.read(dialog, null, null, null, "tl", false, false);
        check("GEAR_DIALOG".equals(d.scene), "сцена диалога, got " + d.scene);
        check(d.dialogOpen, "диалог открыт");
        check(d.deleteBtn != null && d.replaceBtn != null, "кнопки «Удалить» и «Заменить» найдены");
        // измерено по кадру: Удалить (584,219)/720,1280 → (0.811,0.171); Заменить (583,289) → (0.810,0.226)
        near(d.deleteBtn[0], 0.811f, 0.04f, "центр «Удалить» x");
        near(d.deleteBtn[1], 0.172f, 0.04f, "центр «Удалить» y");
        near(d.replaceBtn[0], 0.810f, 0.04f, "центр «Заменить» x");
        near(d.replaceBtn[1], 0.226f, 0.04f, "центр «Заменить» y");
        // вещь в диалоге подтверждена: Меч (UR) 20/44, БМ 72,639 (глазами с кадра)
        check(d.dialogEntry != null, "verifyOpenDialog подтвердил вещь в диалоге");
        EquipmentTable.EquipEntry e = d.dialogEntry;
        check("tl".equals(e.slotKey), "открыт слот Меч (tl), got " + e.slotKey);
        check("UR".equals(e.rarity), "редкость UR, got " + e.rarity);
        check(e.level == 20, "уровень 20, got " + e.level);
        check(e.bm == 72639L, "БМ 72,639, got " + e.bm);
        check(e.itemNameRu != null && e.itemNameRu.contains("Меч"),
              "предмет — Меч, got " + e.itemNameRu);
        // чужой ключ слота не «подтверждается» одной иконкой
        check(EquipmentTable.verifyOpenDialog(dialog, "bl") == null,
              "слот «Наручи» не должен подтверждаться иконкой меча");

        // ============================================================ список замены
        Bitmap list = load(new File(raw, "gear_list.raw"));
        GearScreenReader.Obs l = GearScreenReader.read(list, null, null, null, "tl", false, false);
        check("GEAR_LIST".equals(l.scene), "сцена списка, got " + l.scene);
        check(l.listOpen, "список замены открыт");
        check(l.rows != null && l.rows.length == 4,
            "ровно четыре строки, got " + (l.rows == null ? "null" : l.rows.length));
        // текущий блок: Меч (UR) Lv.10, БМ 49,337 (глазами с кадра)
        check(l.listCurrentRead, "текущий блок прочитан: " + l.note);
        check(l.listCurrent != null && l.listCurrent.isItem(), "текущий блок — вещь");
        check("UR".equals(l.listCurrent.rarity) && l.listCurrent.level == 10,
            "текущий блок UR Lv.10, got " + l.listCurrent.rarity + " " + l.listCurrent.level);
        check(l.listCurrent.bm == 49337L, "текущий блок БМ 49,337, got " + l.listCurrent.bm);
        // строки: три полностью подтверждённые, четвёртая — БМ обрезан кадром (не подтверждена)
        long[] bm = {324827L, 135870L, 133993L};
        int[] lv = {60, 44, 44};
        for (int i = 0; i < 3; i++) {
            GearScreenReader.Obs.Row r = l.rows[i];
            check(r.itemOk, "строка " + (i + 1) + " подтверждена: " + r.note);
            check("UR".equals(r.item.rarity), "строка " + (i + 1) + " — UR, got " + r.item.rarity);
            check(r.item.level == lv[i],
                "строка " + (i + 1) + " — Lv." + lv[i] + ", got " + r.item.level);
            check(r.item.bm == bm[i],
                "строка " + (i + 1) + " — БМ " + bm[i] + ", got " + r.item.bm);
            check(r.btn != null && r.btn[0] > 0.6f && r.btn[0] < 0.95f
                  && r.btn[1] > 0.35f && r.btn[1] < 0.8f,
                "кнопка строки " + (i + 1) + " в измеренном месте, got "
                    + (r.btn == null ? "null" : r.btn[0] + "," + r.btn[1]));
        }
        check(l.rows[3] != null, "четвёртая строка на месте (БМ обрезан — не подтверждена)");
        check(!l.rows[3].itemOk || l.rows[3].item.bm > 0,
            "четвёртая строка: либо не подтверждена, либо с БМ");

        System.out.println("GearScreenReaderTest OK");
    }
}
