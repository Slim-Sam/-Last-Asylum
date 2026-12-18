#!/usr/bin/env python3
"""End-to-end verification of the 3 pure-Java CNN models and the 11-step HeroInspectorEngine.

Runs standalone javac (-source 8 -target 8) + java tests on real held-out game frames:
  - Asset integrity & size budget (< 1 MB combined for all 3 .bin models)
  - Python vs JVM numerical parity (HeroIdCnn, SceneUiCnn, RuTextOcrCnn)
  - Complete 11-step route simulation (Steps 1..11) + VerifiedEquipmentCache warm-skip & invalidation
  - Safety stops: [1019] error modal, portrait/OCR identity conflict, locked-hero boundary, danger-zone veto
"""
from __future__ import annotations

import io
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from PIL import Image, ImageDraw
import numpy as np

REPO = Path(__file__).resolve().parents[1]
ASSETS = REPO / "asylum_helper_apk/assets"
JAVA_SRC = REPO / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"
VISION_DIR = REPO / "scripts/vision_detector"
sys.path.insert(0, str(VISION_DIR))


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


class CnnVisionAndRouteTests(unittest.TestCase):
    def test_assets_size_and_reports(self):
        bins = ["scene_ui_cnn.bin", "hero_id_cnn.bin", "ru_ocr_cnn.bin"]
        total_bytes = 0
        for name in bins:
            p = ASSETS / name
            self.assertTrue(p.is_file(), f"Missing model asset {p}")
            sz = p.stat().st_size
            self.assertGreater(sz, 50_000)
            total_bytes += sz
        # Combined footprint of all 3 neural networks must stay compact (< 1 MB)
        self.assertLess(total_bytes, 1_000_000, f"Combined CNN size too large: {total_bytes}")

        for rep in ["scene_ui_cnn_report.json", "hero_id_cnn_report.json", "ru_ocr_cnn_report.json"]:
            rp = VISION_DIR / "research" / rep
            self.assertTrue(rp.is_file(), f"Missing report {rp}")
            doc = json.loads(rp.read_text(encoding="utf-8"))
            self.assertIn("sha256", doc)

        # Report 1.0.70 («Стеллар»): the shipped scene model is the gated system-head re-fit of the finding-39 model
        # (lineage: scripts/test_live70_stellar.py, scripts/test_live63_kafa.py).
        current = json.loads((VISION_DIR / "research/scene_ui_cnn_stellar_report.json").read_text())
        self.assertEqual(hashlib.sha256((ASSETS / "scene_ui_cnn.bin").read_bytes()).hexdigest(), current["sha256"])

    def test_hero_identity_rarities_match_catalog_or_explicit_promotion(self):
        import re
        text = (JAVA_SRC / "HeroIdCnn.java").read_text()
        names = re.findall(r'"([^"]*)"', text.split('HERO_NAMES_RU = {')[1].split('};')[0])
        rarities = re.findall(r'"([^"]*)"', text.split('HERO_RARITIES = {')[1].split('};')[0])
        catalog = json.loads((ASSETS / "helper_data.json").read_text())["hero_skills"]
        self.assertEqual(len(names), len(rarities))
        for name, rarity in zip(names[1:], rarities[1:]):
            profile = catalog.get(name + " (" + rarity + ")", catalog[name])
            self.assertEqual(rarity, profile["q"], name)
        self.assertEqual(rarities[19], "SR")

    def test_java8_models_and_11step_route_e2e(self):
        javac, java, json_jar = find_java_tools()
        if not Path(javac).is_file() or not Path(json_jar).is_file():
            self.skipTest("Standalone javac or json.jar not available in environment")

        with tempfile.TemporaryDirectory(prefix="cnn_route_e2e_") as tmp:
            tdir = Path(tmp)
            frames_dir = tdir / "frames"
            frames_dir.mkdir()

            write_raw_rgb(Image.open(REPO / "scripts/fixtures/model_input/griffith_skill_stop_360.jpg"),
                          frames_dir / "griffith_skill_stop_360.raw")
            for fixture in (REPO / "scripts/fixtures/emulator42").glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(width*im.height/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em42_"+fixture.stem+"_"+str(width)+".raw"))
            for fixture in (REPO / "scripts/fixtures/emulator43").glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(width*im.height/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em43_"+fixture.stem+"_"+str(width)+".raw"))
            celia=Image.open(REPO / "scripts/fixtures/emulator43/celia_skill_1.jpg").convert("RGB")
            for kind,box in {"badge":(.035,.115,.20,.235),"description":(.15,.576,.67,.614),"tabs":(0,.95,1,1)}.items():
                damaged=celia.copy();ImageDraw.Draw(damaged).rectangle(tuple(round(v*(celia.width if i%2==0 else celia.height)) for i,v in enumerate(box)),fill=(0,0,0))
                for width in (360,720,1080):
                    write_raw_rgb(damaged.resize((width,round(width*damaged.height/damaged.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em43_missing_"+kind+"_"+str(width)+".raw"))
            for fixture in (REPO / "scripts/fixtures/emulator44").glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(width*im.height/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em44_"+fixture.stem+"_"+str(width)+".raw"))
            stellar=Image.open(REPO / "scripts/fixtures/emulator44/stellar_skill_1.jpg").convert("RGB")
            for kind,box in {"badge":(.035,.244,.20,.28),"description":(.15,.576,.67,.614),"tabs":(0,.95,1,1)}.items():
                damaged=stellar.copy();ImageDraw.Draw(damaged).rectangle(tuple(round(v*(stellar.width if i%2==0 else stellar.height)) for i,v in enumerate(box)),fill=(0,0,0))
                for width in (360,720,1080):
                    write_raw_rgb(damaged.resize((width,round(width*damaged.height/damaged.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em44_missing_"+kind+"_"+str(width)+".raw"))
            for fixture in (REPO / "scripts/fixtures/emulator45").glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(width*im.height/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em45_"+fixture.stem+"_"+str(width)+".raw"))
            for fixture in (REPO / "scripts/fixtures/emulator46").glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(width*im.height/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em46_"+fixture.stem+"_"+str(width)+".raw"))
            # Original49 manual selections; only the generated response frames are synthetic.
            f49=REPO / "scripts/fixtures/emulator49"
            for fixture in f49.glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                write_raw_rgb(im,frames_dir / ("em49_"+fixture.stem+".raw"))
            b=Image.open(f49 / "selected3.jpg").convert("RGB")
            four=Image.open(f49 / "selected4_overlay.jpg").convert("RGB")
            stop=Image.open(f49 / "lucius_stop.jpg").convert("RGB").resize(b.size,Image.Resampling.BILINEAR)
            b.paste(stop.crop((0,1105,720,1280)),(0,1105)) # Remove toast, retain clean actual tabs.
            write_raw_rgb(b,frames_dir / "em49_start.raw")
            # 1.0.59 skill walk: synthetic selections of skills 1 and 2 (gold corners moved
            # from the really selected skill 3; the description stays Lv.11/30).
            sq49=[(30,152,138,260),(580,152,688,260),(30,316,138,424)]
            corners=lambda q:[(q[0],q[1]),(q[2],q[1]),(q[0],q[3]),(q[2],q[3])]
            for k in (0,1):
                moved=b.copy()
                for (sx,sy),(dx,dy) in zip(corners(sq49[2]),corners(sq49[k])):
                    src=(sx-14,sy-14,sx+14,sy+14);dst=(dx-14,dy-14,dx+14,dy+14)
                    sel,normal=b.crop(src),b.crop(dst);moved.paste(sel,dst[:2]);moved.paste(normal,src[:2])
                write_raw_rgb(moved,frames_dir / ("em49_sel"+str(k+1)+".raw"))
                if k==0:
                    blank=moved.copy();ImageDraw.Draw(blank).rectangle((30,730,690,790),fill=(0,0,0));write_raw_rgb(blank,frames_dir / "em49_sel1_blank.raw")
            original=b.copy();b.paste(four.crop((0,730,720,1000)),(0,730))
            for x,y in [(30,318),(138,318),(30,426),(138,426)]:
                patch=original.crop((x-13,y-13,x+13,y+13))
                b.paste(stop.crop((x-13,y-13,x+13,y+13)),(x-13,y-13))
                b.paste(patch,(x-13+550,y-13)) # Explicit synthetic selected4 corners.
            for width in (360,720,1080):
                write_raw_rgb(b.resize((width,round(width*b.height/b.width)),Image.Resampling.BILINEAR),frames_dir / ("em49_selected4_"+str(width)+".raw"))
            truncated=b.copy()
            donor=Image.open(REPO / "scripts/fixtures/emulator48/cynthia_skill.jpg").convert("RGB").resize(b.size,Image.Resampling.BILINEAR)
            truncated.paste(donor.crop((30,730,690,790)),(30,730))
            write_raw_rgb(truncated,frames_dir / "em49_missing_leading.raw") # Current parser reads2, not true12: must reject.
            for negative,box in {"center":(30,730,690,790),"stars":(590,397,679,422)}.items():
                damaged=b.copy();ImageDraw.Draw(damaged).rectangle(box,fill=(0,0,0));write_raw_rgb(damaged,frames_dir / ("em49_missing_"+negative+".raw"))

            for fixture in (REPO / "scripts/fixtures/emulator48").glob("*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(width*im.height/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em48_"+fixture.stem+"_"+str(width)+".raw"))
            (frames_dir / "native48.json").write_bytes((REPO / "scripts/fixtures/emulator48/native_skill_masks.json").read_bytes())
            lucius=Image.open(REPO / "scripts/fixtures/emulator48/lucius_skill_1.jpg").convert("RGB")
            for kind,box in {"badge":(.79,.249,.98,.281),"description":(.15,.576,.67,.614),"tabs":(0,.95,1,1),"name":(.36,.005,.64,.055)}.items():
                damaged=lucius.copy();ImageDraw.Draw(damaged).rectangle(tuple(round(v*(lucius.width if i%2==0 else lucius.height)) for i,v in enumerate(box)),fill=(0,0,0))
                for width in (360,720):
                    write_raw_rgb(damaged.resize((width,round(width*damaged.height/damaged.width)),Image.Resampling.BILINEAR),frames_dir / ("em48_missing_"+kind+"_"+str(width)+".raw"))
            cynthia=Image.open(REPO / "scripts/fixtures/emulator48/cynthia_skill.jpg").convert("RGB")
            for level,x0 in [(12,16),(14,290)]:
                changed=lucius.copy();changed.paste(cynthia.crop((x0,76,x0+55,132)),(290,158))
                for width in (360,720):
                    write_raw_rgb(changed.resize((width,round(width*changed.height/changed.width)),Image.Resampling.BILINEAR),frames_dir / ("em48_real"+str(level)+"_"+str(width)+".raw"))

            khastar=Image.open(REPO / "scripts/fixtures/emulator46/khastar_skill_1.jpg").convert("RGB")
            for kind,box in {"badge":(.79,.118,.98,.146),"name":(.36,.005,.64,.055)}.items():
                damaged=khastar.copy();ImageDraw.Draw(damaged).rectangle(tuple(round(v*(khastar.width if i%2==0 else khastar.height)) for i,v in enumerate(box)),fill=(0,0,0))
                write_raw_rgb(damaged,frames_dir / ("em46_missing_"+kind+".raw"))
            skill=Image.open(REPO / "scripts/fixtures/emulator42/skill_1.jpg").convert("RGB")
            for kind,box in {"badge":(.035,.115,.20,.235),"description":(.15,.576,.67,.614),"tabs":(0,.95,1,1)}.items():
                damaged=skill.copy();ImageDraw.Draw(damaged).rectangle(tuple(round(v*(skill.width if i%2==0 else skill.height)) for i,v in enumerate(box)),fill=(0,0,0))
                for width in (360,720,1080):
                    write_raw_rgb(damaged.resize((width,round(width*damaged.height/damaged.width)),Image.Resampling.BILINEAR),
                                  frames_dir / ("em42_missing_"+kind+"_"+str(width)+".raw"))
            # Live39 mini-JPEGs; enlarged variants are synthetic scale regressions.
            for fixture in (REPO / "scripts/fixtures/hero_card_fields").glob("*.jpg"):
                im = Image.open(fixture).convert("RGB")
                for width in (360, 720, 1080):
                    write_raw_rgb(im.resize((width, round(width*im.height/im.width)), Image.Resampling.BILINEAR),
                                  frames_dir / (fixture.stem + "_" + str(width) + ".raw"))
            # Live40 badge-2 failures in saved assignments. Native Android input is absent;
            # these report JPEGs and synthetic phases test robustness, NOT device repro.
            for fixture in (REPO / "scripts/fixtures/squad_live40").glob("card_*.jpg"):
                im=Image.open(fixture).convert("RGB")
                for width in (360,720,1080):
                    write_raw_rgb(im.resize((width,round(im.height*width/im.width)),Image.Resampling.BILINEAR),
                                  frames_dir/("live40_"+fixture.stem+"_"+str(width)+".raw"))
                write_raw_rgb(im.transform(im.size,Image.Transform.AFFINE,(1,0,0,0,1,.4),Image.Resampling.BILINEAR),
                              frames_dir/("live40_phase_"+fixture.stem+".raw"))
                write_raw_rgb(im.transform(im.size,Image.Transform.AFFINE,(1,0,.4,0,1,.2),Image.Resampling.BILINEAR),
                              frames_dir/("live40_ambiguous_"+fixture.stem+".raw"))
            for tag, color, region in [("hidden_badge", (25,30,35), (.79,.055,.88,.102)),
                                       ("hidden_chart", (25,30,35), (.9,.055,.99,.102))]:
                im=Image.open(REPO / "scripts/fixtures/hero_card_fields/card_03.jpg").convert("RGB")
                im.paste(color, tuple(round(v*(im.width if i%2==0 else im.height)) for i,v in enumerate(region)))
                write_raw_rgb(im, frames_dir / (tag+".raw"))

            # Extract authentic test frames from repo helper_data/scans & helper_data/videos!
            # 1) Held-out 04.12 error modal [1019]
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261204_080230_b4d7e4ce.zip") as zf:
                err_im = Image.open(io.BytesIO(zf.read([n for n in zf.namelist() if n.endswith(".jpg")][0])))
                write_raw_rgb(err_im, frames_dir / "error_modal.raw")

            # 2) Held-out 04.12 BlueStacks locked hero (Nikol step_32), UR gear, SSR gear
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261204_171016_ac3d53a4.zip") as zf:
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/step_1796378960398_32.jpg"))), frames_dir / "locked_nikol.raw")
                write_raw_rgb(Image.open(io.BytesIO(zf.read("screens/heroes_sweep_tl_unknown_1796378717265_13745855.jpg"))), frames_dir / "bs_equip_ur.raw")
                bs_ssr_im = Image.open(io.BytesIO(zf.read("screens/heroes_sweep_br_unknown_1796378781752_325a8314.jpg"))).convert("RGB")
                write_raw_rgb(bs_ssr_im, frames_dir / "bs_equip_ssr.raw")
                write_raw_rgb(
                    bs_ssr_im.resize((360, round(360 * bs_ssr_im.height / bs_ssr_im.width)), Image.Resampling.BILINEAR),
                    frames_dir / "bs_equip_ssr_lowres.raw",
                )

            # Six visually verified real locked cards, 20:9; includes one <.90 case.
            locked_ids = ["1796104733078", "1796104735618", "1796104738235", "1796104740815", "1796104743333", "1796104746268"]
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261201_130428_c202bf4d.zip") as zf:
                for index, stamp in enumerate(locked_ids):
                    im = Image.open(io.BytesIO(zf.read(f"screens/heroes_{stamp}.png"))).convert("RGB")
                    for width in (360, 720, 1080):
                        variant = im if width == im.width else im.resize((width, round(im.height * width / im.width)), Image.Resampling.BILINEAR)
                        write_raw_rgb(variant, frames_dir / f"locked209_{index}_{width}.raw")

            # Three real 1.0.37 false-success frames; resized variants are synthetic.
            for index in range(1, 4):
                im = Image.open(REPO / f"scripts/fixtures/locked_boundary/kafa_upgrade_{index}.jpg").convert("RGB")
                for width in (360, 720, 1080):
                    variant = im if width == im.width else im.resize((width, round(im.height * width / im.width)), Image.Resampling.BILINEAR)
                    write_raw_rgb(variant, frames_dir / f"kafa_{index}_{width}.raw")
                # Force the OLD orange predicate true even though screenshot JPEG alone
                # falls just under 30%. Preserve the card, alter only button pixels.
                orange = im.copy()
                for y in range(round(.80*im.height), round(.86*im.height)):
                    for x in range(round(.32*im.width), round(.68*im.width)):
                        orange.putpixel((x, y), (240, 160, 20))
                write_raw_rgb(orange, frames_dir / f"kafa_orange_{index}.raw")

            for tag in ("world", "territory", "roster"):
                im = Image.open(REPO / "scripts/fixtures/return_to_world" / (tag + ".png"))
                for width in (360, 720, 1080):
                    write_raw_rgb(im.resize((width, round(im.height * width / im.width)), Image.Resampling.BILINEAR),
                                  frames_dir / f"return_{tag}_{width}.raw")
            for tag in ("43", "74"):
                im = Image.open(REPO / "scripts/fixtures/hero_skills" / ("robin_"+tag+".jpg"))
                for width in (360, 720, 1080):
                    write_raw_rgb(im.resize((width, round(im.height * width / im.width)), Image.Resampling.BILINEAR),
                                  frames_dir / f"robin_{tag}_{width}.raw")

            bad_robin=Image.open(REPO / "scripts/fixtures/hero_skills/robin_43.jpg").convert("RGB")
            # Remove one NON-selected combat icon: must not silently invent Lv.1.
            bad_robin.paste((28,35,42),(285,125,349,193))
            write_raw_rgb(bad_robin,frames_dir / "robin_missing.raw")
            bad_world=Image.open(REPO / "scripts/fixtures/return_to_world/world.png").convert("RGB")
            bad_world.paste((55,70,87),(570,1380,720,1530))
            write_raw_rgb(bad_world,frames_dir / "world_missing_nav.raw")

            # 3) Banner-occluded header (#052 Griffith from 01.12) & clean #008 Marlena + #015 Daskal
            idx96 = json.loads((REPO / "helper_data/scans/Индекс_96_снимков.json").read_text(encoding="utf-8"))
            for n_idx, out_nm in [(8, "card_marlena_2340.raw"), (15, "card_daskal_2340.raw"), (52, "banner_griffith.raw")]:
                e = idx96[n_idx - 1]
                with zipfile.ZipFile(REPO / e["archive"]) as zf:
                    im = Image.open(io.BytesIO(zf.read(e["file"]))).convert("RGB")
                    write_raw_rgb(im, frames_dir / out_nm)
                    if n_idx == 8:
                        marlena_2340 = im

            # Create synthetic identity-conflict frame: paste Arthur (#018) header name onto Marlena (#008) card!
            e_art = idx96[18 - 1]
            with zipfile.ZipFile(REPO / e_art["archive"]) as zf:
                arthur_2340 = Image.open(io.BytesIO(zf.read(e_art["file"]))).convert("RGB")
            conflict_im = marlena_2340.copy()
            cw, ch = conflict_im.size
            arthur_hdr = arthur_2340.crop((int(0.32 * cw), int(0.058 * ch), int(0.68 * cw), int(0.102 * ch)))
            conflict_im.paste(arthur_hdr, (int(0.32 * cw), int(0.058 * ch)))
            write_raw_rgb(conflict_im, frames_dir / "identity_conflict.raw")

            # 4) Extract held-out 05.12 video frames directly via imageio_ffmpeg (self-contained, no /tmp dependency!)
            import imageio_ffmpeg
            ffmpeg_exe = imageio_ffmpeg.get_ffmpeg_exe()
            vid_extract = tdir / "vid05"
            vid_extract.mkdir()
            with zipfile.ZipFile(REPO / "helper_data/videos/videos_20261205_175628_9a163175.zip") as zf:
                zf.extract("videos/lesson_heroes_1796467326887_cb7cce24.mp4", vid_extract)
            with zipfile.ZipFile(REPO / "helper_data/videos/videos_20261205_175717_c8cd46da.zip") as zf:
                zf.extract("videos/lesson_heroes_1796467354920_7e419cfc.mp4", vid_extract)
            for tag, mp4_rel in [
                ("v0", "videos/lesson_heroes_1796467326887_cb7cce24.mp4"),
                ("v1", "videos/lesson_heroes_1796467354920_7e419cfc.mp4"),
            ]:
                out_p = vid_extract / tag
                out_p.mkdir()
                subprocess.run(
                    [ffmpeg_exe, "-loglevel", "error", "-i", str(vid_extract / mp4_rel), "-vf", "fps=1", str(out_p / "%03d.jpg")],
                    check=True,
                )
            wm_im = Image.open(vid_extract / "v0/001.jpg").convert("RGB")
            write_raw_rgb(wm_im, frames_dir / "world_map.raw")
            # Season 2 snowy World Map: replace middle grass terrain [0.13H..0.87H] with snowy ice while keeping real HUD
            wm_snow = np.asarray(wm_im, dtype=np.uint8).copy()
            sh, sw = wm_snow.shape[:2]
            wm_snow[int(0.13 * sh):int(0.87 * sh), :] = np.array([194, 206, 224], dtype=np.uint8)
            write_raw_rgb(Image.fromarray(wm_snow), frames_dir / "world_map_snowy.raw")
            # Fullscreen steel-header window («Война альянсов»): steel top bar + light body, no HUD Hero/Shop buttons
            aw_arr = np.full((sh, sw, 3), [198, 209, 222], dtype=np.uint8)
            aw_arr[:int(0.11 * sh), :] = np.array([62, 80, 99], dtype=np.uint8)
            aw_arr[int(0.92 * sh):, :] = np.array([60, 77, 96], dtype=np.uint8)
            write_raw_rgb(Image.fromarray(aw_arr), frames_dir / "alliance_war_fake.raw")
            list_frame = Image.open(vid_extract / "v0/003.jpg").convert("RGB")
            write_raw_rgb(list_frame, frames_dir / "hero_list_all.raw")
            def shifted_roster(source):
                # Synthetic single-row scroll, not an independent device capture.
                w,h=source.size; y0=round(.185*h); y1=round(.885*h); shift=round(.185*h)
                moved=source.copy()
                moved.paste(source.crop((0,y0+shift,w,y1)),(0,y0))
                moved.paste((197,205,215),(round(.035*w),y1-shift,round(.965*w),y1))
                return moved
            write_raw_rgb(shifted_roster(list_frame), frames_dir / "hero_list_mid_synthetic.raw")
            top_mini=Image.open(REPO / "scripts/fixtures/hero_card_fields/roster_top.jpg").convert("RGB")
            write_raw_rgb(shifted_roster(top_mini).resize((720,1560),Image.Resampling.BILINEAR), frames_dir / "roster_mid_synthetic_720.raw")
            eq_upg_im = Image.open(vid_extract / "v0/025.jpg").convert("RGB")
            write_raw_rgb(eq_upg_im, frames_dir / "equip_upgrade.raw")
            write_raw_rgb(
                eq_upg_im.resize((360, round(360 * eq_upg_im.height / eq_upg_im.width)), Image.Resampling.BILINEAR),
                frames_dir / "equip_upgrade_lowres.raw",
            )
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261201_162246_6c88f621.zip") as zf:
                write_raw_rgb(
                    Image.open(io.BytesIO(zf.read("screens/gear_1796114573702.png"))).convert("RGB"),
                    frames_dir / "equip_mr_sword_2340.raw",
                )

            # 5) Held-out 02.12 native 720x1560 Kler card + STAT_POPUP (10-row health + 9-row defense) & 10-page HERO_STATS_DIALOG
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261202_205321_e5ce9c9c.zip") as zf:
                write_raw_rgb(
                    Image.open(io.BytesIO(zf.read("screens/heroes_kler_stats_1796219478172_c3ad1d9f.jpg"))).convert("RGB"),
                    frames_dir / "kler_card_720.raw",
                )
                write_raw_rgb(
                    Image.open(io.BytesIO(zf.read("screens/heroes_kler_stats_1796219482420_bdb6bf67.jpg"))).convert("RGB"),
                    frames_dir / "kler_hp_popup_720.raw",
                )
                kler_def_im = Image.open(io.BytesIO(zf.read("screens/heroes_kler_stats_1796219485334_8eda22fe.jpg"))).convert("RGB")
                # Synthesize shrunk left label on single-'0' row 7 ("Пробуждение героя: 0"): erase bottom half of left label ink
                kler_def_arr = np.asarray(kler_def_im, dtype=np.uint8).copy()
                kler_def_arr[1022:1042, 260:520] = np.array([212, 223, 233], dtype=np.uint8)
                write_raw_rgb(Image.fromarray(kler_def_arr), frames_dir / "kler_def_shrunk_zero_720.raw")
                kler_chart_files = [
                    "screens/heroes_kler_stats_1796219496387_a79a8be1.jpg",
                    "screens/heroes_kler_stats_1796219499369_27bba4c9.jpg",
                    "screens/heroes_kler_stats_1796219501776_333d910a.jpg",
                    "screens/heroes_kler_stats_1796219504387_a8d9cf16.jpg",
                    "screens/heroes_kler_stats_1796219506819_9a7abb1a.jpg",
                    "screens/heroes_kler_stats_1796219509634_22957ef8.jpg",
                    "screens/heroes_kler_stats_1796219512128_fecc0e48.jpg",
                    "screens/heroes_kler_stats_1796219514427_816dc123.jpg",
                    "screens/heroes_kler_stats_1796219517058_22a8894c.jpg",
                    "screens/heroes_kler_stats_1796219519841_b6ffe71c.jpg",
                ]
                for ci, cf in enumerate(kler_chart_files):
                    write_raw_rgb(
                        Image.open(io.BytesIO(zf.read(cf))).convert("RGB"),
                        frames_dir / f"kler_chart_{ci:02d}.raw",
                    )
            blur_arr = np.asarray(marlena_2340, dtype=np.uint8).copy()
            # Occlude ONLY top-left slot (tl) on 1080x2340 Marlena to test "не понял tl -> зашёл только в tl, убедился, вышел"
            blur_arr[int(0.235 * 2340):int(0.320 * 2340), int(0.045 * 1080):int(0.200 * 1080)] = 96
            write_raw_rgb(Image.fromarray(blur_arr), frames_dir / "card_marlena_2340_blur_tl.raw")
            write_raw_rgb(Image.open(vid_extract / "v1/003.jpg"), frames_dir / "equip_inner_bang.raw")
            write_raw_rgb(Image.open(vid_extract / "v1/007.jpg"), frames_dir / "equip_promote.raw")
            write_raw_rgb(Image.open(vid_extract / "v1/015.jpg"), frames_dir / "card_marlena.raw")
            for tag, file in [("squad2", "card_08.jpg"), ("squad_none", "card_10.jpg")]:
                base=Image.open(vid_extract / "v1/015.jpg").convert("RGB")
                source=Image.open(REPO / "scripts/fixtures/hero_card_fields" / file).resize(base.size, Image.Resampling.BILINEAR)
                box=tuple(round(v*(base.width if i%2==0 else base.height)) for i,v in enumerate((.79,.045,.995,.135)))
                base.paste(source.crop(box),box[:2])
                write_raw_rgb(base,frames_dir/("marlena_"+tag+".raw"))
            # Keep proven numeric card pixels intact; phase only the badge/chart header.
            for tag, phase in [("ambiguous",(.4,.2)),("clear",(0,0))]:
                base=Image.open(vid_extract / "v1/015.jpg").convert("RGB")
                header=Image.open(REPO / "scripts/fixtures/squad_live40/card_12.jpg").convert("RGB")
                header=header.transform(header.size,Image.Transform.AFFINE,(1,0,phase[0],0,1,phase[1]),Image.Resampling.BILINEAR)
                header=header.resize(base.size,Image.Resampling.NEAREST)
                base.paste(header.crop(box),box[:2])
                if tag=="ambiguous":
                    # Deterministic two-glyph clutter with a real chart anchor; never a valid assignment.
                    draw=ImageDraw.Draw(base)
                    draw.rectangle((round(.805*base.width),round(.060*base.height),round(.865*base.width),round(.103*base.height)),fill=(22,32,42))
                    for x0,x1 in [(.815,.821),(.842,.848)]:
                        draw.rectangle((round(x0*base.width),round(.072*base.height),round(x1*base.width),round(.086*base.height)),fill=(245,245,245))
                write_raw_rgb(base,frames_dir/("retry_squad_"+tag+".raw"))
            base=Image.open(vid_extract / "v1/015.jpg").convert("RGB")
            base.paste((25,30,35),box)
            write_raw_rgb(base,frames_dir/"marlena_squad_unknown.raw")
            write_raw_rgb(Image.open(vid_extract / "v1/023.jpg"), frames_dir / "stats_dialog.raw")

            # 5) Extract STAT_POPUP, STARS, SKILL, AWAKEN, EXCLUSIVE_WEAPON_DIALOG & inactive-All HERO_LIST from 03.12 scans
            vid03 = tdir / "vid03"
            vid03.mkdir()
            mp4_sources = [
                ("2597", "helper_data/scans/screens_20261203_200557_21029b1f.zip", "screens/lesson_heroes_1796302842597_471a6df7.mp4"),
                ("9671", "helper_data/scans/screens_20261203_200625_7f3818de.zip", "screens/lesson_heroes_1796302949671_5b1e28d7.mp4"),
                ("3280", "helper_data/scans/screens_20261203_200625_7f3818de.zip", "screens/lesson_heroes_1796303113280_08e6318b.mp4"),
                ("3710", "helper_data/scans/screens_20261203_222420_3e8cb988.zip", "screens/lesson_heroes_1796310163710_e34f07ca.mp4"),
            ]
            for tag, zip_rel, mp4_rel in mp4_sources:
                with zipfile.ZipFile(REPO / zip_rel) as zf:
                    zf.extract(mp4_rel, vid03)
                od = vid03 / tag
                od.mkdir()
                subprocess.run(
                    [ffmpeg_exe, "-loglevel", "error", "-i", str(vid03 / mp4_rel), "-vf", "fps=1", str(od / "%03d.jpg")],
                    check=True,
                )
            write_raw_rgb(Image.open(vid03 / "2597/002.jpg"), frames_dir / "stat_popup.raw")
            # Same 03.12 lesson, 1 s earlier: the card itself (attack 98,691 / health 8,484,951 /
            # defense 74,717 / leadership 454, read by eye), i.e. the same moment as the popups.
            write_raw_rgb(Image.open(vid03 / "2597/001.jpg"), frames_dir / "card_marlena_0312.raw")
            write_raw_rgb(Image.open(vid03 / "2597/018.jpg"), frames_dir / "tab_stars.raw")
            write_raw_rgb(Image.open(vid03 / "9671/006.jpg"), frames_dir / "tab_skill.raw")
            write_raw_rgb(Image.open(vid03 / "9671/021.jpg"), frames_dir / "tab_awaken.raw")
            write_raw_rgb(Image.open(vid03 / "3280/013.jpg"), frames_dir / "excl_dialog.raw")
            write_raw_rgb(Image.open(vid03 / "3710/017.jpg"), frames_dir / "hero_list_inactive.raw")

            # Skill OCR regressions: independent purple SSR artwork and selected Lv.1/1 support.
            ssr_sources = [
                ("bella", "screens_20261203_002625_dd5d86d9.zip", "heroes_bella_skills_1796231962148_94731888.mp4"),
                ("esh", "screens_20261203_002746_0879b1fb.zip", "heroes_esh_skills_1796232288654_0587c842.mp4"),
                ("griffit", "screens_20261203_002839_c24c5a92.zip", "heroes_griffit_skills_1796232117662_f7b46a55.mp4"),
                ("hastar", "screens_20261203_004938_c6ce626c.zip", "heroes_hastar_skills_1796232269538_5180ce9a.mp4"),
                ("lyucius", "screens_20261203_005058_918df96e.zip", "heroes_lyucius_skills_1796231984209_c5d1122f.mp4"),
                ("seliya", "screens_20261203_005243_7f462812.zip", "heroes_seliya_skills_1796232135678_ef9544ac.mp4"),
            ]
            for tag, archive, video in ssr_sources:
                with zipfile.ZipFile(REPO / "helper_data/scans" / archive) as zf:
                    zf.extract("screens/" + video, vid03)
                frame = vid03 / (tag + ".jpg")
                subprocess.run([ffmpeg_exe, "-loglevel", "error", "-i",
                                str(vid03 / "screens" / video), "-vf", "fps=1", "-frames:v", "1", str(frame)], check=True)
                write_raw_rgb(Image.open(frame), frames_dir / ("skill_" + tag + ".raw"))
            for tag in ["daskal", "joker"]:
                write_raw_rgb(Image.open(REPO / "scripts/fixtures/hero_skills" / (tag + ".png")),
                              frames_dir / ("skill_" + tag + ".raw"))

            # Saved 1.0.33 failure, original JPEG bytes (not a pristine holdout: now recovery training).
            zoya_skill = Image.open(REPO / "scripts/fixtures/hero_skills/zoya_skill_360.jpg").convert("RGB")
            write_raw_rgb(zoya_skill, frames_dir / "zoya_skill_360.raw")
            write_raw_rgb(zoya_skill.resize((720,1280),Image.Resampling.BILINEAR), frames_dir / "zoya_skill_720.raw")

            for tag in ["marlena", "artur", "cynthia", "anni"]:
                im = Image.open(REPO / "scripts/fixtures/hero_skills" / ("awaken_" + tag + ".png"))
                write_raw_rgb(im, frames_dir / ("awaken_" + tag + ".raw"))
                write_raw_rgb(im.resize((720, round(im.height * 720 / im.width)), Image.Resampling.BILINEAR),
                              frames_dir / ("awaken_" + tag + "_720.raw"))

            # 35 regression: authentic saved frames, not independent holdout after calibration.
            tab_manifest = json.loads((REPO / "scripts/fixtures/hero_tabs_35/manifest.json").read_text())
            for idx, row in enumerate(tab_manifest["samples"]):
                im = Image.open(REPO / row["image"]).convert("RGB")
                for width in [360, 720]:
                    write_raw_rgb(im.resize((width, round(im.height*width/im.width)), Image.Resampling.BILINEAR),
                                  frames_dir / f"recovery35_{idx}_{width}.raw")

            # Authentic 47 STOP frames; JPEG regression only, not native bitmap replay.
            for fixture in (REPO / "scripts/fixtures/emulator47").glob("*.jpg"):
                write_raw_rgb(Image.open(fixture).convert("RGB"), frames_dir / (fixture.stem + ".raw"))

            zoya_hp = Image.open(REPO / "scripts/fixtures/stat_rounding/zoya_health_plus3.jpg").convert("RGB")
            for width in [360]:
                write_raw_rgb(zoya_hp.resize((width, round(zoya_hp.height*width/zoya_hp.width)), Image.Resampling.BILINEAR),
                              frames_dir / f"zoya_health_plus3_{width}.raw")

            # Extract all 4 real stat popups (attack, defense, leadership, health) at 5 fps from 2597 (471a6df7.mp4)
            # and synthesize 20:9 (720x1560) counterparts + volume-bar occluded defense popup!
            od5 = vid03 / "2597_5fps"
            od5.mkdir()
            subprocess.run(
                [ffmpeg_exe, "-loglevel", "error", "-i", str(vid03 / "screens/lesson_heroes_1796302842597_471a6df7.mp4"), "-vf", "fps=5", str(od5 / "%03d.jpg")],
                check=True,
            )
            p_atk_169 = Image.open(od5 / "012.jpg").convert("RGB")
            p_def_169 = Image.open(od5 / "029.jpg").convert("RGB")
            p_ldr_169 = Image.open(od5 / "037.jpg").convert("RGB")
            p_hp_169 = Image.open(od5 / "045.jpg").convert("RGB")
            write_raw_rgb(p_def_169, frames_dir / "stat_popup_def_169.raw")
            write_raw_rgb(p_ldr_169, frames_dir / "stat_popup_ldr_169.raw")
            write_raw_rgb(p_hp_169, frames_dir / "stat_popup_hp_169.raw")

            base_209 = Image.open(vid_extract / "v1/015.jpg").convert("RGB").resize((720, 1560), Image.Resampling.BILINEAR)
            write_raw_rgb(base_209, frames_dir / "card_marlena_720x1560.raw")
            bw16, bh16 = p_atk_169.size
            popup_crops_209 = [
                ("stat_popup_atk_209.raw", p_atk_169.crop((int(0.012*bw16), int(0.345*bh16), int(0.533*bw16), int(0.646*bh16))), (0.012, 0.462, 0.535, 0.706)),
                ("stat_popup_hp_209.raw",  p_hp_169.crop((int(0.118*bw16), int(0.352*bh16), int(0.644*bw16), int(0.650*bh16))),  (0.120, 0.463, 0.646, 0.706)),
                ("stat_popup_def_209.raw", p_def_169.crop((int(0.354*bw16), int(0.374*bh16), int(0.874*bw16), int(0.647*bh16))), (0.350, 0.483, 0.876, 0.706)),
                ("stat_popup_ldr_209.raw", p_ldr_169.crop((int(0.463*bw16), int(0.465*bh16), int(0.988*bw16), int(0.650*bh16))), (0.463, 0.558, 0.988, 0.706)),
            ]
            def_209_im = None
            for out_nm, crop_src, (x0, y0, x1, y1) in popup_crops_209:
                im209 = base_209.copy()
                tw, th = int((x1 - x0) * 720), int((y1 - y0) * 1560)
                im209.paste(crop_src.resize((tw, th), Image.Resampling.BILINEAR), (int(x0 * 720), int(y0 * 1560)))
                write_raw_rgb(im209, frames_dir / out_nm)
                if out_nm == "stat_popup_def_209.raw":
                    def_209_im = im209
            # Thin system volume bar overlapping the top-right total number on defense_209
            occ_im = def_209_im.copy()
            dr = ImageDraw.Draw(occ_im)
            dr.rounded_rectangle([int(0.79 * 720), int(0.47 * 1560), int(0.86 * 720), int(0.55 * 1560)], radius=14, fill=(28, 30, 36))
            write_raw_rgb(occ_im, frames_dir / "stat_popup_def_occ.raw")

            # Real 720x1560 Daskal card (with Exclusive Weapon gold box) & 720x1560 Exclusive Weapon dialog
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261204_000423_c51712bd.zip") as zf:
                write_raw_rgb(
                    Image.open(io.BytesIO(zf.read("screens/heroes_daskal_stats_1796317353437_a52852a0.jpg"))).convert("RGB"),
                    frames_dir / "daskal_card_209.raw",
                )
                excl_209_im = Image.open(io.BytesIO(zf.read("screens/heroes_daskal_stats_1796317368952_37aa7898.jpg"))).convert("RGB")
                write_raw_rgb(excl_209_im, frames_dir / "excl_dialog_209.raw")

                # 1080x2340 Exclusive Weapon dialog with simultaneous top alliance banner (y=[0.084..0.125])
                excl_2340 = excl_209_im.resize((1080, 2340), Image.Resampling.BILINEAR)
                dr_b = ImageDraw.Draw(excl_2340)
                dr_b.rectangle([int(0.06 * 1080), int(0.084 * 2340), int(0.95 * 1080), int(0.125 * 2340)], fill=(38, 28, 22))
                dr_b.line([int(0.06 * 1080), int(0.084 * 2340), int(0.95 * 1080), int(0.084 * 2340)], fill=(215, 162, 68), width=3)
                # Bright white text inside alliance banner right above the close X column (x=[0.88..0.93], y=[0.100..0.111])
                dr_b.rectangle([int(0.885 * 1080), int(0.101 * 2340), int(0.922 * 1080), int(0.110 * 2340)], fill=(245, 244, 240))
                write_raw_rgb(excl_2340, frames_dir / "excl_dialog_banner_2340.raw")

            # Multi-page real video frames of HERO_STATS_DIALOG (v1/023 top -> 021 -> 019 -> 016 bottom)
            write_raw_rgb(Image.open(vid_extract / "v1/021.jpg"), frames_dir / "stats_dialog_p1.raw")
            # The full 05.12 chart, same moment as card_marlena (v1/015): it opened low (the game keeps the
            # last scroll position) and was scrolled up to the top in v1/016..023 - fed in that real order.
            for ci, fr in enumerate(range(16, 24)):
                write_raw_rgb(Image.open(vid_extract / f"v1/{fr:03d}.jpg"), frames_dir / f"marlena0512_chart_{ci}.raw")
            # Daskal 02.12 (720x1560): card + the whole chart scrolled top->bottom, one session.
            # Card 62,633 / 12,457,432 / 78,863 / 454 equals the chart headers (read by eye).
            with zipfile.ZipFile(REPO / "helper_data/scans/screens_20261202_202431_f6475ca7.zip") as zf:
                dk_names = sorted(n for n in zf.namelist() if n.startswith("screens/heroes_daskal_stats_"))
                assert len(dk_names) == 15, dk_names
                for di, n in enumerate(dk_names):
                    write_raw_rgb(Image.open(io.BytesIO(zf.read(n))).convert("RGB"), frames_dir / f"daskal0212_{di:02d}.raw")
            write_raw_rgb(Image.open(vid_extract / "v1/019.jpg"), frames_dir / "stats_dialog_p2.raw")
            v1_bot_209 = Image.open(vid_extract / "v1/016.jpg").convert("RGB")
            write_raw_rgb(v1_bot_209, frames_dir / "stats_dialog_p3.raw")

            # Synthesize 16:9 BlueStacks (720x1280) bottom-scrolled HERO_STATS_DIALOG over bright hero hair
            # + translucent golden-brown alliance supply chest toast ("Получен сундук с припасами...")
            vw, vh = v1_bot_209.size
            dialog_crop = v1_bot_209.crop((int(0.03 * vw), int(0.228 * vh), int(0.97 * vw), int(0.831 * vh)))
            bs_bg = np.asarray(p_atk_169.resize((720, 1280), Image.Resampling.BILINEAR), dtype=np.float32) * 0.48
            # Simulate bright white hair silhouette behind dimmed top backdrop (like Cynthia H06 on BlueStacks)
            bs_bg[int(0.03 * 1280):int(0.13 * 1280), int(0.30 * 720):int(0.65 * 720)] = [148, 152, 160]
            bs_169_bot = Image.fromarray(np.clip(bs_bg, 0, 255).astype(np.uint8))
            dw_169 = int((0.97 - 0.03) * 720)
            dh_169 = int((0.864 - 0.130) * 1280)
            bs_169_bot.paste(dialog_crop.resize((dw_169, dh_169), Image.Resampling.BILINEAR), (int(0.03 * 720), int(0.130 * 1280)))
            write_raw_rgb(bs_169_bot, frames_dir / "bs_stats_dialog_169_bot.raw")

            bs_arr = np.asarray(bs_169_bot, dtype=np.float32).copy()
            ty0, ty1 = int(0.312 * 1280), int(0.392 * 1280)
            tx0, tx1 = int(0.06 * 720), int(0.94 * 720)
            toast_tint = np.array([152.0, 118.0, 82.0], dtype=np.float32)
            bs_arr[ty0:ty1, tx0:tx1] = 0.38 * bs_arr[ty0:ty1, tx0:tx1] + 0.62 * toast_tint
            bs_169_toast = Image.fromarray(np.clip(bs_arr, 0, 255).astype(np.uint8))
            write_raw_rgb(bs_169_toast, frames_dir / "bs_stats_dialog_169_toast.raw")

            # Write minimal Android stubs + Java E2E test runner
            stubs = tdir / "stubs"
            (stubs / "android/graphics").mkdir(parents=True)
            (stubs / "android/content/res").mkdir(parents=True)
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
            (stubs / "android/content/res/AssetManager.java").write_text(
                """package android.content.res;
import java.io.*;
public class AssetManager {
    private final File dir;
    public AssetManager(File dir) { this.dir = dir; }
    public InputStream open(String name) throws IOException { return new FileInputStream(new File(dir, name)); }
}
""",
                encoding="utf-8",
            )
            (stubs / "android/util").mkdir(parents=True, exist_ok=True)
            (stubs / "android/util/AtomicFile.java").write_text(
                """package android.util;
import java.io.*;
public class AtomicFile {
    private final File base;
    public AtomicFile(File base) { this.base = base; }
    public FileInputStream openRead() throws FileNotFoundException { return new FileInputStream(base); }
    public FileOutputStream startWrite() throws IOException { return new FileOutputStream(base); }
    public void finishWrite(FileOutputStream str) throws IOException { if (str != null) str.close(); }
    public void failWrite(FileOutputStream str) { try { if (str != null) str.close(); } catch (Exception ignored) {} }
}
""",
                encoding="utf-8",
            )
            (stubs / "android/content/Context.java").write_text(
                """package android.content;
import android.content.res.AssetManager;
import java.io.File;
public class Context {
    private final AssetManager am;
    private final File filesDir;
    public Context(File assetsDir) { this(assetsDir, assetsDir); }
    public Context(File assetsDir, File filesDir) { this.am = new AssetManager(assetsDir); this.filesDir = filesDir; }
    public Context getApplicationContext() { return this; }
    public AssetManager getAssets() { return am; }
    public File getFilesDir() { return filesDir; }
}
""",
                encoding="utf-8",
            )

            (stubs / "ru/doublejoy/asylumhelper/RouteE2ETestMain.java").write_text(
                """package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.graphics.Bitmap;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.nio.ByteBuffer;

public class RouteE2ETestMain {
    private static Bitmap loadRaw(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        DataInputStream dis = new DataInputStream(new FileInputStream(f));
        try { dis.readFully(b); } finally { dis.close(); }
        ByteBuffer bb = ByteBuffer.wrap(b);
        int w = bb.getInt();
        int h = bb.getInt();
        int[] px = new int[w * h];
        int p = 8;
        for (int i = 0; i < px.length; i++) {
            int r = b[p++] & 255;
            int g = b[p++] & 255;
            int bl = b[p++] & 255;
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | bl;
        }
        return new Bitmap(w, h, px);
    }

    // Handler-only simulations supply the source explicitly, as public step() does.
    private static Object invokeTab(java.lang.reflect.Method method, HeroInspectorEngine e, Bitmap b,
                                    SceneUiCnn.SceneResult r, String simulatedSource) throws Exception {
        java.lang.reflect.Field f=HeroInspectorEngine.class.getDeclaredField("skillFrameSource");
        f.setAccessible(true);f.set(e,simulatedSource);
        return method.invoke(e,b,r,simulatedSource);
    }
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }
    // Synthetic selection for the 1.0.59 skill walk: swap the four gold corner patches of
    // the really selected icon with those of another icon. The description is unchanged.
    static Bitmap moveSkillSelection(Bitmap b,int from,int to) throws Exception {
        java.lang.reflect.Method m=EquipmentTable.class.getDeclaredMethod("refineFiveSkillSquares",Bitmap.class);m.setAccessible(true);
        float[][] sq=(float[][])m.invoke(null,b);int w=b.getWidth(),h=b.getHeight();int[] px=new int[w*h];b.getPixels(px,0,w,0,0,w,h);int[] out=px.clone();
        int rad=Math.round(w*14f/720f);
        for(int c=0;c<4;c++){
            int sx=Math.round(sq[from][c%2==0?0:2]*w),sy=Math.round(sq[from][c<2?1:3]*h),dx=Math.round(sq[to][c%2==0?0:2]*w),dy=Math.round(sq[to][c<2?1:3]*h);
            for(int y=-rad;y<rad;y++)for(int x=-rad;x<rad;x++){out[(dy+y)*w+dx+x]=px[(sy+y)*w+sx+x];out[(sy+y)*w+sx+x]=px[(dy+y)*w+dx+x];}
        }
        return new Bitmap(w,h,out);
    }
    // Continues an already started 1.0.59 skill walk through the real dispatcher: fresh
    // sources, and after each «Значок навыка N» tap a synthetic selection of icon N. Returns
    // the first action that is neither WAIT nor an icon tap (normally the next tab, or STOP).
    static HeroInspectorEngine.PlannedAction continueSkillWalk(HeroInspectorEngine e, Bitmap b, SceneUiCnn.SceneResult r,
            HeroInspectorEngine.PlannedAction a, String src) throws Exception {
        java.lang.reflect.Field active=HeroInspectorEngine.class.getDeclaredField("skillWalkActive");active.setAccessible(true);
        if(!active.getBoolean(e))return a;
        java.lang.reflect.Field gate=HeroInspectorEngine.class.getDeclaredField("enteredThroughRoster");gate.setAccessible(true);gate.setBoolean(e,true);
        java.lang.reflect.Field phase=HeroInspectorEngine.class.getDeclaredField("subPhase");phase.setAccessible(true);phase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);
        java.lang.reflect.Method m=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);m.setAccessible(true);
        int sel=EquipmentTable.confirmedSelectedSkill(b);check(sel>=0,"Walk fixture needs one framed icon");
        Bitmap cur=b;
        for(int n=0;n<40;n++){
            if(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.startsWith("Значок навыка ")){
                checkSafeTap(a,r);int k=Integer.parseInt(a.targetLabel.substring("Значок навыка ".length()))-1;
                cur=k==sel?b:moveSkillSelection(b,sel,k);
            } else if(!HeroInspectorEngine.ACT_WAIT.equals(a.kind)) return a;
            check(!e.currentPartialHeroRecord().has("skills"),"No skills mid-walk");
            a=(HeroInspectorEngine.PlannedAction)m.invoke(e,cur,r,src+"_walk_"+n);
            if(HeroInspectorEngine.ACT_STOP.equals(a.kind))System.out.println("WALK STOP "+src+": "+a.decisionReason+" diag="+e.currentSkillDiagnostic());
        }
        throw new AssertionError("FAIL: skill walk did not end: "+a.decisionReason);
    }

    private static void checkSafeTap(HeroInspectorEngine.PlannedAction a, SceneUiCnn.SceneResult sr) {
        check(HeroInspectorEngine.ACT_TAP.equals(a.kind), "Expected TAP, got " + a.kind + " [" + a.seenSummary + "] (" + a.decisionReason + ")");
        check(!sr.isTapInsideDangerZone(a.x0, a.y0), "Tap landed inside danger zone: " + a.x0 + "," + a.y0);
    }

    /** Feeds consecutive real chart pages in scroll order; repeats the last page until the engine closes. */
    /** The p209 stat windows are composites (03.12 popup crops on another day's card). Engines fed with them
     * test geometry, occlusion and icon resolution, so their card reference is set to the windows' totals
     * (98,691 / 8,484,951 / 74,717 / 454, read by eye in the 03.12 lesson). The window == card rule itself is
     * tested on unmodified frames of one moment. */
    static void alignCardToCompositeWindows(HeroInspectorEngine e) throws Exception {
        java.lang.reflect.Field f = HeroInspectorEngine.class.getDeclaredField("cardStatTotals");
        f.setAccessible(true);
        long[] ref = (long[]) f.get(e);
        ref[0] = 98691L; ref[1] = 8484951L; ref[2] = 74717L; ref[3] = 454L;
    }

    /** Percent chart section check: total as read, verified flag, and exact rows (null = no rows expected). */
    static boolean pctSection(JSONObject obs, String title, String total, boolean verified, String[] rows) throws Exception {
        JSONArray secs = obs.optJSONArray("chart_sections");
        if (secs == null) return false;
        for (int i = 0; i < secs.length(); i++) {
            JSONObject s = secs.getJSONObject(i);
            if (!title.equals(s.optString("title"))) continue;
            JSONArray r = s.optJSONArray("rows");
            if (!total.equals(s.optString("total")) || s.optBoolean("verified", !verified) != verified || r == null) return false;
            if (rows == null) return r.length() == 0;
            if (r.length() != rows.length) return false;
            for (int k = 0; k < rows.length; k++)
                if (!rows[k].equals(r.getJSONObject(k).optString("label") + "=" + r.getJSONObject(k).optString("value"))) return false;
            return true;
        }
        return false;
    }

    static String lastChartTrace = "";
    static void chartFeed(HeroInspectorEngine e, Bitmap[] pages, String tag) {
        StringBuilder tr = new StringBuilder();
        lastChartTrace = "";
        for (int i = 0; i < pages.length + 3; i++) {
            Bitmap page = pages[Math.min(i, pages.length - 1)];
            HeroInspectorEngine.PlannedAction a = e.step(page, tag + "_" + i);
            tr.append(" || [").append(i).append("] ").append(a.kind).append(' ').append(a.decisionReason);
            lastChartTrace = tr.toString();
            if (HeroInspectorEngine.ACT_TAP.equals(a.kind)) return;
            check(HeroInspectorEngine.ACT_SWIPE.equals(a.kind), tag + " page " + i + " expected SWIPE/close, got " + a.kind + ": " + a.decisionReason);
        }
        check(false, tag + ": chart never closed");
    }

    static HeroInspectorEngine.PlannedAction landToTop(HeroInspectorEngine e, Bitmap top, Bitmap lower) {
        HeroInspectorEngine.PlannedAction a = e.step(top,"rewind_start");
        check(HeroInspectorEngine.ACT_SWIPE.equals(a.kind),"Never tap first visible before rewind");
        a=e.step(lower,"probe_moved");
        check(HeroInspectorEngine.ACT_SWIPE.equals(a.kind) && a.y1>a.y0,"Probe then seek top");
        a=e.step(top,"top_moved");
        check(HeroInspectorEngine.ACT_SWIPE.equals(a.kind),"Top needs stability");
        a=e.step(top,"top_stable1");
        // Finding 37: the return landed exactly on the pre-probe frame and the next return did not move it ->
        // one unchanged frame is the boundary here. A start inside the list (return does not land on the start
        // frame) and an ignored return still need more: Live63RosterTest on real report frames.
        check(HeroInspectorEngine.ACT_TAP.equals(a.kind),"Exact return to the start frame + one unchanged frame is the boundary");
        return a;
    }

    public static void main(String[] args) throws Exception {
        File assetsDir = new File(args[0]);
        File framesDir = new File(args[1]);
        File storeRoot = new File(args[2]);
        Context ctx = new Context(assetsDir);

        SceneUiCnn scene = SceneUiCnn.get(ctx);
        HeroIdCnn hero = HeroIdCnn.get(ctx);
        RuTextOcrCnn ocr = RuTextOcrCnn.get(ctx);

        EquipmentObservationStore eqStore = new EquipmentObservationStore(new File(storeRoot, "raw_obs"));
        VerifiedEquipmentCache eqCache = new VerifiedEquipmentCache(new File(storeRoot, "cache"));

        Bitmap fMap = loadRaw(new File(framesDir, "world_map.raw"));
        Bitmap fListInact = loadRaw(new File(framesDir, "hero_list_inactive.raw"));
        Bitmap fListAll = loadRaw(new File(framesDir, "hero_list_all.raw"));
        Bitmap fMarlena = loadRaw(new File(framesDir, "card_marlena.raw"));
        Bitmap fDaskal = loadRaw(new File(framesDir, "card_daskal_2340.raw"));
        Bitmap fPopup = loadRaw(new File(framesDir, "stat_popup.raw"));
        Bitmap fMarlena03 = loadRaw(new File(framesDir, "card_marlena_0312.raw"));
        Bitmap[] marlenaChart = new Bitmap[8];
        for (int i = 0; i < marlenaChart.length; i++) marlenaChart[i] = loadRaw(new File(framesDir, "marlena0512_chart_" + i + ".raw"));
        Bitmap[] dk0212 = new Bitmap[15];
        for (int i = 0; i < dk0212.length; i++) dk0212[i] = loadRaw(new File(framesDir, String.format("daskal0212_%02d.raw", i)));
        Bitmap fStatsDlg = loadRaw(new File(framesDir, "stats_dialog.raw"));
        Bitmap fExclDlg = loadRaw(new File(framesDir, "excl_dialog.raw"));
        Bitmap fEqUpg = loadRaw(new File(framesDir, "equip_upgrade.raw"));
        Bitmap fEqUpgLow = loadRaw(new File(framesDir, "equip_upgrade_lowres.raw"));
        Bitmap fEqMrSword2340 = loadRaw(new File(framesDir, "equip_mr_sword_2340.raw"));
        Bitmap fCard209BlurTl = loadRaw(new File(framesDir, "card_marlena_2340_blur_tl.raw"));
        Bitmap fEqBang = loadRaw(new File(framesDir, "equip_inner_bang.raw"));
        Bitmap fEqProm = loadRaw(new File(framesDir, "equip_promote.raw"));
        Bitmap fEqSsr = loadRaw(new File(framesDir, "bs_equip_ssr.raw"));
        Bitmap fEqSsrLow = loadRaw(new File(framesDir, "bs_equip_ssr_lowres.raw"));
        Bitmap fStars = loadRaw(new File(framesDir, "tab_stars.raw"));
        Bitmap fSkill = loadRaw(new File(framesDir, "tab_skill.raw"));
        Bitmap fAwaken = loadRaw(new File(framesDir, "tab_awaken.raw"));
        Bitmap fLocked = loadRaw(new File(framesDir, "locked_nikol.raw"));
        Bitmap fErr = loadRaw(new File(framesDir, "error_modal.raw"));
        Bitmap fBanner = loadRaw(new File(framesDir, "banner_griffith.raw"));
        Bitmap fConflict = loadRaw(new File(framesDir, "identity_conflict.raw"));

        // --- Safety Test A: Error Modal [1019] -> immediate ACT_STOP ---
        HeroInspectorEngine engErr = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        HeroInspectorEngine.PlannedAction aErr = engErr.step(fErr, "test:err");
        check(HeroInspectorEngine.ACT_STOP.equals(aErr.kind), "Error modal must STOP immediately");

        // --- Safety Test B: Banner-occluded header (#052 Griffith) -> OCR marks occludedByBanner=true ---
        RuTextOcrCnn.HeroNameRead bannerRead = ocr.readHeroName(fBanner);
        check(bannerRead.occludedByBanner && bannerRead.matchedHeroRu == null, "Banner occlusion must refuse OCR guess");

        // --- Full 11-Step Route Simulation (Pass 1: Cold Equipment Cache) ---
        HeroInspectorEngine eng = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);

        String[] liveSquads={"1","1","1","1","1","2","3","","2","2","3","3","","","2","3","","2","3","","","","","","","",""};
        for(int width:new int[]{360,720,1080}) for(int n=3;n<=29;n++) {
            Bitmap card=loadRaw(new File(framesDir,String.format("card_%02d_%d.raw",n,width)));
            RuTextOcrCnn.CardStatsRead read=ocr.readCardStats(card);
            String expectedLevel=n==27?"110":n==28?"76":n==29?"50":"150";
            check(expectedLevel.equals(read.level),"Live level "+n+"/"+width+" got "+read.level);
            String assignment=ocr.readCardSquad(card);
            check(liveSquads[n-3].equals(assignment),"Live squad "+n+"/"+width+" expected '"+liveSquads[n-3]+"' got '"+assignment+"'");
        }
        for(int num:new int[]{12,15,16,21,24}) {
            for(int width:new int[]{360,720,1080}) {
                Bitmap card=loadRaw(new File(framesDir,"live40_card_"+num+"_"+width+".raw"));
                RuTextOcrCnn.SquadRead observed=ocr.observeCardSquad(card);
                check("2".equals(observed.value),"Live40 squad2 must read at "+num+"/"+width);
                JSONObject evidence=observed.toJson();
                check(evidence.optInt("input_width")==width && evidence.has("mask_rows")
                    && evidence.optDouble("margin")>=6,"Exact mask/geometry/margin must be exported");
            }
            RuTextOcrCnn.SquadRead phase=ocr.observeCardSquad(loadRaw(new File(framesDir,"live40_phase_card_"+num+".raw")));
            check("2".equals(phase.value) && phase.digit.error>16f,
                "Synthetic phase must fail old cutoff but read a separated2: "+num);
            RuTextOcrCnn.SquadRead ambiguous=ocr.observeCardSquad(loadRaw(new File(framesDir,"live40_ambiguous_card_"+num+".raw")));
            // This phase formerly competed with impossible7. It is now judged
            // only against1..4, while a globally best invalid digit still vetoes.
            check("2".equals(ambiguous.value) && ambiguous.digit.margin>=6,
                "A2 must not be rejected solely for similarity to impossible7: "+num);
        }
        DigitOcr.Mask blankBadge=new DigitOcr.Mask(22,23);
        check(DigitOcr.readSingleWhite(blankBadge).value.isEmpty(),"Blank badge must not produce digit");
        DigitOcr.Mask doubleBadge=new DigitOcr.Mask(22,23);
        for(int y=3;y<18;y++) for(int x=2;x<18;x++) if(x<6 || x>11)doubleBadge.p[x*23+y]=true;
        check(DigitOcr.readSingleWhite(doubleBadge).glyphCount==2
            && DigitOcr.readSingleWhite(doubleBadge).value.isEmpty(),"Two glyphs must not be treated as squad");
        check(!RuTextOcrCnn.validHeroLevel("1150") && !RuTextOcrCnn.validHeroLevel("0")
            && !RuTextOcrCnn.validHeroLevel(""),"Malformed levels must be rejected without truncation");
        check(ocr.readCardSquad(loadRaw(new File(framesDir,"hidden_badge.raw")))==null,"Hidden badge is unknown, not absent");
        check(ocr.readCardSquad(loadRaw(new File(framesDir,"hidden_chart.raw")))==null,"Missing chart anchor is unknown");
        java.lang.reflect.Field testGate=HeroInspectorEngine.class.getDeclaredField("enteredThroughRoster");testGate.setAccessible(true);
        java.lang.reflect.Field testPhase=HeroInspectorEngine.class.getDeclaredField("subPhase");testPhase.setAccessible(true);
        Bitmap uncertainSquad=loadRaw(new File(framesDir,"retry_squad_ambiguous.raw"));
        HeroInspectorEngine retrySquad=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(retrySquad,true);
        for(int attempt=0;attempt<2;attempt++){
            HeroInspectorEngine.PlannedAction wait=retrySquad.step(uncertainSquad,"uncertain_badge");
            check(HeroInspectorEngine.ACT_WAIT.equals(wait.kind),"Ambiguous digit may wait twice without dispatch: "+attempt+" "+wait.kind+" "+wait.decisionReason);
        }
        HeroInspectorEngine.PlannedAction afterRetries=retrySquad.step(uncertainSquad,"still_uncertain");
        JSONObject unknownSquadRecord=retrySquad.currentPartialHeroRecord();
        check(!HeroInspectorEngine.ACT_WAIT.equals(afterRetries.kind) && unknownSquadRecord!=null
            && !unknownSquadRecord.has("squad_observed") && !unknownSquadRecord.has("squad")
            && unknownSquadRecord.getJSONObject("squad_observation").optInt("attempts")==3,
            "After bounded retries unknown must be exported, never clear a squad or loop");
        HeroInspectorEngine settleSquad=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(settleSquad,true);
        check(HeroInspectorEngine.ACT_WAIT.equals(settleSquad.step(uncertainSquad,"uncertain_first").kind),"First ambiguous frame must wait");
        settleSquad.step(loadRaw(new File(framesDir,"marlena_squad2.raw")),"clear_next");
        check("2".equals(settleSquad.currentPartialHeroRecord().optString("squad"))
            && settleSquad.currentPartialHeroRecord().getJSONObject("squad_observation").optInt("attempts")==2,
            "A new clear frame must recover assignment without full retries");
        java.lang.reflect.Field testScroll=HeroInspectorEngine.class.getDeclaredField("chartScrollCount");testScroll.setAccessible(true);
        java.lang.reflect.Field testName=HeroInspectorEngine.class.getDeclaredField("curHeroNameRu");testName.setAccessible(true);
        java.lang.reflect.Field testObs=HeroInspectorEngine.class.getDeclaredField("curHeroObs");testObs.setAccessible(true);
        Bitmap cleanMarlena=loadRaw(new File(framesDir,"card_03_720.raw"));
        for(boolean wrongHero:new boolean[]{false,true}) {
            HeroInspectorEngine recover=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            testGate.setBoolean(recover,true);testPhase.set(recover,HeroInspectorEngine.HeroSubPhase.STATS_CHART_SCROLL);
            testScroll.setInt(recover,4);testName.set(recover,wrongHero?"Другой":"Марлена");
            JSONObject partial=new JSONObject().put("inspection_complete",false).put("chart_pages",new JSONArray().put("old"));testObs.set(recover,partial);
            HeroInspectorEngine.PlannedAction retry=recover.step(cleanMarlena,"lost_chart");
            if(wrongHero)check(HeroInspectorEngine.ACT_STOP.equals(retry.kind),"Different hero must not reopen chart");
            else {
                check(HeroInspectorEngine.ACT_WAIT.equals(retry.kind) && !partial.has("chart_pages")
                    && !partial.optBoolean("inspection_complete"),"Lost chart must reset partial evidence and wait, not finish");
                check(recover.step(cleanMarlena,"reopen").targetLabel.equals("Кнопка диаграммы параметров"),"Same card must reopen chart");
                testScroll.setInt(recover,4);
                check(HeroInspectorEngine.ACT_STOP.equals(recover.step(cleanMarlena,"lost_again").kind),"Second loss must STOP, not loop");
            }
        }
        HeroInspectorEngine ignoredScroll=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
        Bitmap topRoster=loadRaw(new File(framesDir,"roster_top_720.raw"));
        HeroInspectorEngine.PlannedAction ignored=null;
        for(int i=0;i<5;i++) ignored=ignoredScroll.step(topRoster,"ignored_swipe");
        check(HeroInspectorEngine.ACT_STOP.equals(ignored.kind),"Ignored scroll cannot establish top");
        HeroInspectorEngine ignoredReturn=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
        ignoredReturn.step(topRoster,"probe");
        Bitmap bottomRoster=loadRaw(new File(framesDir,"roster_scrolled_720.raw"));
        Bitmap middleRoster=loadRaw(new File(framesDir,"roster_mid_synthetic_720.raw"));
        ignoredReturn.step(middleRoster,"probe_changed");
        ignoredReturn.step(middleRoster,"ignored_return1");
        check(HeroInspectorEngine.ACT_STOP.equals(ignoredReturn.step(middleRoster,"ignored_return2").kind),
            "Movement away from top cannot validate ignored return");

        HeroInspectorEngine fromBottom=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
        for(int i=0;i<3;i++) check(HeroInspectorEngine.ACT_SWIPE.equals(fromBottom.step(middleRoster,"bottom").kind),"Scrolled list must not be opened");
        fromBottom.step(topRoster,"rewind_moved");
        fromBottom.step(topRoster,"rewind_stable1");
        check(fromBottom.step(topRoster,"rewind_stable2").targetLabel.contains("Марлена"),"Matched reverse motion must rewind to actual first");
        HeroInspectorEngine unmatched=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
        for(int i=0;i<3;i++) unmatched.step(bottomRoster,"bottom");
        unmatched.step(topRoster,"unmatched_transition");
        unmatched.step(topRoster,"unmatched_stable1");
        check(HeroInspectorEngine.ACT_STOP.equals(unmatched.step(topRoster,"unmatched_stable2").kind),"Unmatched frames do not prove return direction");
        HeroInspectorEngine endless=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
        HeroInspectorEngine.PlannedAction limit=null;
        for(int i=0;i<25;i++)limit=endless.step(i%2==0?topRoster:bottomRoster,"moving_forever");
        check(HeroInspectorEngine.ACT_STOP.equals(limit.kind),"Unstable endless scroll must stop at limit");

        // Step 1: WORLD_MAP -> tap Hero button
        HeroInspectorEngine.PlannedAction s1 = eng.step(fMap, "s1");
        checkSafeTap(s1, scene.analyze(fMap));
        check(s1.y0 > 0.88f && s1.x0 < 0.25f, "Step 1 must tap bottom-left Hero nav button");

        // Step 2: HERO_LIST (inactive 'Все') -> tap 'Все' tab
        HeroInspectorEngine.PlannedAction s2 = eng.step(fListInact, "s2");
        checkSafeTap(s2, scene.analyze(fListInact));
        check(s2.y0 < 0.16f && s2.x0 < 0.28f, "Step 2 must tap top-left 'Все' filter tab");

        Bitmap liveLower=loadRaw(new File(framesDir,"hero_list_mid_synthetic.raw"));
        // Step 3: HERO_LIST (active 'Все') -> scan 4-col grid & tap top-left hero (Marlena)
        HeroInspectorEngine.PlannedAction s3 = landToTop(eng, fListAll, liveLower);
        checkSafeTap(s3, scene.analyze(fListAll));
        check(s3.targetLabel.contains("Марлена"), "Step 3 top-left hero must be Марлена, got " + s3.targetLabel);

        // Safety Test C: Identity conflict frame right after entering card -> immediate ACT_STOP!
        HeroInspectorEngine engConflict = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(engConflict, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction aConf = engConflict.step(fConflict, "c_card");
        check(HeroInspectorEngine.ACT_STOP.equals(aConf.kind) && aConf.decisionReason.contains("Конфликт"),
            "Identity mismatch between portrait and OCR must STOP, got: " + aConf.kind + " / " + aConf.decisionReason);

        // Step 4 + Step 5: Identify Marlena -> IMMEDIATELY open HERO_STATS_DIALOG (no upfront 4 stat popup taps!)
        String[] skOrder = {"attack", "health", "defense", "leadership"};
        HeroInspectorEngine.PlannedAction s6Open = eng.step(fMarlena, "s5_chart_open");
        checkSafeTap(s6Open, scene.analyze(fMarlena));
        check(s6Open.x0 > 0.88f && s6Open.y0 < 0.12f, "First action on card must tap top-right stats chart button");

        // The whole real 05.12 chart from the same moment as the card (v1/016..023, in the real scroll order).
        // Health, defense and leadership are read from the chart and equal the card, so no stat window is needed.
        // (Formerly one 03.12 attack window was fed for all four stats and accepted as health/defense/leadership.)
        chartFeed(eng, marlenaChart, "s5_chart");
        JSONObject mainObs = eng.currentPartialHeroRecord();
        JSONObject mainStats = mainObs.getJSONObject("stat_popups");
        String[] marlenaCard = {"98693", "8488243", "74732", "454"};
        for (int p = 1; p < 4; p++) {
            check(mainStats.has(skOrder[p]) && marlenaCard[p].equals(Long.toString(mainStats.getJSONObject(skOrder[p]).getLong("total")))
                && marlenaCard[p].equals(mainObs.getString(skOrder[p])),
                "05.12 chart " + skOrder[p] + " must equal the card " + marlenaCard[p] + ": " + mainStats.opt(skOrder[p]) + lastChartTrace);
        }
        // Percent sections of the same real chart. Labels are positional; the header is never replaced by the row sum.
        // Truth (read by eye on v1/016..021): «Атака героя-воина ↑» 75.5% = 30.0+12.5+2.5+0.0+20.0+0.0+10.5+0.0, the
        // «VIP 2.5%» row was split by a 1 px light line into two too-short bands and lost (7 of 8 rows, labels shifted);
        // «Общая Защита героя ↑» is 5.0% (row misread 50.6%).
        check(pctSection(mainObs, "Атака героя-воина ↑", "75.5%", true,
            new String[]{"Снаряжение=30.0%", "Бонус технологий=12.5%", "VIP=2.5%", "Оформление=0.0%", "Навык=20.0%", "Официальный=0.0%", "Бонус Ворона=10.5%", "Бонус эксклюзивного оружия=0.0%"}),
            "Attack % section with the VIP row: " + mainObs.opt("chart_sections"));
        // The row «Звездная система 5.0%» is read «506» ('%' as '6'): only the 5.0% reading adds up to the header.
        check(pctSection(mainObs, "Общая Защита героя ↑", "5.0%", true, new String[]{"Звездная система=5.0%"}),
            "Header 5.0% must not be replaced by a misread row 50.6%: " + mainObs.opt("chart_sections"));
        check(pctSection(mainObs, "Здоровье героя-воина ↑", "58.0%", true,
            new String[]{"Снаряжение=17.0%", "Бонус технологий=10.5%", "VIP=2.5%", "Оформление=0.0%", "Навык=20.0%", "Официальный=0.0%", "Бонус Ворона=8.0%", "Бонус эксклюзивного оружия=0.0%"}),
            "Complete exact section must be verified with real rows: " + mainObs.opt("chart_sections"));
        check(pctSection(mainObs, "Шанс крита ↑", "41.0%", true, new String[]{"Снаряжение=40.0%", "Бонус Ворона=1.0%"}), "Crit chance 41.0%: " + mainObs.opt("chart_sections"));
        check(HeroInspectorEngine.strictTenthsPct("41.0%") == 410L && HeroInspectorEngine.strictTenthsPct("5.06%") == -1L
            && HeroInspectorEngine.strictTenthsPct("410") == -1L && HeroInspectorEngine.strictTenthsPct("0.0%") == 0L
            && HeroInspectorEngine.strictTenthsPct("00.6%") == -1L, "strictTenthsPct");
        // '%' read as '6': «506» → {50.6, 5.0}; «5.06%» → {5.0}; an explicit strict «50.6%» is trusted alone.
        check(java.util.Arrays.equals(HeroInspectorEngine.pctCandidates10("50.6%", "506"), new long[]{506L, 50L})
            && java.util.Arrays.equals(HeroInspectorEngine.pctCandidates10("5.06%", "5.06%"), new long[]{50L})
            && java.util.Arrays.equals(HeroInspectorEngine.pctCandidates10("50.6%", "50.6%"), new long[]{506L})
            && java.util.Arrays.equals(HeroInspectorEngine.pctCandidates10("30.0%", "300"), new long[]{300L}), "pctCandidates10");
        // One-row section with header and row both «506»: 50.6 and 5.0 both add up → ambiguous, never verified as 50.6%.
        check(HeroInspectorEngine.uniqueExactPctCombination(new long[][]{{506L, 50L}, {506L, 50L}}) == null
            && java.util.Arrays.equals(HeroInspectorEngine.uniqueExactPctCombination(new long[][]{{50L}, {506L, 50L}}), new long[]{50L, 50L})
            && HeroInspectorEngine.uniqueExactPctCombination(new long[][]{{50L}, {}}) == null, "uniqueExactPctCombination");
        // Attack: the text CNN reads the «Бонус зданий» row 4585 on v1/023 as 45285 (row sum 139391 vs header 98693),
        // so the ±4 sum check correctly refuses the chart attack and the engine asks for the attack window.
        JSONObject atkCheck = mainObs.getJSONObject("stat_sum_checks").getJSONObject("attack");
        check(!mainStats.has("attack") && !atkCheck.getBoolean("accepted") && atkCheck.getLong("total") == 98693L,
            "Chart attack with a misread row must stay open: " + atkCheck + lastChartTrace);
        // No real 05.12 attack window exists. To exercise the later steps, the attack record is injected from the
        // same chart frame as read by eye (v1/023): header 98693 = card, rows 33504/9567/22148/4585/24104/30/4753/0/0
        // (sum 98691). Not an engine read; the engine's own window/card rule is checked on real frames below.
        {
            long[] atkRows = {33504L, 9567L, 22148L, 4585L, 24104L, 30L, 4753L, 0L, 0L};
            String[] atkLabels = {"Бонус уровня", "Бонус звездного уровня", "Бонус снаряжения", "Бонус зданий", "Бонус Ворона",
                "Звездная система", "Пробуждение героя", "Эксклюзивное оружие", "Выживший"};
            JSONArray rows = new JSONArray().put(new JSONObject().put("label", "Общая Атака героя").put("value", 98693L).put("conf", 1.0));
            long sum = 0L;
            for (int r = 0; r < atkRows.length; r++) { rows.put(new JSONObject().put("label", atkLabels[r]).put("value", atkRows[r]).put("conf", 1.0)); sum += atkRows[r]; }
            check(sum == 98691L, "eye-read attack rows sum");
            mainStats.put("attack", new JSONObject().put("total", 98693L).put("bonus_sum", sum).put("min_conf", 1.0)
                .put("source", "test_eye_read_chart_v1_023").put("rows", rows));
            mainObs.put("attack", "98693");
            java.lang.reflect.Field doneF = HeroInspectorEngine.class.getDeclaredField("statPopupDone");
            doneF.setAccessible(true);
            ((boolean[]) doneF.get(eng))[0] = true;
        }

        // A stat window counts only if its total equals the cross-checked card number. Real frames, fresh engines:
        // (1) same 03.12 moment, health requested but the attack window is on screen (sum-consistent, wrong stat);
        // (2) 05.12 card 98,693 + 03.12 attack window 98,691 (bonus sum 98,689): inside the ±4 sum check, 2 off the card.
        check(HeroInspectorEngine.statTotalMatchesCard(98691L, 98691L) && !HeroInspectorEngine.statTotalMatchesCard(98693L, 98691L)
            && !HeroInspectorEngine.statTotalMatchesCard(-1L, 98691L), "statTotalMatchesCard: exact equality with a known card value");
        {
            HeroInspectorEngine wrongStat = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
            landToTop(wrongStat, fListAll, liveLower);
            HeroInspectorEngine.PlannedAction wo = wrongStat.step(fMarlena03, "ws_chart_open");
            check(HeroInspectorEngine.ACT_TAP.equals(wo.kind) && wo.targetLabel.contains("диаграммы"), "03.12 card must open the chart: " + wo.decisionReason);
            check("98691".equals(wrongStat.currentPartialHeroRecord().getString("attack"))
                && "8484951".equals(wrongStat.currentPartialHeroRecord().getString("health")), "03.12 card stats: " + wrongStat.currentPartialHeroRecord());
            wrongStat.step(fStatsDlg, "ws_chart_scroll");
            checkSafeTap(wrongStat.step(fStatsDlg, "ws_chart_close"), scene.analyze(fStatsDlg));
            check(!wrongStat.currentPartialHeroRecord().getJSONObject("stat_popups").has("attack"), "05.12 chart must not settle the 03.12 attack");
            checkSafeTap(wrongStat.step(fMarlena03, "ws_open_attack"), scene.analyze(fMarlena03));
            HeroInspectorEngine.PlannedAction atkOk = wrongStat.step(fPopup, "ws_attack_window");
            check(HeroInspectorEngine.ACT_TAP.equals(atkOk.kind) && wrongStat.currentPartialHeroRecord().getJSONObject("stat_popups")
                .getJSONObject("attack").getLong("total") == 98691L, "Matching 03.12 attack window must be accepted: " + atkOk.decisionReason);
            checkSafeTap(wrongStat.step(fMarlena03, "ws_open_health"), scene.analyze(fMarlena03));
            HeroInspectorEngine.PlannedAction hpWrong = wrongStat.step(fPopup, "ws_attack_as_health");
            check(HeroInspectorEngine.ACT_WAIT.equals(hpWrong.kind) && hpWrong.decisionReason.contains("не совпал с карточкой")
                && !wrongStat.currentPartialHeroRecord().getJSONObject("stat_popups").has("health"),
                "Attack window must not be accepted as health (98691 vs card 8484951): " + hpWrong.kind + " " + hpWrong.decisionReason);
            HeroInspectorEngine.PlannedAction last = hpWrong;
            for (int r = 0; r < 4 && HeroInspectorEngine.ACT_WAIT.equals(last.kind) && wrongStat.currentPartialHeroRecord() != null; r++)
                last = wrongStat.step(fPopup, "ws_attack_as_health_" + r);
            check(wrongStat.currentPartialHeroRecord() == null && last.completedHeroRecord == null,
                "Persistent window/card mismatch must drop the hero without a record: " + last.decisionReason);

            HeroInspectorEngine nearMiss = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
            landToTop(nearMiss, fListAll, liveLower);
            nearMiss.step(fMarlena, "nm_chart_open");
            nearMiss.step(fStatsDlg, "nm_chart_scroll");
            checkSafeTap(nearMiss.step(fStatsDlg, "nm_chart_close"), scene.analyze(fStatsDlg));
            check(!nearMiss.currentPartialHeroRecord().getJSONObject("stat_popups").has("attack"), "Single chart page must leave attack open");
            checkSafeTap(nearMiss.step(fMarlena, "nm_open_attack"), scene.analyze(fMarlena));
            HeroInspectorEngine.PlannedAction near = nearMiss.step(fPopup, "nm_attack_window");
            check(HeroInspectorEngine.ACT_WAIT.equals(near.kind) && near.decisionReason.contains("не совпал с карточкой")
                && "98693".equals(nearMiss.currentPartialHeroRecord().getString("attack")),
                "Window 98691 (sum 98689, within ±4) must not overwrite card 98693: " + near.kind + " " + near.decisionReason);
        }

        // Step 7 on Marlena: Marlena has NO exclusive weapon equipped -> locateExclusiveWeaponSlot == null -> jumps straight to Step 8 (tl slot)!
        check(HeroInspectorEngine.locateExclusiveWeaponSlot(fMarlena) == null, "Marlena must NOT falsely trigger exclusive weapon slot");
        check(HeroInspectorEngine.locateExclusiveWeaponSlot(fDaskal) != null, "Daskal MUST trigger center-waist exclusive weapon slot");

        // Step 8: the real chart's equipment bonus does not resolve the 05.12 card icons (MR stars unclean), so slots are opened:
        //   - sl=0 (720p fEqUpg): recognized on Screen 1 ("зашёл, убедился, вышел") -> immediate X close!
        //   - sl=1..2 (360p fEqUpgLow): unrecognized on Screen 1 -> full fallback (! -> X -> Повысить -> X)!
        //   - sl=3 (fEqSsr): SSR item verified & closed!
        for (int sl = 0; sl < 4; sl++) {
            HeroInspectorEngine.PlannedAction openEq = eng.step(fMarlena, "s8_open_" + sl);
            checkSafeTap(openEq, scene.analyze(fMarlena));

            if (sl == 0) {
                HeroInspectorEngine.PlannedAction instantExit = eng.step(fEqMrSword2340, "s8_instant_exit_0");
                checkSafeTap(instantExit, scene.analyze(fEqMrSword2340));
                check(instantExit.targetLabel.contains("Кнопка «✕» окна снаряжения")
                    && instantExit.decisionReason.contains("сразу выхожу"),
                    "Dialog recognized by EquipmentTable must immediately tap X, got: " + instantExit.decisionReason);
            } else if (sl < 3) {
                HeroInspectorEngine.PlannedAction tapBang = eng.step(fEqUpgLow, "s8_upg_" + sl);
                checkSafeTap(tapBang, scene.analyze(fEqUpgLow));

                HeroInspectorEngine.PlannedAction closeBang = eng.step(fEqBang, "s8_bang_" + sl);
                checkSafeTap(closeBang, scene.analyze(fEqBang));

                HeroInspectorEngine.PlannedAction tapProm = eng.step(fEqUpgLow, "s8_after_bang_" + sl);
                checkSafeTap(tapProm, scene.analyze(fEqUpgLow));

                HeroInspectorEngine.PlannedAction closeEq = eng.step(fEqProm, "s8_prom_" + sl);
                checkSafeTap(closeEq, scene.analyze(fEqProm));
            } else {
                // SSR equipment dialog: full-res fEqSsr verified on Screen 1 ("зашёл, убедился, вышел")!
                HeroInspectorEngine.PlannedAction ssrInstant = eng.step(fEqSsr, "s8_ssr_instant");
                checkSafeTap(ssrInstant, scene.analyze(fEqSsr));
                check(ssrInstant.targetLabel.contains("Кнопка «✕» окна снаряжения")
                    && ssrInstant.decisionReason.contains("сразу выхожу"),
                    "Full-res BlueStacks SSR dialog must be verified on Screen 1 and immediately tap X, got: " + ssrInstant.decisionReason);
            }
        }
        // Raw EquipmentObservationStore must have recorded 4 observations AND keep maySkipOpening == false!
        check(eqStore.ids().size() == 4, "Expected 4 raw equipment observations, got " + eqStore.ids().size());
        for (String id : eqStore.ids()) {
            check(!eqStore.maySkipOpening(id), "Raw store maySkipOpening must remain false");
        }

        // Cleanup uses an explicit expectation plus the next accepted frame, not gesture success.
        HeroInspectorEngine.PlannedAction openSkill=HeroInspectorEngine.PlannedAction.tap(0.6f,0.968f,"stats","open","Вкладка «Навык»");
        HeroInspectorEngine.ScreenshotExpectation skillExpected=eng.screenshotExpectation(openSkill,fMarlena);
        HeroInspectorEngine.PlannedAction accepted=HeroInspectorEngine.PlannedAction.tap(0.8f,0.968f,"skill","next","Вкладка «Пробуждение»");
        check(eng.screenshotExpectationObserved(skillExpected,fSkill,accepted),"Skill transition must allow cleanup");
        check(!eng.screenshotExpectationObserved(skillExpected,fMarlena,accepted),"Ignored tap must retain screenshot");
        check(!eng.screenshotExpectationObserved(skillExpected,fSkill,HeroInspectorEngine.PlannedAction.stop("skill","failed read")),"Failed next step must retain screenshot");
        check(!eng.screenshotExpectationObserved(skillExpected,fSkill,HeroInspectorEngine.PlannedAction.waitSettle("skill","settling")),"WAIT must retain screenshot");
        check(!eng.screenshotExpectationObserved(skillExpected,fErr,accepted),"Error modal must retain screenshot");
        check(eng.screenshotExpectation(HeroInspectorEngine.PlannedAction.tap(0.2f,0.2f,"?","?","unknown target"),fMarlena)==null,
            "Unknown expectations must not delete anything");
        HeroInspectorEngine.PlannedAction chartSwipe=HeroInspectorEngine.PlannedAction.swipe(0.5f,0.68f,0.5f,0.34f,520,"chart","scroll","Таблица параметров (прокрутка вниз 1)");
        check(!eng.screenshotExpectationObserved(eng.screenshotExpectation(chartSwipe,fStatsDlg),fStatsDlg,accepted),
            "Unchanged chart viewport must retain screenshot");

        HeroInspectorEngine.ScreenshotExpectation innerExpected=eng.screenshotExpectation(
            HeroInspectorEngine.PlannedAction.tap(0.6f,0.4f,"equip","open inner","Кнопка «!» базовых характеристик"),fEqUpg);
        check(eng.screenshotExpectationObserved(innerExpected,fEqBang,accepted),"Expected inner stats flag must confirm cleanup");
        check(!eng.screenshotExpectationObserved(innerExpected,fEqUpg,accepted),"Same EQUIPMENT_DIALOG without inner flag must retain screenshot");

        // Pure 0-tap skill OCR: exact levels, cap, visual stars, EW and support unlock.
        String[][] skillCases = {
            {"tab_skill", "35,35,35,35,1", "3,3,3,3,1", "35", "false", "UR"},
            {"skill_daskal", "23,30,21,30,1", "4,3,3,4,1", "30", "true", "UR"},
            {"skill_joker", "8,8,8,8,0", "2,2,1,1,0", "10", "false", "UR"},
            {"skill_bella", "20,20,20,20,1", "3,3,3,3,1", "30", "false", "SSR"},
            {"skill_esh", "4,4,4,3,1", "3,3,3,3,1", "30", "false", "SSR"},
            {"skill_griffit", "5,5,5,1,1", "3,3,3,3,1", "30", "false", "SSR"},
            {"skill_hastar", "5,5,5,5,1", "3,3,3,3,1", "30", "false", "SSR"},
            {"skill_lyucius", "11,11,11,11,1", "3,3,3,3,1", "30", "false", "SSR"},
            {"skill_seliya", "15,15,12,11,1", "3,3,3,3,1", "30", "false", "SSR"},
        };
        for (String[] sc : skillCases) {
            JSONObject sk = EquipmentTable.readHeroSkillsTab(loadRaw(new File(framesDir, sc[0]+".raw")),
                ocr, Boolean.parseBoolean(sc[4]), sc[5]);
            check(sk!=null,"Null skills: "+sc[0]);
            check(sk.getJSONArray("levels").toString().equals("["+sc[1]+"]")
                && sk.getJSONArray("stars").toString().equals("["+sc[2]+"]")
                && sk.getInt("max_level") == Integer.parseInt(sc[3])
                && sk.getBoolean("slot5_unlocked") == !sc[0].equals("skill_joker"),
                "Skill OCR regression " + sc[0] + ": " + sk);
        }
        String[][] awakenCases = {{"marlena","21"},{"artur","0"},{"cynthia","1"},{"anni","1"}};
        for (String[] ac : awakenCases) {
            for (String suffix : new String[]{"", "_720"}) {
                int actual = EquipmentTable.readHeroAwakenLevel(loadRaw(new File(framesDir, "awaken_"+ac[0]+suffix+".raw")));
                check(actual == Integer.parseInt(ac[1]), "Awakening regression " + ac[0] + suffix + ": " + actual);
            }
        }
        check(EquipmentTable.readHeroAwakenLevel(fAwaken) == 21, "Marlena awaken Lv.21 got " + EquipmentTable.readHeroAwakenLevel(fAwaken));

        // The preceding reused dialog images are deliberately NOT evidence for the
        // four items. Inject coherent synthetic table records solely to exercise
        // subsequent route transitions, not as a claim about Marlena's real gear.
        java.lang.reflect.Field lvField=HeroInspectorEngine.class.getDeclaredField("curHeroSlotBadgeLevels");lvField.setAccessible(true);
        String[] syntheticLevels=(String[])lvField.get(eng);
        JSONObject syntheticSlots=eng.currentPartialHeroRecord().getJSONObject("equipment_slots");
        System.out.println("Marlena card badge levels after step 8: "+java.util.Arrays.toString(syntheticLevels));
        // The real card shows Lv.60/60/44/44; the former CNN fallback read 49 and 9 here.
        check(java.util.Arrays.equals(syntheticLevels,new String[]{"60","60","44","44"}),
            "Marlena card badges must be read exactly or not at all: "+java.util.Arrays.toString(syntheticLevels));
        for(int i=0;i<4;i++) {
            String key=new String[]{"tl","bl","tr","br"}[i], lv=syntheticLevels[i];
            EquipmentTable.EquipEntry item=null;
            for(String rar:new String[]{"SSR","UR","MR","SR","R"})for(int st=0;st<=5;st++)for(int stage=0;stage<=5;stage++){
                EquipmentTable.EquipEntry candidate=EquipmentTable.lookup(key,rar,Integer.parseInt(lv),st,stage);
                if(item==null && candidate!=null && candidate.equipped)item=candidate;
            }
            check(item!=null,"synthetic primary gear row "+key+" "+lv);
            JSONObject canonical=item.toSlotJson(lv,"dialog_table_verified");
            if(i<3)syntheticSlots.put(key,canonical);
            else {java.lang.reflect.Field detail=HeroInspectorEngine.class.getDeclaredField("curSlotDetails");detail.setAccessible(true);detail.set(eng,canonical);}
        }
        // Step 9: Hero bottom sub-tabs (Stars -> Skill -> Awaken -> back to Stats)
        HeroInspectorEngine.PlannedAction tStars = eng.step(fMarlena, "s9_to_stars");
        checkSafeTap(tStars, scene.analyze(fMarlena));
        HeroInspectorEngine.PlannedAction tSkill = eng.step(fStars, "s9_to_skill");
        checkSafeTap(tSkill, scene.analyze(fStars));
        // Regression: a high-confidence old tab must not advance the cursor or imply skills were read.
        for (int wait = 0; wait < 2; wait++) {
            HeroInspectorEngine.PlannedAction waiting = eng.step(fStars, "s9_skill_not_open_" + wait);
            check(HeroInspectorEngine.ACT_WAIT.equals(waiting.kind) && waiting.completedHeroRecord == null,
                "Wrong tab must WAIT without completing hero");
        }
        HeroInspectorEngine.PlannedAction retrySkill = eng.step(fStars, "s9_retry_skill");
        checkSafeTap(retrySkill, scene.analyze(fStars));
        check(retrySkill.targetLabel.equals("Вкладка «Навык»"), "Retry must target the pending tab, not Awaken");
        // 1.0.59: each combat skill level comes only from its own selected description.
        // The real frame shows skill 3 selected (35/35); skills 1/2/4 are synthetic selections.
        int selSkill=EquipmentTable.confirmedSelectedSkill(fSkill);
        check(java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(fSkill,null),new int[]{selSkill,35,35}),"Marlena selected description 35/35");
        HeroInspectorEngine.PlannedAction walk = null;
        for (int n = 0; n < 4; n++) {
            walk = eng.step(fSkill, "s9_skill_" + n);
            if (!HeroInspectorEngine.ACT_WAIT.equals(walk.kind)) break;
            check(!eng.currentPartialHeroRecord().has("skills"), "No skills while the selected skill is confirmed");
        }
        int[] order = new int[4]; order[0] = selSkill; for (int i = 0, j = 1; i < 4; i++) if (i != selSkill) order[j++] = i;
        for (int k = 1; k < 4; k++) {
            checkSafeTap(walk, scene.analyze(fSkill));
            check(walk.targetLabel.equals("Значок навыка " + (order[k] + 1)), "Walk selects skill " + (order[k] + 1) + ": " + walk.targetLabel + " / " + walk.decisionReason);
            Bitmap chosen = moveSkillSelection(fSkill, selSkill, order[k]);
            check(java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(chosen, null), new int[]{order[k], 35, 35}), "Synthetic selection " + order[k]);
            walk = eng.step(chosen, "s9_skill_" + k + "_a");
            check(HeroInspectorEngine.ACT_WAIT.equals(walk.kind), "Read once, wait for a second frame: " + walk.decisionReason);
            walk = eng.step(chosen, "s9_skill_" + k + "_b");
        }
        HeroInspectorEngine.PlannedAction tAwk = walk;
        checkSafeTap(tAwk, scene.analyze(fSkill));
        check(tAwk.targetLabel.equals("Вкладка «Пробуждение»"), "After the walk go to Awaken: " + tAwk.targetLabel);
        HeroInspectorEngine.PlannedAction tBackStats = eng.step(fAwaken, "s9_back_stats");
        checkSafeTap(tBackStats, scene.analyze(fAwaken));

        java.lang.reflect.Field countField=HeroInspectorEngine.class.getDeclaredField("visitedHeroCodes");countField.setAccessible(true);
        java.util.Set<String> countSet=(java.util.Set<String>)countField.get(eng);
        for(int i=0;i<31;i++)countSet.add("catalog_test_"+i);
        // Step 10: Advance to next hero via '>' arrow & emit verified hero JSON!
        HeroInspectorEngine.PlannedAction s10 = eng.step(fMarlena, "s10_next");
        checkSafeTap(s10, scene.analyze(fMarlena));
        check(s10.completedHeroRecord != null, "Completed hero record must be emitted on Step 10");
        check(HeroInspectorEngine.ACT_TAP.equals(s10.kind),"Catalog count cannot finish an owned hero");
        // Finding 41: live cleanup trigger fires once per NEW hero, not on every return to its stats card.
        check(eng.heroIdentityConfirmations()==1,"Marlena identity confirmed exactly once: "+eng.heroIdentityConfirmations());
        countSet.clear();countSet.add("H01");
        JSONObject hRec = s10.completedHeroRecord;
        check("H01".equals(hRec.getString("hero_code")) && "Марлена".equals(hRec.getString("name")),
            "Verified hero record must be H01 Марлена");
        check("4454638".equals(hRec.getString("bm")) && "150".equals(hRec.getString("level")),
            "Verified BM & Level must match exact ground truth");

        check(hRec.getJSONObject("skills").getJSONArray("levels").toString().equals("[35,35,35,35,1]")
            && hRec.getInt("awaken_level") == 21, "Step 9 must persist skill/awaken OCR");

        for(String resolution : new String[]{"360","720"}) {
            Bitmap zoyaFrame=loadRaw(new File(framesDir,"zoya_skill_"+resolution+".raw"));
            SceneUiCnn.SceneResult zoyaScene=scene.analyze(zoyaFrame);
            check("HERO_CARD_SKILL".equals(zoyaScene.scene) && zoyaScene.sceneConfidence>=.75f,
                "Zoya saved failure must now classify SKILL at "+resolution);
            JSONObject zoyaSkills=EquipmentTable.readHeroSkillsTab(zoyaFrame,ocr,false,"Зоя");
            check(zoyaSkills!=null && zoyaSkills.getJSONArray("levels").toString().equals("[24,24,24,24,1]"),
                "Zoya levels must read 24/24/24/24/1 at "+resolution+": "+zoyaSkills);
        }

        // Classification AND actual step-9 handler regression on all saved sessions.
        String[] recoveryScenes = {"SKILL","AWAKEN","LIST","STATS","SKILL","AWAKEN","LIST",
            "AWAKEN","STATS","STATS","STATS","STARS","SKILL","AWAKEN"};
        java.lang.reflect.Method tabHandler = HeroInspectorEngine.class.getDeclaredMethod(
            "handleHeroSubTabs", Bitmap.class, SceneUiCnn.SceneResult.class, String.class);
        tabHandler.setAccessible(true);
        java.lang.reflect.Field tabObs = HeroInspectorEngine.class.getDeclaredField("curHeroObs");
        tabObs.setAccessible(true);
        java.lang.reflect.Field tabName = HeroInspectorEngine.class.getDeclaredField("curHeroNameRu");
        tabName.setAccessible(true);
        java.lang.reflect.Field tabPending = HeroInspectorEngine.class.getDeclaredField("pendingHeroTab");
        tabPending.setAccessible(true);
        // Actual emulator42 failures: confirm with independent evidence, never fake CNN confidence.
        for(int width:new int[]{360,720,1080}) {
            Bitmap loading=loadRaw(new File(framesDir,"em42_loading_"+width+".raw"));
            check(HeroScreen.loadingPortrait(loading),"Unloaded portrait must be detected at "+width);
            HeroInspectorEngine cold=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(cold,true);
            for(int n=0;n<4;n++) {
                HeroInspectorEngine.PlannedAction a=cold.step(loading,"loading");
                check((n<3?HeroInspectorEngine.ACT_WAIT:HeroInspectorEngine.ACT_STOP).equals(a.kind),"Loading must wait3 then stop: "+a.decisionReason);
                check(a.completedHeroRecord==null && cold.currentPartialHeroRecord()==null,"Loading must not create a record");
            }
            HeroInspectorEngine recover=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(recover,true);
            recover.step(loading,"loading");
            HeroInspectorEngine.PlannedAction loaded=recover.step(fMarlena,"loaded");
            check(!loaded.decisionReason.contains("Конфликт") && !loaded.decisionReason.contains("загруз"),"Loaded portrait must recover: "+loaded.decisionReason);
            for(int i=1;i<=4;i++) {
                Bitmap skill=loadRaw(new File(framesDir,"em42_skill_"+i+"_"+width+".raw"));
                SceneUiCnn.SceneResult r=scene.analyze(skill);
                check("HERO_CARD_SKILL".equals(r.scene),"Emulator skill scene lost");
                check(EquipmentTable.hasStrictSkillEvidence(skill,ocr,"Гриффит"),"Strict evidence missing "+i+"/"+width);
                JSONObject sk=EquipmentTable.readHeroSkillsTab(skill,ocr,false,"Гриффит");
                check("[5,5,5,1,1]".equals(sk.getJSONArray("levels").toString()),"Emulator exact levels: "+sk);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                tabObs.set(e,new JSONObject());tabName.set(e,"Гриффит");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,e,skill,r,"em42");
                if(r.sceneConfidence<.75f) {
                    check(HeroInspectorEngine.ACT_WAIT.equals(a.kind),"Independent skill must first wait fresh frame");
                    check(!e.currentPartialHeroRecord().has("skills"),"First frame must not record skill");
                    a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,e,skill,r,"em42_repeat");
                    check(e.currentPartialHeroRecord().has("skill_tab_confirmation"),"Independent proof must be exported");
                }
                a=continueSkillWalk(e,skill,r,a,"em42_"+i+"_"+width);
                check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.contains("Характеристики"),"Must leave ownedSSR skills safely, not STOP: "+a.decisionReason);
                checkSafeTap(a,r);
                check(a.completedHeroRecord==null && HeroInspectorEngine.hasCompleteSkills(e.currentPartialHeroRecord()),"Only skill segment read, not whole hero");
                HeroInspectorEngine wrongName=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                tabObs.set(wrongName,new JSONObject());tabName.set(wrongName,"Марлена");tabPending.setInt(wrongName,2);
                SceneUiCnn.SceneResult low=new SceneUiCnn.SceneResult(r.sceneIdx,r.scene,.64f,r.runnerUpConfidence,r.sceneProbs,r.flagProbs,r.errorPlateDetected,r.helperOverlayDetected,r.boxesByClass);
                for(int n=0;n<3;n++)a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,wrongName,skill,low,"wrong_identity");
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!wrongName.currentPartialHeroRecord().has("skills"),"Different identity must not use independent confirmation");
            }
            Bitmap positive=loadRaw(new File(framesDir,"em42_skill_1_"+width+".raw"));
            SceneUiCnn.SceneResult positiveScene=scene.analyze(positive);
            for(String missing:new String[]{"badge","description","tabs"}) {
                Bitmap damaged=loadRaw(new File(framesDir,"em42_missing_"+missing+"_"+width+".raw"));
                check(!EquipmentTable.hasStrictSkillEvidence(damaged,ocr,"Гриффит"),"Missing "+missing+" must veto independent proof");
                HeroInspectorEngine negative=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                tabObs.set(negative,new JSONObject());tabName.set(negative,"Гриффит");tabPending.setInt(negative,2);
                SceneUiCnn.SceneResult low=new SceneUiCnn.SceneResult(7,"HERO_CARD_SKILL",.64f,positiveScene.runnerUpConfidence,positiveScene.sceneProbs,positiveScene.flagProbs,false,false,positiveScene.boxesByClass);
                HeroInspectorEngine.PlannedAction a=null;
                for(int n=0;n<3;n++)a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,negative,damaged,low,"missing_"+missing);
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!negative.currentPartialHeroRecord().has("skills"),"Missing evidence must stop, not record fallbackLv1");
            }
            HeroInspectorEngine unstable=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            tabObs.set(unstable,new JSONObject());tabName.set(unstable,"Гриффит");tabPending.setInt(unstable,2);
            java.lang.reflect.Field previousEvidence=HeroInspectorEngine.class.getDeclaredField("previousSkillEvidence");previousEvidence.setAccessible(true);
            SceneUiCnn.SceneResult lowSkill=new SceneUiCnn.SceneResult(7,"HERO_CARD_SKILL",.64f,positiveScene.runnerUpConfidence,positiveScene.sceneProbs,positiveScene.flagProbs,false,false,positiveScene.boxesByClass);
            for(int n=0;n<5;n++){
                previousEvidence.set(unstable,"changed_reading_"+n);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,unstable,positive,lowSkill,"unstable_readings");
                check((n<4?HeroInspectorEngine.ACT_WAIT:HeroInspectorEngine.ACT_STOP).equals(a.kind),"Changing evidence must have bounded wait");
            }
            check(!unstable.currentPartialHeroRecord().has("skills"),"Unstable evidence must not record skills");
            for(int flag:new int[]{0,1,2}) {
                float[] flags=positiveScene.flagProbs.clone();flags[flag]=1f;
                SceneUiCnn.SceneResult blocked=new SceneUiCnn.SceneResult(7,"HERO_CARD_SKILL",.64f,positiveScene.runnerUpConfidence,positiveScene.sceneProbs,flags,false,false,positiveScene.boxesByClass);
                HeroInspectorEngine negative=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                tabObs.set(negative,new JSONObject());tabName.set(negative,"Гриффит");tabPending.setInt(negative,2);
                HeroInspectorEngine.PlannedAction a=null;
                for(int n=0;n<(flag==2?HeroInspectorEngine.MAX_BANNER_WAITS+1:7);n++){
                    a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,negative,positive,blocked,"blocked");
                    check(!HeroInspectorEngine.ACT_TAP.equals(a.kind)&&!HeroInspectorEngine.ACT_BACK.equals(a.kind),"Blocked frame cannot gesture");
                }
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!negative.currentPartialHeroRecord().has("skills"),"Overlay/error/banner must veto corroboration");
            }
            Bitmap stars=loadRaw(new File(framesDir,"em42_stars_"+width+".raw"));
            check(!EquipmentTable.hasStrictSkillEvidence(stars,ocr,"Гриффит"),"Stars must not masquerade as skills");
        }
        // Live43 Celia: miniJPEG p differs from native; inject the documented native
        // class/confidence only at handler boundary. Do NOT lower global .55 or forge scene.
        for(int width:new int[]{360,720,1080}) {
            for(int image=1;image<=2;image++) {
                Bitmap b=loadRaw(new File(framesDir,"em43_celia_skill_"+image+"_"+width+".raw"));
                SceneUiCnn.SceneResult actual=scene.analyze(b);
                check("HERO_CARD_STARS".equals(actual.scene),"Celia confusion fixture changed");
                for(float confidence:new float[]{.6342909f,.6354655f,.99f}) {
                    SceneUiCnn.SceneResult nativeLike=new SceneUiCnn.SceneResult(6,"HERO_CARD_STARS",confidence,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                    HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                    tabObs.set(e,new JSONObject());tabName.set(e,"Селия");tabPending.setInt(e,2);
                    HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,e,b,nativeLike,"celia43");
                    check(HeroInspectorEngine.ACT_WAIT.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"First reading must wait/no writes");
                    a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,e,b,nativeLike,"celia43_second");
                    JSONObject obs=e.currentPartialHeroRecord();
                    // 1.0.59: the 1.0.43 «strict badge» 1080 gate is gone; the description reader
                    // is exact for this JPEG at 360/720/1080 (15/30). Skills 2..4 are synthetic
                    // selections that keep skill 1's description, hence 15 everywhere.
                    a=continueSkillWalk(e,b,nativeLike,a,"celia43_"+width+"_"+image);
                    check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.contains("Характеристики"),"Celia must finish SKILL segment: "+width+"/"+image+"/"+confidence+" strict="+EquipmentTable.strictSkillEvidenceKey(b,ocr,"Селия")+" namep="+ocr.readHeroName(b).confidence+" "+a.decisionReason);
                    checkSafeTap(a,nativeLike);
                    check("[15,15,15,15,1]".equals(obs.getJSONObject("skills").getJSONArray("levels").toString()),"Celia levels from descriptions (synthetic 2..4): "+obs.optJSONObject("skills"));
                    check(obs.getJSONObject("skills").getInt("max_level")==30 && HeroInspectorEngine.hasCompleteSkills(obs),"Celia max/completeness");
                    check(!obs.optBoolean("inspection_complete")&&a.completedHeroRecord==null,"Not full hero until stats verified");
                    JSONObject proof=obs.getJSONObject("skill_tab_confirmation");
                    check("HERO_CARD_STARS".equals(proof.getString("observed_scene"))&&proof.getInt("matching_observations")==2,"Export actual class/two observations");
                    check(Math.abs(proof.getDouble("scene_confidence")-confidence)<.00001,"Never forge confidence");
                }
                // Semantic/overlay gates cannot be overridden even with perfect image evidence.
                for(String forbidden:new String[]{"UNKNOWN","HERO_CARD_LOCKED","CITY","EQUIPMENT_DIALOG","wrong_name","wrong_pending","low_confidence","error","helper","banner","system"}) {
                    float[] flags=actual.flagProbs.clone();
                    if("banner".equals(forbidden))flags[2]=1f;
                    if("system".equals(forbidden))flags[1]=1f;
                    boolean imageCase=forbidden.equals("wrong_name")||forbidden.equals("wrong_pending")||forbidden.equals("low_confidence")||forbidden.equals("error")||forbidden.equals("helper")||forbidden.equals("banner")||forbidden.equals("system");
                    SceneUiCnn.SceneResult bad=new SceneUiCnn.SceneResult(6,imageCase?"HERO_CARD_STARS":forbidden,forbidden.equals("low_confidence")?.54f:(forbidden.equals("HERO_CARD_LOCKED")?.95f:.64f),actual.runnerUpConfidence,actual.sceneProbs,flags,forbidden.equals("error"),forbidden.equals("helper"),actual.boxesByClass);
                    HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                    tabObs.set(e,new JSONObject());tabName.set(e,forbidden.equals("wrong_name")?"Марлена":"Селия");tabPending.setInt(e,forbidden.equals("wrong_pending")?3:2);
                    HeroInspectorEngine.PlannedAction a=null;
                    // The scrolling banner has its own longer (still bounded) wait budget.
                    for(int n=0;n<(forbidden.equals("banner")?HeroInspectorEngine.MAX_BANNER_WAITS+1:7);n++) {
                        a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,e,b,bad,"negative43");
                        check(!a.kind.equals("tap")&&!a.kind.equals("back")&&a.completedHeroRecord==null,"Blocked frame cannot gesture/write during bounded wait");
                    }
                    check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"Forbidden "+forbidden+" must not read skills");
                }
                // Actual miniJPEG below .55 retains the ordinary global stabilization gate.
                if(actual.sceneConfidence<.55f) {
                    HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);
                    tabObs.set(e,new JSONObject());tabName.set(e,"Селия");tabPending.setInt(e,2);
                    HeroInspectorEngine.PlannedAction a=e.step(b,"low_global");
                    check(HeroInspectorEngine.ACT_WAIT.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"Global .55 gate must remain");
                }
            }
            for(String name:new String[]{"celia_stars","hastar_stars","missing_badge","missing_description","missing_tabs"}) {
                Bitmap b=loadRaw(new File(framesDir,"em43_"+name+"_"+width+".raw"));
                check(!EquipmentTable.hasStrictSkillEvidence(b,ocr,"Селия"),"Negative evidence "+name);
                SceneUiCnn.SceneResult actual=scene.analyze(b);
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(6,"HERO_CARD_STARS",.64f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);tabObs.set(e,new JSONObject());tabName.set(e,"Селия");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=null;for(int n=0;n<3;n++)a=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,e,b,r,"negative_image");
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"Negative image must stop: "+name);
            }
        }
        java.lang.reflect.Method analyzed=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);analyzed.setAccessible(true);
        java.lang.reflect.Field returningField=HeroInspectorEngine.class.getDeclaredField("returningToWorld");returningField.setAccessible(true);
        // Regression must cross the actual dispatcher BEFORE its locked-boundary gate,
        // not only invoke handleHeroSubTabs. Native scores explicitly injected on JPEG.
        for(int width:new int[]{360,720,1080}) {
            for(int image=1;image<=3;image++) {
                Bitmap b=loadRaw(new File(framesDir,"em44_stellar_skill_"+image+"_"+width+".raw"));
                SceneUiCnn.SceneResult actual=scene.analyze(b);
                check("HERO_CARD_LOCKED".equals(actual.scene),"Stellar saved confusion changed");
                // 1.0.59: badge digits are diagnostics only (the synthetic 1080 upscale may lack them);
                // the level comes from each selected description.
                String strictKey=EquipmentTable.strictSkillEvidenceKey(b,ocr,"Стеллар");
                if(strictKey!=null){
                    check("0:4/25:4:4:4:4".equals(strictKey),"Stellar strict levels at "+width+"/"+image);
                    check("[4,4,4,4,1]".equals(EquipmentTable.readHeroSkillsTab(b,ocr,false,"Стеллар").getJSONArray("levels").toString()),"Stellar third4 must not be11");
                } else check(width==1080,"Strict badge key only missing on the synthetic upscale");
                check(!EquipmentTable.skillsMatchStrictEvidence(new JSONObject().put("levels",new JSONArray("[4,4,11,4,1]")).put("max_level",25),"0:4/25:4:4:4:4"),"Permissive11 must not overwrite strict4");
                check(!EquipmentTable.skillsMatchStrictEvidence(new JSONObject().put("levels",new JSONArray("[4,4,4,4,1]")).put("max_level",30),"0:4/25:4:4:4:4"),"Wrong cap must not match strict evidence");
                float nativeConfidence=new float[]{.6012457f,.6032393f,.60142404f}[image-1];
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_LOCKED",nativeConfidence,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Стеллар");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"stellar_first");
                check(HeroInspectorEngine.ACT_WAIT.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills")&&!returningField.getBoolean(e),"First Stellar reading must wait, NOT locked-return");
                a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"stellar_second");
                a=continueSkillWalk(e,b,r,a,"stellar_"+width+"_"+image);
                check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.contains("Характеристики"),"Stellar dispatcher must reach skill reader: "+width+" "+a.decisionReason);
                checkSafeTap(a,r);
                JSONObject obs=e.currentPartialHeroRecord();
                check("[4,4,4,4,1]".equals(obs.getJSONObject("skills").getJSONArray("levels").toString())&&obs.getJSONObject("skills").getInt("max_level")==25,"Stellar recorded exact levels");
                check(!returningField.getBoolean(e)&&!obs.optBoolean("inspection_complete")&&a.completedHeroRecord==null,"Skill segment is not roster/full-hero success");
                check("HERO_CARD_LOCKED".equals(obs.getJSONObject("skill_tab_confirmation").getString("observed_scene")),"Keep actual LOCKED diagnostic");
                check(Math.abs(obs.getJSONObject("skill_tab_confirmation").getDouble("scene_confidence")-nativeConfidence)<.00001,"Never forge Stellar confidence");
                for(String forbidden:new String[]{"wrong_name","wrong_pending","wrong_phase","strong_locked","error","helper","system","banner","changing"}) {
                    HeroInspectorEngine bad=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(bad,true);testPhase.set(bad,forbidden.equals("wrong_phase")?HeroInspectorEngine.HeroSubPhase.SUMMARY_AND_ID:HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);
                    tabObs.set(bad,new JSONObject());tabName.set(bad,forbidden.equals("wrong_name")?"Селия":"Стеллар");tabPending.setInt(bad,forbidden.equals("wrong_pending")?1:2);
                    float[] flags=actual.flagProbs.clone();if(forbidden.equals("system"))flags[1]=1;if(forbidden.equals("banner"))flags[2]=1;
                    SceneUiCnn.SceneResult br=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_LOCKED",forbidden.equals("strong_locked")?.95f:nativeConfidence,actual.runnerUpConfidence,actual.sceneProbs,flags,forbidden.equals("error"),forbidden.equals("helper"),actual.boxesByClass);
                    java.lang.reflect.Field prev=HeroInspectorEngine.class.getDeclaredField("previousSkillEvidence");prev.setAccessible(true);
                    for(int n=0;n<(forbidden.equals("banner")?HeroInspectorEngine.MAX_BANNER_WAITS+1:5);n++) {
                        if(forbidden.equals("changing"))prev.set(bad,"different"+n);
                        a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(bad,b,br,"stellar_negative");
                    }
                    check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!bad.currentPartialHeroRecord().has("skills")&&!returningField.getBoolean(bad),"Stellar negative "+forbidden+" must STOP/no skills/no world");
                }
            }
            for(String negative:new String[]{"stellar_stars","missing_badge","missing_description","missing_tabs"}) {
                Bitmap b=loadRaw(new File(framesDir,"em44_"+negative+"_"+width+".raw"));SceneUiCnn.SceneResult actual=scene.analyze(b);
                check(!EquipmentTable.hasStrictSkillEvidence(b,ocr,"Стеллар"),"Negative Stellar strict evidence: "+negative+"/"+width+" key="+EquipmentTable.strictSkillEvidenceKey(b,ocr,"Стеллар"));
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_LOCKED",.6014f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Стеллар");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"stellar_bad_image");
                if(negative.equals("missing_badge")){ // 1.0.59: badge digits are not needed, the description is.
                    check(HeroInspectorEngine.ACT_WAIT.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"Erased badge digits only wait for a second frame: "+a.decisionReason);continue;}
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills")&&!returningField.getBoolean(e),"No independent proof must retain locked refusal: "+negative);
            }
        }
        check(EquipmentTable.agreeSkillEvidence("0:4/25:4:4:14:4","0:4/25:4:4:4:4")==null,"Conflicting native14 versus scaled4 must not become proof");
        check(EquipmentTable.agreeSkillEvidence("0:4/25:4:4:14:4",null)==null,"Missing second scale must not become proof");
        JSONObject normalWrong14=new JSONObject().put("levels",new org.json.JSONArray("[4,4,14,4,1]")).put("max_level",25);
        check(EquipmentTable.skillEvidenceConflicts(normalWrong14,new JSONObject().put("width360_key","0:4/25:4:4:4:4")),"Normal SKILL must also reject positive scaled4 versus accepted14");
        check(!EquipmentTable.skillEvidenceConflicts(normalWrong14,new JSONObject().put("native_key","0:4/25:4:4:14:4")),"Matching positive audit is not a conflict");
        for(int width:new int[]{360,720,1080}) {
            for(int image=1;image<=2;image++) {
                Bitmap b=loadRaw(new File(framesDir,"em45_grenvald_skill_"+image+"_"+width+".raw"));
                String evidence=EquipmentTable.strictSkillEvidenceKey(b,ocr,"Гренвальд");
                SceneUiCnn.SceneResult actual=scene.analyze(b);
                float confidence=image==1?.68499964f:.5911782f;
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_LOCKED",confidence,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Гренвальд");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"grenvald_first");
                // 1.0.59: the badge proof may be missing on synthetic upscales; levels come from descriptions.
                check(evidence==null?width>360:"0:3/15:3:3:3:3".equals(evidence),"Grenvald strict proof is diagnostic "+width+" "+evidence);
                check(java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(b,null),new int[]{0,3,15}),"Grenvald selected description 3/15 at "+width);
                check(HeroInspectorEngine.ACT_WAIT.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"First Grenvald must wait/no skills");
                a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"grenvald_second");
                a=continueSkillWalk(e,b,r,a,"grenvald_"+width+"_"+image);
                check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.contains("Характеристики"),"Grenvald must reach skill reader "+width+" "+a.decisionReason);checkSafeTap(a,r);
                JSONObject obs=e.currentPartialHeroRecord();
                check("[3,3,3,3,0]".equals(obs.getJSONObject("skills").getJSONArray("levels").toString())&&obs.getJSONObject("skills").getInt("max_level")==15,"Grenvald exact levels and cap");
                check(obs.getInt("skill_reader_revision")==HeroInspectorEngine.SKILL_READER_REVISION&&!HeroInspectorEngine.needsSkillRefresh(obs),"Fresh revision must be reusable");
                JSONObject audit=obs.getJSONObject("skill_read_audit");
                check(audit.getInt("input_width")==width&&audit.getJSONArray("badges").length()==4,"Export native badge audit");
                JSONObject badge=audit.getJSONArray("badges").getJSONObject(1);
                check((evidence==null||badge.getInt("strict_value")==3)&&badge.getJSONArray("native_white_mask").length()>0&&badge.has("template_reject"),"Audit must expose right-top digit and native mask");
                HeroInspectorEngine.ScreenshotExpectation expect=e.screenshotExpectation(a,b);
                check(expect!=null&&expect.retainEvidence,"Accepted skill frame MUST survive cleanup");
                check(!returningField.getBoolean(e)&&a.completedHeroRecord==null,"No full-hero/world success yet");
            }
            for(String negative:new String[]{"grenvald_banner","grenvald_stars"}) {
                Bitmap b=loadRaw(new File(framesDir,"em45_"+negative+"_"+width+".raw"));SceneUiCnn.SceneResult actual=scene.analyze(b);
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_LOCKED",.7737231f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Гренвальд");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"grenvald_negative");
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills")&&!returningField.getBoolean(e),"Banner/stars must STOP without false boundary");
                check(e.currentPartialHeroRecord().has("skill_read_audit"),"Rejected skill must retain diagnostic too");
            }
        }
        for(int width:new int[]{360,720,1080}) {
            for(int image=1;image<=3;image++) {
                Bitmap b=loadRaw(new File(framesDir,"em48_lucius_skill_"+image+"_"+width+".raw"));
                String key=EquipmentTable.strictSkillEvidenceKey(b,ocr,"Люциус");
                check("0:11/30:11:11:11:11".equals(key),"Lucius strict consistent11 at "+width+"/"+image+": "+key);
                JSONObject sk=EquipmentTable.readHeroSkillsTab(b,ocr,false,"Люциус");
                check(sk!=null && sk.getJSONArray("levels").toString().equals("[11,11,11,11,1]") && sk.getInt("max_level")==30,"Lucius exact skills, no14");
                SceneUiCnn.SceneResult actual=scene.analyze(b);
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.75526804f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Люциус");tabPending.setInt(e,2);
                HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"lucius48");
                a=continueSkillWalk(e,b,r,a,"lucius48_"+width+"_"+image);
                check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.contains("Характеристики"),"Lucius must advance safely: "+a.decisionReason);checkSafeTap(a,r);
                check(e.currentPartialHeroRecord().getJSONObject("skills").getJSONArray("levels").toString().equals("[11,11,11,11,1]"),"Dispatcher must save exact Lucius skills");
                check(a.completedHeroRecord==null&&!returningField.getBoolean(e),"Skill read is not full-route completion");
            }
            Bitmap u=loadRaw(new File(framesDir,"em48_ulfrid_skill_"+width+".raw"));
            JSONObject us=EquipmentTable.readHeroSkillsTab(u,ocr,false,"Ульфрид");
            check(us!=null && us.getInt("max_level")==1 && us.getJSONArray("levels").toString().equals("[1,1,1,1,0]")
                && us.getJSONArray("stars").toString().equals("[0,0,0,0,0]"),"Ulfrid1/1 must not invent cap10 or stars: "+us);
            check("0:1/1:1:1:1:1".equals(EquipmentTable.strictSkillEvidenceKey(u,ocr,"Ульфрид")),"Real cap1 must supply strict evidence");
        }
        for(int width:new int[]{360,720}) {
            for(int level:new int[]{12,14}) {
                Bitmap b=loadRaw(new File(framesDir,"em48_real"+level+"_"+width+".raw"));
                JSONObject sk=EquipmentTable.readHeroSkillsTab(b,ocr,false,"Люциус");
                check(sk!=null && sk.getJSONArray("levels").getInt(3)==level,"True pasted"+level+" must not become11: "+sk);
            }
            for(String negative:new String[]{"badge","description","tabs","name","wrong_hero"}) {
                String path=negative.equals("wrong_hero")?"em48_lucius_skill_1_"+width+".raw":"em48_missing_"+negative+"_"+width+".raw";
                Bitmap b=loadRaw(new File(framesDir,path));
                if(!negative.equals("name")&&!negative.equals("wrong_hero"))check(!EquipmentTable.hasStrictSkillEvidence(b,ocr,"Люциус"),"Missing evidence cannot become11: "+negative);
                SceneUiCnn.SceneResult actual=scene.analyze(b);
                // Low confidence exercises strict identity+tab+badge corroboration.
                SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.70f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,negative.equals("wrong_hero")?"Марлена":"Люциус");tabPending.setInt(e,2);
                // One repeated source: never two independent observations, so a bounded STOP.
                HeroInspectorEngine.PlannedAction a=null;for(int n=0;n<12;n++){a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"lucius48_negative");check(!HeroInspectorEngine.ACT_TAP.equals(a.kind),"Repeated source never taps: "+negative);if(HeroInspectorEngine.ACT_STOP.equals(a.kind))break;}
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"Lucius negative must stop: "+negative+"/"+width);
            }
        }
        // Binary165 native masks cannot reconstruct RGB185/205: replay only the
        // preserved digit band and prove its contaminated wrong14 stays rejected.
        JSONObject masks=new JSONObject(new String(java.nio.file.Files.readAllBytes(new File(framesDir,"native48.json").toPath()),"UTF-8"));
        java.lang.reflect.Method matchMask=EquipmentTable.class.getDeclaredMethod("matchSkillLvInk",boolean[].class,int.class,int.class,String.class,float[].class);matchMask.setAccessible(true);
        check(masks.getJSONArray("frames").length()==3,"Three independent STOP diagnostics retained");
        for(int n=0;n<3;n++) {
            JSONObject badge=masks.getJSONArray("frames").getJSONObject(n).getJSONObject("diagnostic").getJSONArray("badges").getJSONObject(3);
            check(badge.getInt("strict_value")==-1 && badge.getDouble("template_reject")>25,"Do not waive old native rejection");
            JSONArray rows=badge.getJSONArray("native_white_mask");
            // Native square108: band(.525,.10)-(.835,.24), mask origin(.16,.045).
            boolean[] band=new boolean[33*15];for(int y=0;y<15;y++)for(int x=0;x<33;x++)band[y*33+x]=rows.getString(y+6).charAt(x+40)=='1';
            float[] quality=new float[1];String candidate=(String)matchMask.invoke(null,band,33,15,"digits_only",quality);
            check("14".equals(candidate)&&quality[0]>25,"Native artwork wrong14 must fail stricter18, not be accepted");
        }
        JSONObject rev3=new JSONObject().put("skill_reader_revision",3).put("skills",new JSONObject());
        check(HeroInspectorEngine.needsSkillRefresh(rev3),"All revision3 skills must reread, including old inferred cap10");

        { //49 real manual JPEG -> 1.0.59 skill walk: every level only from its own selected description.
            Bitmap start=loadRaw(new File(framesDir,"em49_start.raw"));
            Bitmap sel1=loadRaw(new File(framesDir,"em49_sel1.raw")),sel2=loadRaw(new File(framesDir,"em49_sel2.raw"));
            Bitmap chosen=loadRaw(new File(framesDir,"em49_selected4_720.raw")),blank1=loadRaw(new File(framesDir,"em49_sel1_blank.raw"));
            check(EquipmentTable.confirmedSelectedSkill(start)==2,"Original selected3 is not selected4 despite same Lv11");
            check(java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(start,null),new int[]{2,11,30}),"Actual49 selected3 description Lv.11/30");
            check(java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(sel1,null),new int[]{0,11,30})&&java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(sel2,null),new int[]{1,11,30}),"Synthetic selections 1/2");
            for(int width:new int[]{360,720,1080}) {
                Bitmap w=loadRaw(new File(framesDir,"em49_selected4_"+width+".raw"));
                check(EquipmentTable.confirmedSelectedSkill(w)==3,"Four-corner selector "+width);
                int[] r=EquipmentTable.readSelectedSkillLevel(w,null);
                check(r==null||java.util.Arrays.equals(r,new int[]{3,11,30}),"Selected4 reads 11/30 or nothing at "+width+": "+java.util.Arrays.toString(r));
                if(width>=720)check(r!=null,"Selected4 readable at "+width);
            }
            check(EquipmentTable.readSelectedSkillLevel(loadRaw(new File(framesDir,"em49_missing_center.raw")),null)==null,"Erased description gives no level");
            // Stars under the icon are not a level source: the description still reads 11/30.
            check(java.util.Arrays.equals(EquipmentTable.readSelectedSkillLevel(loadRaw(new File(framesDir,"em49_missing_stars.raw")),null),new int[]{3,11,30}),"Erased stars do not change the description level");
            check(EquipmentTable.readSelectedSkillLevel(blank1,null)==null,"Erased description gives no level");
            int[] leading=EquipmentTable.readSelectedSkillLevel(loadRaw(new File(framesDir,"em49_missing_leading.raw")),null);
            check(leading==null||leading[1]==12,"Pasted Cynthia description is read as its own 12, never truncated 2: "+java.util.Arrays.toString(leading));
            for(String overlay:new String[]{"selected2_overlay","selected4_overlay"})check(EquipmentTable.confirmedSelectedSkill(loadRaw(new File(framesDir,"em49_"+overlay+".raw")))==-1,"Occluded corners never default to slot0");
            SceneUiCnn.SceneResult actual=scene.analyze(start);
            SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.80f,actual.runnerUpConfidence,actual.sceneProbs,new float[actual.flagProbs.length],false,false,actual.boxesByClass);
            for(String mode:new String[]{"success","ignored","duplicate","changing","blank","helper","banner","system","wrong_hero","wrong_scene","danger","stars_scene"}) {
                HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Люциус");tabPending.setInt(e,2);
                SceneUiCnn.SceneResult rr0=r;
                if(mode.equals("danger")) {
                    java.util.Map<String,java.util.List<SceneUiCnn.UiBox>> boxes=new java.util.HashMap<String,java.util.List<SceneUiCnn.UiBox>>(r.boxesByClass);
                    boxes.put("danger_bottom_spend_btn",java.util.Collections.singletonList(new SceneUiCnn.UiBox("danger_bottom_spend_btn",1f,0f,.08f,.25f,.25f)));
                    rr0=new SceneUiCnn.SceneResult(r.sceneIdx,r.scene,.8f,r.runnerUpConfidence,r.sceneProbs,r.flagProbs,false,false,boxes);
                }
                HeroInspectorEngine.PlannedAction a=null;
                for(int n=0;n<3;n++){a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,start,rr0,"walk_start_"+n);if(!HeroInspectorEngine.ACT_WAIT.equals(a.kind))break;check(!e.currentPartialHeroRecord().has("skills"),"No skills while confirming skill 3");}
                if(mode.equals("danger")){check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills"),"Danger zone vetoes the skill icon tap: "+a.decisionReason);continue;}
                check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.equals("Значок навыка 1"),"Skill 3 (already selected) read first, then select skill 1: "+a.decisionReason);checkSafeTap(a,r);
                check(a.x0<.25f&&a.y0<.25f&&!e.currentPartialHeroRecord().has("skills"),"Top-left icon, no upgrade/arrow taps, no premature skills");
                if(mode.equals("success")) {
                    Bitmap[] next={sel1,sel2,chosen};String[] label={"Значок навыка 2","Значок навыка 4",null};
                    for(int k=0;k<3;k++) {
                        a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,next[k],r,"walk_"+k+"_a");check(HeroInspectorEngine.ACT_WAIT.equals(a.kind),"First description read waits "+k+": "+a.decisionReason);
                        check(e.screenshotExpectation(a,next[k])==null,"Skill frames are never pruned as confirmed");
                        a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,next[k],r,"walk_"+k+"_b");
                        if(label[k]!=null){check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.equals(label[k]),"Next icon "+label[k]+": "+a.decisionReason);checkSafeTap(a,r);check(e.screenshotExpectation(a,next[k])==null,"Icon tap has no guessed expectation");}
                    }
                    check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.startsWith("Вкладка «"),"All four read, leave the skill tab: "+a.decisionReason);
                    JSONObject obs=e.currentPartialHeroRecord();
                    check(obs.getJSONObject("skills").getJSONArray("levels").toString().equals("[11,11,11,11,1]")&&obs.getJSONObject("skills").getInt("max_level")==30&&obs.getInt("skill_reader_revision")==HeroInspectorEngine.SKILL_READER_REVISION,"Exact walk skills "+obs.optJSONObject("skills"));
                    check(obs.getJSONArray("skill_level_reads").length()==8,"Two reads per skill kept");
                    check(a.completedHeroRecord==null&&!returningField.getBoolean(e),"Skill segment is not a full hero");
                    continue;
                }
                for(int n=0;n<(mode.equals("banner")?HeroInspectorEngine.MAX_BANNER_WAITS+2:14);n++) {
                    Bitmap image=mode.equals("ignored")?start:mode.equals("blank")?blank1:(mode.equals("changing")&&n%2==1)?start:sel1;
                    SceneUiCnn.SceneResult rr=r;
                    if(mode.equals("helper")||mode.equals("banner")||mode.equals("system")) {
                        float[] flags=new float[r.flagProbs.length];if(mode.equals("banner"))flags[2]=1;if(mode.equals("system"))flags[0]=1;
                        rr=new SceneUiCnn.SceneResult(r.sceneIdx,r.scene,.80f,r.runnerUpConfidence,r.sceneProbs,flags,false,mode.equals("helper"),r.boxesByClass);
                    }
                    if(mode.equals("wrong_hero"))tabName.set(e,"Марлена");
                    if(mode.equals("wrong_scene"))rr=new SceneUiCnn.SceneResult(r.sceneIdx,"EQUIPMENT_DIALOG",.95f,r.runnerUpConfidence,r.sceneProbs,r.flagProbs,false,false,r.boxesByClass);
                    if(mode.equals("stars_scene"))rr=new SceneUiCnn.SceneResult(r.sceneIdx,"HERO_CARD_STARS",.95f,r.runnerUpConfidence,r.sceneProbs,r.flagProbs,false,false,r.boxesByClass);
                    a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,image,rr,mode.equals("duplicate")?"walk_dup":"walk_fresh_"+n);
                    if(mode.equals("stars_scene")&&HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.equals("Значок навыка 2"))break;
                    if(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.equals("Значок навыка 1")){checkSafeTap(a,r);continue;}
                    if(!HeroInspectorEngine.ACT_WAIT.equals(a.kind))break;
                    check(!e.currentPartialHeroRecord().has("skills"),"WAIT cannot expose unconfirmed skills");
                }
                if(mode.equals("stars_scene"))check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.equals("Значок навыка 2"),"192x256 STARS label on the open «Навык» (Бестар 11.12) does not stall the walk: "+a.decisionReason);
                else check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills")&&!e.currentPartialHeroRecord().optBoolean("inspection_complete",true),"Bounded walk must STOP without skills: "+mode+" "+a.decisionReason);
                check(a.completedHeroRecord==null&&!returningField.getBoolean(e),"Walk is not full hero/roster success");
            }
        }

        for(int width:new int[]{360,720,1080})for(int image=1;image<=2;image++) {
            Bitmap b=loadRaw(new File(framesDir,"em46_khastar_skill_"+image+"_"+width+".raw"));
            SceneUiCnn.SceneResult actual=scene.analyze(b);
            float confidence=image==1?.663563f:.6472311f;
            SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",confidence,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
            HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Хастар");tabPending.setInt(e,2);
            HeroInspectorEngine.PlannedAction a=null;
            for(int n=0;n<3;n++) {
                a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"khastar46_simulated_frame_"+n);
                if(!HeroInspectorEngine.ACT_WAIT.equals(a.kind))break;
                check(!e.currentPartialHeroRecord().has("skills"),"No Khastar skills before second confirmation");
            }
            JSONObject diagnostic=e.currentSkillDiagnostic();
            check(diagnostic!=null&&diagnostic.has("identity_reason")&&diagnostic.getJSONArray("badges").length()==4,"Preconfirmation diagnostic survives all decisions");
            if(width==1080 && HeroInspectorEngine.ACT_STOP.equals(a.kind)) {
                check(!e.currentPartialHeroRecord().has("skills")&&!returningField.getBoolean(e),"Synthetic unreadable1080 fail closed");continue;
            }
            a=continueSkillWalk(e,b,r,a,"khastar46_"+width+"_"+image);
            check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&a.targetLabel.contains("Характеристики"),"Khastar must reach skill reader "+width+" "+a.decisionReason);checkSafeTap(a,r);
            check("[5,5,5,5,1]".equals(e.currentPartialHeroRecord().getJSONObject("skills").getJSONArray("levels").toString()),"No default1 in Khastar badge");
            check(e.currentPartialHeroRecord().getJSONObject("skills").getInt("max_level")==30,"Khastar cap30");
            boolean nativeName="native_name".equals(diagnostic.optString("identity_reason"));
            check(diagnostic.getBoolean("identity_confirmed")&&(nativeName?diagnostic.getDouble("name_confidence")>=.90:diagnostic.getDouble("name320_confidence")>=.90),"Name threshold NOT lowered: "+diagnostic.optString("identity_reason"));
            check(nativeName||diagnostic.getDouble("portrait_confidence")>=.92,"Fresh independent portrait required for the scaled name");
            check(e.screenshotExpectation(a,b).retainEvidence,"Keep accepted Khastar image");
            check(!returningField.getBoolean(e)&&a.completedHeroRecord==null,"No false full hero/world");
            System.out.println("KHASTAR "+image+"/"+width+": verified levels5/5/5/5/1 cap30 + identity + retention");
        }
        for(String negative:new String[]{"badge","name","wrong_hero"}) {
            Bitmap b=loadRaw(new File(framesDir,negative.equals("wrong_hero")?"em46_khastar_skill_1_360.raw":"em46_missing_"+negative+".raw"));
            if(negative.equals("badge"))check(EquipmentTable.readHeroSkillsTab(b,ocr,false,"Хастар")==null,"Erased ordinary badge must NOT default to1");
            SceneUiCnn.SceneResult actual=scene.analyze(b);
            SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.663563f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
            HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,negative.equals("wrong_hero")?"Марлена":"Хастар");tabPending.setInt(e,2);
            // A repeated source never gives two independent observations (1.0.59: the erased
            // badge itself is no longer a reason to stop, the description is the level source).
            HeroInspectorEngine.PlannedAction a=null;for(int n=0;n<12;n++){a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"khastar_negative");check(!HeroInspectorEngine.ACT_TAP.equals(a.kind),"Repeated source never taps "+negative);if(HeroInspectorEngine.ACT_STOP.equals(a.kind))break;}
            check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&!e.currentPartialHeroRecord().has("skills")&&!returningField.getBoolean(e),"Negative Khastar must STOP "+negative);
            JSONObject diagnostic=e.currentSkillDiagnostic();check(diagnostic!=null&&diagnostic.has("name_raw")&&diagnostic.has("badges"),"Failure audit outside verified data "+negative);
            diagnostic.put("mutation",true);check(!e.currentSkillDiagnostic().has("mutation"),"Diagnostic accessor must return detached copy");
        }
        { // A high-confidence normal scene cannot turn an erased badge into Lv.1.
            Bitmap b=loadRaw(new File(framesDir,"em46_missing_badge.raw"));SceneUiCnn.SceneResult actual=scene.analyze(b);
            SceneUiCnn.SceneResult r=new SceneUiCnn.SceneResult(actual.sceneIdx,"HERO_CARD_SKILL",.99f,actual.runnerUpConfidence,actual.sceneProbs,actual.flagProbs,false,false,actual.boxesByClass);
            HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);testGate.setBoolean(e,true);testPhase.set(e,HeroInspectorEngine.HeroSubPhase.HERO_SUBTABS);tabObs.set(e,new JSONObject());tabName.set(e,"Хастар");tabPending.setInt(e,2);
            HeroInspectorEngine.PlannedAction a=(HeroInspectorEngine.PlannedAction)analyzed.invoke(e,b,r,"strong_normal_erased_badge");
            // 1.0.59: the badge digit is not read at all; levels come from descriptions, never default1.
            a=continueSkillWalk(e,b,r,a,"strong_normal_erased_badge");
            JSONObject got=e.currentPartialHeroRecord().optJSONObject("skills");
            check(HeroInspectorEngine.ACT_STOP.equals(a.kind)?got==null:(got!=null&&"[5,5,5,5,1]".equals(got.getJSONArray("levels").toString())),"Erased badge never records default1: "+a.decisionReason+" "+got);
            check(e.currentSkillDiagnostic()!=null,"Strong scene rejection also retains diagnostics");
        }
        for(int n=3;n<=29;n++)check(!HeroScreen.loadingPortrait(loadRaw(new File(framesDir,String.format("card_%02d_720.raw",n)))),"Real loaded hero mistaken for loading: "+n);
        check(!EquipmentTable.hasStrictSkillEvidence(fLocked,ocr,"Гриффит")
            && !EquipmentTable.hasStrictSkillEvidence(fErr,ocr,"Гриффит")
            && !EquipmentTable.hasStrictSkillEvidence(fBanner,ocr,"Гриффит"),"Locked/error/banner must not supply independent skill evidence");
        for (int width : new int[]{360,720}) {
            for (int i=0; i<recoveryScenes.length; i++) {
                Bitmap frame=loadRaw(new File(framesDir,"recovery35_"+i+"_"+width+".raw"));
                SceneUiCnn.SceneResult result=scene.analyze(frame);
                String expected="LIST".equals(recoveryScenes[i]) ? "HERO_LIST" : "HERO_CARD_"+recoveryScenes[i];
                check(expected.equals(result.scene) && result.sceneConfidence>=.75f,
                    "Saved35 frame "+i+" at "+width+" expected "+expected+", got "+result.scene+" p="+result.sceneConfidence);
                if (i==1 || i==5 || i==13) check(result.sceneConfidence>=.90f,"Arthur awakening needs recovery margin");
            }
            for (int[] session : new int[][]{{0,1},{4,5},{12,13}}) {
                HeroInspectorEngine tabEngine=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                tabObs.set(tabEngine,new JSONObject());
                tabName.set(tabEngine,"Артур");
                int[] sequence={10,11,session[0],session[1]};
                String[] targets={"Звёзды","Навык","Пробуждение","Характеристики"};
                for (int i=0;i<sequence.length;i++) {
                    Bitmap frame=loadRaw(new File(framesDir,"recovery35_"+sequence[i]+"_"+width+".raw"));
                    SceneUiCnn.SceneResult result=scene.analyze(frame);
                    HeroInspectorEngine.PlannedAction action=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,
                        tabEngine,frame,result,"recovery35");
                    if(i==2)action=continueSkillWalk(tabEngine,frame,result,action,"recovery35_"+session[0]+"_"+width);
                    checkSafeTap(action,result);
                    check(action.targetLabel.equals("Вкладка «"+targets[i]+"»"),
                        "Arthur step9 must continue to "+targets[i]+", got "+action.decisionReason);
                    check(action.completedHeroRecord==null,"Tab segment must not fake a completed full sweep");
                }
                check(tabEngine.currentPartialHeroRecord().getInt("awaken_level")==0,"Arthur awaken Lv0 must be read");
                check(HeroInspectorEngine.hasCompleteSkills(tabEngine.currentPartialHeroRecord()),"Arthur skills must remain complete");
                // Real Arthur levels 25/30/25/30. The selected description must match its slot;
                // the other skills are synthetic selections keeping that description.
                int[] sel=EquipmentTable.readSelectedSkillLevel(loadRaw(new File(framesDir,"recovery35_"+session[0]+"_"+width+".raw")),null);
                check(sel!=null&&sel[2]==30&&sel[1]==new int[]{25,30,25,30}[sel[0]],"Arthur selected description matches the real level of its slot: "+java.util.Arrays.toString(sel));
                check(tabEngine.currentPartialHeroRecord().getJSONObject("skills").getJSONArray("levels")
                    .toString().equals("["+sel[1]+","+sel[1]+","+sel[1]+","+sel[1]+",1]"),"Arthur skill levels from descriptions");
            }
        }
        // Do NOT fix recovery by lowering thresholds or accepting the expected class blindly.
        Bitmap arthurAwaken=loadRaw(new File(framesDir,"recovery35_13_360.raw"));
        SceneUiCnn.SceneResult realAwaken=scene.analyze(arthurAwaken);
        for (float confidence : new float[]{.70f,.74999f}) {
            HeroInspectorEngine lowEngine=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            tabObs.set(lowEngine,new JSONObject()); tabName.set(lowEngine,"Артур"); tabPending.setInt(lowEngine,3);
            SceneUiCnn.SceneResult low=new SceneUiCnn.SceneResult(realAwaken.sceneIdx,realAwaken.scene,
                confidence,realAwaken.runnerUpConfidence,realAwaken.sceneProbs,realAwaken.flagProbs,
                realAwaken.errorPlateDetected,realAwaken.helperOverlayDetected,realAwaken.boxesByClass);
            // Finding 43: this real Arthur frame carries the structural awaken proof (4th tab active + «Lv.0»).
            // Re-reading ONE capture is never a second observation: bounded waits, then STOP, nothing recorded.
            for(int attempt=0;attempt<5;attempt++) {
                HeroInspectorEngine.PlannedAction action=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,
                    lowEngine,arthurAwaken,low,"low-confidence");
                check((attempt<4 ? HeroInspectorEngine.ACT_WAIT : HeroInspectorEngine.ACT_STOP).equals(action.kind),
                    "Low-confidence expected scene from one capture must wait (bounded) then STOP without tapping");
                check(action.decisionReason.contains(Float.toString(confidence)) && action.decisionReason.contains("0.75"),
                    "Diagnostic must preserve exact confidence and threshold");
                check(action.completedHeroRecord==null && !lowEngine.currentPartialHeroRecord().has("awaken_level"),
                    "Unconfirmed tab must not record awakening or complete hero");
            }
            // Two independent captures with the same structural proof confirm the tab; the model's low
            // confidence is recorded verbatim and the 0.75 threshold is unchanged.
            HeroInspectorEngine twoEngine=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            tabObs.set(twoEngine,new JSONObject()); tabName.set(twoEngine,"Артур"); tabPending.setInt(twoEngine,3);
            HeroInspectorEngine.PlannedAction first=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,
                twoEngine,arthurAwaken,low,"capture-a");
            check(HeroInspectorEngine.ACT_WAIT.equals(first.kind)&&first.decisionReason.contains("(1/2)")
                &&first.decisionReason.contains(Float.toString(confidence)),"First structural awaken proof waits: "+first.decisionReason);
            HeroInspectorEngine.PlannedAction second=(HeroInspectorEngine.PlannedAction)invokeTab(tabHandler,
                twoEngine,arthurAwaken,low,"capture-b");
            JSONObject twoRec=twoEngine.currentPartialHeroRecord();
            check("tap".equals(second.kind)&&String.valueOf(second.targetLabel).contains("Характеристики"),
                "Second independent structural proof proceeds to stats: "+second.kind+" "+second.decisionReason);
            check(twoRec.getInt("awaken_level")==0&&twoRec.getJSONObject("awaken_tab_confirmation").getInt("matching_observations")==2
                &&Math.abs(twoRec.getJSONObject("awaken_tab_confirmation").getDouble("scene_confidence")-confidence)<1e-6
                &&twoRec.getJSONObject("awaken_tab_confirmation").getDouble("scene_threshold")==0.75,
                "Structural awaken confirmation records Lv0 and the real low model confidence");
        }

        // Structural completeness, cached-sum policy and actual chart acceptance share the explicit <=4 rounding rule.
        check(HeroInspectorEngine.hasCompleteSkills(hRec), "Known full skills must validate");
        JSONObject incompleteSkills = new JSONObject(hRec.toString());
        incompleteSkills.getJSONObject("skills").put("levels", new JSONArray().put(35));
        check(!HeroInspectorEngine.hasCompleteSkills(incompleteSkills), "Malformed skills must not enable warm skip");
        for (int delta : new int[]{-10,-5,-4,-3,-2,-1,0,1,2,3,4,5,10}) {
            JSONObject sums = new JSONObject(hRec.toString());
            JSONObject hp = sums.getJSONObject("stat_popups").getJSONObject("health");
            hp.put("bonus_sum", hp.getLong("total") - delta);
            check(HeroInspectorEngine.hasVerifiedStatSums(sums) == (Math.abs(delta) <= 4), "Cache sum tolerance delta=" + delta);
        }
        java.lang.reflect.Field obsField = HeroInspectorEngine.class.getDeclaredField("curHeroObs");
        obsField.setAccessible(true);
        java.lang.reflect.Method populateChart = HeroInspectorEngine.class.getDeclaredMethod(
            "populateVerifiedStatPopupsFromChart", JSONArray.class, String.class);
        populateChart.setAccessible(true);
        JSONObject hpSource = hRec.getJSONObject("stat_popups").getJSONObject("health");
        long sumHp = hpSource.getLong("bonus_sum");
        for (int delta : new int[]{-10,-5,-4,-3,-2,-1,0,1,2,3,4,5,10}) {
            HeroInspectorEngine toleranceEngine = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
            JSONObject obs = new JSONObject().put("stat_popups",new JSONObject()).put("health",Long.toString(sumHp));
            obsField.set(toleranceEngine,obs);
            JSONArray rows = new JSONArray();
            JSONArray originalRows = hpSource.getJSONArray("rows");
            for(int i=1;i<originalRows.length();i++) rows.put(new JSONObject(originalRows.getJSONObject(i).toString()));
            JSONObject sec = new JSONObject().put("title","Общее Здоровье героя")
                .put("raw_total",Long.toString(sumHp+delta)).put("total",Long.toString(sumHp+delta)).put("rows",rows);
            // The card shows the same total as the chart header, as on a consistent screen.
            java.lang.reflect.Field cardRefF = HeroInspectorEngine.class.getDeclaredField("cardStatTotals");
            cardRefF.setAccessible(true);
            ((long[]) cardRefF.get(toleranceEngine))[1] = sumHp + delta;
            populateChart.invoke(toleranceEngine,new JSONArray().put(sec),"tolerance_test");
            check(obs.getJSONObject("stat_popups").has("health") == (Math.abs(delta)<=4),
                "Chart must reject >4 even when card total happens to match sum: delta="+delta);
            JSONObject checkSum=obs.getJSONObject("stat_sum_checks").getJSONObject("health");
            check(checkSum.getLong("difference")==delta && checkSum.getLong("original_difference")==delta
                && checkSum.getLong("total")==sumHp+delta && checkSum.getLong("bonus_sum")==sumHp
                && checkSum.getLong("tolerance")==4 && checkSum.getBoolean("accepted")== (Math.abs(delta)<=4),
                "Raw totals/sums/differences must remain unchanged for accepted and rejected rounding cases");
        }
        // Chart header within ±4 of the rows but not equal to the card (or no card value) must not settle the stat.
        for (long cardOffset : new long[]{1L, -1L, Long.MIN_VALUE}) {
            HeroInspectorEngine cardEngine = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
            JSONObject obs = new JSONObject().put("stat_popups",new JSONObject()).put("health",Long.toString(sumHp + 2));
            obsField.set(cardEngine,obs);
            java.lang.reflect.Field cardRefF = HeroInspectorEngine.class.getDeclaredField("cardStatTotals");
            cardRefF.setAccessible(true);
            if (cardOffset != Long.MIN_VALUE) ((long[]) cardRefF.get(cardEngine))[1] = sumHp + 2 + cardOffset;
            JSONArray rows = new JSONArray();
            JSONArray originalRows = hpSource.getJSONArray("rows");
            for(int i=1;i<originalRows.length();i++) rows.put(new JSONObject(originalRows.getJSONObject(i).toString()));
            JSONObject sec = new JSONObject().put("title","Общее Здоровье героя")
                .put("raw_total",Long.toString(sumHp+2)).put("total",Long.toString(sumHp+2)).put("rows",rows);
            populateChart.invoke(cardEngine,new JSONArray().put(sec),"card_mismatch_test");
            check(!obs.getJSONObject("stat_popups").has("health")
                && obs.getJSONObject("stat_sum_checks").getJSONObject("health").getBoolean("accepted")
                && Long.toString(sumHp + 2).equals(obs.getString("health")),
                "Chart header passing ±4 but differing from the card (offset " + cardOffset + ") must stay open: " + obs);
        }

        // Failure diagnostics must report arithmetic, not invent overlap or alter values.
        for (int delta : new int[]{-5,-4,-3,0,3,4,5}) {
            JSONObject sumCheck=new JSONObject().put("total",100).put("bonus_sum",100-delta)
                .put("difference",delta).put("source","stat_popup");
            String failure=HeroInspectorEngine.describeStatSumFailure(sumCheck,"Здоровье");
            if(Math.abs(delta)<=4) check(failure==null,"Accepted rounding must not produce a failure message");
            else check(failure!=null && failure.contains("итог 100") && failure.contains("бонусов "+(100-delta))
                && failure.contains("разница "+(delta>0?"+":"")+delta) && failure.contains("±4")
                && !failure.contains("перекрытие"),"Failure must expose exact numbers and tolerance: "+failure);
            check(sumCheck.getInt("total")==100 && sumCheck.getInt("difference")==delta,
                "Formatting diagnostics must not modify raw observations");
        }
        check(HeroInspectorEngine.describeStatSumFailure(null,"Здоровье")==null,"Missing reading is not arithmetic evidence");
        check(HeroInspectorEngine.describeStatSumFailure(new JSONObject().put("total",100).put("bonus_sum",96)
            .put("difference",4).put("source","chart_dialog"),"Здоровье")==null,
            "Old chart check must not masquerade as current popup reading");

        // Both actual Harper +4 STOP images must pass without changing any row/total.
        for (int n=1;n<=2;n++) {
            Bitmap harper=loadRaw(new File(framesDir,"harper_attack_plus4_"+n+".raw"));
            SceneUiCnn.UiBox box=scene.analyze(harper).box("stat_popup_box",.25f);
            check(box!=null,"Harper attack popup must be located");
            HeroInspectorEngine e=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            JSONObject obs=new JSONObject();obsField.set(e,obs);
            JSONObject out=e.readVerifiedStatPopup(harper,box,"attack");
            check(out!=null && out.getLong("total")==70395L && out.getLong("bonus_sum")==70391L,
                "Harper +4 must pass with unchanged numbers, frame="+n+": "+out);
            JSONObject audit=obs.getJSONObject("stat_sum_checks").getJSONObject("attack");
            check(audit.getLong("difference")==4 && audit.getLong("tolerance")==4
                && audit.getBoolean("accepted") && audit.getLong("original_total")==70395L
                && audit.getLong("original_bonus_sum")==70391L && audit.getLong("original_difference")==4,
                "Harper audit must preserve the original +4 discrepancy: "+audit);
        }

        // Actual saved Zoya failure must now pass without changing any read value.
        for (int width : new int[]{360}) {
            Bitmap zoyaHp=loadRaw(new File(framesDir,"zoya_health_plus3_"+width+".raw"));
            SceneUiCnn.UiBox zoyaBox=scene.analyze(zoyaHp).box("stat_popup_box",.25f);
            check(zoyaBox!=null,"Zoya health popup must be located");
            HeroInspectorEngine zoyaEngine=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            JSONObject zoyaObs=new JSONObject(); obsField.set(zoyaEngine,zoyaObs);
            JSONObject zoyaOut=zoyaEngine.readVerifiedStatPopup(zoyaHp,zoyaBox,"health");
            check(zoyaOut!=null && zoyaOut.getLong("total")==7800852L
                && zoyaOut.getLong("bonus_sum")==7800849L,"Zoya +3 must be accepted unchanged at "+width+": "+zoyaOut);
            JSONObject zoyaCheck=zoyaObs.getJSONObject("stat_sum_checks").getJSONObject("health");
            check(zoyaCheck.getLong("difference")==3
                && zoyaCheck.getLong("original_total")-zoyaCheck.getLong("original_bonus_sum")
                    ==zoyaCheck.getLong("original_difference")
                && zoyaCheck.getLong("tolerance")==4 && zoyaCheck.getBoolean("accepted"),
                "Zoya +3 audit and initial OCR attempt must remain explicit at "+width+": "+zoyaCheck);
        }

        // --- Hero #2 (Daskal) right after Step 10 '>' arrow: chart first -> targeted fallback -> Step 7 Exclusive Weapon! ---
        // Daskal's own 02.12 card and chart (one session). Formerly Marlena's attack window was fed here
        // and accepted as all four of Daskal's stats.
        checkSafeTap(eng.step(dk0212[0], "dk_s5_chart_open"), scene.analyze(dk0212[0]));
        chartFeed(eng, java.util.Arrays.copyOfRange(dk0212, 3, 15), "dk_s5_chart");
        JSONObject dkChartStats = eng.currentPartialHeroRecord().getJSONObject("stat_popups");
        String[] daskalCard = {"62633", "12457432", "78863", "454"};
        for (int p = 0; p < 4; p++) {
            check(dkChartStats.has(skOrder[p]) && daskalCard[p].equals(Long.toString(dkChartStats.getJSONObject(skOrder[p]).getLong("total")))
                && daskalCard[p].equals(eng.currentPartialHeroRecord().getString(skOrder[p])),
                "Daskal 02.12 chart " + skOrder[p] + " must equal the card " + daskalCard[p] + ": " + dkChartStats.opt(skOrder[p]) + lastChartTrace);
        }
        // Daskal 02.12 percent sections (truth read by eye): «Атака героя-воина ↑» 72.5% is complete and exact; the header
        // of «Получаемый шанс крита ↓» (1.6%) is misread as 0.0% - formerly replaced by the row sum, now unverified.
        JSONObject dkObs = eng.currentPartialHeroRecord();
        check(pctSection(dkObs, "Атака героя-воина ↑", "72.5%", true,
            new String[]{"Снаряжение=17.0%", "Бонус технологий=12.5%", "VIP=2.5%", "Оформление=0.0%", "Навык=20.0%", "Официальный=0.0%", "Бонус Ворона=10.5%", "Бонус эксклюзивного оружия=10.0%"}),
            "Daskal attack % section: " + dkObs.opt("chart_sections"));
        check(pctSection(dkObs, "Получаемый шанс крита ↓", "0.0%", false, null), "Misread header must leave the section unverified: " + dkObs.opt("chart_sections"));
        // Daskal 02.12: header «5.0%», row «Звездная система» read «5.06%» / «506» on every frame (truth 5.0%, frame bc210784).
        for (String t : new String[]{"Общая Атака героя ↑", "Общее Здоровье героя ↑", "Общая Защита героя ↑"})
            check(pctSection(dkObs, t, "5.0%", true, new String[]{"Звездная система=5.0%"}), "Daskal " + t + ": " + dkObs.opt("chart_sections"));
        // Now Step 7 on Daskal MUST tap center-waist exclusive weapon (~0.50, 0.50), then close EXCLUSIVE_WEAPON_DIALOG via X!
        HeroInspectorEngine.PlannedAction dkExclOpen = eng.step(dk0212[0], "dk_s7_open");
        checkSafeTap(dkExclOpen, scene.analyze(dk0212[0]));
        check(dkExclOpen.decisionReason.contains("Шаг 7") && Math.abs(dkExclOpen.x0 - 0.505f) < 0.05f,
            "Daskal Step 7 must tap center-waist exclusive weapon, got: " + dkExclOpen.x0 + "," + dkExclOpen.y0 + " / " + dkExclOpen.decisionReason);
        HeroInspectorEngine.PlannedAction dkExclClose = eng.step(fExclDlg, "dk_s7_close");
        checkSafeTap(dkExclClose, scene.analyze(fExclDlg));

        // These dialog frames are intentionally reused for different slots, so the first-pass
        // slot details may be absent or disagree with the card badge. They are NOT proof of
        // equipment identity, and must never authorize a warm whole-hero skip.
        HeroInspectorEngine badGearWarm = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(badGearWarm, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction badGearAction=badGearWarm.step(fMarlena,"bad_gear_no_skip");
        check(badGearAction.completedHeroRecord==null && badGearAction.targetLabel.contains("диаграммы"),
            "Incomplete/contradictory first-pass gear must not authorize warm skip");
        // Independently exercise the warm path using explicitly synthetic, internally
        // consistent table rows while retaining the real card's signatures and badge OCR.
        java.lang.reflect.Field warmRootField=VerifiedEquipmentCache.class.getDeclaredField("rootJson");warmRootField.setAccessible(true);
        JSONObject warmRoot=(JSONObject)warmRootField.get(eqCache);
        JSONObject warmSlots=warmRoot.getJSONObject("slots");
        JSONObject warmSnapSlots=warmRoot.getJSONObject("heroes").getJSONObject("H01").getJSONObject("hero_snapshot").getJSONObject("equipment_slots");
        for(String key:new String[]{"tl","bl","tr","br"}) {
            JSONObject cachedSlot=warmSlots.getJSONObject("H01:"+key);String lv=cachedSlot.getString("badge_level");
            EquipmentTable.EquipEntry valid=null;
            for(String rar:new String[]{"SSR","UR","MR","SR","R"})for(int st=0;st<=5;st++)for(int stage=0;stage<=5;stage++) {
                EquipmentTable.EquipEntry candidate=EquipmentTable.lookup(key,rar,Integer.parseInt(lv),st,stage);
                if(valid==null && candidate!=null && candidate.equipped)valid=candidate;
            }
            check(valid!=null,"synthetic warm gear row for "+key+" level "+lv);
            JSONObject canonical=valid.toSlotJson(lv,"dialog_table_verified");
            cachedSlot.put("details",new JSONObject(canonical.toString()));warmSnapSlots.put(key,new JSONObject(canonical.toString()));
        }
        // Pass 1 read the 05.12 card and the 05.12 chart of the same moment: the snapshot totals already
        // equal the card (no alignment needed; the skip requires card stats == snapshot totals).
        {
            RuTextOcrCnn.CardStatsRead cardNow=ocr.readCardStats(fMarlena);
            check(cardNow.crossCheckedOk && "98693".equals(cardNow.attack),"Marlena 05.12 card stats: "+cardNow.attack);
            JSONObject warmSnap=warmRoot.getJSONObject("heroes").getJSONObject("H01").getJSONObject("hero_snapshot");
            JSONObject warmPopups=warmSnap.getJSONObject("stat_popups");
            String[][] cardVals={{"attack",cardNow.attack},{"health",cardNow.health},{"defense",cardNow.defense},{"leadership",cardNow.leadership}};
            for(String[] kv:cardVals)
                check(Long.parseLong(kv[1])==warmPopups.getJSONObject(kv[0]).getLong("total"),
                    "Pass-1 snapshot "+kv[0]+" must equal the card "+kv[1]+": "+warmPopups.getJSONObject(kv[0]).opt("total"));
        }
        // --- Pass 2: Fast Hero Skip when BOTH BM and all 4 validated armor slots match ---
        HeroInspectorEngine engWarm = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(engWarm, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction fastSkipMarlena = engWarm.step(fMarlena, "w_fast_skip_marlena");
        checkSafeTap(fastSkipMarlena, scene.analyze(fMarlena));
        check(fastSkipMarlena.targetLabel.contains("Стрелка следующего героя")
            && fastSkipMarlena.decisionReason.contains("БМ (4454638) и доспехи совпадают")
            && fastSkipMarlena.completedHeroRecord != null
            && fastSkipMarlena.completedHeroRecord.optBoolean("skipped_unchanged_hero", false),
            "Unchanged BM + unchanged 4 armor slots must immediately skip to next hero '>', got: " + fastSkipMarlena.decisionReason);

        // Old recording has a glowing chart animation: conservative unknown is correct.
        check(!fastSkipMarlena.completedHeroRecord.has("squad_observed"),"Animated header must not invent assignment");
        for(String tag:new String[]{"2","_none","_unknown"}) {
            Bitmap assigned=loadRaw(new File(framesDir,"marlena_squad"+tag+".raw"));
            HeroInspectorEngine squadEng=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            landToTop(squadEng,fListAll,liveLower);
            HeroInspectorEngine.PlannedAction freshSquad=squadEng.step(assigned,"fresh_squad");
            JSONObject rec=freshSquad.completedHeroRecord;
            check(rec!=null && rec.optBoolean("skipped_unchanged_hero"),"Squad change must preserve warm equipment path: "+tag+" "+freshSquad.decisionReason);
            if(tag.equals("_unknown")) check(!rec.has("squad_observed") && !rec.has("squad"),"Unknown must not resurrect cached assignment");
            else check(rec.optBoolean("squad_observed") && (tag.equals("2")?"2":"").equals(rec.optString("squad")),"Fresh squad must override cached value: "+tag+" "+rec.opt("squad"));
        }

        // Equal BM is not equal stats (VIP/month pass/buildings): the skip writes cached totals as current,
        // so a card whose cross-checked attack differs from the snapshot must be re-read, not skipped.
        {
            JSONObject snapPopups=warmRoot.getJSONObject("heroes").getJSONObject("H01").getJSONObject("hero_snapshot").getJSONObject("stat_popups");
            JSONObject atkPopup=snapPopups.getJSONObject("attack");
            long atkTotal=atkPopup.getLong("total"), atkSum=atkPopup.getLong("bonus_sum");
            atkPopup.put("total",atkTotal+1000L).put("bonus_sum",atkSum+1000L);
            HeroInspectorEngine staleEng=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            landToTop(staleEng,fListAll,liveLower);
            HeroInspectorEngine.PlannedAction stale=staleEng.step(fMarlena,"stale_stats_no_skip");
            check(stale.completedHeroRecord==null && !stale.decisionReason.contains("совпадают с базой"),
                "Card attack differing from the cached snapshot must not fast-skip with stale totals: "+stale.decisionReason);
            atkPopup.put("total",atkTotal).put("bonus_sum",atkSum);
            HeroInspectorEngine againEng=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            landToTop(againEng,fListAll,liveLower);
            HeroInspectorEngine.PlannedAction again=againEng.step(fMarlena,"stats_match_skip");
            check(again.completedHeroRecord!=null && again.completedHeroRecord.optBoolean("skipped_unchanged_hero"),
                "Restored snapshot must fast-skip again: "+again.decisionReason);
        }

        // Old schema-3 snapshots without skills must refresh only subtabs, not popups/gear.
        java.lang.reflect.Field cacheRootField = VerifiedEquipmentCache.class.getDeclaredField("rootJson");
        cacheRootField.setAccessible(true);
        JSONObject cacheRoot = (JSONObject) cacheRootField.get(eqCache);
        JSONObject cachedMarlena = cacheRoot.getJSONObject("heroes").getJSONObject("H01").getJSONObject("hero_snapshot");
        JSONObject oldNormalSkillCache=new JSONObject(cachedMarlena.toString());
        oldNormalSkillCache.remove("skill_tab_confirmation");oldNormalSkillCache.remove("skill_reader_revision");
        check(HeroInspectorEngine.needsSkillRefresh(oldNormalSkillCache),"Legacy normal skills with possible default1 must also require reread");
        cachedMarlena.put("skill_tab_confirmation",new JSONObject().put("evidence","historical14"));
        cachedMarlena.remove("skill_reader_revision");
        check(HeroInspectorEngine.needsSkillRefresh(cachedMarlena),"Old confirmations require reread regardless of complete marker");
        HeroInspectorEngine staleSkills=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);landToTop(staleSkills,fListAll,liveLower);
        HeroInspectorEngine.PlannedAction staleAction=staleSkills.step(fMarlena,"stale_confirmed_skills");
        check(staleAction.completedHeroRecord==null&&staleAction.decisionReason.contains("Шаг 9"),"Stale proof must refresh tabs, not skip hero or reopen gear");
        JSONObject staleObs=staleSkills.currentPartialHeroRecord();
        check(staleObs.optBoolean("skill_revalidation_required")&&!staleObs.has("skills")&&!staleObs.has("skill_tab_confirmation")&&!staleObs.optBoolean("inspection_complete"),"No old14/complete/proof during refresh");
        check(staleObs.has("stat_popups")&&staleObs.has("equipment_slots"),"Skill reread preserves verified stats/equipment");
        cachedMarlena.put("skill_reader_revision",HeroInspectorEngine.SKILL_READER_REVISION);
        check(!HeroInspectorEngine.needsSkillRefresh(cachedMarlena),"Current revision must not cause endless refresh");
        cachedMarlena.remove("skill_tab_confirmation");
        cachedMarlena.remove("skills");
        HeroInspectorEngine oldCacheEng = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(oldCacheEng, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction refreshTabs = oldCacheEng.step(fMarlena, "old_cache_tabs");
        checkSafeTap(refreshTabs, scene.analyze(fMarlena));
        check(refreshTabs.completedHeroRecord == null && refreshTabs.decisionReason.contains("Шаг 9"),
            "Old snapshot must refresh only bottom tabs, got: " + refreshTabs.decisionReason);
        HeroInspectorEngine stuckTabEng = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(stuckTabEng, fListAll, liveLower);
        stuckTabEng.step(fMarlena, "stuck_stars");
        stuckTabEng.step(fStars, "stuck_skill");
        HeroInspectorEngine.PlannedAction stuckResult = null;
        for(int i=0;i<6;i++) stuckResult=stuckTabEng.step(fStars,"stuck_skill_"+i);
        check(HeroInspectorEngine.ACT_STOP.equals(stuckResult.kind) && stuckResult.completedHeroRecord==null,
            "Unconfirmed skill must STOP after one retry, never skip to next hero");
        check(!stuckTabEng.currentPartialHeroRecord().optBoolean("inspection_complete",true),
            "Old cached complete marker must be cleared during subtab migration");
        oldCacheEng.step(fStars, "old_cache_stars");
        HeroInspectorEngine.PlannedAction oldWalk = continueSkillWalk(oldCacheEng, fSkill, scene.analyze(fSkill), oldCacheEng.step(fSkill, "old_cache_skill"), "old_cache_skill");
        check(oldWalk.targetLabel.equals("Вкладка «Пробуждение»"), "Old cache skill walk ends on Awaken: " + oldWalk.decisionReason);
        oldCacheEng.step(fAwaken, "old_cache_awaken");
        HeroInspectorEngine.PlannedAction updatedOld = oldCacheEng.step(fMarlena, "old_cache_done");
        check(updatedOld.completedHeroRecord != null && updatedOld.completedHeroRecord.has("skills"),
            "Subtab-only migration must emit enriched record");

        // Regression (v1.0.30 Run 1): if game ignores '>' taps and stays on Marlena while '>' arrow is visible,
        // engine must retry up to 5 times and then ACT_STOP — NEVER emit false ACT_FINISH after 1 hero!
        HeroInspectorEngine engStuckArrow = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(engStuckArrow, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction aSkip0 = engStuckArrow.step(fMarlena, "sa_skip_0");
        check(HeroInspectorEngine.ACT_TAP.equals(aSkip0.kind) && aSkip0.completedHeroRecord != null,
            "Warm-cached Marlena must emit fast-skip '>' tap");
        HeroInspectorEngine.PlannedAction lastRetryAct = null;
        for (int r = 0; r < 6; r++) {
            lastRetryAct = engStuckArrow.step(fMarlena, "sa_stuck_" + r);
            check(!HeroInspectorEngine.ACT_FINISH.equals(lastRetryAct.kind),
                "Visible '>' arrow after 1 hero must NEVER emit false ACT_FINISH on retry " + r);
        }
        check(HeroInspectorEngine.ACT_STOP.equals(lastRetryAct.kind),
            "After exhausting '>' retries with arrow still visible, engine must ACT_STOP, got: " + lastRetryAct.kind);

        // Daskal was NOT completed through Step 10 yet in Pass 1 -> MUST NOT be skipped!
        HeroInspectorEngine.PlannedAction daskalNotComplete = engWarm.step(fDaskal, "w_daskal_must_inspect");
        checkSafeTap(daskalNotComplete, scene.analyze(fDaskal));
        check(daskalNotComplete.decisionReason.contains("диаграмму") || daskalNotComplete.decisionReason.contains("Шаг 5"),
            "Hero whose previous inspection stopped mid-card must NOT be skipped, got: " + daskalNotComplete.decisionReason);

        // Verify badge level normalization ('2.47'/'247' -> '47', '227' -> '27', 'Lv.5'/'2.5' -> '5', 'Lv.0' -> '0')
        check("47".equals(VerifiedEquipmentCache.normalizeBadgeLevel("2.47"))
            && "47".equals(VerifiedEquipmentCache.normalizeBadgeLevel("247"))
            && "27".equals(VerifiedEquipmentCache.normalizeBadgeLevel("227"))
            && "5".equals(VerifiedEquipmentCache.normalizeBadgeLevel("Lv.5"))
            && "5".equals(VerifiedEquipmentCache.normalizeBadgeLevel("2.5"))
            && "0".equals(VerifiedEquipmentCache.normalizeBadgeLevel("Lv.0")),
            "normalizeBadgeLevel must strip Lv./2. prefix artifacts cleanly");

        // Verify cache invalidation if badge level changes (e.g., Lv.60 -> Lv.99):
        float[] dummySig = new float[48];
        check(!eqCache.maySkipSlot("H01", "tl", dummySig, "99"), "Modified badge level must invalidate cache skip");

        // --- Boundary regressions: owned Kafa MUST NOT finish, even with orange spend button. ---
        java.lang.reflect.Field rosterGate=HeroInspectorEngine.class.getDeclaredField("enteredThroughRoster");
        rosterGate.setAccessible(true);
        for(int index=1;index<=3;index++) {
            for(String suffix:new String[]{"360","720","1080","orange"}) {
                Bitmap kafa=loadRaw(new File(framesDir,suffix.equals("orange")
                    ? "kafa_orange_"+index+".raw" : "kafa_"+index+"_"+suffix+".raw"));
                SceneUiCnn.SceneResult ks=scene.analyze(kafa);
                if(!suffix.equals("orange")) {
                    check("HERO_CARD_STATS".equals(ks.scene),"Saved Kafa must be semantic STATS: "+suffix+" "+ks.scene);
                    check(!HeroInspectorEngine.confirmedLockedBoundary(ks,false),"STATS must never prove a locked boundary");
                }
                HeroInspectorEngine ke=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                rosterGate.setBoolean(ke,true);
                HeroInspectorEngine.PlannedAction ka=ke.step(kafa,"kafa_owned_"+suffix);
                check(!HeroInspectorEngine.ACT_FINISH.equals(ka.kind),"Owned Kafa must never finish: "+ka.decisionReason);
                if(!suffix.equals("orange")) {
                    RuTextOcrCnn.CardStatsRead kr=ocr.readCardStats(kafa);
                    check("1666757".equals(kr.bm)
                        && "38450".equals(kr.attack) && "38383".equals(kr.defense) && "348".equals(kr.leadership),
                        "Kafa leading digits must not be cut at "+index+"/"+suffix);
                    // Exact complete read is asserted at the device's 720 geometry.
                    // At 360 the CNN reads HP 5145983 and the template 5165983: the
                    // disagreement is now rejected instead of passing as cross-checked.
                    if(suffix.equals("360")) {
                        check(!kr.crossCheckedOk && kr.health.isEmpty(),"Disagreeing mini-JPEG HP must not pass as cross-checked");
                        check(HeroInspectorEngine.ACT_WAIT.equals(ka.kind) && ka.completedHeroRecord==null,
                            "Rejected Kafa summary is report-only: "+ka.kind+" "+ka.decisionReason);
                    } else {
                        check(kr.crossCheckedOk && "5165983".equals(kr.health),"Kafa HP must be cross-checked at "+suffix);
                        if(suffix.equals("720")) check("102".equals(kr.level),"Kafa exact level at 720 must match screenshot");
                        checkSafeTap(ka,ks);
                    }
                }
                else if("HERO_CARD_LOCKED".equals(ks.scene)) check(HeroInspectorEngine.ACT_STOP.equals(ka.kind),
                    "Contradictory LOCKED/equipped frame must stop without success or spending: "+ka.kind);
                else {
                    // Finding 39: the scene model now reads this owned card (orange-painted button) as the card it is.
                    // It must still never finish and never spend; a wait/report-only rejection is fine.
                    System.out.println("BOUNDARY Kafa orange "+index+": "+ks.scene+" "+ks.sceneConfidence+" -> "+ka.kind+" "+ka.decisionReason);
                    check(ks.scene.startsWith("HERO_CARD_")&&!HeroInspectorEngine.confirmedLockedBoundary(ks,false),"Orange Kafa is an owned card, not a boundary");
                    check(ka.completedHeroRecord==null,"Orange Kafa publishes nothing");
                    if(HeroInspectorEngine.ACT_TAP.equals(ka.kind))checkSafeTap(ka,ks);
                    else check(HeroInspectorEngine.ACT_WAIT.equals(ka.kind)||HeroInspectorEngine.ACT_STOP.equals(ka.kind),"Orange Kafa: wait/stop or safe tap: "+ka.kind);
                }
                System.out.println("BOUNDARY Kafa "+index+"/"+suffix+": "+ks.scene+" -> "+ka.kind+" "+ka.decisionReason);
            }
        }
        SceneUiCnn.SceneResult lockedScene=scene.analyze(fLocked);
        check(HeroInspectorEngine.confirmedLockedBoundary(lockedScene,false),"Real locked Nikol must be confirmed");
        check(!HeroInspectorEngine.confirmedLockedBoundary(lockedScene,true),"Equipment must veto even high-confidence LOCKED");
        check(!HeroInspectorEngine.confirmedLockedBoundary(null,false),"Missing scene is not success");
        for(float confidence:new float[]{.55f,.89f}) {
            SceneUiCnn.SceneResult uncertain=new SceneUiCnn.SceneResult(5,"HERO_CARD_LOCKED",confidence,.1f,
                lockedScene.sceneProbs,lockedScene.flagProbs,false,false,lockedScene.boxesByClass);
            check(!HeroInspectorEngine.confirmedLockedBoundary(uncertain,false),"Weak LOCKED must not finish");
        }
        SceneUiCnn.SceneResult ambiguousLocked=new SceneUiCnn.SceneResult(5,"HERO_CARD_LOCKED",.91f,.80f,
            lockedScene.sceneProbs,lockedScene.flagProbs,false,false,lockedScene.boxesByClass);
        check(!HeroInspectorEngine.confirmedLockedBoundary(ambiguousLocked,false),"Ambiguous LOCKED must not finish");

        int confirmed209=0;
        for(int index=0;index<6;index++) for(int width:new int[]{360,720,1080}) {
            Bitmap closed=loadRaw(new File(framesDir,"locked209_"+index+"_"+width+".raw"));
            HeroInspectorEngine le=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            rosterGate.setBoolean(le,true);
            HeroInspectorEngine.PlannedAction la=le.step(closed,"closed209");
            check(HeroInspectorEngine.ACT_BACK.equals(la.kind) || HeroInspectorEngine.ACT_STOP.equals(la.kind),
                "Closed/uncertain card must exit or stop, never tap Get: "+index+"/"+width+" "+la.kind);
            if(HeroInspectorEngine.ACT_BACK.equals(la.kind)) confirmed209++;
            System.out.println("BOUNDARY locked20:9 "+index+"/"+width+": "+la.kind);
        }
        check(confirmed209>=12,"At least four real closed cards at three sizes must still exit, got "+confirmed209);

        HeroInspectorEngine repeated=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);rosterGate.setBoolean(repeated,true);
        java.util.Set<String> repeatedSet=(java.util.Set<String>)countField.get(repeated);repeatedSet.add("H01");
        check(HeroInspectorEngine.ACT_STOP.equals(repeated.step(fMarlena,"already_visited").kind),"Full loop is diagnostic STOP, not success");
        // --- Step 11: Locked Hero Boundary ('Получить') -> clean ACT_FINISH, zero tap! ---
        HeroInspectorEngine.PlannedAction s11 = eng.step(fLocked, "s11_locked");
        System.out.println("LOCKED_RETURN "+s11.kind+" "+s11.decisionReason+" helper="+lockedScene.helperOverlayDetected);
        check(!HeroInspectorEngine.ACT_FINISH.equals(s11.kind),
            "Locked hero card must start returning without tapping 'Получить', got: " + s11.kind);

        check(EquipmentTable.readHeroSkillsTab(loadRaw(new File(framesDir,"robin_missing.raw")),ocr,false,"Робин")==null,
            "Missing SR skill evidence must not become default Lv.1");
        check("UNKNOWN".equals(SceneUiCnn.confirmedMainHudScene(loadRaw(new File(framesDir,"world_missing_nav.raw")))),
            "Hidden navigation icon cannot prove WORLD");
        check("SR".equals(HeroIdCnn.HERO_RARITIES[19]),"Robin rarity must agree with the skill table");
        java.lang.reflect.Method returning=HeroInspectorEngine.class.getDeclaredMethod("stepReturnToWorld",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);
        returning.setAccessible(true);
        for (int width : new int[]{360,720,1080}) {
            Bitmap world=loadRaw(new File(framesDir,"return_world_"+width+".raw"));
            Bitmap city=loadRaw(new File(framesDir,"return_territory_"+width+".raw"));
            Bitmap roster=loadRaw(new File(framesDir,"return_roster_"+width+".raw"));
            check("WORLD_MAP".equals(SceneUiCnn.confirmedMainHudScene(world)),"Destination Territory proves WORLD at "+width);
            check("CITY".equals(SceneUiCnn.confirmedMainHudScene(city)),"Destination World proves CITY at "+width);
            check("UNKNOWN".equals(SceneUiCnn.confirmedMainHudScene(roster)),"Roster is not a main HUD");
            Bitmap closed=loadRaw(new File(framesDir,"locked209_0_"+width+".raw"));
            for(boolean viaCity:new boolean[]{false,true}) for(int count:new int[]{0,1,27,31,55}) {
                HeroInspectorEngine re=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                rosterGate.setBoolean(re,true);
                java.lang.reflect.Field vf=HeroInspectorEngine.class.getDeclaredField("visitedHeroCodes");vf.setAccessible(true);
                java.util.Set<String> visited=(java.util.Set<String>)vf.get(re);
                for(int i=0;i<count;i++)visited.add("diagnostic_"+i);
                check(HeroInspectorEngine.ACT_BACK.equals(re.step(closed,"locked").kind),"Locked starts return regardless of count "+count);
                check(HeroInspectorEngine.ACT_BACK.equals(re.step(roster,"roster").kind),"Roster must Back, not reenter heroes");
                if(viaCity) {
                    HeroInspectorEngine.PlannedAction toWorld=re.step(city,"territory");
                    checkSafeTap(toWorld,scene.analyze(city));
                    check("Кнопка «Мир»".equals(toWorld.targetLabel),"CITY must tap World");
                    check(!HeroInspectorEngine.ACT_FINISH.equals(re.step(city,"ignored_world_tap").kind),"Ignored tap must never succeed");
                }
                HeroInspectorEngine.PlannedAction done=re.step(world,"fresh_world");
                check(HeroInspectorEngine.ACT_FINISH.equals(done.kind),"Only confirmed fresh WORLD must finish at "+width+" viaCity="+viaCity+": "+done.decisionReason);
            }
            // Conflicting generic CNN/HUD labels and weak or overlaid scenes cannot finish.
            SceneUiCnn.SceneResult ws=scene.analyze(world),cs=scene.analyze(city);
            HeroInspectorEngine neg=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
            HeroInspectorEngine.PlannedAction conflict=(HeroInspectorEngine.PlannedAction)returning.invoke(neg,city,ws,"CITY mislabeled WORLD");
            check(!HeroInspectorEngine.ACT_FINISH.equals(conflict.kind),"CITY must veto generic WORLD confidence");
            conflict=(HeroInspectorEngine.PlannedAction)returning.invoke(neg,world,cs,"WORLD mislabeled CITY");
            check(!HeroInspectorEngine.ACT_TAP.equals(conflict.kind),"WORLD must veto accidental Territory tap");
            for(boolean overlay:new boolean[]{false,true}) {
                SceneUiCnn.SceneResult weak=new SceneUiCnn.SceneResult(2,"WORLD_MAP",overlay?.99f:.89f,.01f,ws.sceneProbs,ws.flagProbs,false,overlay,ws.boxesByClass);
                HeroInspectorEngine.PlannedAction no=(HeroInspectorEngine.PlannedAction)returning.invoke(neg,world,weak,"weak world");
                check(!HeroInspectorEngine.ACT_FINISH.equals(no.kind),"Weak/overlaid WORLD cannot finish");
            }
            HeroInspectorEngine stuck=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);rosterGate.setBoolean(stuck,true);
            stuck.step(closed,"locked");HeroInspectorEngine.PlannedAction last=null;
            for(int i=0;i<12;i++) {last=stuck.step(roster,"ignored_back");check(!HeroInspectorEngine.ACT_FINISH.equals(last.kind),"Back retry limit is not success");}
            check(HeroInspectorEngine.ACT_STOP.equals(last.kind),"Stuck return must STOP");
            // Mid-inspection the card may close (game kicked to Territory/World, roster): no
            // sub-phase may keep tapping card coordinates (tabs, chart, slots) on that screen.
            java.lang.reflect.Field midPhase=HeroInspectorEngine.class.getDeclaredField("subPhase");midPhase.setAccessible(true);
            for(HeroInspectorEngine.HeroSubPhase ph:HeroInspectorEngine.HeroSubPhase.values())
                for(Bitmap off:new Bitmap[]{world,city,roster}) {
                    HeroInspectorEngine mid=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);rosterGate.setBoolean(mid,true);midPhase.set(mid,ph);
                    obsField.set(mid,new JSONObject());
                    String sc=scene.analyze(off).scene;
                    HeroInspectorEngine.PlannedAction a=mid.step(off,"card_closed_mid_run");
                    boolean landingWait=ph==HeroInspectorEngine.HeroSubPhase.SUMMARY_AND_ID&&"HERO_LIST".equals(sc)&&HeroInspectorEngine.ACT_WAIT.equals(a.kind);
                    check(HeroInspectorEngine.ACT_STOP.equals(a.kind)||landingWait,
                        "Card closed mid-run ("+ph+" on "+sc+" at "+width+") must STOP, got "+a.kind+" «"+a.targetLabel+"»: "+a.decisionReason);
                }
            // A scrolling news ticker on the start screen waits (bounded, no tap) instead of an instant stop;
            // over the hero name with an unsure portrait the wait was unbounded — now 30 x 1 s, then stop.
            java.lang.reflect.Method bannerStep=HeroInspectorEngine.class.getDeclaredMethod("stepAnalyzed",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);bannerStep.setAccessible(true);
            {
                SceneUiCnn.SceneResult wsr=scene.analyze(world);check(SceneUiCnn.locateMainHudHeroButton(world)!=null,"World HUD hero button");
                float[] bf=wsr.flagProbs.clone();bf[2]=1f;
                SceneUiCnn.SceneResult tick=new SceneUiCnn.SceneResult(wsr.sceneIdx,wsr.scene,wsr.sceneConfidence,wsr.runnerUpConfidence,wsr.sceneProbs,bf,false,false,wsr.boxesByClass);
                HeroInspectorEngine land=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);HeroInspectorEngine.PlannedAction a=null;
                for(int i=0;i<5;i++){a=(HeroInspectorEngine.PlannedAction)bannerStep.invoke(land,world,tick,"landing_banner_"+i);
                    check(HeroInspectorEngine.ACT_WAIT.equals(a.kind)&&a.durationMs==HeroInspectorEngine.BANNER_WAIT_MS,"Banner on start screen waits: "+a.decisionReason);}
                a=(HeroInspectorEngine.PlannedAction)bannerStep.invoke(land,world,wsr,"landing_clear");
                check(HeroInspectorEngine.ACT_TAP.equals(a.kind)&&"Кнопка «Герой»".equals(a.targetLabel),"Banner gone -> Hero button: "+a.decisionReason);
                HeroInspectorEngine landStuck=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                for(int i=0;i<=HeroInspectorEngine.MAX_BANNER_WAITS;i++)a=(HeroInspectorEngine.PlannedAction)bannerStep.invoke(landStuck,world,tick,"landing_stuck_"+i);
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind),"Banner that never leaves stops at start: "+a.decisionReason);
                SceneUiCnn.SceneResult helperTick=new SceneUiCnn.SceneResult(wsr.sceneIdx,wsr.scene,wsr.sceneConfidence,wsr.runnerUpConfidence,wsr.sceneProbs,bf,false,true,wsr.boxesByClass);
                a=(HeroInspectorEngine.PlannedAction)bannerStep.invoke(new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache),world,helperTick,"landing_helper");
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind),"Helper pixels keep the immediate start veto");
                // Identity: card scene whose portrait cannot be confirmed (world pixels) under a banner flag.
                SceneUiCnn.SceneResult cardTick=new SceneUiCnn.SceneResult(4,"HERO_CARD_STATS",.97f,.01f,wsr.sceneProbs,bf,false,false,wsr.boxesByClass);
                HeroInspectorEngine idE=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);rosterGate.setBoolean(idE,true);
                int waits=0;
                for(int i=0;i<=HeroInspectorEngine.MAX_BANNER_WAITS+5;i++){
                    a=(HeroInspectorEngine.PlannedAction)bannerStep.invoke(idE,world,cardTick,"identity_banner_"+i);
                    if(!HeroInspectorEngine.ACT_WAIT.equals(a.kind))break;
                    if(a.decisionReason.contains("баннер перекрыл имя"))waits++;
                }
                check(HeroInspectorEngine.ACT_STOP.equals(a.kind)&&waits<=HeroInspectorEngine.MAX_BANNER_WAITS,"Identity banner wait is bounded: waits="+waits+" "+a.kind+" "+a.decisionReason);
                System.out.println("RETURN BANNER "+width+": identity waits="+waits+" end="+a.decisionReason);
            }
            System.out.println("RETURN verified "+width+": card closed mid-run on WORLD/CITY/roster stops in every sub-phase");
            System.out.println("RETURN verified "+width+": direct / CITY / ignored taps / count independence / conflicts / retry limit");
            for(String tag:new String[]{"43","74"}) {
                Bitmap frame=loadRaw(new File(framesDir,"robin_"+tag+"_"+width+".raw"));
                SceneUiCnn.SceneResult rs=scene.analyze(frame);
                check("HERO_CARD_SKILL".equals(rs.scene),"Robin skill scene must be recognized");
                for(String identity:new String[]{"Робин","H19","SR"}) {
                    JSONObject sk=EquipmentTable.readHeroSkillsTab(frame,ocr,false,identity);
                    check(sk.getJSONArray("levels").toString().equals("[2,2,2,0,1]")
                        && sk.getJSONArray("stars").toString().equals("[2,2,2,0,1]")
                        && sk.getInt("max_level")==20 && sk.getBoolean("slot5_unlocked"), "Robin SR physical support mapping: "+sk);
                }
                HeroInspectorEngine robinEngine=new HeroInspectorEngine(scene,hero,ocr,eqStore,eqCache);
                JSONObject robinObs=new JSONObject().put("rarity",HeroIdCnn.HERO_RARITIES[19]);obsField.set(robinEngine,robinObs);
                java.lang.reflect.Field nameField=HeroInspectorEngine.class.getDeclaredField("curHeroNameRu");nameField.setAccessible(true);nameField.set(robinEngine,"Робин");
                java.lang.reflect.Field pendingField=HeroInspectorEngine.class.getDeclaredField("pendingHeroTab");pendingField.setAccessible(true);pendingField.setInt(robinEngine,2);
                java.lang.reflect.Method subTabs=HeroInspectorEngine.class.getDeclaredMethod("handleHeroSubTabs",Bitmap.class,SceneUiCnn.SceneResult.class,String.class);subTabs.setAccessible(true);
                HeroInspectorEngine.PlannedAction robinNext=(HeroInspectorEngine.PlannedAction)subTabs.invoke(robinEngine,frame,rs,"saved_robin_skill");
                robinNext=continueSkillWalk(robinEngine,frame,rs,robinNext,"saved_robin_skill_"+tag+"_"+width);
                check(robinObs.optJSONObject("skills")!=null&&"[2,2,2,0,1]".equals(robinObs.getJSONObject("skills").getJSONArray("levels").toString()),"Robin SR walk: three combat skills, support not a combat level: "+robinObs.optJSONObject("skills"));
                checkSafeTap(robinNext,rs);
                check(ProfileDb.hasCompleteSkills(robinObs) && robinNext.targetLabel.equals("Вкладка «Характеристики»"),
                    "Actual SR subtab route must persist support and advance, not STOP: "+robinNext.decisionReason);
                System.out.println("ROBIN verified "+tag+"/"+width+": levels/stars [2,2,2,0,1], cap 20");
            }
        }

        // --- All 4 Stat Popups (Attack, Health, Defense, Leadership) on 16:9 + 20:9 + Occlusion Guard ---
        Bitmap fCard209 = loadRaw(new File(framesDir, "card_marlena_720x1560.raw"));
        Bitmap[] p209 = {
            loadRaw(new File(framesDir, "stat_popup_atk_209.raw")),
            loadRaw(new File(framesDir, "stat_popup_hp_209.raw")),
            loadRaw(new File(framesDir, "stat_popup_def_209.raw")),
            loadRaw(new File(framesDir, "stat_popup_ldr_209.raw"))
        };
        Bitmap fDefOcc = loadRaw(new File(framesDir, "stat_popup_def_occ.raw"));
        for (int i = 0; i < 4; i++) {
            SceneUiCnn.SceneResult srP = scene.analyze(p209[i]);
            check("STAT_POPUP".equals(srP.scene) && srP.sceneConfidence >= 0.90f,
                "20:9 stat popup #" + i + " must be STAT_POPUP, got " + srP.scene + " (" + srP.sceneConfidence + ")");
            check(srP.box("stat_popup_box", 0.25f) != null, "20:9 stat popup #" + i + " must have stat_popup_box");
        }

        // Simulate BM change (e.g., stored BM was 4400000, now 4454638 on card, while all 4 armor slots remain Lv.60):
        // Hero MUST NOT be fast-skipped when BM changed, even though all 4 armor slots still match!
        eqCache.putVerifiedHero("H01", "4400000", "149",
            new boolean[]{true, true, true, true},
            new float[][]{new float[48], new float[48], new float[48], new float[48]},
            new String[]{"60", "60", "60", "60"},
            false, null, hRec);

        HeroInspectorEngine eng209 = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(eng209, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction after4 = eng209.step(fCard209, "209_chart_first");
        checkSafeTap(after4, scene.analyze(fCard209));
        check(after4.targetLabel.contains("диаграммы") && after4.y0 >= 0.056f && after4.y0 <= 0.118f,
            "First action on 20:9 card must tap chart icon below status bar (y in 0.056..0.118), got y=" + after4.y0);

        // Multi-page HERO_STATS_DIALOG scroll-to-bottom on eng209 (p0 -> p1 -> p2 -> p3 -> p3 stops & taps X)
        Bitmap[] chartPages = {
            fStatsDlg,
            loadRaw(new File(framesDir, "stats_dialog_p1.raw")),
            loadRaw(new File(framesDir, "stats_dialog_p2.raw")),
            loadRaw(new File(framesDir, "stats_dialog_p3.raw"))
        };
        check(HeroInspectorEngine.isChartAtVeryTop(chartPages[0])
            && !HeroInspectorEngine.isChartAtVeryTop(chartPages[2])
            && !HeroInspectorEngine.isChartAtVeryTop(chartPages[3]),
            "isChartAtVeryTop must distinguish top page from middle/bottom pages");
        for (int cp = 0; cp < chartPages.length; cp++) {
            HeroInspectorEngine.PlannedAction swAct = eng209.step(chartPages[cp], "209_chart_sw_" + cp);
            check(HeroInspectorEngine.ACT_SWIPE.equals(swAct.kind) && swAct.y0 > swAct.y1,
                "Moving chart page #" + cp + " from top must SWIPE down (y0>y1), got: " + swAct.kind);
        }
        HeroInspectorEngine.PlannedAction closeAtBottom = eng209.step(chartPages[3], "209_chart_bottom_close");
        checkSafeTap(closeAtBottom, scene.analyze(chartPages[3]));
        check(closeAtBottom.decisionReason.contains("сверху вниз до самого конца")
            && eng209.currentPartialHeroRecord().getJSONArray("chart_pages").length() == 4,
            "Chart must record all 4 distinct pages top->bottom and close via X at bottom");

        // The 20:9 stat windows are synthetic composites: 03.12 popup crops pasted onto the 05.12 card (attack 98,693).
        // Their totals (98,691 / 8,484,951 / 74,717 / 454, read by eye in the 03.12 lesson) cannot equal that card, so the
        // card reference is set to them here; this block tests 20:9 window geometry, occlusion and closing. The
        // window == card rule itself is checked above on unmodified frames.
        {
            java.lang.reflect.Field cardRef = HeroInspectorEngine.class.getDeclaredField("cardStatTotals");
            cardRef.setAccessible(true);
            long[] ref = (long[]) cardRef.get(eng209);
            check(ref[0] == 98693L, "20:9 card reference before alignment: " + java.util.Arrays.toString(ref));
            alignCardToCompositeWindows(eng209);
        }
        // Targeted fallback on sparse 4-frame video extract: Attack & Leadership came from chart; Health (1) & Defense (2) fallback!
        for (int i = 0; i < 4; i++) {
            String sk = new String[]{"attack", "health", "defense", "leadership"}[i];
            if (eng209.currentPartialHeroRecord().getJSONObject("stat_popups").has(sk)) continue;
            HeroInspectorEngine.PlannedAction op = eng209.step(fCard209, "209_open_" + i);
            checkSafeTap(op, scene.analyze(fCard209));
            if (i == 2) {
                HeroInspectorEngine.PlannedAction occWait = eng209.step(fDefOcc, "209_def_occ");
                check(HeroInspectorEngine.ACT_WAIT.equals(occWait.kind),
                    "Occluded defense popup must WAIT instead of accepting corrupted total, got: " + occWait.kind);
            }
            HeroInspectorEngine.PlannedAction cl = eng209.step(p209[i], "209_close_" + i);
            checkSafeTap(cl, scene.analyze(p209[i]));
            check(Math.abs(cl.x0 - op.x0) < 0.005f && Math.abs(cl.y0 - op.y0) < 0.005f,
                "Closing STAT_POPUP #" + i + " must re-tap the same stat cell (" + op.x0 + "," + op.y0 + "), got (" + cl.x0 + "," + cl.y0 + ")");
            if (i == 1) {
                HeroInspectorEngine.PlannedAction retryCl = eng209.step(p209[i], "209_retry_close_1");
                checkSafeTap(retryCl, scene.analyze(p209[i]));
            }
        }
        JSONObject sp209 = eng209.currentPartialHeroRecord().getJSONObject("stat_popups");
        check((sp209.getJSONObject("attack").getLong("total") == 98689L
               || sp209.getJSONObject("attack").getLong("total") == 98691L)
            && sp209.getJSONObject("health").getJSONArray("rows").length() == 10
            && sp209.getJSONObject("defense").getLong("total") == 74717L
            && sp209.getJSONObject("leadership").getLong("total") == 454L,
            "All 4 stat popup totals must be verified on 20:9, got: " + sp209);
        // The 03.12 popup crops carry Marlena's real «Бонус снаряжения», while the warm H01 cache holds synthetic
        // table rows (see the warm-path setup above). Since 4992dfc cached slots that cannot add up to «Бонус
        // снаряжения» are rejected as stale and re-read (EquipmentBonusResolveTest). This block tests 20:9 geometry
        // and the warm skip, so the composite's equipment-bonus values are hidden, as the totals are aligned below.
        {
            java.lang.reflect.Field rej209 = HeroInspectorEngine.class.getDeclaredField("curHeroEquipCacheRejected");
            rej209.setAccessible(true);
            check(EquipmentTable.extractPopupEquipmentBonus(eng209.currentPartialHeroRecord()) != null && !rej209.getBoolean(eng209),
                "20:9 composite popups carry «Бонус снаряжения»; cache not yet checked against it");
            for (String sk : new String[]{"attack", "health", "defense"}) {
                org.json.JSONArray rows = sp209.getJSONObject(sk).getJSONArray("rows");
                for (int r = 0; r < rows.length(); r++)
                    if ("Бонус снаряжения".equals(rows.getJSONObject(r).optString("label"))) rows.getJSONObject(r).remove("value");
            }
            check(EquipmentTable.extractPopupEquipmentBonus(eng209.currentPartialHeroRecord()) == null, "20:9 composite equipment-bonus values hidden");
        }

        // Complete Hero #1 on eng209 (warm eqCache skips 4 slots -> subtabs -> '>' to Hero #2 Daskal),
        // then verify Hero #2 opens HERO_STATS_DIALOG AT THE BOTTOM (remembered by game!) and scrolls BOTTOM->TOP!
        eng209.step(fCard209, "209_h1_s9_stars");
        eng209.step(fStars, "209_h1_s9_skill");
        HeroInspectorEngine.PlannedAction walk209 = continueSkillWalk(eng209, fSkill, scene.analyze(fSkill), eng209.step(fSkill, "209_h1_s9_awk"), "209_h1_s9_awk");
        check(walk209.targetLabel.equals("Вкладка «Пробуждение»"), "20:9 skill walk ends on Awaken: " + walk209.decisionReason);
        eng209.step(fAwaken, "209_h1_s9_back");
        eng209.step(fCard209, "209_h1_s10_next");
        Bitmap fDaskal209 = loadRaw(new File(framesDir, "daskal_card_209.raw"));
        eng209.step(fDaskal209, "209_dk_chart_open");
        // Game opens Hero #2's chart at the bottom (chartPages[3] -> [2] -> [1] -> [0] -> [0])!
        for (int cp = 3; cp >= 0; cp--) {
            HeroInspectorEngine.PlannedAction swUp = eng209.step(chartPages[cp], "209_dk_chart_up_" + cp);
            check(HeroInspectorEngine.ACT_SWIPE.equals(swUp.kind) && swUp.y0 < swUp.y1,
                "Hero #2 chart opened at bottom must SWIPE back up (y0<y1), got: " + swUp.kind + " y0=" + swUp.y0 + " y1=" + swUp.y1);
        }
        HeroInspectorEngine.PlannedAction closeAtTop = eng209.step(chartPages[0], "209_dk_chart_top_close");
        checkSafeTap(closeAtTop, scene.analyze(chartPages[0]));
        check(closeAtTop.decisionReason.contains("снизу вверх до самого начала")
            && "bottom_to_top".equals(eng209.currentPartialHeroRecord().getString("chart_scroll_direction"))
            && eng209.currentPartialHeroRecord().getJSONArray("chart_pages").length() == 4,
            "Hero #2 chart must read all 4 pages bottom->top and close via X at top");

        // eng209 also mixes 03.12 popups (attack 98,691 / defense 74,717) with the 05.12 card (BM 4,454,638, attack
        // 98,693): align the cached H01 totals with this card, as a real same-moment pass would.
        {
            java.lang.reflect.Field rf209=VerifiedEquipmentCache.class.getDeclaredField("rootJson");rf209.setAccessible(true);
            JSONObject snap209=((JSONObject)rf209.get(eqCache)).getJSONObject("heroes").getJSONObject("H01").getJSONObject("hero_snapshot");
            RuTextOcrCnn.CardStatsRead card209=ocr.readCardStats(fCard209);
            check(card209.crossCheckedOk,"20:9 Marlena card stats must be cross-checked");
            String[][] kv209={{"attack",card209.attack},{"health",card209.health},{"defense",card209.defense},{"leadership",card209.leadership}};
            for(String[] kv:kv209) {
                JSONObject pop=snap209.getJSONObject("stat_popups").getJSONObject(kv[0]);long card=Long.parseLong(kv[1]),delta=card-pop.getLong("total");
                pop.put("total",card).put("bonus_sum",pop.getLong("bonus_sum")+delta);snap209.put(kv[0],kv[1]);
            }
        }
        // Verify 20:9 fast-skip after H01 (BM=4454638) was completed on eng209, AND verify armor-change invalidation!
        HeroInspectorEngine eng209Skip = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(eng209Skip, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction skip209 = eng209Skip.step(fCard209, "209_skip_h1");
        checkSafeTap(skip209, scene.analyze(fCard209));
        check(skip209.targetLabel.contains("Стрелка следующего героя")
            && skip209.decisionReason.contains("БМ (4454638) и доспехи совпадают"),
            "20:9 Marlena with unchanged BM=4454638 and unchanged armor must skip immediately to '>', got: " + skip209.decisionReason);

        // Now change 1 armor slot in eqCache (e.g., tl level 60 -> 59 while BM stays 4454645) -> MUST NOT skip hero!
        eqCache.putVerifiedSlot("H01", "tl", new float[48], "59", "obs_changed", null, true, true, true);
        HeroInspectorEngine eng209ArmorChanged = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        landToTop(eng209ArmorChanged, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction noSkipArmor = eng209ArmorChanged.step(fCard209, "209_armchg_h1");
        checkSafeTap(noSkipArmor, scene.analyze(fCard209));
        check(noSkipArmor.decisionReason.contains("диаграмму") || noSkipArmor.decisionReason.contains("Шаг"),
            "Even with matching BM, a changed armor slot MUST prevent hero skip and start full inspection, got: " + noSkipArmor.decisionReason);

        // Also verify Hero #1 starting with chart previously left IN THE MIDDLE (p2 -> p1 -> p0 -> p0 rewinds, then sweeps p0..p3)!
        File midCacheDir = new File(storeRoot, "mid_cache");
        midCacheDir.mkdirs();
        VerifiedEquipmentCache midCache = new VerifiedEquipmentCache(midCacheDir);
        HeroInspectorEngine engMid = new HeroInspectorEngine(scene, hero, ocr, eqStore, midCache);
        landToTop(engMid, fListAll, liveLower);
        engMid.step(fCard209, "mid_chart_open");
        check(engMid.step(chartPages[2], "mid_up_2").y0 < 0.5f, "Middle-start chart must first scroll up");
        check(engMid.step(chartPages[1], "mid_up_1").y0 < 0.5f, "Middle-start chart continues up");
        check(engMid.step(chartPages[0], "mid_up_0").y0 < 0.5f, "Middle-start chart reaches top");
        // Now chartPages[0] repeats (< 5 upward swipes on Hero #1) -> automatically flips to full top->bottom sweep!
        HeroInspectorEngine.PlannedAction rewFlip = engMid.step(chartPages[0], "mid_rewind_flip");
        check(HeroInspectorEngine.ACT_SWIPE.equals(rewFlip.kind) && rewFlip.y0 > rewFlip.y1,
            "After rewinding from middle to top on Hero #1, must sweep top->bottom");
        for (int cp = 1; cp <= 3; cp++) {
            check(engMid.step(chartPages[cp], "mid_down_" + cp).y0 > 0.5f, "Full top->bottom sweep after rewind");
        }
        HeroInspectorEngine.PlannedAction midDone = engMid.step(chartPages[3], "mid_done_close");
        checkSafeTap(midDone, scene.analyze(chartPages[3]));
        check(engMid.currentPartialHeroRecord().getJSONArray("chart_pages").length() == 4,
            "Rewound middle-start chart must capture all 4 full pages top->bottom");

        // 13. 20:9 Daskal card BM & 1080x2340 EXCLUSIVE_WEAPON_DIALOG close X with top alliance banner!
        Bitmap fExcl209 = loadRaw(new File(framesDir, "excl_dialog_209.raw"));
        Bitmap fExclBanner2340 = loadRaw(new File(framesDir, "excl_dialog_banner_2340.raw"));
        RuTextOcrCnn.CardStatsRead dkStats = ocr.readCardStats(fDaskal209);
        check("4232530".equals(dkStats.bm) && "150".equals(dkStats.level) && dkStats.crossCheckedOk,
            "20:9 Daskal BM/level must read 4232530 / 150, got bm=" + dkStats.bm + " lv=" + dkStats.level);
        for (Bitmap exBm : new Bitmap[]{fExcl209, fExclBanner2340}) {
            SceneUiCnn.SceneResult srEx = scene.analyze(exBm);
            check("EXCLUSIVE_WEAPON_DIALOG".equals(srEx.scene) && !srEx.hasBlockingErrorModal(),
                "Expected clean EXCLUSIVE_WEAPON_DIALOG, got " + srEx.scene + " err=" + srEx.hasBlockingErrorModal());
            SceneUiCnn.UiBox exClose = srEx.box("dialog_close_x", 0.25f);
            check(exClose != null && exClose.cx >= 0.88f && exClose.cx <= 0.93f
                && exClose.cy >= 0.145f && exClose.cy <= 0.175f,
                "20:9 EXCLUSIVE_WEAPON_DIALOG close X (even with alliance banner) must sit at ~(0.906, 0.161), got "
                + (exClose == null ? "null" : (exClose.cx + "," + exClose.cy)));
        }

        // 14. BlueStacks 16:9 (720x1280) HERO_STATS_DIALOG bottom page + alliance chest toast + lag resilience!
        Bitmap fBsStatsBot = loadRaw(new File(framesDir, "bs_stats_dialog_169_bot.raw"));
        Bitmap fBsStatsToast = loadRaw(new File(framesDir, "bs_stats_dialog_169_toast.raw"));
        check(!HeroInspectorEngine.isChartToastOccluded(fBsStatsBot),
            "Clean 16:9 HERO_STATS_DIALOG bottom page must not report toast occlusion");
        check(HeroInspectorEngine.isChartToastOccluded(fBsStatsToast),
            "Toast-covered 16:9 HERO_STATS_DIALOG must report toast occlusion");
        for (Bitmap bsBm : new Bitmap[]{fBsStatsBot, fBsStatsToast}) {
            SceneUiCnn.SceneResult srBs = scene.analyze(bsBm);
            check("HERO_STATS_DIALOG".equals(srBs.scene) && srBs.sceneConfidence >= 0.92f && !srBs.hasBlockingErrorModal(),
                "16:9 BlueStacks HERO_STATS_DIALOG (clean & toast) must be confirmed >=0.92, got "
                + srBs.scene + " (" + srBs.sceneConfidence + ")");
            SceneUiCnn.UiBox bsClose = srBs.box("dialog_close_x", 0.25f);
            check(bsClose != null && bsClose.cx >= 0.90f && bsClose.cx <= 0.95f
                && bsClose.cy >= 0.14f && bsClose.cy <= 0.19f,
                "16:9 HERO_STATS_DIALOG close X must sit at ~(0.922, 0.163), got "
                + (bsClose == null ? "null" : (bsClose.cx + "," + bsClose.cy)));
        }

        // Verify cold HERO_LIST -> first hero lag & STATS_CHART_OPEN lag + toast settle + close lag!
        File bsCacheDir = new File(storeRoot, "bs_lag_cache");
        bsCacheDir.mkdirs();
        VerifiedEquipmentCache bsLagCache = new VerifiedEquipmentCache(bsCacheDir);
        HeroInspectorEngine engBsLag = new HeroInspectorEngine(scene, hero, ocr, eqStore, bsLagCache);
        HeroInspectorEngine.PlannedAction openFirst = landToTop(engBsLag, fListAll, liveLower);
        checkSafeTap(openFirst, scene.analyze(fListAll));
        // Simulate BlueStacks holding HERO_LIST for 2 frames on cold load instead of immediate HERO_CARD_STATS:
        HeroInspectorEngine.PlannedAction lagWait1 = engBsLag.step(fListAll, "bs_list_lag_1");
        check(HeroInspectorEngine.ACT_WAIT.equals(lagWait1.kind), "Cold HERO_LIST lag #1 must waitSettle");
        HeroInspectorEngine.PlannedAction lagRetap = engBsLag.step(fListAll, "bs_list_lag_2");
        checkSafeTap(lagRetap, scene.analyze(fListAll));
        // Finding 39 (a82895dc): the card that arrives after the repeated tap first gets one settled frame — the late
        // tap may have hit an equipment slot whose dialog appears a moment later.
        HeroInspectorEngine.PlannedAction retapSettle = engBsLag.step(fCard209, "bs_lag_retap_settle");
        check(HeroInspectorEngine.ACT_WAIT.equals(retapSettle.kind), "Card after repeated tap must settle once: " + retapSettle.decisionReason);
        // Now the card is settled and IMMEDIATELY taps STATS_CHART_OPEN (no upfront 4 stat popup taps):
        HeroInspectorEngine.PlannedAction tapChart = engBsLag.step(fCard209, "bs_lag_chart_tap");
        checkSafeTap(tapChart, scene.analyze(fCard209));
        // Simulate 2 slow open frames + 3rd frame re-tap of chart button:
        check(HeroInspectorEngine.ACT_WAIT.equals(engBsLag.step(fCard209, "bs_chart_open_lag1").kind), "Chart open lag #1 must wait");
        check(HeroInspectorEngine.ACT_WAIT.equals(engBsLag.step(fCard209, "bs_chart_open_lag2").kind), "Chart open lag #2 must wait");
        HeroInspectorEngine.PlannedAction chartRetap = engBsLag.step(fCard209, "bs_chart_open_retap");
        checkSafeTap(chartRetap, scene.analyze(fCard209));
        // Dialog opens at bottom WITH alliance chest toast -> waits twice for toast to fade, then scrolls upward!
        check(HeroInspectorEngine.ACT_WAIT.equals(engBsLag.step(fBsStatsToast, "bs_toast_wait1").kind), "Chart toast #1 must wait");
        check(HeroInspectorEngine.ACT_WAIT.equals(engBsLag.step(fBsStatsToast, "bs_toast_wait2").kind), "Chart toast #2 must wait");
        HeroInspectorEngine.PlannedAction bsSwipeAfterToast = engBsLag.step(fBsStatsBot, "bs_bot_swipe1");
        check(HeroInspectorEngine.ACT_SWIPE.equals(bsSwipeAfterToast.kind) && bsSwipeAfterToast.y0 < bsSwipeAfterToast.y1,
            "16:9 bottom chart after toast must scroll upward (bottom_to_top), got " + bsSwipeAfterToast.kind);

        // --- Icon-based EquipmentTable resolution ("понял по иконке -> не заходит; не понял -> зашёл, убедился, вышел") ---
        // A) Fresh cache + crisp 1080x2340 Marlena + chart + targeted fallback -> 0 dialogs opened, jumps straight to Звёзды!
        Bitmap fMarlena2340 = loadRaw(new File(framesDir, "card_marlena_2340.raw"));
        VerifiedEquipmentCache freshIconCache = new VerifiedEquipmentCache(new File(storeRoot, "fresh_icon_cache"));
        HeroInspectorEngine engZeroClick = new HeroInspectorEngine(scene, hero, ocr, eqStore, freshIconCache);
        landToTop(engZeroClick, fListAll, liveLower);
        engZeroClick.step(fMarlena2340, "zc_chart_open");
        alignCardToCompositeWindows(engZeroClick);
        for (int cp = 0; cp < chartPages.length; cp++) {
            engZeroClick.step(chartPages[cp], "zc_chart_sw_" + cp);
        }
        engZeroClick.step(chartPages[3], "zc_chart_close");
        for (int p = 0; p < 4; p++) {
            if (engZeroClick.currentPartialHeroRecord().getJSONObject("stat_popups").has(skOrder[p])) continue;
            engZeroClick.step(fMarlena2340, "zc_p" + p);
            engZeroClick.step(p209[p], "zc_pc" + p);
        }
        HeroInspectorEngine.PlannedAction afterChartZero = engZeroClick.step(fMarlena2340, "zc_step8_zero_click");
        checkSafeTap(afterChartZero, scene.analyze(fMarlena2340));
        check(afterChartZero.targetLabel.contains("Вкладка «Звёзды»"),
            "When all 4 icons match Бонус снаряжения, engine MUST NOT open any equipment dialog and jump straight to Звёзды, got: "
            + afterChartZero.targetLabel + " (" + afterChartZero.decisionReason + ")");
        JSONObject zcHero = engZeroClick.currentPartialHeroRecord();
        check(zcHero.getBoolean("equipment_resolved_from_icons") && zcHero.getInt("equipment_dialogs_opened") == 0,
            "equipment_dialogs_opened must be 0 on clean card");
        JSONObject zcSlots = zcHero.getJSONObject("equipment_slots");
        check(zcSlots.getJSONObject("tl").getLong("bm") == 355823L
            && zcSlots.getJSONObject("bl").getLong("bm") == 418328L
            && zcSlots.getJSONObject("tr").getLong("bm") == 193507L
            && zcSlots.getJSONObject("br").getLong("bm") == 163798L,
            "Icon-resolved equipment slots must contain exact EquipmentTable BMs (355823, 418328, 193507, 163798)");

        // B) Fresh cache + occluded tl icon ONLY -> enters ONLY tl, verifies 355823 on Screen 1, exits via X, skips bl/tr/br!
        VerifiedEquipmentCache blurCache = new VerifiedEquipmentCache(new File(storeRoot, "blur_tl_cache"));
        HeroInspectorEngine engBlurTl = new HeroInspectorEngine(scene, hero, ocr, eqStore, blurCache);
        landToTop(engBlurTl, fListAll, liveLower);
        engBlurTl.step(fCard209BlurTl, "bt_chart_open");
        alignCardToCompositeWindows(engBlurTl);
        for (int cp = 0; cp < chartPages.length; cp++) {
            engBlurTl.step(chartPages[cp], "bt_chart_sw_" + cp);
        }
        engBlurTl.step(chartPages[3], "bt_chart_close");
        for (int p = 0; p < 4; p++) {
            if (engBlurTl.currentPartialHeroRecord().getJSONObject("stat_popups").has(skOrder[p])) continue;
            engBlurTl.step(fCard209BlurTl, "bt_p" + p);
            engBlurTl.step(p209[p], "bt_pc" + p);
        }
        HeroInspectorEngine.PlannedAction openOnlyTl = engBlurTl.step(fCard209BlurTl, "bt_open_tl");
        checkSafeTap(openOnlyTl, scene.analyze(fCard209BlurTl));
        check(openOnlyTl.targetLabel.contains("Слот снаряжения «tl»"),
            "Occluded tl slot must be opened for verification, got: " + openOnlyTl.targetLabel);
        HeroInspectorEngine.PlannedAction verifyAndExitTl = engBlurTl.step(fEqMrSword2340, "bt_verify_exit_tl");
        checkSafeTap(verifyAndExitTl, scene.analyze(fEqMrSword2340));
        check(verifyAndExitTl.targetLabel.contains("Кнопка «✕» окна снаряжения")
            && verifyAndExitTl.decisionReason.contains("355823"),
            "Open dialog must confirm MR Sword BM=355823 on Screen 1 and immediately tap X, got: " + verifyAndExitTl.decisionReason);
        HeroInspectorEngine.PlannedAction skipRestToStars = engBlurTl.step(fCard209BlurTl, "bt_after_tl_closed");
        checkSafeTap(skipRestToStars, scene.analyze(fCard209BlurTl));
        check(skipRestToStars.targetLabel.contains("Вкладка «Звёзды»")
            && engBlurTl.currentPartialHeroRecord().getInt("equipment_dialogs_opened") == 1,
            "After verifying the 1 uncertain slot, remaining 3 clear icons + Бонус снаряжения must skip opening bl/tr/br! Got: "
            + skipRestToStars.targetLabel);

        // --- v1.0.29 Regressions: Snowy Season 2 WORLD_MAP, Alliance War rejection, Schema v2 & ProfileDb healing ---
        Bitmap fSnowMap = loadRaw(new File(framesDir, "world_map_snowy.raw"));
        SceneUiCnn.SceneResult srSnow = scene.analyze(fSnowMap);
        check(("WORLD_MAP".equals(srSnow.scene) || "CITY".equals(srSnow.scene)) && srSnow.sceneConfidence >= 0.90f,
            "Snowy Season 2 World Map must be recognized with >=0.90 conf, got " + srSnow.scene + " (" + srSnow.sceneConfidence + ")");
        HeroInspectorEngine engSnow = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        HeroInspectorEngine.PlannedAction aSnow = engSnow.step(fSnowMap, "snow_map_1");
        checkSafeTap(aSnow, srSnow);
        check(aSnow.y0 > 0.88f && aSnow.x0 < 0.20f, "Snowy World Map must tap bottom-left Hero button");

        Bitmap fAwFake = loadRaw(new File(framesDir, "alliance_war_fake.raw"));
        SceneUiCnn.SceneResult srAwFake = scene.analyze(fAwFake);
        check(!"WORLD_MAP".equals(srAwFake.scene) && !"CITY".equals(srAwFake.scene),
            "Fullscreen steel-header window (Alliance War) must NEVER be classified as WORLD_MAP/CITY!");
        HeroInspectorEngine engAwFake = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        for (int k = 0; k < 5; k++) {
            HeroInspectorEngine.PlannedAction aAw = engAwFake.step(fAwFake, "aw_" + k);
            check(!HeroInspectorEngine.ACT_TAP.equals(aAw.kind) && !HeroInspectorEngine.ACT_SWIPE.equals(aAw.kind),
                "Alliance War must never trigger TAP/SWIPE");
        }

        // Schema v1 cache invalidation -> v2
        File v1CacheDir = new File(storeRoot, "v1_poisoned_cache");
        v1CacheDir.mkdirs();
        JSONObject v1Root = new JSONObject();
        v1Root.put("schema", 1);
        v1Root.put("heroes", new JSONObject().put("H03", new JSONObject().put("bm", "3730361").put("slots", new JSONObject())));
        FileOutputStream v1Fos = new FileOutputStream(new File(v1CacheDir, "verified_equipment_cache.json"));
        v1Fos.write(v1Root.toString().getBytes("UTF-8"));
        v1Fos.close();
        VerifiedEquipmentCache upgradedCache = new VerifiedEquipmentCache(v1CacheDir);
        check(upgradedCache.getVerifiedHeroSnapshot("H03") == null, "Schema v1 cache must be invalidated on upgrade to v2");

        // ProfileDb auto-healing (Arthur 1633 -> 71633, '?' 8888888 purge, partial BM change & verifiedHeroesUiJson)
        File pdbDir = new File(storeRoot, "pdb_files");
        pdbDir.mkdirs();
        JSONObject eq4 = new JSONObject()
            .put("tl", new JSONObject().put("equipped", true).put("rarity", "UR").put("level", 44))
            .put("bl", new JSONObject().put("equipped", true).put("rarity", "UR").put("level", 44))
            .put("tr", new JSONObject().put("equipped", true).put("rarity", "UR").put("level", 52))
            .put("br", new JSONObject().put("equipped", true).put("rarity", "UR").put("level", 52));
        JSONObject arthurCv = new JSONObject()
            .put("hero_code", "H03").put("name", "Артур").put("rarity", "UR").put("bm", "3730361").put("level", "130")
            .put("defense", "1633").put("inspection_complete", true)
            .put("skills", hRec.getJSONObject("skills")).put("awaken_level", 21)
            .put("stat_popups", new JSONObject().put("defense", new JSONObject().put("total", 71633L)))
            .put("equipment_slots", eq4);
        JSONObject seedDbObj = new JSONObject()
            .put("heroes", new org.json.JSONArray()
                .put(new JSONObject().put("name", "?").put("power", "8888888").put("slots", new JSONObject()))
                .put(new JSONObject().put("name", "Артур").put("power", "3730361").put("def", "1633").put("slots", new JSONObject()).put("cnn_verified", arthurCv)))
            .put("changes", new org.json.JSONArray());
        FileOutputStream pdbFos = new FileOutputStream(new File(pdbDir, "profile_db.json"));
        pdbFos.write(seedDbObj.toString().getBytes("UTF-8"));
        pdbFos.close();
        ProfileDb pdb = ProfileDb.get(new Context(assetsDir, pdbDir));
        JSONObject uiJson = pdb.verifiedHeroesUiJson();
        check(uiJson.getBoolean("ok") && uiJson.getInt("cnn_count") == 1 && uiJson.getInt("total_count") == 1,
            "ProfileDb must purge '?' 8888888 and expose 1 verified hero, got: " + uiJson);
        JSONObject uiArthur = uiJson.getJSONArray("heroes").getJSONObject(0);
        check("71633".equals(uiArthur.getString("defense")) && uiArthur.getJSONArray("slots").length() == 4,
            "ProfileDb must heal Arthur defense 1633 -> 71633 and expose 4 equipment slots, got: " + uiArthur);

        check(uiArthur.getJSONObject("skills").getInt("max_level") == 35
            && uiArthur.getInt("awaken_level") == 21, "ProfileDb UI must expose skills and awakening");

        pdb.addStep(new JSONObject().put("phase","cnn").put("screen","cnn_step_1_1.jpg").put("verdict","kept text"));
        pdb.addStep(new JSONObject().put("phase","manual").put("screen","manual.jpg"));
        String verifiedBeforeDiagnostic=pdb.verifiedHeroesUiJson().toString();
        pdb.addStep(new JSONObject().put("phase","cnn").put("verdict","STOP diagnostic only")
            .put("skill_diagnostic",new JSONObject().put("identity_reason","identity_unconfirmed").put("badges",new org.json.JSONArray())));
        check(pdb.recentSteps().getJSONObject(2).getJSONObject("skill_diagnostic").getString("identity_reason").equals("identity_unconfirmed"),"STOP diagnostic must survive journal export");
        check(verifiedBeforeDiagnostic.equals(pdb.verifiedHeroesUiJson().toString()),"Diagnostic journal write must not change verified heroes/squads");
        pdb.markCnnScreenPruned("cnn_step_1_1.jpg");
        org.json.JSONArray logSteps=pdb.recentSteps();
        check(!logSteps.getJSONObject(0).has("screen") && logSteps.getJSONObject(0).getBoolean("screen_pruned")
            && "kept text".equals(logSteps.getJSONObject(0).getString("verdict")),"Mini cleanup must preserve text and mark removed image");
        check("manual.jpg".equals(logSteps.getJSONObject(1).getString("screen")),"Manual screenshots must be untouched");

        // Partial BM change must update power/BM without wiping existing verified stat_popups
        pdb.upsertVerifiedHeroByName("H03", 10007, "Артур", "UR", "150", "3800000", "24783", "5868878", "34829", "350",
            new JSONObject().put("hero_code", "H03").put("name", "Артур").put("bm", "3800000").put("inspection_complete", false));
        JSONObject uiArthurAfterPartial = pdb.verifiedHeroesUiJson().getJSONArray("heroes").getJSONObject(0);
        check("3800000".equals(uiArthurAfterPartial.getString("bm")) && "71633".equals(uiArthurAfterPartial.getString("defense")),
            "Partial BM update must preserve previously verified popup defense 71633, got: " + uiArthurAfterPartial);

        check(uiArthurAfterPartial.getJSONObject("skills").getJSONArray("levels").getInt(0) == 35
            && uiArthurAfterPartial.getInt("awaken_level") == 21, "Partial update must preserve skills/awakening");

        pdb.upsertVerifiedHeroByName("H03",10007,"Артур","UR","150","3800000","24783","5868878","34829","350",
            new JSONObject().put("bm","3800000").put("inspection_complete",false).put("skill_revalidation_required",true));
        JSONObject uiRevalidate=pdb.verifiedHeroesUiJson().getJSONArray("heroes").getJSONObject(0);
        check(!uiRevalidate.optBoolean("inspection_complete")&&!uiRevalidate.has("skills"),"Suspect old skills cannot stay marked complete/visible during same-BM revalidation");
        check("71633".equals(uiRevalidate.getString("defense")),"Revalidation must retain verified stats");

        // Game-client network desync guard ([-10013] zeroed global Building/Crow/StarSystem/Tech bonuses at high BM)
        JSONObject desyncedAtkPopup = new JSONObject()
            .put("total", 24783L).put("bonus_sum", 24782L)
            .put("rows", new org.json.JSONArray()
                .put(new JSONObject().put("label", "Общая Атака героя").put("value", 24783L))
                .put(new JSONObject().put("label", "Бонус уровня").put("value", 13966L))
                .put(new JSONObject().put("label", "Бонус звездного уровня").put("value", 3988L))
                .put(new JSONObject().put("label", "Бонус снаряжения").put("value", 6828L))
                .put(new JSONObject().put("label", "Бонус зданий").put("value", 0L))
                .put(new JSONObject().put("label", "Бонус Ворона").put("value", 0L))
                .put(new JSONObject().put("label", "Звездная система").put("value", 0L)));
        check(HeroInspectorEngine.isClientGlobalBonusDesynced(desyncedAtkPopup, "attack", "3730361"),
            "Zeroed Building/Crow/StarSystem on 3.73M BM hero must be flagged as client network desync");
        check(!HeroInspectorEngine.isClientGlobalBonusDesynced(desyncedAtkPopup, "attack", "900000"),
            "Starter hero (< 1.5M BM) without buildings/Crow must NOT be flagged as desync");
        JSONObject healthyLeadPopup = new JSONObject()
            .put("total", 454L).put("bonus_sum", 454L)
            .put("rows", new org.json.JSONArray()
                .put(new JSONObject().put("label", "Лидерство").put("value", 454L))
                .put(new JSONObject().put("label", "Бонус уровня").put("value", 350L))
                .put(new JSONObject().put("label", "Бонус зданий").put("value", 102L))
                .put(new JSONObject().put("label", "Выживший").put("value", 0L))
                .put(new JSONObject().put("label", "Бонус технологий").put("value", 2L)));
        check(!HeroInspectorEngine.isClientGlobalBonusDesynced(healthyLeadPopup, "leadership", "4292825"),
            "Healthy leadership popup (buildings=102, tech=2) must NOT be flagged as desync");
        JSONObject desyncedLeadPopup = new JSONObject()
            .put("total", 350L).put("bonus_sum", 350L)
            .put("rows", new org.json.JSONArray()
                .put(new JSONObject().put("label", "Лидерство").put("value", 350L))
                .put(new JSONObject().put("label", "Бонус уровня").put("value", 350L))
                .put(new JSONObject().put("label", "Бонус зданий").put("value", 0L))
                .put(new JSONObject().put("label", "Выживший").put("value", 0L))
                .put(new JSONObject().put("label", "Бонус технологий").put("value", 0L)));
        check(HeroInspectorEngine.isClientGlobalBonusDesynced(desyncedLeadPopup, "leadership", "3730361"),
            "Zeroed Building+Tech leadership popup on 3.73M BM hero must be flagged as client network desync");

        // --- Field Report v1.0.30 Regressions (07.12, 21730d1) ---
        // 1) 10-row Health STAT_POPUP must assign row[7] = "Бонус Зала чести" (never "Выживший")
        Bitmap fKlerHp = loadRaw(new File(framesDir, "kler_hp_popup_720.raw"));
        SceneUiCnn.UiBox klerHpBox = scene.analyze(fKlerHp).box("stat_popup_box", 0.25f);
        JSONObject klerHpOut = eng.readVerifiedStatPopup(fKlerHp, klerHpBox, "health");
        check(klerHpOut != null && klerHpOut.getLong("total") == 8106377L,
            "Kler 720p health popup must verify 8106377, got: " + klerHpOut);
        check("Бонус Зала чести".equals(klerHpOut.getJSONArray("rows").getJSONObject(7).getString("label")),
            "10-row health popup row[7] must be 'Бонус Зала чести'");

        // 2) Shrunk left label on single-'0' row in 720p Defense STAT_POPUP must NOT bottom-chop '0'
        Bitmap fKlerDefZero = loadRaw(new File(framesDir, "kler_def_shrunk_zero_720.raw"));
        SceneUiCnn.UiBox klerDefBox = scene.analyze(fKlerDefZero).box("stat_popup_box", 0.25f);
        JSONObject klerDefOut = eng.readVerifiedStatPopup(fKlerDefZero, klerDefBox, "defense");
        check(klerDefOut != null && klerDefOut.getLong("total") == 67999L,
            "Shrunk-label single-'0' defense popup must still verify 67999, got: " + klerDefOut);

        // 3) 10-page native 720p HERO_STATS_DIALOG merge must recover all 25/25 unique canonical sections in order
        org.json.JSONArray klerPages = new org.json.JSONArray();
        for (int ci = 0; ci < 10; ci++) {
            Bitmap fChart = loadRaw(new File(framesDir, String.format("kler_chart_%02d.raw", ci)));
            klerPages.put(eng.readChartPageStructured(fChart));
        }
        org.json.JSONArray klerMerged = HeroInspectorEngine.mergeChartSectionPagesForClass(
            klerPages, true, HeroInspectorEngine.heroClassGenitiveRu("Клэр"));
        check(klerMerged.length() == 25, "Kler 10-page chart must merge all 25 sections, got: " + klerMerged.length());
        check("Общая Защита героя".equals(klerMerged.getJSONObject(2).getString("title"))
            && "67999".equals(klerMerged.getJSONObject(2).getString("total")),
            "Kler chart section[2] must be 'Общая Защита героя' = 67999, got: " + klerMerged.getJSONObject(2));

        // 4) Shield-verified 31-hero classes (Ulfrid = колдуна, Red Lady / Sintiya = рейнджера, Marlena = воина)
        check("колдуна".equals(HeroInspectorEngine.heroClassGenitiveRu("Ульфрид"))
            && "колдуна".equals(HeroInspectorEngine.heroClassGenitiveRu("Анни"))
            && "колдуна".equals(HeroInspectorEngine.heroClassGenitiveRu("Джокер"))
            && "рейнджера".equals(HeroInspectorEngine.heroClassGenitiveRu("Красная Леди"))
            && "рейнджера".equals(HeroInspectorEngine.heroClassGenitiveRu("Синтия"))
            && "воина".equals(HeroInspectorEngine.heroClassGenitiveRu("Марлена")),
            "31-hero shield class mapping mismatch");

        // 5) Unexpected STAT_POPUP at SUMMARY_AND_ID must safely tap neutral area instead of stopping
        HeroInspectorEngine engUnexp = new HeroInspectorEngine(scene, hero, ocr, eqStore, eqCache);
        HeroInspectorEngine.PlannedAction aUnexp = engUnexp.step(fPopup, "unexp_popup");
        checkSafeTap(aUnexp, scene.analyze(fPopup));

        // 7) VerifiedEquipmentCache schema v2 -> v3 migration preserves verified slots while dropping v1.0.30 hero snapshots
        File v2CacheDir = new File(storeRoot, "v2_cache");
        v2CacheDir.mkdirs();
        JSONObject v2Root = new JSONObject()
            .put("schema", 2)
            .put("slots", new JSONObject().put("H01:tl", new JSONObject().put("badge_level", "60")))
            .put("heroes", new JSONObject().put("H01", new JSONObject().put("hero_snapshot", new JSONObject().put("bm", "4454638"))));
        FileOutputStream v2Fos = new FileOutputStream(new File(v2CacheDir, "verified_equipment_cache.json"));
        v2Fos.write(v2Root.toString().getBytes("UTF-8"));
        v2Fos.close();
        VerifiedEquipmentCache migratedV3 = new VerifiedEquipmentCache(v2CacheDir);
        check(migratedV3.getVerifiedHeroSnapshot("H01") == null,
            "Schema v2 -> v3 migration must drop incomplete v1.0.30 hero snapshot");

        // 8) ProfileDb healCnnHeroRecord heals 10-row health row[7], Ulfrid class headers, duplicates, and 'Бонус эры'
        org.json.JSONArray ulfHpRows = new org.json.JSONArray();
        for (int ri = 0; ri < 10; ri++) {
            ulfHpRows.put(new JSONObject().put("label", ri == 7 ? "Пробуждение героя" : ("L" + ri)).put("value", ri == 0 ? 7511956L : 100L));
        }
        org.json.JSONArray ulfChart = new org.json.JSONArray()
            .put(new JSONObject().put("title", "Атака героя-воина ↑").put("total", "43.0%").put("is_percent", true)
                .put("rows", new org.json.JSONArray().put(new JSONObject().put("label", "Эпоха").put("value", "5.0%"))))
            .put(new JSONObject().put("title", "Атака героя-колдуна ↑").put("total", "43.0%").put("is_percent", true)
                .put("rows", new org.json.JSONArray()));
        JSONObject ulfCv = new JSONObject()
            .put("hero_code", "H12").put("name", "Ульфрид").put("rarity", "UR").put("bm", "2148315").put("level", "150")
            .put("inspection_complete", true)
            .put("skills", new JSONObject(hRec.getJSONObject("skills").toString()))
            .put("stat_popups", new JSONObject()
                .put("health", new JSONObject().put("total", 7511956L).put("bonus_sum",7511956L).put("rows", ulfHpRows))
                .put("attack", new JSONObject().put("total",40376L).put("bonus_sum",40376L))
                .put("defense", new JSONObject().put("total",55033L).put("bonus_sum",55033L))
                .put("leadership", new JSONObject().put("total",454L).put("bonus_sum",454L)))
            .put("chart_sections", ulfChart);
        ProfileDb pdbHeal = ProfileDb.get(ctx);
        pdbHeal.upsertVerifiedHeroByName("H12", 12, "Ульфрид", "UR", "150", "2148315", "40376", "7511956", "55033", "454", ulfCv);
        org.json.JSONArray uiHeroes = pdbHeal.verifiedHeroesUiJson().getJSONArray("heroes");
        JSONObject uiUlf = null;
        for (int hi = 0; hi < uiHeroes.length(); hi++) {
            if ("Ульфрид".equals(uiHeroes.getJSONObject(hi).optString("name", ""))) {
                uiUlf = uiHeroes.getJSONObject(hi);
                break;
            }
        }
        check(uiUlf != null, "Ulfrid must be present in ProfileDb.verifiedHeroesUiJson()");
        org.json.JSONArray healedSecs = uiUlf.getJSONArray("chart_sections");
        check(healedSecs.length() == 1 && "Атака героя-колдуна ↑".equals(healedSecs.getJSONObject(0).getString("title")),
            "ProfileDb must rewrite Ulfrid warrior header to mage and deduplicate, got: " + healedSecs);
        check("Бонус эры".equals(healedSecs.getJSONObject(0).getJSONArray("rows").getJSONObject(0).getString("label")),
            "ProfileDb must heal 'Эпоха' -> 'Бонус эры'");
        check("Бонус Зала чести".equals(uiUlf.getJSONObject("stat_popups").getJSONObject("health").getJSONArray("rows").getJSONObject(7).getString("label")),
            "ProfileDb must heal 10-row health row[7] -> 'Бонус Зала чести'");

        // 9) Zero-Stat-Popup E2E on real 720p Kler: card -> chart (10 pages) -> X -> ZERO stat popup taps & ZERO equip taps -> Stars tab!
        Bitmap fKlerCard = loadRaw(new File(framesDir, "kler_card_720.raw"));
        VerifiedEquipmentCache coldKlerCache = new VerifiedEquipmentCache(new File(storeRoot, "kler_cold_cache"));
        HeroInspectorEngine engKlerZeroPop = new HeroInspectorEngine(scene, hero, ocr, eqStore, coldKlerCache);
        landToTop(engKlerZeroPop, fListAll, liveLower);
        HeroInspectorEngine.PlannedAction klOpenChart = engKlerZeroPop.step(fKlerCard, "kl_open_chart");
        checkSafeTap(klOpenChart, scene.analyze(fKlerCard));
        check(klOpenChart.targetLabel.contains("диаграммы"), "Kler first card action must open chart directly, got: " + klOpenChart.targetLabel);
        for (int ci = 0; ci < 10; ci++) {
            Bitmap fc = loadRaw(new File(framesDir, String.format("kler_chart_%02d.raw", ci)));
            HeroInspectorEngine.PlannedAction sw = engKlerZeroPop.step(fc, "kl_sw_" + ci);
            check(HeroInspectorEngine.ACT_SWIPE.equals(sw.kind), "Kler chart page " + ci + " must swipe");
        }
        Bitmap fKlerBot = loadRaw(new File(framesDir, "kler_chart_09.raw"));
        HeroInspectorEngine.PlannedAction klCloseChart = engKlerZeroPop.step(fKlerBot, "kl_close_chart");
        checkSafeTap(klCloseChart, scene.analyze(fKlerBot));
        check(klCloseChart.decisionReason.contains("без лишних кликов"),
            "All 4 Kler base stats must verify directly from chart with zero popup clicks, got: " + klCloseChart.decisionReason);
        // Next step back on Kler card MUST skip all 4 stat popups AND resolve all 4 armor slots via EquipmentTable in 0 clicks -> straight to Stars tab!
        HeroInspectorEngine.PlannedAction klNextAfterChart = engKlerZeroPop.step(fKlerCard, "kl_after_chart");
        checkSafeTap(klNextAfterChart, scene.analyze(fKlerCard));
        check(klNextAfterChart.targetLabel.contains("Звёзды") || klNextAfterChart.decisionReason.contains("Шаг 9"),
            "After chart closes on SSR Kler, engine must jump straight to Step 9 Stars tab (0 popup taps + 0 gear taps!), got: "
            + klNextAfterChart.targetLabel + " / " + klNextAfterChart.decisionReason);
        JSONObject klRec = engKlerZeroPop.currentPartialHeroRecord();
        JSONObject klSp = klRec.getJSONObject("stat_popups");
        check(klSp.getJSONObject("attack").getLong("total") == 90503L
            && klSp.getJSONObject("health").getLong("total") == 8106377L
            && klSp.getJSONObject("defense").getLong("total") == 67999L
            && klSp.getJSONObject("leadership").getLong("total") == 454L
            && klRec.getJSONArray("chart_sections").length() == 25
            && klRec.getJSONObject("equipment_slots").length() == 4,
            "Kler partial record must hold all 4 chart-verified popups, 25 chart sections, and 4 table-verified gear slots");

        System.out.println("PASS: Full 11-step CNN route, warm cache skip, invalidation & 4 safety gates verified!");
    }
}
""",
                encoding="utf-8",
            )

            classes = tdir / "classes"
            classes.mkdir()
            compile_cmd = [
                javac, "-encoding", "UTF-8", "-source", "8", "-target", "8",
                "-cp", json_jar,
                "-d", str(classes),
                str(stubs / "android/graphics/Bitmap.java"),
                str(stubs / "android/content/res/AssetManager.java"),
                str(stubs / "android/content/Context.java"),
                str(stubs / "android/util/AtomicFile.java"),
                str(JAVA_SRC / "ErrorPlate.java"),
                str(JAVA_SRC / "HeroScreen.java"),
                str(JAVA_SRC / "DigitOcr.java"),
                str(JAVA_SRC / "CnnOps.java"),
                str(JAVA_SRC / "HeroIdCnn.java"),
                str(JAVA_SRC / "SceneUiCnn.java"),
                str(REPO / "scripts/tests/SceneInputSizeTest.java"),
                str(REPO / "scripts/tests/GriffithSceneFailureTest.java"),
                str(REPO / "scripts/tests/AutoSceneResolutionTest.java"),
                str(JAVA_SRC / "RuTextOcrCnn.java"),
                str(JAVA_SRC / "EquipmentObservationStore.java"),
                str(JAVA_SRC / "VerifiedEquipmentCache.java"),
                str(JAVA_SRC / "EquipmentTable.java"),
                str(JAVA_SRC / "HeroInspectorEngine.java"),
                str(JAVA_SRC / "ProfileDb.java"),
                str(stubs / "ru/doublejoy/asylumhelper/RouteE2ETestMain.java"),
            ]
            subprocess.run(compile_cmd, check=True)

            store_dir = tdir / "stores"
            store_dir.mkdir()
            run_cmd = [
                java, "-cp", f"{classes}:{json_jar}",
                "ru.doublejoy.asylumhelper.RouteE2ETestMain",
                str(ASSETS), str(frames_dir), str(store_dir),
            ]
            res = subprocess.run(run_cmd, capture_output=True, text=True)
            if res.returncode != 0:
                self.fail(f"JVM E2E failed (rc={res.returncode}):\nSTDOUT:\n{res.stdout}\nSTDERR:\n{res.stderr}")
            self.assertIn("PASS: Full 11-step CNN route", res.stdout)
            sizes = subprocess.run([java, "-cp", f"{classes}:{json_jar}",
                "ru.doublejoy.asylumhelper.SceneInputSizeTest", str(ASSETS), str(frames_dir)],
                check=True, capture_output=True, text=True)
            print(sizes.stdout)

            for line in res.stdout.splitlines():
                if line.startswith(("BOUNDARY ", "RETURN ", "ROBIN ", "LOCKED_RETURN", "KHASTAR ")):
                    print(line)


if __name__ == "__main__":
    unittest.main(verbosity=2)
