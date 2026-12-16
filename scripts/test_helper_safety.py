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
        self.assertIn("s.worker.post(() -> s.requestFrame(key, shot))", capture)
        self.assertIn("worker.postDelayed(() -> grab(shot)", capture)
        self.assertNotIn("main.postDelayed(() -> grab(shot)", capture)
        self.assertNotIn("private static volatile ShotDone shotListener", capture)
        self.assertIn("captureThread.quitSafely()", capture)
        self.assertNotIn("removeCallbacksAndMessages", capture)  # не терять очередь закрытия потока
        self.assertIn("catch (OutOfMemoryError", capture)
        self.assertIn("if (bitmap != null) bitmap.recycle()", capture)

    def test_gallery_and_lifecycle(self):
        main = (SRC / "MainActivity.java").read_text()
        scan = (SRC / "ScanActivity.java").read_text()
        self.assertNotIn("pendingScanKey", main)
        # код 78 в MainActivity используется только для локального экспорта ZIP отчёта решений
        self.assertIn("ACTION_CREATE_DOCUMENT", main)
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
        # 1.0.35: one codec/surface, keyframe muxer rotation; no delayed recorder restart.
        encoder = (SRC / "SurfaceVideoRecorder.java").read_text()
        policy = (SRC / "VideoTimeline.java").read_text()
        self.assertNotIn("MediaRecorder", capture)
        self.assertNotIn("continueNextPart", capture)
        self.assertIn("VIDEO_MAX_PARTS = 24", capture)
        self.assertIn("LESSON_MAX_PARTS = 60", capture)
        self.assertIn("VideoTimeline.belongs(video, owner, recording)", capture)
        self.assertIn("video = null; // queued pumps", capture)
        self.assertIn("часть %d · к отправке %d", overlay)
        for required in ("display.setSurface(current.surface())", "display.setSurface(reader.getSurface())",
                         "s.worker.post(() -> s.beginVideo(key))", "s.worker.post(() -> s.endVideo(false))"):
            self.assertIn(required, capture)
        self.assertEqual(encoder.count("createEncoderByType("), 1)
        for required in ("COLOR_FormatSurface", "rotating && key", "codec.releaseOutputBuffer(index, false)",
                         "tmp.renameTo(file)", "listener.saved(file, part)", "codec.signalEndOfInputStream()"):
            self.assertIn(required, encoder)
        self.assertNotIn(".delete()", encoder)  # failures retained, not discarded as successful MP4
        self.assertIn("14L * 1024 * 1024", policy)  # payload margin below 16 MiB upload budget
        self.assertIn("timeline.stalled(now)", encoder)
        self.assertIn("VideoDiagnostics.event", encoder)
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
        # жесты: касание/проведение (маршруты, нейрообход) + щипок и проведение с остановкой (скрипты 14.12,
        # только из ScriptRunner с проверкой среды; проведение с остановкой — два диспетчера: ход и удержание)
        self.assertEqual(tap.count("dispatchGesture("), 4)
        for src in SRC.glob("*.java"):
            if src.name not in ("AutoTapService.java", "ScriptRunner.java"):
                text = src.read_text()
                self.assertNotIn("AutoTapService.pinch(", text, src.name)
                self.assertNotIn("AutoTapService.swipeHold(", text, src.name)
        self.assertNotIn("AutoTapService.gesture(", overlay)
        self.assertIn("player.stop(", overlay)
        self.assertIn("ProfileUploader.start(OverlayService.this", overlay)
        self.assertIn("OverlayService.passTouches(false, touchOwner)", route)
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
        """Обход героев: касания только по проверенным элементам; кнопки трат и запасные слепые координаты запрещены."""
        route = (SRC / "AutoRoute.java").read_text()
        db_src = (SRC / "ProfileDb.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(abs(fx - 0.5) < 0.03 and 0.72 < fy < 0.90,
                             f"обход героев не должен попадать в кнопку «Получить» ({fx}, {fy})")
            self.assertFalse(0.75 < fy < 0.99 and fx < 0.35 and abs(fx - 0.16) > 0.02,
                             f"обход героев не должен попадать в нижние кнопки карточки ({fx}, {fy})")
        for marker in ('HeroScreen.tabs(', 'awakenLevel(', 'heroes_sweep_awaken_', 'setAwaken(', 'verifiedTab('):
            self.assertIn(marker, sweep)
        self.assertIn('"awaken"', db_src)
        # запасные слепые координаты закрытия удалены в 1.0.21
        self.assertNotIn('0.921f, 0.196f', sweep)
        self.assertIn('finish("Закрытый герой', sweep)
        for marker in ('private void finish(String why)', 'exiting = true', 'stillList', 'AutoTapService.back()'):
            self.assertIn(marker, sweep)
        for marker in ('findBmBox()', 'findStats()', 'slotRects(', 'locateSlots()', 'slotLevel(int i)'):
            self.assertIn(marker, sweep)
        self.assertIn('"lvl"', db_src)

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
        # Saved-file callback schedules detection outside codec's held output buffer, guarded by owner.
        self.assertIn('VideoTimeline.belongs(video, owner, recording)) checkPartForPlate(file)', cap)
        encoder = (SRC / 'SurfaceVideoRecorder.java').read_text()
        self.assertLess(encoder.index('tmp.renameTo(file)'), encoder.index('listener.saved(file, part)'))
        # обход: плашка проверяется на каждом кадре grab() до любых действий
        self.assertIn('ErrorPlate.detect(bm)', route)
        self.assertIn('Плашка ошибки игры на экране — обход остановлен', sweep)
        # детектор не нажимает и «Подтвердить»: нет новых тапов с координатами кнопки (y≈0.52–0.57H, x≈0.32–0.68W)
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(0.30 < fx < 0.70 and 0.50 < fy < 0.60,
                             f"плашка не должна нажиматься автотапом ({fx}, {fy})")

    def test_name_fingerprint(self):
        """Герой анимируется всегда — отпечаток по статичной полосе имени,
        без небезопасного угадывания миграции по БМ при неоднозначности (1.0.20+)."""
        route = (SRC / "AutoRoute.java").read_text()
        db_src = (SRC / "ProfileDb.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        for marker in ('nameFp(', 'fpMass(', 'NAME_MASS_MIN = 20', '0.040f * H', '0.095f * H'):
            self.assertIn(marker, sweep)
        self.assertNotIn('0.055f * bm.getHeight()', sweep)
        self.assertIn('nameOk', sweep)
        self.assertNotIn('sameFp(', sweep)
        self.assertNotIn('lastAvFp', sweep)
        self.assertNotIn('Карточка не замирает', sweep)
        # в 1.0.20+ автоподстановка по БМ отключена в обходе, чтобы не переписать чужого героя
        self.assertNotIn('heroForMigration(power, atk, hp, nameCols)', sweep)
        self.assertIn('Герой не опознан однозначно — данные героя не изменены', sweep)
        self.assertIn('NAME_FP_DIFF = 55', db_src)

    def test_panel_scroll_and_loose_migration(self):
        """Панель «Характеристики» сбрасывается свайпом перед чтением;
        фолбэк-окна статов только для 1280; записи героев не удаляются автоматически (1.0.20+)."""
        route = (SRC / "AutoRoute.java").read_text()
        db_src = (SRC / "ProfileDb.java").read_text()
        sweep = route[route.index("static final class HeroSweep"):]
        self.assertIn('panelTop()', sweep)
        self.assertIn('0.30f * dm.widthPixels, 0.62f * dm.heightPixels', sweep)
        self.assertIn('needPanelTop = true', sweep)
        self.assertGreaterEqual(sweep.count('needPanelTop = true'), 3)
        self.assertIn('if (needPanelTop) { needPanelTop = false; panelTop(); return; }', sweep)
        for x, y in re.findall(r"tap\(([\d.]+)f, ([\d.]+)f", sweep):
            fx, fy = float(x), float(y)
            self.assertFalse(abs(fx - 0.5) < 0.03 and 0.72 < fy < 0.90)
        self.assertIn('b[1] - b[0] < Math.round(0.011f * H)', sweep)
        self.assertIn('} else if (H <= 1450) {', sweep)
        self.assertNotIn('db.removeHero(hero);', sweep)
        self.assertIn('HeroScreen.safeName(', sweep)
        self.assertIn('Math.round(0.03f * H), Math.round(0.11f * H), WHITE195', sweep)
        self.assertIn('colClusters(frame, Math.round(0.60f * W), W, band[0], band[1], WHITE195)', sweep)
        self.assertIn('Y0 = Math.round(0.040f * bm.getHeight()), Y1 = Math.round(0.095f * bm.getHeight())', sweep)
        self.assertIn('recentChanges(30)', (SRC / "ProfileUploader.java").read_text())
        self.assertIn('recentChanges(int max)', db_src)
        self.assertIn('heroSummary()', db_src)
        self.assertIn('addTap("тап ', sweep)
        self.assertIn('String.format(java.util.Locale.ROOT, "%.3f/%.3f", fx, fy)', sweep)
        self.assertIn('private String phase()', sweep)
        self.assertIn('addTap("свайп панели', sweep)
        self.assertIn('addTap("Назад (выход из карточки)', sweep)
        self.assertIn('recentTaps()', db_src)
        self.assertIn('TAPS_CAP = 80', db_src)
        upl = (SRC / "ProfileUploader.java").read_text()
        self.assertIn('pr.put("taps",db.recentTaps())', upl)
        self.assertIn('private void logStep(String found, String verdict, String tap, boolean screen)', sweep)
        self.assertIn('CaptureService.saveMini(frame, name,', sweep)
        self.assertIn('db.addStep(o)', sweep)
        self.assertIn('addStep(JSONObject o)', db_src)
        self.assertIn('STEPS_CAP = 400', db_src)
        self.assertIn('recentSteps()', db_src)
        self.assertIn('pr.put("steps",db.recentSteps())', upl)
        self.assertIn('saveMini(android.graphics.Bitmap src, String name)', (SRC / "CaptureService.java").read_text())
        self.assertIn('HeroScreen.nextButton(frame)', sweep)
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

    def test_account_snapshot_sources_removed(self):
        """Ни APK, ни генератор не восстанавливают персональные снимки/исключения."""
        data = json.loads((HTML.parent / "helper_data.json").read_text())
        self.assertEqual(data["account_heroes"], [])
        self.assertEqual(data["lab_skip"], {})
        self.assertEqual(data["calendar"], [])
        self.assertGreaterEqual(len(data["hero_roster"]), 31)  # general game reference stays
        self.assertTrue(all("days" not in d for d in data["demon_kings"]))
        generator = (ROOT / "asylum_helper_apk/make_helper_data.py").read_text()
        for assignment in ['data["account_heroes"] = []', 'data["lab_skip"] = {}', 'data["calendar"] = []']:
            self.assertIn(assignment, generator)
        import ast
        found = {}
        for node in ast.walk(ast.parse(generator)):
            if isinstance(node, ast.Assign):
                for target in node.targets:
                    if (isinstance(target, ast.Subscript) and isinstance(target.value, ast.Name)
                            and target.value.id == "data"):
                        key_node = target.slice
                        if hasattr(ast, 'Index') and isinstance(key_node, ast.Index):
                            key_node = key_node.value
                        try:
                            key = ast.literal_eval(key_node)
                            if key in ("account_heroes", "lab_skip", "calendar", "demon_kings"):
                                found[key] = ast.literal_eval(node.value)
                        except (ValueError, TypeError):
                            pass
        for key in ("account_heroes", "lab_skip", "calendar", "demon_kings"):
            self.assertEqual(found[key], data[key], key)
        html = HTML.read_text()
        for stale in ['[KTG]', 'SlimSam', 'Сервер #35', 'BASELINE_SKILLS_0712', 'SQUADS_DATA',
                      'buildBaselinePctSections', 'relicVal:', '96908179', '96 908 179', 'свежих CNN']:
            self.assertNotIn(stale, html)
        overlay = (SRC / "OverlayService.java").read_text()
        self.assertNotIn('optJSONArray("account_heroes")', overlay)
        self.assertNotIn('labSkip.has(', overlay)
        self.assertIn('ProfileDb.get(this).verifiedHeroesUiJson()', overlay)

    def test_profile_seed(self):
        """Чистая установка не получает снимок аккаунта из APK."""
        seed = json.loads((ROOT / "asylum_helper_apk/assets/profile_seed.json").read_text())
        self.assertEqual(seed["heroes"], [])
        capture = (SRC / "CaptureService.java").read_text()
        db = (SRC / "ProfileDb.java").read_text()
        self.assertNotIn('getAssets().open("profile_seed.json")', db)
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

    def test_private_repo_receiver(self):
        """С 1.0.19+ все выгрузки Помощника (снимки, видео, логи, отчёты) идут только в приватный основной репозиторий."""
        up = (SRC / "ProfileUploader.java").read_text()
        duty = (SRC / "Duty.java").read_text()
        self.assertNotIn("Double-joy", up)
        self.assertNotIn("Double-joy", duty)
        self.assertIn('REPO="Slim-Sam/-Last-Asylum"', up)
        self.assertIn('DIR="helper_data/scans"', up)
        self.assertIn('VIDEO_DIR="helper_data/videos"', up)
        self.assertIn('LOG_DIR="helper_data/logs"', up)
        self.assertIn('isVideo(File f)', up)
        self.assertIn('checkPrivate(token)', up)
        self.assertIn('ProfileUploader.REPO + "/contents/" + REPORT_DIR', duty)
        self.assertIn('REPORT_DIR = "helper_data/reports"', duty)

    def test_cnn_runner_overlay_passthrough(self):
        """Нейрообход CNN обязан включать OverlayService.passTouches(true) на время жеста и показывать компактную плашку Стоп."""
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        overlay = (SRC / "OverlayService.java").read_text()
        self.assertIn("if (!beginTouch(touchOwner))", runner)
        self.assertGreaterEqual(runner.count("endTouch(touchOwner);"), 4)
        self.assertIn("if(cnnInspector!=null&&cnnInspector.running())", overlay)
        self.assertIn("cnnInspector.stopByUser()", overlay)
        start = overlay[overlay.index("private void startOrStopCnnSweep()"):overlay.index("private String captureKey()")]
        self.assertIn("if(cnnInspector.running())cnnInspector.stopByUser()", start)
        self.assertIn("Предыдущий обход ещё завершает отчёт и очистку", start)
        self.assertIn("Завершение обхода…", overlay)

    def test_single_ui_version_consistency(self):
        """В helper.html версия приложения выводится строго один раз в <small id="ver">vX.Y.Z</small> и совпадает с AndroidManifest.xml."""
        manifest = (ROOT / "asylum_helper_apk/AndroidManifest.xml").read_text()
        html = HTML.read_text()
        m_ver = re.search(r'android:versionName="(1\.0\.\d+)"', manifest)
        self.assertIsNotNone(m_ver, "android:versionName не найден в AndroidManifest.xml")
        ver = m_ver.group(1)
        self.assertIn(f'<small id="ver">v{ver}</small>', html)
        all_vers = re.findall(r'(?<!\d)1\.0\.\d+(?!\d)', html)
        self.assertEqual(all_vers, [ver], f"Лишние или устаревшие номера версий в helper.html: {all_vers}")
        # Совместимость со встроенным WebView Android 9-11 / BlueStacks 5 (Chromium 74-83 < 86):
        # метод Element.replaceChildren() отсутствует в Chromium < 86 и ломал инициализацию кнопки «В игру».
        self.assertNotIn("replaceChildren", html)
        self.assertIn("window.triggerGoToGame", html)

    def test_crash_fixes_and_diagnostics(self):
        """Защита от вылета Помощника во время работы игры и нейрообхода (07.12, логи 59a748b/b9572eb/0c2c391):
        1) CaptureService.saveMini создаёт независимую уменьшенную копию ДО возврата (нет гонки с src.recycle() в Skia);
        2) MainActivity.WebViewClient перехватывает onRenderProcessGone и возвращает true (LMKD в фоне не роняет процесс);
        3) HeroInspectorRunner использует один HandlerThread вместо сотен new Thread(...) и уменьшает кадры отчёта;
        4) OverlayService.passTouches/hideForCapture переключаются на UI-поток;
        5) CrashDiagnostics сохраняет стек непойманных исключений и ApplicationExitInfo для журнала."""
        cap = (SRC / "CaptureService.java").read_text()
        save_mini = cap[cap.index("public static boolean saveMini("):cap.index("private void frame(TimedFrameDone cb)")]
        before_post, after_post = save_mini.split("s.worker.post(", 1)
        self.assertIn("Bitmap.createScaledBitmap(src,", before_post)
        self.assertIn("src.copy(", before_post)
        self.assertNotIn("src", after_post, "поток helper-capture не должен обращаться к src после возврата из saveMini")
        self.assertIn("ownedSmall.recycle()", after_post)
        self.assertIn("if (!posted) ownedSmall.recycle()", after_post)

        main = (SRC / "MainActivity.java").read_text()
        self.assertIn("public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail)", main)
        rpg = main[main.index("public boolean onRenderProcessGone("):main.index("created.addJavascriptInterface(")]
        self.assertIn("return true;", rpg)
        self.assertIn("view.destroy()", rpg)
        self.assertIn("resumed", rpg)

        runner = (SRC / "HeroInspectorRunner.java").read_text()
        self.assertNotIn("new Thread(", runner, "HeroInspectorRunner не должен порождать новые потоки на каждом шаге")
        self.assertIn('new HandlerThread("helper-cnn-worker")', runner)
        self.assertIn("wt.quitSafely()", runner)
        self.assertIn("REPORT_JPEG_MAX_W = 640", runner)

        store = (SRC / "DecisionReportStore.java").read_text()
        self.assertIn("MAX_STEPS = 1000", store)
        self.assertIn("MAX_STORE = 256L * 1024 * 1024", store)

        overlay = (SRC / "OverlayService.java").read_text()
        pt = overlay[overlay.index("public static void passTouches("):overlay.index("public static void restore(")]
        self.assertGreaterEqual(pt.count("Looper.myLooper()!=android.os.Looper.getMainLooper()"), 2)

        app = (SRC / "App.java").read_text()
        diag = (SRC / "CrashDiagnostics.java").read_text()
        upl = (SRC / "ProfileUploader.java").read_text()
        self.assertIn("CrashDiagnostics.install(this)", app)
        self.assertIn("setDefaultUncaughtExceptionHandler", diag)
        self.assertIn("getHistoricalProcessExitReasons", diag)
        self.assertIn('pr.put("diagnostics",diag)', upl)

    def test_hero_skills_dataset(self):
        data = json.loads((HTML.parent / "helper_data.json").read_text())
        heroes = data["hero_skills"]
        self.assertEqual(len(heroes), 33)
        self.assertIn("Стеллар", heroes)
        self.assertEqual(heroes["Клэр (UR)"]["q"], "UR")
        self.assertEqual(heroes["Эш (UR)"]["q"], "UR")
        for name, hero in heroes.items():
            with self.subTest(hero=name):
                self.assertIn(hero["role"], ["Танк", "Урон", "Поддержка"])
                self.assertIn(hero["tier"], "SABC")
                for key in ["summary", "worth", "prio"]:
                    self.assertTrue(hero[key])
                slots = [s["slot"] for s in hero["skills"]]
                self.assertEqual(slots, [1, 2, 3, 5] if hero["q"] == "SR" else [1, 2, 3, 4, 5])
                for sk in hero["skills"]:
                    self.assertTrue(sk["name"])
                    self.assertTrue(sk["desc"])
                    if sk["slot"] == 5:
                        continue
                    self.assertEqual(sk["scale"]["maxLv"], 30 if hero["q"] == "SR" else 40)
                    self.assertGreaterEqual(len(sk["scale"]["tiers"]), 4)
                    for tier in sk["scale"]["tiers"]:
                        for pair in tier:
                            self.assertEqual(len(pair), 2)
                            self.assertTrue(all(isinstance(v, (float, int)) for v in pair))
        self.assertEqual(len(heroes["Даскал"]["skills"][0]["scale"]["tiers"]), 5)
        self.assertEqual([v["lv"] for v in heroes["Марлена"]["awakenSkills"]], [1, 10, 20, 30, 40])

    def test_uploaded_report_cleanup_boundary(self):
        store = (SRC / "DecisionReportStore.java").read_text()
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        overlay = (SRC / "OverlayService.java").read_text()
        uploader = (SRC / "ProfileUploader.java").read_text()
        self.assertIn("reportStore.createActiveSession()", runner)
        self.assertIn("store.createActiveSession()", overlay)
        stop = runner[runner.index("private void stopInternal("):]
        self.assertLess(stop.index("postWorker(finalizeRun)"), stop.index("this.worker = null"))
        self.assertIn("closingStore.closeSession(session)", stop)
        self.assertIn("CaptureService.deleteConfirmedCnnMinis(minisToDelete", stop)
        self.assertIn("cnnInspector != owner[0]", overlay)
        # A failed start posts onFinished asynchronously; clearing ownership
        # immediately would discard the only user-visible storage error.
        self.assertIn("cnnInspector.start();", overlay)
        self.assertIn("restore(hideOwner)", overlay)
        self.assertNotIn("if(!cnnInspector.start()){cnnInspector=null;", overlay)
        self.assertIn('"reports_verified"', uploader)
        self.assertIn("store.removeUploaded(snapshot,reportReceipts(p))", uploader)
        self.assertIn('"helper_data/decision_reports"', uploader)
        self.assertIn("uploadSnapshot(snapshot.session).fingerprint.equals(snapshot.fingerprint)", store)
        self.assertIn('".uploaded-"+snapshot.session', store)
        self.assertIn("getCanonicalFile().equals", store)

    def test_selected_description_wait_frames_are_fresh_and_retained(self):
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        self.assertIn("++capturedFrameNumber", runner)
        self.assertIn('":frame:" + frameId', runner)
        process = runner[runner.index("private void processCapturedFrame("):runner.index("private void dispatchActionOnMain(")]
        self.assertNotIn("++capturedFrameNumber", process)
        wait = process[process.index("if (HeroInspectorEngine.ACT_WAIT.equals(plan.kind)) {"):]
        self.assertIn('"ожидание " + plan.durationMs + " мс", true)', wait)
        self.assertIn("requestNextCycle(plan.durationMs)", wait)
        self.assertIn("|| currentFrameReused || currentFrameSharesPreviousOutcome) return", runner)

    def test_scene_resolution_retries_are_automatic_and_not_settings(self):
        main = (SRC / "MainActivity.java").read_text()
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        scene = (SRC / "SceneUiCnn.java").read_text()
        engine = (SRC / "HeroInspectorEngine.java").read_text()
        self.assertNotIn('id="scene-model-resolution"', HTML.read_text())
        self.assertNotIn("setSceneModelInputWidth", main)
        self.assertNotIn("scene_model_input_width", runner)
        self.assertIn('o.put("scene_model_input", analyzed ? engine.currentSceneInputTrace() : "not_analyzed_invalid_capture")', runner)
        auto = scene[scene.index("static SceneResult analyzeAutomatic("):scene.index("static boolean needsResolutionRetry(")]
        self.assertIn("pass.run(bm, 96)", auto)
        self.assertIn("pass.run(bm, 144)", auto)
        self.assertIn("pass.run(bm, 192)", auto)
        self.assertNotIn("CaptureService", auto)
        self.assertIn("resolutionRecoveryGate(sr, sourceRef)", engine)
        self.assertIn("!sourceRef.equals(resolutionCandidateSource)", engine)
        self.assertIn("medium.sceneConfidence >= .75f && large.sceneConfidence >= .75f", scene)

    def test_problem_screens_do_not_degrade_recognition_input(self):
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        capture = (SRC / "CaptureService.java").read_text()
        process = runner[runner.index("private void processCapturedFrame("):runner.index("private void dispatchActionOnMain(")]
        self.assertLess(process.index("unusableFrame(beforeBm)"), process.index("engine.step(beforeBm, srcRef)"))
        analyzed = process[process.index("engine.step(beforeBm, srcRef)"):]
        self.assertLess(analyzed.index("engine.step(beforeBm, srcRef)"), analyzed.index("compressJpeg(beforeBm)"))
        self.assertNotIn("currentFrameDetailed", runner)
        self.assertNotIn("boolean detailed", runner)
        self.assertIn("int sw = REPORT_JPEG_MAX_W", runner)
        self.assertIn("target.compress(Bitmap.CompressFormat.JPEG, 60, bos)", runner)
        self.assertIn("int w = 360", capture)
        self.assertIn("CompressFormat.JPEG, 42, f", capture)
        self.assertNotIn("boolean detailed", capture)
        self.assertIn('o.put("frame_origin", currentFrameReused ? "after_reused" : "fresh_capture")', runner)

    def test_squad_badge_waits_for_top_banner(self):
        # Report 16.12 (1.0.71): Гриффит and Селия — a game notification covered the card, squad kept unknown.
        engine = (SRC / "HeroInspectorEngine.java").read_text()
        squad = engine[engine.index("squadReadRetries++;"):engine.index('squadObservation.put("attempts", squadReadRetries)')]
        self.assertIn('"banner".equals(squadRead.reason) && squadReadRetries <= SQUAD_BANNER_RETRIES', squad)
        self.assertIn("PlannedAction.waitFor(seen,", squad)
        self.assertIn("static final int SQUAD_BANNER_RETRIES = 4;", engine)
        self.assertIn("static final long SQUAD_BANNER_WAIT_MS = 900L;", engine)
        # the retry happens before anything is written for the card; unknown never clears a known squad
        self.assertLess(engine.index('"banner".equals(squadRead.reason)'), engine.index("curHeroCode = code;\n        curHeroId = HeroIdCnn.HERO_IDS[resolvedIdx];"))

    def test_skill_failure_diagnostics_do_not_write_verified_hero(self):
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        engine = (SRC / "HeroInspectorEngine.java").read_text()
        log = runner[runner.index("private void logStepToProfileDb("):runner.index("private void cleanupPreviousSuccessfulStep(")]
        self.assertIn('o.put("skill_diagnostic",diagnostic)', log)
        self.assertIn('engine.currentSkillDiagnostic()', log)
        self.assertIn('ProfileDb profile = ProfileDb.get(ctx)', log)
        self.assertIn('profile.addStep(o)', log)
        self.assertNotIn('saveVerifiedHeroToProfile', log)
        stop = runner[runner.index('if (HeroInspectorEngine.ACT_STOP.equals(plan.kind)) {'):runner.index('if (HeroInspectorEngine.ACT_FINISH.equals(plan.kind)) {')]
        self.assertIn('logStepToProfileDb(', stop)
        self.assertNotIn('saveVerifiedHeroToProfile', stop)
        before_gate = engine[engine.index('private PlannedAction stepAnalyzed('):engine.index('// 1. Глобальный вентиль')]
        self.assertIn('skillDiagnostic=null', before_gate)
        self.assertIn('ensureSkillDiagnostic(bm,sr)', before_gate)

    def test_hero_skill_javascript_and_rendering(self):
        html = HTML.read_text()
        for script in re.findall(r"<script[^>]*>(.*?)</script>", html, re.S):
            subprocess.run(["node", "--check"], input=script, text=True, check=True, capture_output=True)
        skills = html[html.index("function getHeroSkillProfile"):html.index("function renderHeroBody(")]
        collapsed = html[html.index("window.refreshVerifiedHeroes = function()"):html.index("/* ---------- Справочник, таймеры")]
        data = (HTML.parent / "helper_data.json").read_text()
        js = r"""
const assert = require('node:assert/strict');
const D = DATA;
class El {
  constructor(){this.children=[];this.style={};this.className='';this._text='';this.innerHTML='';}
  set textContent(t){this._text=String(t);this.children=[];}
  get textContent(){return this._text+this.innerHTML+this.children.map(x=>x.textContent).join(' ');}
  appendChild(c){this.children.push(c);return c;}
  setAttribute(){}
}
const list=new El();
const document={createElement:()=>new El(),querySelectorAll:()=>[],
  getElementById:id=>id==='cnn-heroes-list'?list:null};
const window={};
const esc=String, fmtInt=String;
function appendSubNote(el,t){const n=new El();n.textContent=t;el.appendChild(n);}
SKILLS
assert.equal(typeof BASELINE_SKILLS_0712,'undefined');
assert.equal(getHeroSkillProfile({name:'Клэр',rarity:'UR'}),D.hero_skills['Клэр (UR)']);
assert.equal(getHeroSkillProfile({name:'Эш',rarity:'SSR'}),D.hero_skills['Эш']);
assert.equal(getHeroSkillProfile({name:'Эш',rarity:'UR'}),D.hero_skills['Эш (UR)']);
assert.equal(resolveHeroSkillState({name:'Марлена'}),null);
const live={name:'Марлена',skills:{levels:[36,35,35,35,1],stars:[3,3,3,3,1],max_level:40,slot5_unlocked:true},awaken_level:40};
assert.equal(resolveHeroSkillState(live).levels[0],36);
assert.equal(resolveHeroSkillState(live).live,true);
assert.equal(resolveHeroSkillState(live).awaken_level,40);
assert.equal(resolveHeroSkillState({name:'Шэдоу'}),null);
assert.equal(resolveHeroSkillState({name:'Неизвестный'}),null);
// Promotion must not reuse the lower-rarity snapshot; new live OCR still wins.
for (const name of ['Клэр','Эш']) {
  assert.equal(resolveHeroSkillState({name,rarity:'UR'}),null);
  const state=resolveHeroSkillState({...live,name,rarity:'UR'});
  assert.equal(state.live,true);
  assert.equal(state.levels[0],36);
}
// A partial or malformed live record must never be completed using invented stars/caps
// or silently replaced by an older baseline for this hero.
for (const bad of [
  {}, {levels:[]}, {...live.skills,stars:undefined},
  {...live.skills,levels:[1,2]}, {...live.skills,levels:[41,35,35,35,1]},
  {...live.skills,levels:[NaN,35,35,35,1]}, {...live.skills,levels:['36',35,35,35,1]},
  {...live.skills,stars:[3,3,3,5,1]}, {...live.skills,stars:[3,3,3,3,-1]},
  {...live.skills,max_level:30}, {...live.skills,max_level:undefined},
  {...live.skills,slot5_unlocked:'false'}, {...live.skills,slot5_unlocked:false},
  {...live.skills,levels:[36,35,35,35,0]},
]) {
  const state=resolveHeroSkillState({name:'Марлена',skills:bad});
  assert.equal(state.levels,null);
  assert.equal(state.skills_unknown,true);
  const body=new El();renderHeroSkillsAndPotential(body,{name:'Марлена',skills:bad},'Воин');
  assert.match(body.textContent,/неизвестны/);
  assert.doesNotMatch(body.textContent,/Навыки: CNN|Сейчас \(/);
}
const srLive={levels:[30,30,30,0,1],stars:[3,3,3,0,1],max_level:30,slot5_unlocked:true};
assert.equal(resolveHeroSkillState({name:'Робин',rarity:'SR',skills:srLive}).live,true);
assert.equal(resolveHeroSkillState({name:'Робин',rarity:'SR',skills:live.skills}).levels,null);
for (const awaken of ['40 осколков', 'Lv.99', 'Lv.-1', 'Lv.1/40']) {
  assert.equal(resolveHeroSkillState({name:'Неизвестный',awaken}),null);
}
assert.equal(resolveHeroSkillState({name:'Неизвестный',awaken:'Lv.0'}).awaken_level,0);
assert.equal(resolveHeroSkillState({name:'Неизвестный',awaken:'Lv.40'}).awaken_level,40);
assert.equal(resolveHeroSkillState({name:'Неизвестный',awaken_level:41}),null);
const capAdvice=buildPersonalSkillAdvice(D.hero_skills['Марлена'],
  {levels:[35,35,35,35,1],max_level:35,awaken_level:null});
assert.match(capAdvice,/152000/);
assert.doesNotMatch(capAdvice,/осталось/);
assert.equal(buildPersonalSkillAdvice(D.hero_skills['Марлена'],
  {levels:[0,0,0,0,0],max_level:30}),'');
assert.doesNotMatch(buildPersonalSkillAdvice(D.hero_skills['Белла'],
  {levels:[30,30,30,30,1],max_level:30}),/полном потолке/);

const scale={maxLv:40,tiers:[[[10,88]],[[20,98]],[[30,108]],[[40,118]],[[50,128]]]};
assert.equal(calcSkillNums(scale,0,1).curVals[0],10);
assert.equal(calcSkillNums(scale,3,40).curVals[0],118);
assert.equal(calcSkillNums(scale,4,20).curVals[0],88);
assert.equal(cumSkillBadges(30),170200);
assert.equal(cumSkillBadges(35),284700);
assert.equal(cumSkillBadges(40),436700);
for(const name of Object.keys(D.hero_skills)){
  const body=new El();renderHeroSkillsAndPotential(body,{name,rarity:D.hero_skills[name].q},'Воин');
  assert.match(body.textContent,/Тир/);
  assert.match(body.textContent,/Порядок прокачки/);
  assert.ok(body.children.some(x=>x.className==='sk-grid'));
}
function nodes(el){return [el,...el.children.flatMap(nodes)];}
const ewBody=new El();renderHeroSkillsAndPotential(ewBody,{name:'Даскал',skills:{...live.skills,stars:[4,3,3,4,1]}},'Воин');
assert.equal(nodes(ewBody).filter(n=>n.className.includes('sk-card')&&n.className.includes('ew4')).length,2);
assert.match(ewBody.textContent,/Оружие/);
const locked=new El();renderHeroSkillsAndPotential(locked,{name:'Джокер',skills:{levels:[8,8,8,8,0],stars:[2,2,1,1,0],max_level:10,slot5_unlocked:false}},'Колдун');
assert.match(locked.textContent,/Закрыт/);
let VERIFIED_DB={heroes:[{name:'Марлена',rarity:'UR',slots:[]},{name:'Даскал',rarity:'UR',slots:[]},{name:'Белла',rarity:'SSR',slots:[]}]};
const AH={},ACTIVE_HERO_CLS='all',OPEN_HERO_NAMES={test:true};
const renderSquadView=()=>{},heroClassOf=()=> 'Воин',squadIndexOfHero=()=>0,clsBadgeClass=()=>'';
const renderHeroBody=()=>{throw Error('Collapsed cards must not render bodies');};
COLLAPSED
window.refreshVerifiedHeroes();
assert.equal(list.children.length,3);
assert.doesNotMatch(list.textContent,/⚡ Навыки|Пробужд\. Lv\.|Оружие ×|· срез/);
assert.match(list.children[0].textContent,/Тир A/);
VERIFIED_DB={heroes:[{...live,slots:[]},{name:'Эш',rarity:'UR',slots:[]}]};
window.refreshVerifiedHeroes();
assert.match(list.children[0].textContent,/⚡ Навыки 36/);
assert.doesNotMatch(list.children[0].textContent,/CNN/);
assert.doesNotMatch(list.children[1].textContent,/⚡ Навыки/);

"""
        js = js.replace("DATA", data).replace("\nSKILLS\n", "\n" + skills + "\n").replace("\nCOLLAPSED\n", "\n" + collapsed + "\n")
        result = subprocess.run(["node", "-"], input=js, text=True, capture_output=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_script_cleanup_setting_and_report_ui(self):
        html = HTML.read_text()
        self.assertIn('id="scripts-list"', html)
        self.assertRegex(html, r'id="hero-script-cleanup" checked')
        init = html[html.index("function initScriptSettings()"):html.index("window.triggerGoToGame =")]
        js = r"""
const assert=require('node:assert/strict'),vm=require('node:vm');
const source=SOURCE;
function setup(host){
  const box={checked:false},status={textContent:''};
  const c={AH:host,document:{getElementById:id=>id==='hero-script-cleanup'?box:status}};
  vm.createContext(c);vm.runInContext(source,c);return {box,status};
}
let t=setup({});assert.equal(t.box.checked,true);
t.box.checked=false;t.box.onchange();assert.equal(t.box.checked,true);
assert.match(t.status.textContent,/отменено/);
let saved=null;
t=setup({heroScriptCleanupEnabled:()=>false,setHeroScriptCleanupEnabled:v=>{saved=v;return true;}});
assert.equal(t.box.checked,false);
t.box.checked=true;t.box.onchange();assert.equal(saved,true);assert.equal(t.box.checked,true);
assert.match(t.status.textContent,/следующем запуске/);
t=setup({heroScriptCleanupEnabled:()=>true,setHeroScriptCleanupEnabled:v=>{saved=v;return true;}});
t.box.checked=false;t.box.onchange();assert.equal(saved,false);assert.equal(t.box.checked,false);
t=setup({heroScriptCleanupEnabled:()=>true,setHeroScriptCleanupEnabled:()=>{throw Error('disk full');}});
t.box.checked=false;t.box.onchange();assert.equal(t.box.checked,true);
""".replace("SOURCE", json.dumps(init))
        result = subprocess.run(["node", "-"], input=js, text=True, capture_output=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        main = (SRC / "MainActivity.java").read_text()
        runner = (SRC / "HeroInspectorRunner.java").read_text()
        for source in [main, runner]:
            self.assertIn('getSharedPreferences("script_settings", 0)', source)
            self.assertIn('getBoolean("heroes_cleanup_success", true)', source)
        self.assertIn('.putBoolean("heroes_cleanup_success", enabled).commit()', main)
        cleanup = runner[runner.index("private void cleanupPreviousSuccessfulStep("):runner.index("private synchronized boolean ensureReportSession()")]
        self.assertIn("!cleanupSuccessfulScreens", cleanup)
        self.assertIn("ACT_WAIT", cleanup)
        self.assertIn("previous.expected.retainEvidence",cleanup)
        self.assertLess(cleanup.index("previous.expected.retainEvidence"),cleanup.index("acceptCleanup(previous,"))
        self.assertLess(cleanup.index("screenshotExpectationObserved"), cleanup.index("acceptCleanup(previous,"))
        self.assertNotIn("pruneConfirmedImages",cleanup)
        self.assertIn("completed_hero_verified",runner)
        self.assertIn("CaptureService.deleteConfirmedCnnMinis(minisToDelete",runner)
        capture = runner[runner.index("private void processCapturedFrame("):runner.index("private void dispatchActionOnMain(")]
        self.assertGreater(capture.index("if (stepNum > 0) cleanupPreviousSuccessfulStep"), capture.index("beginReportStep("))
        # Finding 41: live cleanup only after a NEW hero is confirmed and after the current frame is durable.
        self.assertGreater(capture.rindex("if (nextHeroConfirmed) pruneAcceptedDuringRun();"), capture.index("if (stepNum > 0) cleanupPreviousSuccessfulStep"))
        stop_branch = capture[capture.index("if (HeroInspectorEngine.ACT_STOP.equals(plan.kind)) {"):capture.index("if (HeroInspectorEngine.ACT_WAIT.equals(plan.kind)) {")]
        self.assertNotIn("pruneAcceptedDuringRun", stop_branch)
        live = runner[runner.index("private void pruneAcceptedDuringRun()"):runner.index("private volatile boolean stopped")]
        self.assertIn("!cleanupSuccessfulScreens || stopped", live)
        self.assertIn("acceptedCleanup.addAll(retry)", live)
        self.assertNotIn("closeSession", live)
        engine = (SRC / "HeroInspectorEngine.java").read_text()
        ident = engine[engine.index("Повтор уже осмотренного героя"):engine.index("ocrCnn.readCardStats(bm)")]
        self.assertIn("heroIdentityConfirmations++", ident)
        self.assertLess(engine.index("code.equals(lastFinishedHeroCode)"), engine.index("heroIdentityConfirmations++"))
        self.assertIn("if (step.images_pruned)", html)
        self.assertIn("if(o.after_sha256 && !step.images_pruned)", html)
        cap = (SRC / "CaptureService.java").read_text()
        deletion = cap[cap.index("static boolean deleteConfirmedCnnMini("):cap.index("/** Как thumb(), но отдаёт весь кадр")]
        self.assertIn("s.worker.post", deletion)
        self.assertIn('name.matches("cnn_step_', deletion)
        self.assertNotIn("listFiles", deletion)

    def test_self_updater_safety(self):
        """Самообновление APK из приватного репозитория (AppUpdater + UpdateInstallReceiver):
        - REQUEST_INSTALL_PACKAGES и неэкспортируемый UpdateInstallReceiver в AndroidManifest.xml;
        - проверка приватности репозитория, редирект 302 на CDN без утечки Authorization, проверка SHA-256 и пакета;
        - явный PendingIntent с FLAG_MUTABLE для PackageInstaller на Android 14 (targetSdk 34);
        - кнопки обновления в шапке helper.html и в меню «Авто ▼» OverlayService (вне captureReport)."""
        manifest = (ROOT / "asylum_helper_apk/AndroidManifest.xml").read_text()
        self.assertIn("android.permission.REQUEST_INSTALL_PACKAGES", manifest)
        self.assertIn('android:name=".UpdateInstallReceiver"', manifest)
        self.assertIn('android:exported="false"', manifest)

        upd = (SRC / "AppUpdater.java").read_text()
        recv = (SRC / "UpdateInstallReceiver.java").read_text()
        self.assertIn("checkPrivateRepo(token)", upd)
        self.assertIn('setInstanceFollowRedirects(false)', upd)
        self.assertIn("MessageDigest.getInstance(\"SHA-256\")", upd)
        self.assertIn("getPackageArchiveInfo(", upd)
        self.assertIn("PendingIntent.FLAG_MUTABLE", upd)
        self.assertIn("new Intent(app, UpdateInstallReceiver.class)", upd)
        self.assertIn("PackageInstaller.STATUS_PENDING_USER_ACTION", recv)

        html = HTML.read_text()
        self.assertIn('id="updbtn"', html)
        self.assertIn("window.triggerUpdateApk", html)
        self.assertIn("window.onUpdateStatus", html)

        main = (SRC / "MainActivity.java").read_text()
        self.assertIn("public boolean updateApk()", main)
        self.assertIn("AppUpdater.resumeIfPermitted(this)", main)

        overlay = (SRC / "OverlayService.java").read_text()
        self.assertIn("AppUpdater.start(OverlayService.this", overlay)

    @unittest.skipUnless(importlib.util.find_spec("javalang"), "javalang не установлен: разбор Java пропущен")
    def test_css_works_in_old_webview(self):
        """minSdk 24: WebView на устройстве может быть старше Chrome 88. aspect-ratio и inset там не работают —
        плитки отрядов схлопывались в полоску без портретов (скрин игрока, 1.0.64)."""
        html = HTML.read_text()
        css = "\n".join(re.findall(r"<style[^>]*>(.*?)</style>", html, re.S))
        css = re.sub(r"/\*.*?\*/", "", css, flags=re.S)
        self.assertTrue(css)
        for bad in ("aspect-ratio", "inset:"):
            self.assertFalse(bad in css, "в CSS есть " + bad)
        # Новые функции CSS — только после обычного значения того же свойства (запасной вариант).
        for decl in re.finditer(r"([a-z-]+):([^;{}]*\b(?:clamp|min|max)\()", css):
            prop = decl.group(1)
            before = css[:decl.start()]
            self.assertRegex(before[before.rfind("{"):], prop + r":(?![^;]*\b(?:clamp|min|max)\()", prop)
        self.assertIn(".sq-tile::before{content:'';display:block;padding-top:100%}", css)

    def test_java_syntax(self):
        import javalang
        for java_file in sorted(SRC.glob("*.java")):
            with self.subTest(source=java_file.stem):
                javalang.parse.parse(java_file.read_text())


if __name__ == "__main__":
    unittest.main(verbosity=2)
