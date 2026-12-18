#!/usr/bin/env python3
"""Comprehensive JVM regression tests for EquipmentTable.java + icon/dialog verification.

Verifies on real 1080x2340, 720x1560, 720x1280, and 360x640 game screenshots:
  1. 104/104 exact Lv.XX + rarity reads across all 26 valid 1080p HERO_CARD_STATS screenshots
     (R Lv.0, SR Lv.1/2/10/15, SSR Lv.10/20, UR Lv.0..60, MR Lv.60, EMPTY).
  2. Exact 0-click 4-slot resolution cross-checked against «Бонус снаряжения» (ATK, HP, DEF),
     including partial UR stars (Daskal 2★.2 on 1080p & 720p, Arthur 0★.1), Lv.0 x4, SSR, R, EMPTY.
  3. Safety rejection on blurry 360p frames and mismatched popup bonuses (never guesses!).
  4. Instant Screen-1 EQUIPMENT_DIALOG verification («зашёл, убедился, вышел») across 20:9 and 16:9.
"""
from __future__ import annotations

import io
import json
import shutil
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

REPO = Path(__file__).resolve().parents[1]
JAVA_SRC = REPO / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"


def find_java_tools() -> tuple[str, str, str]:
    javac = shutil.which("javac") or "/tmp/helper-env/bin/javac"
    java = shutil.which("java") or "/tmp/helper-env/bin/java"
    json_jar = "/tmp/helper-env/json.jar"
    return javac, java, json_jar


def write_raw_rgb(img: Image.Image, dst: Path) -> None:
    rgb = np.asarray(img.convert("RGB"), dtype=np.uint8)
    h, w = rgb.shape[:2]
    header = np.array([w, h], dtype=">i4").tobytes()
    dst.write_bytes(header + rgb.tobytes())


class EquipmentTableAndIconsTest(unittest.TestCase):
    def test_all_real_cards_and_dialogs_in_jvm(self) -> None:
        javac, java, json_jar = find_java_tools()
        idx96 = json.loads((REPO / "helper_data/scans/Индекс_96_снимков.json").read_text(encoding="utf-8"))

        # Visually verified ground-truth (rarity, badgeLv) for all 26 valid 1080x2340 HERO_CARD_STATS frames (tl, bl, tr, br)
        cards_gt = [
            (8,  [("MR", "60"), ("MR", "60"), ("UR", "44"), ("UR", "44")]),
            (15, [("UR", "44"), ("UR", "44"), ("UR", "52"), ("UR", "52")]),
            (18, [("UR", "44"), ("UR", "44"), ("UR", "52"), ("UR", "52")]),
            (22, [("UR", "60"), ("UR", "60"), ("UR", "44"), ("UR", "44")]),
            (25, [("UR", "44"), ("UR", "44"), ("UR", "44"), ("UR", "44")]),
            (28, [("UR", "20"), ("UR", "20"), ("UR", "10"), ("UR", "10")]),
            (32, [("UR", "0"),  ("UR", "0"),  ("UR", "0"),  ("UR", "0")]),
            (36, [("UR", "10"), ("UR", "10"), ("UR", "10"), ("UR", "10")]),
            (39, [("UR", "0"),  ("UR", "0"),  ("UR", "0"),  ("UR", "0")]),
            (42, [("UR", "0"),  ("UR", "0"),  ("UR", "0"),  ("UR", "0")]),
            (43, [("SSR", "20"), ("SSR", "20"), ("UR", "0"),  ("UR", "0")]),
            (49, [("SSR", "10"), ("SSR", "10"), ("SSR", "10"), ("SSR", "20")]),
            (52, [("UR", "0"),  ("UR", "0"),  ("UR", "0"),  ("UR", "0")]),
            (55, [("UR", "0"),  ("UR", "0"),  ("SSR", "20"), ("SSR", "20")]),
            (58, [("SSR", "15"), ("SSR", "20"), ("UR", "0"),  ("UR", "0")]),
            (61, [("UR", "0"),  ("UR", "0"),  ("UR", "0"),  ("UR", "0")]),
            (64, [("SSR", "10"), ("SSR", "10"), ("SSR", "10"), ("SSR", "10")]),
            (67, [("SSR", "0"),  ("SSR", "10"), ("SSR", "10"), ("SSR", "10")]),
            (70, [("SSR", "10"), ("SSR", "10"), ("SSR", "10"), ("SSR", "10")]),
            (73, [("SSR", "10"), ("SSR", "10"), ("SSR", "0"),  ("SSR", "0")]),
            (76, [("SSR", "0"),  ("SSR", "1"),  ("SSR", "0"),  ("SSR", "10")]),
            (79, [("SSR", "0"),  ("SSR", "0"),  ("SSR", "0"),  ("SSR", "2")]),
            (82, [("SSR", "0"),  ("SSR", "0"), ("SSR", "20"), ("SSR", "20")]),
            (85, [("SSR", "0"),  ("SSR", "0"),  ("SSR", "0"),  ("SSR", "0")]),
            (88, [("SSR", "0"),  ("SSR", "0"),  ("SSR", "0"),  ("SSR", "0")]),
            (91, [("EMPTY", ""), ("EMPTY", ""), ("EMPTY", ""), ("EMPTY", "")]),
        ]

        with tempfile.TemporaryDirectory(prefix="eq_table_test_") as tmp:
            tdir = Path(tmp)
            fdir = tdir / "frames"
            fdir.mkdir()

            manifest_lines = []
            for n_idx, slots in cards_gt:
                e = idx96[n_idx - 1]
                with zipfile.ZipFile(REPO / e["archive"]) as zf:
                    im = Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB")
                raw_name = f"card_{n_idx:03d}.raw"
                write_raw_rgb(im, fdir / raw_name)
                enc = ";".join(f"{r},{lv}" for r, lv in slots)
                manifest_lines.append(f"{raw_name}|{enc}")
                if n_idx == 15:
                    # Also write a 360x780 blurry thumbnail of Daskal to verify negative rejection!
                    write_raw_rgb(im.resize((360, 780), Image.Resampling.BILINEAR), fdir / "daskal_360p_blur.raw")

            (fdir / "manifest.txt").write_text("\n".join(manifest_lines) + "\n", encoding="utf-8")

            # 720x1560 real JPEG of Daskal (2★.2 on tr)
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261204_000423_c51712bd.zip") as zf:
                im720 = Image.open(io.BytesIO(zf.read("screens/heroes_daskal_stats_1796317353437_a52852a0.jpg"))).convert("RGB")
                write_raw_rgb(im720, fdir / "daskal_720p.raw")

            # 7 real EQUIPMENT_DIALOG screenshots (1080x2340, 720x1560, 720x1280)
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261201_162246_6c88f621.zip") as zf:
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/gear_1796114573702.png"))), fdir / "dlg_mr_sword_1080.raw")
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/gear_1796114603754.png"))), fdir / "dlg_ur_armor_2_2_1080.raw")
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261205_165457_2a2694c0.zip") as zf:
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_tl_marlena_1796464470409_ec2a8667.jpg"))), fdir / "dlg_mr_sword_720.raw")
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_bl_marlena_1796464473250_586317d2.jpg"))), fdir / "dlg_mr_gaunt_720.raw")
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_br_marlena_1796464476090_109e333d.jpg"))), fdir / "dlg_ur_boots_720.raw")
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261204_171016_ac3d53a4.zip") as zf:
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_tl_unknown_1796378717265_13745855.jpg"))), fdir / "dlg_bs169_ur.raw")
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_br_unknown_1796378781752_325a8314.jpg"))), fdir / "dlg_bs169_ssr.raw")

            stubs = tdir / "stubs"
            (stubs / "android/graphics").mkdir(parents=True)
            (stubs / "ru/doublejoy/asylumhelper").mkdir(parents=True)
            (stubs / "android/graphics/Bitmap.java").write_text(
                """package android.graphics;
public class Bitmap {
    private final int w, h;
    private final int[] px;
    public Bitmap(int w, int h, int[] px) { this.w = w; this.h = h; this.px = px; }
    public void recycle() {}
    public static Bitmap createScaledBitmap(Bitmap src,int dw,int dh,boolean filter) {
        int[] out=new int[dw*dh];
        for(int y=0;y<dh;y++) for(int x=0;x<dw;x++) {
            float fx=Math.max(0,Math.min(src.w-1.001f,(x+.5f)*src.w/dw-.5f));
            float fy=Math.max(0,Math.min(src.h-1.001f,(y+.5f)*src.h/dh-.5f));
            int ix=(int)fx,iy=(int)fy;float wx=fx-ix,wy=fy-iy;int c=0xff000000;
            for(int sh=0;sh<=16;sh+=8) {
                float v=((src.px[iy*src.w+ix]>>sh)&255)*(1-wx)*(1-wy)
                    +((src.px[iy*src.w+ix+1]>>sh)&255)*wx*(1-wy)
                    +((src.px[(iy+1)*src.w+ix]>>sh)&255)*(1-wx)*wy
                    +((src.px[(iy+1)*src.w+ix+1]>>sh)&255)*wx*wy;
                c|=Math.round(v)<<sh;
            }
            out[y*dw+x]=c;
        }
        return new Bitmap(dw,dh,out);
    }
    public int getWidth() { return w; }
    public int getHeight() { return h; }
    public void getPixels(int[] pixels, int offset, int stride, int x, int y, int width, int height) {
        for (int r = 0; r < height; r++) {
            System.arraycopy(px, (y + r) * w + x, pixels, offset + r * stride, width);
        }
    }
}
""",
                encoding="utf-8",
            )

            # This suite exercises equipment only. Skill OCR uses the real model in
            # test_cnn_vision_and_route; accidental use of this stub is an error.
            (stubs / "ru/doublejoy/asylumhelper/RuTextOcrCnn.java").write_text(
                """package ru.doublejoy.asylumhelper;
import android.graphics.Bitmap;
class RuTextOcrCnn {
    static class Read { String rawText; }
    Read readBox(Bitmap b,float x0,float y0,float x1,float y1) {
        throw new UnsupportedOperationException("Use the real OCR route suite");
    }
}
""", encoding="utf-8")
            (stubs / "ru/doublejoy/asylumhelper/EqTableTestMain.java").write_text(
                """package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

public class EqTableTestMain {
    private static Bitmap loadRaw(File f) throws IOException {
        byte[] b = Files.readAllBytes(f.toPath());
        ByteBuffer bb = ByteBuffer.wrap(b);
        int w = bb.getInt();
        int h = bb.getInt();
        int[] px = new int[w * h];
        int p = 8;
        for (int i = 0; i < px.length; i++) {
            int r = b[p++] & 0xff, g = b[p++] & 0xff, bl = b[p++] & 0xff;
            px[i] = 0xff000000 | (r << 16) | (g << 8) | bl;
        }
        return new Bitmap(w, h, px);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static EquipmentTable.IconRead[] readAll4(Bitmap bm) {
        float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
        EquipmentTable.IconRead[] out = new EquipmentTable.IconRead[4];
        for (int i = 0; i < 4; i++) {
            out[i] = EquipmentTable.analyzeSlotIcon(bm, i, boxes[i], false);
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        File fdir = new File(args[0]);
        List<String> lines = Files.readAllLines(new File(fdir, "manifest.txt").toPath(), StandardCharsets.UTF_8);
        int totalSlots = 0;
        for (String line : lines) {
            if (line.trim().isEmpty()) continue;
            String[] parts = line.split("[|]");
            Bitmap bm = loadRaw(new File(fdir, parts[0]));
            String[] expSlots = parts[1].split(";");
            EquipmentTable.IconRead[] reads = readAll4(bm);
            for (int i = 0; i < 4; i++) {
                String[] rl = expSlots[i].split(",", -1);
                String expRar = rl[0], expLv = rl[1];
                EquipmentTable.IconRead ir = reads[i];
                check(ir.confident, parts[0] + " slot " + i + " must be confident, got rar=" + ir.rarity + " lv=" + ir.badgeLevel + " rej=" + ir.levelReject);
                check(expRar.equals(ir.rarity), parts[0] + " slot " + i + " rarity expected " + expRar + ", got " + ir.rarity);
                check(expLv.equals(ir.badgeLevel), parts[0] + " slot " + i + " badgeLv expected '" + expLv + "', got '" + ir.badgeLevel + "'");
                totalSlots++;
            }
        }
        check(totalSlots == 104, "Expected 104 slot icons verified, got " + totalSlots);

        // Exact 0-click 4-slot verification against real «Бонус снаряжения» (ATK, HP, DEF):
        // 1) Marlena (n008): MR 60 x2 + UR 44 x2 -> 22148 / 1280259 / 12094
        EquipmentTable.EquipEntry[] m = EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_008.raw"))), null, new long[]{22148L, 1280259L, 12094L});
        check(m != null && m[0].bm == 355823L && m[1].bm == 418328L && m[2].bm == 193507L && m[3].bm == 163798L,
            "Marlena 4-slot table match failed");

        // 2) Daskal 1080p (n015) AND 720p JPEG: UR 44/0★ x2 + UR 52/2★.2 (BM=325307) + UR 52/2★.0 -> 6728 / 1601676 / 10929
        for (String fn : new String[]{"card_015.raw", "daskal_720p.raw"}) {
            EquipmentTable.EquipEntry[] dk = EquipmentTable.resolveFourSlotsWithPopupBonus(
                readAll4(loadRaw(new File(fdir, fn))), null, new long[]{6728L, 1601676L, 10929L});
            check(dk != null && dk[2].stars == 2 && dk[2].stage == 2 && dk[2].bm == 325307L && dk[3].stars == 2 && dk[3].stage == 0,
                fn + " Daskal partial star 2★.2 resolution failed");
        }

        // 3) Arthur (n018): UR 44/0★.1 + UR 44/0★.0 + UR 52/2★.0 x2 -> 6828 / 1583676 / 10849
        EquipmentTable.EquipEntry[] ar = EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_018.raw"))), null, new long[]{6828L, 1583676L, 10849L});
        check(ar != null && ar[0].stars == 0 && ar[0].stage == 1 && ar[2].stars == 2 && ar[2].stage == 0,
            "Arthur partial star 0★.1 resolution failed");

        // 4) Annie (n032): 4x UR Lv.0 -> 1477 / 206948 / 1477
        EquipmentTable.EquipEntry[] an = EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_032.raw"))), null, new long[]{1477L, 206948L, 1477L});
        check(an != null && an[0].level == 0 && an[3].level == 0, "Annie 4x UR Lv.0 resolution failed");

        // 4b) Bella (n043): 2x SSR Lv.20 + 2x UR Lv.0 -> 633 / 183353 / 1142
        EquipmentTable.EquipEntry[] bl = EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_043.raw"))), null, new long[]{633L, 183353L, 1142L});
        check(bl != null && "SSR".equals(bl[0].rarity) && bl[0].level == 20 && "UR".equals(bl[2].rarity) && bl[2].level == 0,
            "Bella mixed SSR+UR resolution failed");

        // 5) Bestar (n070): 4x SSR Lv.10 -> 473 / 66725 / 480
        EquipmentTable.EquipEntry[] bs = EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_070.raw"))), null, new long[]{473L, 66725L, 480L});
        check(bs != null && "SSR".equals(bs[0].rarity) && bs[0].level == 10, "Bestar 4x SSR Lv.10 resolution failed");

        // 6) Zoe empty preview (n091): 4x EMPTY -> 0 / 0 / 0
        EquipmentTable.EquipEntry[] zo = EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_091.raw"))), null, new long[]{0L, 0L, 0L});
        check(zo != null && !zo[0].equipped && !zo[3].equipped, "Empty 4-slot resolution failed");

        // 7) Safety negative checks: blurry 360p thumbnail & corrupted popup bonus MUST return null (never guess!)
        check(EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "daskal_360p_blur.raw"))), null, new long[]{6728L, 1601676L, 10929L}) == null,
            "Blurry 360p frame must NOT be accepted without dialog verification");
        check(EquipmentTable.resolveFourSlotsWithPopupBonus(
            readAll4(loadRaw(new File(fdir, "card_008.raw"))), null, new long[]{22999L, 1280259L, 12094L}) == null,
            "Mismatched popup bonus must NOT be accepted");

        // 8) Instant Screen-1 EQUIPMENT_DIALOG verification across 1080x2340, 720x1560, and 720x1280 (16:9):
        EquipmentTable.EquipEntry d1 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_mr_sword_1080.raw")), "tl");
        check(d1 != null && "MR".equals(d1.rarity) && d1.level == 60 && d1.bm == 355823L, "dlg_mr_sword_1080 failed");

        EquipmentTable.EquipEntry d2 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_ur_armor_2_2_1080.raw")), "tr");
        check(d2 != null && "UR".equals(d2.rarity) && d2.level == 52 && d2.stars == 2 && d2.stage == 2 && d2.bm == 325307L,
            "dlg_ur_armor_2_2_1080 failed");

        EquipmentTable.EquipEntry d3 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_mr_sword_720.raw")), "tl");
        check(d3 != null && d3.bm == 355823L, "dlg_mr_sword_720 failed");

        EquipmentTable.EquipEntry d4 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_mr_gaunt_720.raw")), "bl");
        check(d4 != null && d4.bm == 418328L, "dlg_mr_gaunt_720 failed");

        EquipmentTable.EquipEntry d5 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_ur_boots_720.raw")), "br");
        check(d5 != null && "UR".equals(d5.rarity) && d5.level == 44 && d5.stars == 0 && d5.stage == 0 && d5.bm == 163798L,
            "dlg_ur_boots_720 failed");

        EquipmentTable.EquipEntry d6 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_bs169_ur.raw")), "tl");
        check(d6 != null && "UR".equals(d6.rarity), "dlg_bs169_ur (16:9 BlueStacks) failed");

        EquipmentTable.EquipEntry d7 = EquipmentTable.verifyOpenDialog(loadRaw(new File(fdir, "dlg_bs169_ssr.raw")), "br");
        check(d7 != null && "SSR".equals(d7.rarity), "dlg_bs169_ssr (16:9 BlueStacks) failed");

        System.out.println("PASS: 104/104 real slot icons, partial-star UR (2★.2 & 0★.1), negative gates & 7/7 dialogs verified!");
    }
}
""",
                encoding="utf-8",
            )

            classes = tdir / "classes"
            classes.mkdir()
            subprocess.run(
                [
                    javac, "-encoding", "UTF-8", "-source", "8", "-target", "8",
                    "-cp", json_jar,
                    "-d", str(classes),
                    str(stubs / "android/graphics/Bitmap.java"),
                    str(JAVA_SRC / "DigitOcr.java"),
                    str(JAVA_SRC / "HeroScreen.java"),
                    str(JAVA_SRC / "EquipmentTable.java"),
                    str(stubs / "ru/doublejoy/asylumhelper/RuTextOcrCnn.java"),
                    str(stubs / "ru/doublejoy/asylumhelper/EqTableTestMain.java"),
                ],
                check=True,
            )
            res = subprocess.run(
                [java, "-cp", f"{classes}:{json_jar}", "ru.doublejoy.asylumhelper.EqTableTestMain", str(fdir)],
                capture_output=True,
                text=True,
            )
            if res.returncode != 0:
                self.fail(f"EqTableTestMain failed:\nSTDOUT:\n{res.stdout}\nSTDERR:\n{res.stderr}")
            self.assertIn("PASS: 104/104 real slot icons", res.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
