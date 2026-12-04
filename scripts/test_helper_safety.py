#!/usr/bin/env python3
"""Проверки исправлений Помощника без сборки APK и без сетевых запросов.

Запуск: python3 -B scripts/test_helper_safety.py
Нужен node. При наличии javalang дополнительно разбираются изменённые Java-файлы.
Проверки исходников не заменяют компиляцию и тестирование жизненного цикла Android.
"""
import importlib.util
import json
from pathlib import Path
import re
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "asylum_helper_apk/src/ru/doublejoy/asylumhelper"
HTML = ROOT / "asylum_helper_apk/assets/helper.html"


class HelperSafetyTests(unittest.TestCase):
    def test_profile_javascript(self):
        html = HTML.read_text()
        functions = html[html.index("function readProfile("):html.index("function restoreProfile(")]
        test = r'''
const vm = require('node:vm'), assert = require('node:assert/strict');
const functions = FUNCTIONS;
function setup({local, file='', localFails=false, fileOK=true, fileThrows=false}={}) {
  const statuses=[]; let saved=null, value=local;
  const storage={};
  Object.defineProperty(storage,'profile', {
    get(){return value;}, set(v){if(localFails)throw Error('disk full');value=v;}
  });
  const context={localStorage:storage, AH:{loadProfile(){return file;},saveProfile(p){
    saved=p;if(fileThrows)throw Error('I/O');return fileOK;
  }},rowsOf:()=>[],document:{getElementById:()=>({value:''})},
  setStatus:(text,ok)=>statuses.push({text,ok})};
  vm.createContext(context);vm.runInContext(functions,context);
  return {run:code=>vm.runInContext(code,context),statuses,saved:()=>saved};
}
let c=setup();c.run('saveProfile(false)');assert.equal(c.statuses.at(-1).ok,true);
c=setup({fileOK:false});c.run('saveProfile(false)');assert.equal(c.statuses.at(-1).ok,false);
assert.ok(c.statuses.at(-1).text.includes('только копия'));
c=setup({fileThrows:true});c.run('saveProfile(true)');assert.equal(c.statuses.at(-1).ok,false);
c=setup({localFails:true});c.run('saveProfile(false)');assert.equal(c.statuses.at(-1).ok,false);
assert.ok(c.statuses.at(-1).text.includes('Файл профиля сохранён'));
c=setup({localFails:true,fileOK:false});c.run('saveProfile(false)');
assert.ok(c.statuses.at(-1).text.includes('не сохранён'));
c=setup({local:'broken',file:'{"uid":"recovered"}'});
assert.equal(c.run('loadP().uid'),'recovered');
c=setup({local:'[]',file:'{"uid":"recovered"}'});assert.equal(c.run('loadP().uid'),'recovered');
c=setup({local:'{"uid":"old","updated":"2026-12-01"}',file:'{"uid":"new","updated":"2026-12-02"}'});
assert.equal(c.run('loadP().uid'),'new');c.run('saveProfile(false)');assert.equal(JSON.parse(c.saved()).uid,'new');
c=setup({local:'{"uid":"local","updated":"2026-12-02"}',file:'{"uid":"old","updated":"2026-12-01"}'});
assert.equal(c.run('loadP().uid'),'local');
c=setup({local:'{"uid":"local"}',file:'broken'});assert.equal(c.run('loadP().uid'),'local');
console.log('PASS: save failures, partial copies, silent error, malformed JSON recovery, newest copy and UID preservation');
'''.replace("FUNCTIONS", json.dumps(functions, ensure_ascii=False))
        subprocess.run(["node", "-e", test], check=True)
        script = re.search(r"<script>(.*?)</script>", html, re.S)[1]
        subprocess.run(["node", "--check"], input=script, text=True, check=True)

    def test_profile_atomic_storage(self):
        main = (SRC / "MainActivity.java").read_text()
        save = main[main.index("public boolean saveProfile"):main.index("public String getScans")]
        for required in ("synchronized (PROFILE_LOCK)", "new AtomicFile", "file.startWrite()",
                         "file.finishWrite(out)", "file.failWrite(out)", "file.openRead()", "new JSONObject(json)"):
            self.assertIn(required, save)
        self.assertNotIn('openFileOutput("profile.json"', main)

    def test_capture_worker_ownership(self):
        capture = (SRC / "CaptureService.java").read_text()
        self.assertIn('new HandlerThread("helper-capture")', capture)
        self.assertIn("worker.post(() -> initialize(intent, dm))", capture)
        self.assertIn("projection.registerCallback(callback, worker)", capture)
        self.assertIn("s.worker.post(() -> s.requestFrame(key))", capture)
        self.assertIn("worker.postDelayed(this::grab", capture)
        self.assertNotIn("main.postDelayed(this::grab", capture)
        self.assertIn("captureThread.quitSafely()", capture)
        self.assertNotIn("removeCallbacksAndMessages", capture)  # не терять очередь закрытия потока
        self.assertIn("catch (OutOfMemoryError", capture)
        self.assertIn("if (bitmap != null) bitmap.recycle()", capture)

    def test_gallery_and_lifecycle(self):
        main = (SRC / "MainActivity.java").read_text()
        scan = (SRC / "ScanActivity.java").read_text()
        self.assertNotIn("pendingScanKey", main)
        self.assertNotIn("requestCode == 78", main)
        self.assertIn('i.setAction("gallery")', main)
        self.assertIn("getLastNonConfigurationInstance()", scan)
        self.assertIn("onRetainNonConfigurationInstance()", scan)
        self.assertIn("new TransferJob(getApplicationContext(), category)", scan)
        self.assertIn("WeakReference<ScanActivity>", scan)
        self.assertIn('"helper-file-transfer"', scan)
        self.assertIn('out.putString("phase", phase)', scan)
        self.assertIn('"working".equals(phase)', scan)
        self.assertIn("повтори действие вручную", scan)
        self.assertIn('"picker".equals(phase)', scan)
        self.assertIn("if (!resumed || isFinishing() || isDestroyed()", scan)
        self.assertIn("if (owner.get() == a) owner.clear()", scan)
        self.assertIn('openOutputStream(uri, "wt")', scan)

    def test_webview_restrictions(self):
        main = (SRC / "MainActivity.java").read_text()
        html = HTML.read_text()
        self.assertIn('HELPER_PAGE = "file:///android_asset/helper.html"', main)
        for setting in ("setAllowFileAccess(false)", "setAllowContentAccess(false)",
                        "setAllowFileAccessFromFileURLs(false)", "setAllowUniversalAccessFromFileURLs(false)",
                        "setBlockNetworkLoads(true)"):
            self.assertIn(setting, main)
        self.assertEqual(main.count("shouldOverrideUrlLoading("), 2)
        self.assertEqual(main.count("shouldInterceptRequest("), 2)
        self.assertIn("return !isHelperPage(", main)
        self.assertIn('view.removeJavascriptInterface("AndroidHost")', main)
        for rule in ("Content-Security-Policy", "frame-src 'none'", "object-src 'none'", "connect-src 'none'"):
            self.assertIn(rule, html)

    def test_video_recording(self):
        """Видео пишется в тот же VirtualDisplay (повторный createVirtualDisplay на Android 14 запрещён)."""
        capture = (SRC / "CaptureService.java").read_text()
        overlay = (SRC / "OverlayService.java").read_text()
        uploader = (SRC / "ProfileUploader.java").read_text()
        scan = (SRC / "ScanActivity.java").read_text()
        self.assertEqual(capture.count("createVirtualDisplay("), 1)
        # 05.12: обрыв по 15 МБ (BlueStacks ~25 с на часть) — запись продолжается сама, без игрока
        self.assertIn("continueNextPart", capture)
        self.assertIn("if (limitReached && saved && videoPart < maxParts())", capture)
        self.assertIn("isVideoMode()", capture)          # плашка таймера не мигает меню между частями
        self.assertIn("VIDEO_MAX_PARTS = 24", capture)
        self.assertIn("LESSON_MAX_PARTS = 60", capture)   # 20-минутный урок должен поместиться
        # 05.12 (телефон): рекордер умер тихо → stop() бросает — снятое не стирается, а сохраняется
        self.assertIn("videoTmp.length() > 0 && saveVideoPart", capture)
        self.assertNotIn("if (!saved && videoTmp != null) videoTmp.delete()", capture)
        self.assertIn("postDelayed(watch, 5000)", capture)  # сторож: не растёт часть 10 с → перезапуск
        self.assertIn("рекордер остановился сам", capture)
        # плашка записи показывает часть и очередь — игрок видит, что запись жива
        self.assertIn("часть %d · к отправке %d", overlay)
        for required in ("display.setSurface(r.getSurface())", "display.setSurface(reader.getSurface())",
                         "MediaRecorder.VideoSource.SURFACE", "MediaRecorder.VideoEncoder.H264",
                         "r.setMaxFileSize(VIDEO_MAX_BYTES)", "MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED",
                         "s.worker.post(() -> s.beginVideo(key))", "s.worker.post(() -> s.endVideo(false))",
                         "if (recording) endVideo(false);", "tmp.renameTo(file)", '".mp4"',
                         "Идёт запись видео"):
            self.assertIn(required, capture)
        # Предел видео должен уместиться в одну порцию отправки.
        self.assertIn("VIDEO_MAX_BYTES = 15L * 1024 * 1024", capture)
        # Запись не обрывается на 15 МБ: Android 8+ продолжает в следующую часть.
        for required in ("recorder.setNextOutputFile(tmp)", "MEDIA_RECORDER_INFO_MAX_FILESIZE_APPROACHING",
                         "MEDIA_RECORDER_INFO_NEXT_OUTPUT_FILE_STARTED", "worker.post(this::finishPart)",
                         "videoPart >= maxParts()", "saveVideoPart(nextTmp, nextFile)"):
            self.assertIn(required, capture)
        self.assertIn("MAX_TOTAL=16L*1024*1024", uploader)
        self.assertIn('n.endsWith(".mp4")', uploader)
        self.assertIn("CaptureService.startVideo(captureKey())", overlay)
        self.assertIn("CaptureService.stopVideo()", overlay)
        self.assertIn("CaptureService.isRecording()", overlay)
        self.assertIn('"video/mp4"', scan)
        self.assertIn('ext = ".mp4"', scan)

    def test_autopilot_safety(self):
        route = (SRC / "AutoRoute.java").read_text()
        tap = (SRC / "AutoTapService.java").read_text()
        overlay = (SRC / "OverlayService.java").read_text()
        manifest = (ROOT / "asylum_helper_apk/AndroidManifest.xml").read_text()
        xml = (ROOT / "asylum_helper_apk/res/xml/autotap_service.xml").read_text()
        # служба привязана только системой и умеет жесты; маршруты — только записанные игроком
        self.assertIn('android.permission.BIND_ACCESSIBILITY_SERVICE', manifest)
        self.assertIn('android:canPerformGestures="true"', xml)
        self.assertIn('static final String GAME = "com.phs.global"', route)
        # перед каждым шагом: служба, игра на переднем плане, сверка эскиза экрана
        verify = route[route.index("private void verify("):route.index("private void advance(")]
        for need in ("AutoTapService.enabled()", "GAME.equals(fg)", "same(want, got)", "VERIFY_TRIES"):
            self.assertIn(need, verify)
        self.assertLess(verify.index("GAME.equals(fg)"), verify.index("act(st)"))
        # жесты только из AutoRoute (координаты из маршрута), других вызовов dispatchGesture нет
        self.assertEqual(tap.count("dispatchGesture("), 1)
        self.assertNotIn("AutoTapService.gesture(", overlay)
        self.assertIn("player.stop(", overlay)
        self.assertIn("ProfileUploader.start(OverlayService.this", overlay)
        self.assertIn("OverlayService.passTouches(false)", route)
        # дежурство: задание из сети запускает только записанные игроком маршруты, координат не принимает
        duty = (SRC / "Duty.java").read_text()
        self.assertNotIn("AutoTapService.gesture", duty)
        self.assertNotIn("AutoTapService.back", duty)
        self.assertNotIn('"x0"', duty)
        self.assertIn("findRoute(name)", duty)
        self.assertIn("AutoRoute.GAME.equals(AutoTapService.foreground())", duty)
        self.assertIn("MAX_FAILS", duty)
        task = json.loads((ROOT / "helper_data/tasks/current.json").read_text())
        for key in ("id", "created", "active", "jobs"):
            self.assertIn(key, task)

    def test_hero_sweep_safety(self):
        """Обход героев: касания только по слотам, вкладкам, «✕» и «›»; кнопки трат не нажимаются никогда."""
        route = (SRC / "AutoRoute.java").read_text()
        db_src = (SRC / "ProfileDb.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(abs(fx - 0.5) < 0.03 and 0.72 < fy < 0.90,
                             f"обход героев не должен попадать в кнопку «Получить» ({fx}, {fy})")
            self.assertFalse(0.75 < fy < 0.99 and fx < 0.35 and abs(fx - 0.16) > 0.02,
                             f"обход героев не должен попадать в нижние кнопки карточки ({fx}, {fy})")
        self.assertIn('float[] xm = bm != null ? xmark(bm)', sweep)   # «✕» ищется на свежем кадре всплывашки
        # 06.12 (пробуждение): вкладки ищутся по кнопкам (телефон 4 вкладки ≠ эмулятор 3), уровень с панели
        for marker in ('tabButtons(', 'awakenLevel(', 'heroes_sweep_awaken_', 'setAwaken('):
            self.assertIn(marker, sweep)
        self.assertIn('"awaken"', db_src)
        # на панели пробуждения кнопки «Усилить» не нажимаются
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(abs(fx - 0.5) < 0.03 and 0.72 < fy < 0.90,
                             f"«Усилить» пробуждения не нажимается ({fx}, {fy})")
        self.assertIn('0.921f, 0.196f', sweep)              # запасное «✕» для телефона
        self.assertIn('finish("Закрытый герой', sweep)       # стоп+выход на превью закрытого героя
        # 04.12: после обхода список героев не уходил — finish() делает системное «Назад»
        for marker in ('private void finish(String why)', 'exiting = true', 'stillList', 'AutoTapService.back()'):
            self.assertIn(marker, sweep)
        self.assertIn('nextHero(); return;', sweep)         # БМ не изменился — герой пропускается
        popup = sweep[sweep.index("private void scanNext()"):]
        self.assertLess(popup.index("shot("), popup.index("xmark(bm)"))  # снимок всплывашки → закрыть, не «Повысить»
        # 06.12: адаптивная геометрия (телефон 720×1552) и уровень вещи с бейджа «Lv.N»
        for marker in ('findBmBox()', 'findStats()', 'slotRects(', 'locateSlots()', 'slotLevel(int i)'):
            self.assertIn(marker, sweep)
        self.assertIn('"lvl"', db_src)
        self.assertIn('setHeroSlot(hero, SLOT_NAMES[i], ProfileDb.fpToJson(gfp), rarity, stars, lvl)', sweep)

    def test_error_plate_stop(self):
        """Запрос 49: модальная плашка игры = немедленный стоп записи и обхода; детектор ничего не нажимает."""
        plate = (SRC / "ErrorPlate.java").read_text()
        cap = (SRC / "CaptureService.java").read_text()
        route = (SRC / "AutoRoute.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        # детектор: светлое тело + оранжевая кнопка, пороги из замера 04.12 (720×1280)
        for marker in ('r >= 165 && g >= 170 && b >= 175', 'r >= 190 && g >= 120 && g <= 205 && b <= 115',
                       '0.62f * W', '0.10f * H'):
            self.assertIn(marker, plate)
        self.assertNotIn('tap', plate.lower())   # детектор только сигналит — никаких касаний
        # запись: закрытая часть проверяется на плашку (MediaMetadataRetriever, последний кадр)
        self.assertIn('checkPartForPlate', cap)
        self.assertIn('ErrorPlate.detect(f)', cap)
        self.assertIn('METADATA_KEY_DURATION', cap)
        self.assertIn('Плашка ошибки игры — запись остановлена', cap)
        # при остановке по плашке снятое сохраняется: endVideo(false) идёт после saveVideoPart-ветки endVideo
        self.assertIn('if (saved) checkPartForPlate(closedFile);', cap)
        # обход: плашка проверяется на каждом кадре grab() до любых действий
        self.assertIn('ErrorPlate.detect(bm)', route)
        self.assertIn('Плашка ошибки игры на экране — обход остановлен', sweep)
        # детектор не нажимает и «Подтвердить»: нет новых тапов с координатами кнопки (y≈0.52–0.57H, x≈0.32–0.68W)
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(0.30 < fx < 0.70 and 0.50 < fy < 0.60,
                             f"плашка не должна нажиматься автотапом ({fx}, {fy})")

    def test_name_fingerprint(self):
        """Запрос 50: герой анимируется всегда — отпечаток по статичной полосе имени,
        осадки карточки по имени и БМ (не по всему кадру), миграция старых записей."""
        route = (SRC / "AutoRoute.java").read_text()
        db_src = (SRC / "ProfileDb.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        # отпечаток по полосе имени (0.15–0.85 × 0.040–0.095), старый портретный удалён
        for marker in ('nameFp(', 'fpMass(', 'NAME_MASS_MIN = 20', '0.040f * H', '0.095f * H'):
            self.assertIn(marker, sweep)
        self.assertNotIn('0.055f * bm.getHeight()', sweep)
        # осадки: БМ + резкое имя + неподвижная протяжённость имени; сравнение всего кадра удалено
        self.assertIn('nameOk', sweep)
        self.assertNotIn('sameFp(', sweep)
        self.assertNotIn('lastAvFp', sweep)
        self.assertNotIn('Карточка не замирает', sweep)
        # миграция со старого отпечатка-портрета и фиксация нового
        self.assertIn('heroForMigration(power, atk, hp, nameCols)', sweep)
        self.assertIn('adoptNameFp(', sweep)
        self.assertIn('опознание переведено на отпечаток имени', sweep)
        # валидированные пороги в базе
        self.assertIn('NAME_FP_DIFF = 55', db_src)
        self.assertIn('NAME_FP_LOOSE = 40', db_src)
        self.assertIn('heroForMigration', db_src)
        self.assertIn('adoptNameFp', db_src)

    def test_panel_scroll_and_loose_migration(self):
        """07.12: панель «Характеристики» помнит прокрутку — сброс свайпом перед чтением;
        фолбэк-окна статов только для 1280; loose-миграция (БМ+отряд+ширина) только при
        уверенном зазоре; «?»-дубли удаляются; who() → unknown для «?»."""
        route = (SRC / "AutoRoute.java").read_text()
        db_src = (SRC / "ProfileDb.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        # свайп панели: палец вниз по x≈0.3, зона без кнопок-трат; флаг при входе в героя
        self.assertIn('panelTop()', sweep)
        self.assertIn('0.30f * dm.widthPixels, 0.62f * dm.heightPixels', sweep)
        self.assertIn('needPanelTop = true', sweep)
        self.assertGreaterEqual(sweep.count('needPanelTop = true'), 3)   # оба входа в карточку и «›»
        self.assertIn('if (needPanelTop) { needPanelTop = false; panelTop(); return; }', sweep)
        # свайп не тап: кнопки трат не нажимаются (регэксп tap( не должен видеть координат свайпа)
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(abs(fx - 0.5) < 0.03 and 0.72 < fy < 0.90)
        # статы: порог полосы 1.1%H (полоса 23–25px на 1560), фолбэк только 1280
        self.assertIn('b[1] - b[0] < Math.round(0.011f * H)', sweep)
        self.assertIn('} else if (H <= 1450) {', sweep)
        # loose-миграция и её вызов; dedup «?»-дублей; unknown в именах файлов
        self.assertIn('heroForMigrationLoose(power, nameCols, squad)', sweep)
        self.assertIn('second - bestScore < 0.3', db_src)
        self.assertIn('Убрал пустого героя-дубль', db_src)
        self.assertIn('return "unknown";', sweep)
        # запрос 56: плашка отряда (0.03–0.11H, x 0.60–1.0W — стрелка «←» отсечена), nameCols в зоне имени,
        # «?»-дубль не перехватывает опознание, removeHero по объекту, журнал+сводка в manifest посылки
        self.assertIn('Math.round(0.03f * H), Math.round(0.11f * H), WHITE195', sweep)
        self.assertIn('colClusters(frame, Math.round(0.60f * W), W, band[0], band[1], WHITE195)', sweep)
        self.assertIn('Y0 = Math.round(0.040f * bm.getHeight()), Y1 = Math.round(0.095f * bm.getHeight())', sweep)
        self.assertIn('"?".equals(hero.optString("name", ""))', sweep)
        self.assertIn('db.removeHero(hero);', sweep)
        self.assertIn('recentChanges(30)', (SRC / "ProfileUploader.java").read_text())
        self.assertIn('removeHero(JSONObject h)', db_src)
        self.assertIn('recentChanges(int max)', db_src)
        self.assertIn('heroSummary()', db_src)
        # запрос 57: телеметрия тапов — каждый автотап/свайп/«Назад» с координатами уходит в manifest
        self.assertIn('addTap("тап ', sweep)
        self.assertIn('String.format(java.util.Locale.ROOT, "%.3f/%.3f", fx, fy)', sweep)
        self.assertIn('private String phase()', sweep)
        self.assertIn('addTap("свайп панели', sweep)
        self.assertIn('addTap("Назад (выход из карточки)', sweep)
        self.assertIn('recentTaps()', db_src)
        self.assertIn('TAPS_CAP = 80', db_src)
        upl = (SRC / "ProfileUploader.java").read_text()
        self.assertIn('pr.put("taps",ru.doublejoy.asylumhelper.ProfileDb.get(c).recentTaps())', upl)
        # запрос 58: протокол решений — шаг = мини-скрин + «что нашёл / вывод / действие / куда тап»
        self.assertIn('private void logStep(String found, String verdict, String tap, boolean screen)', sweep)
        self.assertIn('CaptureService.saveMini(frame, name)', sweep)
        self.assertIn('db.addStep(o)', sweep)
        # шаги на ключевых решениях
        for marker in ('"это главный экран города"', '"это список героев"', '"это карточка героя — со середины не сканирую"',
                       '"герой НЕ опознан — создаю запись «?»"', '"опознан: "', '"есть незнакомые/изменённые вещи — сделаю снимки всплывах"',
                       '"все вещи знакомы — к вкладкам"', '"нужны снимки звёзд/навыков"', '"этот герой разобран — иду к следующему"'):
            self.assertIn(marker, sweep)
        self.assertIn('addStep(JSONObject o)', db_src)
        self.assertIn('STEPS_CAP = 400', db_src)
        self.assertIn('recentSteps()', db_src)
        self.assertIn('pr.put("steps",ru.doublejoy.asylumhelper.ProfileDb.get(c).recentSteps())', upl)
        self.assertIn('saveMini(android.graphics.Bitmap src, String name)', (SRC / "CaptureService.java").read_text())
        # «›» следующий герой: адаптивный детект (фикс 0.4625→0.479, кнопка 0.465–0.494H на 1560)
        self.assertIn('nextBtn(', sweep)
        self.assertIn('NEXT_BTN_X = 0.927f, NEXT_BTN_Y = 0.479f', sweep)
        self.assertNotIn('tap(0.9375f, 0.4625f', sweep)
        self.assertIn('a.length() < 300', db_src)

    def test_start_screen_detection(self):
        """Запрос 51+52: обход опознаёт стартовый экран (город / список / карточка героя) сам;
        с карточки выходит «←» к списку; перед первой карточкой всегда включает вкладку «Все»
        (на вкладках состав разный: «Все» — все герои, остальные — войны/рейнджеры/колдуны).
        Замеры: город goldBtn ≥800; карточка масса имени ≥30 (осевшие ≥45, списки ≤25), ext ≤300;
        плашка выбранной вкладки 0.10–0.30W, у «Все» центр x ≈ 0.138W, у остальных ≥0.30W."""
        route = (SRC / "AutoRoute.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        for marker in ('START_MASS_MIN = 30', 'START_EXT_MAX = 300', 'ALL_TAB_X = 0.137f',
                       'goldBtn(frame) >= 800', 'backToList(', 'AutoTapService.back()', 'selTab(',
                       'listScreen(frame) || selTab(frame) != null',
                       'Обход: старт с главного экрана', 'Обход: старт со списка героев',
                       'Обход: старт с карточки героя — выхожу к списку системным «Назад»',
                       'Не опознал стартовый экран', 'Не удалось включить вкладку «Все»'):
            self.assertIn(marker, sweep)
        # порядок: карточка (mass/ext) до listScreen внутри landingState==0
        zero = sweep[sweep.index('if (landingState == 0)'):]
        self.assertLess(zero.index('START_MASS_MIN'), zero.index('listScreen(frame)'))
        # «Все» включается ДО открытия первой карточки: selTab в landingState==1, тап первой карточки после
        one = sweep[sweep.index('if (landingState == 1)'):]
        self.assertLess(one.index('selTab(frame)'), one.index('FIRST_CARD_X'))
        # вкладка «Все» — только тап по плашке/центру первой вкладки, никаких тапов по кнопкам трат
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(abs(fx - 0.5) < 0.03 and 0.72 < fy < 0.90,
                             f"посадка не должна попадать в кнопки трат ({fx}, {fy})")

    def test_profile_seed(self):
        """Начальная база профиля — валидный JSON с таблицей героев; числа — строки цифр."""
        seed = json.loads((ROOT / "asylum_helper_apk/assets/profile_seed.json").read_text())
        self.assertGreaterEqual(len(seed["heroes"]), 24)
        names = [h["name"] for h in seed["heroes"]]
        self.assertEqual(len(names), len(set(names)))
        for h in seed["heroes"]:
            for f in ("power", "atk", "hp", "def", "lead"):
                if f in h:
                    self.assertRegex(h[f], r"^\d+$")
        capture = (SRC / "CaptureService.java").read_text()
        db = (SRC / "ProfileDb.java").read_text()
        self.assertIn("profile_seed.json", db)
        self.assertIn("grabFrame", capture)

    def test_lessons(self):
        overlay = (SRC / "OverlayService.java").read_text()
        up = (SRC / "ProfileUploader.java").read_text()
        self.assertIn('"lessons"', overlay)
        self.assertIn('"Обучение (уроки)"', overlay)
        self.assertIn("if(needLesson())return;", overlay)
        # ввод текста: фокус окна только на время ввода, затем возвращается FLAG_NOT_FOCUSABLE
        self.assertIn("lp.flags&=~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE", overlay)
        self.assertIn("lp.flags|=WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE", overlay)
        self.assertIn("if(root==null||typing)return;", overlay)
        self.assertIn('item.put("lesson_title",t)', up)
        # каталог уроков ассистента + «Своё…» с полем ввода; ключи постоянные и проходят проверку имени файла
        import re as _re0
        keys = _re0.findall(r'"(lesson_[a-z0-9_]+)"', _re0.search(r'LESSON_KEYS=\{(.*?)\};', overlay, _re0.S).group(1))
        titles = _re0.findall(r'"([^"]+)"', _re0.search(r'LESSON_TITLES=\{(.*?)\};', overlay, _re0.S).group(1))
        hints = _re0.findall(r'"([^"]+)"', _re0.search(r'LESSON_HINTS=\{(.*?)\};', overlay, _re0.S).group(1))
        self.assertGreaterEqual(len(keys), 15)
        self.assertEqual(len(keys), len(set(keys)))
        self.assertEqual((len(keys), len(keys)), (len(titles), len(hints)))
        for k in keys: self.assertRegex(k, r"^[a-z0-9_]{1,60}$")
        self.assertIn('"✎ Своё…"', overlay)
        self.assertIn("customLesson=true", overlay)
        # ключ урока проходит проверку имени файла CaptureService
        import re as _re
        def key(title):
            frm = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
            to = ["a","b","v","g","d","e","e","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","h","c","ch","sh","sch","","y","","e","yu","ya"]
            b = ""
            for ch in title.lower():
                if ch in frm: b += to[frm.index(ch)]
                elif "a" <= ch <= "z" or "0" <= ch <= "9": b += ch
                elif b and b[-1] != "_": b += "_"
            b = b.rstrip("_")[:36].rstrip("_") or "urok"
            return "lesson_" + b + "_ffff"
        for t in ("Сбор ресурсов утром", "Как ставить отряд №2 на короля демонов — подробно и долго", "!!!"):
            self.assertRegex(key(t), r"^[a-z0-9_]{1,60}$")

    def test_double_joy_receiver(self):
        """Запрос 61: логи, отчёты и видео — во второй репозиторий (Double-joy) в разные папки."""
        up = (SRC / "ProfileUploader.java").read_text()
        duty = (SRC / "Duty.java").read_text()
        self.assertIn('LOG_REPO="Slim-Sam/Double-joy"', up)
        self.assertIn('VIDEO_DIR="helper_data/videos"', up)
        self.assertIn('LOG_DIR="helper_data/logs"', up)
        # снимки остаются в основном репозитории
        self.assertIn('REPO="Slim-Sam/-Last-Asylum"', up)
        self.assertIn('DIR="helper_data/scans"', up)
        # видео отправляются отдельно от снимок
        self.assertIn('isVideo(File f)', up)
        self.assertIn('sent=sendBatch(c,h,cb,p,dir,shots,REPO,DIR,"screens","screens_","Снимки Помощника: ",sent,total,token);', up)
        self.assertIn('sent=sendBatch(c,h,cb,p,dir,vids,LOG_REPO,VIDEO_DIR,"videos","videos_","Видео Помощника: ",sent,total,token);', up)
        # логи-журнал в отдельную папку во втором репозитории
        self.assertIn('"https://api.github.com/repos/"+LOG_REPO+"/contents/"+LOG_DIR+"/"+name', up)
        # отчёты дежурства во второй репозиторий
        self.assertIn('ProfileUploader.LOG_REPO + "/contents/" + REPORT_DIR', duty)
        self.assertIn('REPORT_DIR = "helper_data/reports"', duty)
        # проверка доступа к приёмнику
        self.assertIn('checkLogRepo(token)', up)

    @unittest.skipUnless(importlib.util.find_spec("javalang"), "javalang не установлен: разбор Java пропущен")
    def test_java_syntax(self):
        import javalang
        for name in ("MainActivity", "CaptureService", "ScanActivity", "OverlayService", "AutoRoute", "AutoTapService", "Duty", "ProfileUploader"):
            with self.subTest(source=name):
                javalang.parse.parse((SRC / (name + ".java")).read_text())


if __name__ == "__main__":
    unittest.main(verbosity=2)
