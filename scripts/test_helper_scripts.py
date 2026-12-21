#!/usr/bin/env python3
"""Скрипты Помощника (14.12): обход города и загрузка скриптов из GitHub без нового APK.

JVM-проверка HelperScript (разбор, отказы, геометрия щипка/проведений, змейка, git-sha) и точки кнопки
«Мир/Территория» SceneUiCnn.destinationTapPoint на настоящих кадрах 20:9 и 16:9. Сдвиг города и шум —
синтетические варианты настоящего кадра территории (помечены как таковые). Плюс статические проверки:
OverlayService не запускает скрипт параллельно другим режимам, ScriptRunner проверяет среду перед жестами,
загрузчик берёт только приватный репозиторий и сверяет sha. Без телефона и без сборки APK.
"""
import ast
import hashlib
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image

from test_cnn_vision_and_route import write_raw_rgb

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
JAR = Path(sys.argv[1] if len(sys.argv) > 1 else '/tmp/helper-env/json.jar')


def static_checks():
    runner = (SRC / 'ScriptRunner.java').read_text(encoding='utf-8')
    overlay = (SRC / 'OverlayService.java').read_text(encoding='utf-8')
    remote = (SRC / 'RemoteScripts.java').read_text(encoding='utf-8')
    tap = (SRC / 'AutoTapService.java').read_text(encoding='utf-8')
    # every gesture goes through the guarded path that re-checks the environment right before sending
    assert runner.count('AutoTapService.swipeHold(') == 1 and runner.count('AutoTapService.pinch(') == 1, 'gestures only via gestureGuarded'
    guarded = runner[runner.index('private void gestureGuarded'):runner.index('private void endTouch')]
    assert guarded.count('safe()') >= 2 and 'passTouches(true' in guarded, 'environment re-checked before and at the gesture'
    # player 17.12: «Я нажал стоп» — during a gesture the panel passes touches to the game, so «Стоп» cancels the
    # gesture; a cancelled gesture is a stop by the player (reported as such), never re-sent or continued
    assert guarded.count('sender.send(') == 1 and guarded.count('stop(false, USER_TOUCH_STOP); return;') == 1 and 'Жест отменён системой' not in runner
    assert 'if (log.length() < LOG_MAX) log.append(' in runner and 'static final int LOG_MAX = 8000;' in runner
    # report 1.0.73 (17.12): lab — a toast over the tiles after closing a branch does not abandon the lab (list at start:
    # re-read the fresh frame); an unread branch title falls back to the tapped tile; one still scroll is not the list end
    assert 'if (sc == 0) {' in runner and 'openUnread(b2, then);' in runner and 'if (!same(b2) || sc == 0 ||' not in runner
    assert 'if (br < 0 && tile.branch >= 0) {' in runner and 'return tile.branch; }' in runner
    assert 'static final int STILL_SCROLLS = 2;' in runner and '++stillScrolls < STILL_SCROLLS' in runner
    # player 17.12: a plain step report — every checked frame, gesture with its reason, saved shot inline, one HTML file
    assert 'journal = new StepJournal(script.title, startedAt);' in runner and 'journal.look(System.currentTimeMillis(), StepJournal.seen(' in runner
    assert 'journal.shot(System.currentTimeMillis(), key, journalJpeg(bm), bm)' in runner and 'StepJournal.saved(je, saved);' in runner
    assert 'journal.tap(now, x0, y0' in runner and 'journal.swipe(now, x0, y0, x1, y1' in runner and 'journal.back(System.currentTimeMillis());' in runner
    assert 'if (journal != null) journal.step(System.currentTimeMillis(), s);' in runner and 'journal.note(System.currentTimeMillis(), s);' in runner
    assert '"steps_" + id + "_"' in runner and 'boolean wrote = writeSteps(j, head);' in runner
    assert 'n.endsWith(".html")' in (SRC / 'ProfileUploader.java').read_text(encoding='utf-8')
    assert 'java.util.Base64' not in (SRC / 'StepJournal.java').read_text(encoding='utf-8')  # minSdk 24
    assert 'AutoRoute.GAME.equals(fg)' in runner and 'isVideoMode()' in runner, 'game foreground + no recording'
    assert 'AutoTapService.gesture(' not in runner and 'Runtime.getRuntime' not in runner and 'exec(' not in runner
    # mutual exclusion with the other automation modes
    assert 'cnnInspector!=null||scriptRunner!=null)return false;' in overlay, 'play() refuses while a script runs'
    assert 'if(player!=null||teacher!=null||scriptRunner!=null)' in overlay, 'CNN sweep refuses while a script runs'
    assert 'if(player!=null||teacher!=null||heroSweep!=null||cnnInspector!=null){' in overlay, 'script refuses while others run'
    assert 'if(scriptRunner!=null)scriptRunner.stopByUser();' in overlay, 'onDestroy stops the script'
    # 15.12: one «Скрипт ▼» button on the panel with our two scripts; no other run buttons anywhere on the panel
    assert 'button(menu==7?"Скрипт ▲":"Скрипт ▼"' in overlay and 'else if(menu==7)scriptList(card);' in overlay
    assert 'Герои (авто' not in overlay, 'old hero-sweep buttons removed'
    lst = overlay[overlay.index('private void scriptList'):overlay.index('private void modelsMenu')]
    assert lst.count('startOrStopCnnSweep()') == 1 and lst.count('startOrStopScript(toRun)') == 1 and '"▶ Обход героев"' in lst, 'heroes + city-sweep run from the «Скрипт» list'
    assert 'static final String[] SCRIPT_IDS={"city_sweep","city_profile","city_temple","city_hall","city_res","city_sanct","city_lord","city_relics","city_crow","city_lab","gear_transfer","gear_restore"};' in overlay and 'contains(sc0.id))continue;' in lst, 'city + gear-rotation scripts are listed'
    # 17.12: наборы скриптов — источник обхода города и запуск набора
    assert 'HelperScript toRun=sc;' in lst and '"city_sweep".equals(sc.id)&&!"auto".equals(citySweepSource)' in lst, 'city sweep respects the configured source (auto or a set)'
    assert 'else if(menu==8)setsMenu(card);' in overlay and 'private void setsMenu(LinearLayout card)' in overlay, '«Наборы скриптов» menu exists'
    # 21.12: редактирование наборов переехало в интерфейс хелпера — на плашке только запуск
    assert 'ScriptSets.create(' not in overlay and 'setEditor' not in overlay, 'set editing lives in the helper UI, not on the panel'
    assert 'reloadCitySource()' in overlay and '"\\u25b6 "+s.title' in overlay, 'panel runs sets and re-reads the shared city source'
    main = (ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/MainActivity.java').read_text(encoding='utf-8')
    assert 'public String scriptSetsLoad()' in main and 'public String scriptSetsSave(String setsJson, String source)' in main, 'helper bridge reads/writes script_settings sets'
    assert 'HelperScript.parse(o.optString(\"text\", \"\"), \"набор\")' in main, 'set text validated by HelperScript.parse before write'
    assert 'public String scriptList()' in main, 'editor gets the script pool from the bridge'
    auto = overlay[overlay.index('private void autoMenu'):overlay.index('private boolean play(')]
    assert 'startOrStopScript' not in auto and 'startOrStopCnnSweep' not in auto and 'fetchScripts' not in auto, '«Ещё» has no script buttons'
    assert overlay.count('startOrStopScript(') == 3 and overlay.count('RemoteScripts.available(') == 1, 'scripts start only from the «Скрипт» list and sets menu'
    assert overlay.count('v->startOrStopCnnSweep()') == 1, 'hero sweep starts only from the «Скрипт» list (stop bar uses its own lambda)'
    # loader: private repo check, sha, schema validation; no raw.githubusercontent / arbitrary URLs
    assert 'ProfileUploader.checkPrivate(token)' in remote
    assert 'HelperScript.gitBlobSha(data)' in remote and 'HelperScript.parse(text' in remote
    assert 'raw.githubusercontent' not in remote and 'optString("download_url")' not in remote
    assert re.search(r'"https://api\.github\.com/repos/" \+ ProfileUploader\.REPO', remote)
    # two-finger pinch is a single gesture with two strokes
    pinch = tap[tap.index('public static boolean pinch'):tap.index('public static boolean swipeHold')]
    assert pinch.count('.addStroke(') == 2
    # building recon (14.12): taps ONLY the detected building point; next tap only after the city view came back
    probe = runner[runner.index('private final class Probe'):runner.index('* Профиль командира в начале')]
    assert runner.index('private final class Probe') < runner.index('* Профиль командира в начале') < runner.index('// ---------- кадр и анализ ----------')
    assert probe.count('touch(') == 3 and probe.count('touch(px[0], px[1], px[0], px[1], 60, 0') == 2, 'probe taps only a building point or a found close point'
    nud = probe[probe.index('private void nudge()'):]
    assert 'touch(a0[0], a0[1], a1[0], a1[1], 600, 150' in nud and 'frac(0.5f + d, 0.5f), a1 = frac(0.5f - d, 0.5f)' in nud and 'float d = (replans & 1) == 1 ? 0.08f : -0.08f;' in nud, 'nudge: a short drag through the screen centre, never a tap'
    assert 'a.types[i] <= 0 || seenTypes.contains(a.types[i])' in probe, 'after a ring only recognised, not yet seen building types are tapped'
    assert 'float[] px = frac(t.fx, t.fy);' in probe
    assert 'if (t.skip) { sk++; continue; }' in probe and 'if (a.noTap[i]) { kp++; continue; }' in probe, 'icon above or production/squad type → never tapped'
    assert 'if (a.noTap == null)' in probe and 'stop(false, "Модель зданий не загрузилась' in probe, 'no building model → no taps'
    assert probe.count('d < closeDiff && strong <= 3') == 1 and '!a.exitDialog && d < closeDiff' in probe, 'exit dialog never counts as the city'
    # 15.12 (player): no «Назад» that makes the game ask «Выйти из игры?»; «Назад» only when the game already shows that dialog
    assert probe.count('back(') == 1, 'probe presses «Назад» in exactly one place'
    dec = probe[probe.index('private void decide'):probe.index('private void tapAt')]
    assert dec.index('if (a.exitDialog) {') < dec.index('back(') < dec.index('if (a.cross != null)'), '«Назад» only inside the exit-dialog branch'
    order = [dec.index(x) for x in ('if (a.exitDialog)', '"CITY".equals(a.scene) && a.avatarTop >= 0', 'if (a.cross != null)', 'if (a.arrow != null)', 'if (a.ring && a.avatarTop < 0 && a.emptySpot != null')]
    assert order == sorted(order), 'exit dialog → city (zoom out) → cross → arrow → ring (empty spot) → stop'
    assert dec.count('tapAt(') == 3 and 'empties < EMPTY_TRIES' in dec and 'stop(false, a.ring' in dec, 'unknown screen → stop, no blind taps'
    assert 'if (n >= SETTLE_MAX) { stopStuck(tag); return; }' in dec
    tap = probe[probe.index('private void tapNext'):probe.index('private void decide')]
    assert 'analyze(bm, false, true, a ->' in tap and 'decide(tag, a, 0);' in tap and 'if (sameAsBase(a)) { tapNext(); return; }' in tap
    rec = probe[probe.index('private void recover'):]
    assert rec.count('pinchGesture(') == 1 and probe.count('pinchGesture(') == 1, 'zoom out only in recover()'
    assert 'recover(tag, 0, a.grid)' in dec and dec.count('recover(') == 1, 'pinch only on the city with HUD (avatar visible, ring closed)'
    assert 'if (!"CITY".equals(a.scene) || a.exitDialog) {' in rec, 'after each pinch the city must still be there'
    assert 'sceneAllowed(a, bm, key + (again ? "_replan" : "_start"))' in probe, 'probe plans only on the expected scene'
    assert 'if (a.avatarTop < 0 && a.cross == null && a.arrow == null && !a.exitDialog) a.ringCenters = HelperScript.ringButtonCenters(px, bw, bh);' in runner
    assert 'a.ring = a.ringCenters.size() >= 2;' in runner
    sc = runner[runner.index('private void sceneStep'):runner.index('private void pinchStep')]
    assert sc.index('a.cross != null || a.arrow != null || (a.ring && a.emptySpot != null)') < sc.index('back('), 'scene: window/ring closed by cross/arrow/empty spot before any «Назад»'
    assert 'a.exitDialog = HelperScript.exitDialog(px, bw, bh);' in runner and 'BuildingId.get(ctx).noTap(px, bw, bh, a.plates, a.types)' in runner
    assert 'float[] spot = a.exitDialog ? null : HelperScript.emptySpot(px, bw, bh);' in runner
    assert 'Подтвердить' not in runner.replace('«Подтвердить» не нажимается никогда', ''), 'nothing taps «Подтвердить»'
    sweep = runner[runner.index('private final class Sweep'):runner.index('private interface MoveDone')]
    assert sweep.count('HelperScript.cameraMoved(last, a.grid, edge, edgeMedian)') == 3 and 'HelperScript.sweepCols(cols, dm.widthPixels, dm.heightPixels)' in sweep
    # profile (15.12): taps only the avatar, the power number and the close cross; «Усиление» removed by the player (not needed)
    prof = runner[runner.index('private final class Profile'):runner.index('private interface Looked')]
    assert prof.count('touch(') == 2 and prof.count('touch(px[0], px[1], px[0], px[1], 60, 0') == 1, 'profile: one tap helper + one list drag'
    assert prof.count('tapThen(') == 7, 'profile taps: avatar, power, VIP crown, cross (+ 2 helper definitions and 1 delegation)'
    # player 17.12: the VIP crown is tapped only when the city badge was not confirmed, once per sweep
    assert 'vipNeedTap = true; // игрок 17.12' in prof and 'if (vipNeedTap && !vipTapped) { tapVip(bm, a); return; }' in prof
    # Player's video 17.12: the VIP window is read (VipWindow) and closed by «←»; «Забрать», the points chest, «+», the cart,
    # the offer price and «Активировать» are never tapped — the only tap inside tapVip is the crown, and only if it is visible
    tv = prof[prof.index('private void tapVip'):prof.index('private void onVip')]
    ov = prof[prof.index('private void onVip'):prof.index('private void storeVipBadge')]
    assert tv.count('tapThen(') == 1 and 'HelperScript.vipCrown(px, w, h, a.avatarTop)' in tv and 'tapThen(' not in ov and 'touch(' not in ov
    assert 'VipWindow.agree(vipPrev, r)' in ov and 'closeAll(Profile.this::openPower)' in ov
    assert 'HelperScript.avatarTap(a.avatarTop' in prof and 'HelperScript.powerTap(a.avatarTop' in prof
    assert 'boost' not in prof.lower() and 'boostButton' not in runner, 'the «Усиление» window is never opened'
    assert 'float[] p = a.cross != null ? a.cross : a.arrow;' in prof and 'Вперед' not in prof.replace('«Вперед»', ''), 'close: the window cross (or «←») only'
    assert 'touch(a0[0], a0[1], a1[0], a1[1], 700, 120' in prof and prof.count('scroll(0.33f') == 1, 'list scroll: a drag in the left half of «Подробности мощи», away from the buttons'
    cl = prof[prof.index('private void closeAll'):prof.index('private void finish')]
    assert cl.index('a.exitDialog') < cl.index('a.cross != null') and 'backsUsed >= BACKS_MAX' in cl and cl.count('back(') == 2
    assert cl.index('if ("CITY".equals(a.scene) || backsUsed >= BACKS_MAX)') < cl.rindex('back('), 'no «Назад» on the bare city'
    assert 'a.cross = a.exitDialog ? null : HelperScript.closeCross(px, bw, bh);' in runner
    # visit (16.12, schema 5): route by buildings. Taps: the building point found by the locator, ONE ring button out of
    # exactly ring_of, tabs under the title, «›», and the close cross / «←» / empty snow. «Назад» only for «Выйти из игры?».
    visit = runner[runner.index('private final class Visit'):runner.index('// ---------- кадр и анализ ----------')]
    assert runner.index('private interface Looked') < runner.index('private final class Visit')
    assert visit.count('touch(') == 9, 'visit: drags (nudge, centre, list scroll, list replay after «←», list to top, «Усиление» list, lord tree, lab branch tree) + one tap helper'
    assert visit.count('touch(px[0], px[1], px[0], px[1], 60, 0') == 1 and visit.count('pinchGesture(') == 1
    assert 'touch(a0[0], a0[1], a1[0], a1[1], 700, 120' in visit, 'list scroll is a slow drag'
    assert visit.count('back(') == 3 and visit.count('if (a.exitDialog)') == 3, '«Назад» only inside exit-dialog branches'
    for i in [m.start() for m in re.finditer(r'back\(', visit)]:
        assert 'exitDialog' in visit[max(0, i - 200):i], '«Назад» only right after an exit-dialog check'
    assert 'a.ringCenters.size() == of' in visit and 'a.ringCenters.get(idx)' in visit, 'ring button only when the count matches exactly'
    assert 'HelperScript.centerDrag(p[0], p[1], a.w, a.h, top)' in visit and 'CityLocator.toScreen(mapX, mapY, a.fix, a.w, a.h)' in visit
    assert 'a.fix == null || !a.fix.ok()' in visit and 'nudges < NUDGE_MAX' in visit, 'unknown camera → small drag, then skip — never a blind tap'
    assert 'title.isEmpty() || title.equals(a.title)' in visit and visit.count('same(a)') == 9 and visit.count('same(a2)') == 1, 'title re-checked after every tab/page/scroll/list-to-top/«Усиление»/lord-button/lord-tree/bottom-tab/crow-growth-button step'
    assert visit.count('growTapped = true') == 1 and 'if (gb != null && !growTapped)' in visit, 'crow growth panel: the blue «Развитие Ворона» button is tapped at most once per visit'
    assert 'stop(false, name + ": экран не узнан' in visit, 'unknown screen → snapshot and stop'
    # route numbers → profile right away (RouteReader); hall mentors are stored by Visit (it knows the tab)
    assert 'readRoute(bm, px, a); // после «Подробностей мощи»' in runner and runner.index('a.powerRows = rows == null ? 0 : rows.size();') < runner.index('readRoute(bm, px, a); //')
    assert 'storeRoute("mentors", tk.optString(t), RouteReader.mentorsJson(a.mentors))' in visit
    assert 'ProfileDb.get(ctx).editRoot(root -> RouteReader.apply(root, section, sub, v, now))' in runner
    # «Усиление»: rows are expanded only through BoostReader.Walk, only the row button is tapped, power details skip it
    assert 'BoostReader.Walk.Act act = walk.next(a.boost, a.w / 720f);' in runner
    assert 'float fx = (a.cross[0] + BoostReader.BTN_TAP_X * k) / a.w, fy = act.y / (float) a.h;' in runner
    # TAP2 (1.0.70): the same row-button column, collapse first, then the next row after the panel has gone
    assert 'final float fx = (a.cross[0] + BoostReader.BTN_TAP_X * k) / a.w, fy0 = act.y / (float) a.h, fy1 = act.y1 / (float) a.h;' in runner
    # a ticker over the city: wait, never «Назад» on the city (it asks to quit the game)
    assert 'a.ticker = HeroScreen.hasScrollingTopBanner(bm);' in runner and runner.count('tickerWaits < TICKER_WAITS') == 4
    assert 'if (a.cross != null && !"boost".equals(a.title)) {' in runner
    assert 'case "visit": new Visit(st).begin(); break;' in runner
    assert 'a.fix = CityLocator.get(ctx).locate(px, bw, bh, CityLocator.uiTop(a.avatarTop, bw));' in runner
    hs = (SRC / 'HelperScript.java').read_text(encoding='utf-8')
    assert 'static final int SCHEMA = 7;' in hs and 'double dyMax = "relics".equals(e.optString("title")) ? 220 : 160;' in hs and 'if (!(dy >= 40 && dy <= dyMax))' in hs, 'tabs only in the strip(s) under the title'
    # 19.12: schema 7 — шаги переодевания и встроенные скрипты
    assert '"gear_transfer"' in (ROOT / 'asylum_helper_apk/assets/scripts/gear_transfer.json').read_text(encoding='utf-8')
    assert '"gear_restore"' in (ROOT / 'asylum_helper_apk/assets/scripts/gear_restore.json').read_text(encoding='utf-8')
    assert 'case "gear_transfer":' in hs and 'case "gear_restore":' in hs, 'gear ops known to the parser'
    # 17.12: schema 6 — step run (script sets)
    assert 'case "run":' in hs and 'run.id: [a-z0-9_]' in hs, 'step run is validated'
    assert 'if (!(dy >= -70 && dy <= -20))' in hs and 'if (!"crow".equals(e.optString("title"))) throw' in hs, 'raven nest: only the bottom tab strip, never «Улучшить»'
    city = json.loads((ROOT / 'helper_scripts/city_sweep.json').read_text(encoding='utf-8'))
    ops = [st['op'] for st in city['steps']]
    assert ops == ['scene', 'profile'] + ['visit'] * 8 + ['scene'], ops
    assert [st['key'] for st in city['steps'] if st['op'] == 'visit'] == ['temple', 'hall', 'res', 'sanct', 'lord', 'relics', 'crow', 'lab'], 'player order 15.12 + Статуя лорда 16.12 + v13 (relics, raven nest, lab — west to east)'
    assert 'sweep' not in ops and 'probe' not in ops, 'no snake and no aimless recon taps (player 15.12)'
    assert (ROOT / 'asylum_helper_apk/assets/scripts/city_sweep.json').read_bytes() == (ROOT / 'helper_scripts/city_sweep.json').read_bytes()
    # Report 1.0.69 (player): no zoom-out after every building, statues not in circles, residence without the survivor
    # list («Все»), every list scrolled to its end.
    vis = {st['key']: st for st in city['steps'] if st['op'] == 'visit'}
    assert vis['temple']['open'][0]['pages'] == 2, 'three statues: two «›»'
    res = vis['res']['open'][0]
    assert res['tabs'] == [[73, 82], [528, 82]] and res['tab_keys'] == ['overview', 'send'] and res['scrolls'] == [40, 40], 'residence: «Обзор» and «Отправить» to the end, no «Все»'
    # Player 16.12 («убирай»): the Sanctuary level table is built in and the level comes from «Отправить» — no «Подробнее»
    assert [o['sub'] for o in vis['sanct']['open']] == ['boost'] and city['version'] >= 11, 'sanctuary: only «Усиление»'
    # Player 16.12: Статуя лорда → «Специализация» (ring 0 of 2) → «Навык специализации» (one templated button) → tree read
    lord = vis['lord']['open'][0]
    assert lord == {'sub': 'tree', 'ring': 0, 'ring_of': 2, 'title': 'lord', 'button': 'lord_skill', 'then_title': 'lord_tree', 'read': 'lord'}, lord
    # Player 16.12 («добавляй в скрипт эти новые здания»): only snapshots, no reading yet; lab via «Исследовать» (ring 1 of 3)
    assert vis['lab']['open'][0]['ring'] == 1 and vis['lab']['open'][0]['ring_of'] == 3 and vis['lab']['open'][0]['title'] == 'lab'
    assert 'ring' not in vis['relics']['open'][0]
    # Report 1.0.71 (BlueStacks 16.12): the Crow's Nest now opens a ring «Подробнее · Ворон»; a window that opens directly is still accepted
    assert vis['crow']['open'][0]['ring'] == 1 and vis['crow']['open'][0]['ring_of'] == 2 and city['version'] >= 14
    assert 'if (win && !title.isEmpty() && title.equals(a.title)) { note(key + " ring: окно открылось сразу"); bm.recycle(); onWindow(0); return; }' in visit
    for o in [vis['relics']['open'][0], vis['crow']['open'][0], vis['lab']['open'][0]]:
        assert 'button' not in o and 'read' not in o and 'expand' not in o, o
    assert 'if (bt != null && btab < bt.length()) { btabPhase = true; nextBtab(); return; }' in visit
    assert 'if (cur.has("button")) { pressButton(0); return; }' in visit and 'a.button = HelperScript.findButton(px, bw, bh, "lord_skill");' in runner
    assert 'LordReader.Walk.Act act = lordWalk.next(a.lord, a.w, a.h);' in visit and 'storeRoute("lord", null, v)' in visit
    lw = visit[visit.index('private void lordStep'):visit.index('private void lordFlush')]
    assert 'tapThen' not in lw and 'touch(s0[0], s0[1], s1[0], s1[1], 900, 350' in lw, 'tree: only slow drags, never a tap'
    # Player 17.12: a lab branch whose % differs from the base is read node by node — only slow drags inside it, no taps
    tw = visit[visit.index('private void treeStep'):visit.index('private void treeFlush')]
    assert 'tapThen' not in tw and 'touch(s0[0], s0[1], s1[0], s1[1], 900, 350' in tw and 'LabTreeReader.Walk.Act act = treeWalk.next(p, w, h);' in tw, 'branch tree: only slow drags, never a tap'
    assert 'treeWanted(br, tile.pct)' in visit and 'trees < TREE_MAX' in visit and 'storeMerged("lab_tree", null' in visit
    # Player 17.12: relic parts — the window opens only when «Детали бонусов» are not explained; «Получить» is never tapped
    assert 'rb.wantWindow(name, level, lv, relFrag' in visit and 'frags < FRAG_MAX' in visit and 'rb.matchesWindow(rel, lv, f[0], shown)' in visit
    assert 'closeAll(this::locate);' in visit and 'if (!zoomTried) { bm.recycle(); zoomTried = true; zoomOut(null); return; }' in visit, 'zoom out only when the camera is not recognised'
    assert 'if (a.statue != null && !statuesSeen.add(a.statue))' in visit, 'temple: stop when a statue comes round again'
    # Player 16.12: all statues at max in the profile — the temple is not visited (rechecked weekly)
    skip = visit[visit.index('private void nextEntry'):visit.index('closeAll(this::locate);')]
    assert '"temple".equals(title) && RouteReader.templeAllMax(ProfileDb.get(ctx).routeSummary(), System.currentTimeMillis())' in skip
    assert 'result("max");' in skip and 'post(this::nextEntry, 0);' in skip, 'temple skipped before any gesture'
    plates = (SRC / 'BuildingPlates.java').read_text(encoding='utf-8')
    assert 'static boolean hud(' in plates and 'vividBlob(' in plates
    # Player 16.12: «■ Стоп» во время записи не нажимался — плашка перерисовывалась каждую секунду посреди касания
    rnd = overlay[overlay.index('    private void render(){'):overlay.index('        if(duty!=null&&duty.isOn())')]
    assert 'if(touchHeld&&' in rnd and 'renderPending=true;return;' in rnd, 'no rebuild while a finger is on a pill'
    drag = overlay[overlay.index('    private void attachDrag(View v,boolean expandOnTap,Runnable onTap)'):overlay.index('    private String label(')]
    assert 'touchHeld=true' in drag and 'case MotionEvent.ACTION_CANCEL:releaseTouch()' in drag and 'case MotionEvent.ACTION_UP:releaseTouch()' in drag
    assert overlay.count('holdRenderWhilePressed(stopBtn);') == 2, 'script/CNN stop buttons keep their click'
    # …и «Стоп» ждал слива прошлого куска (до 32 с) на потоке захвата: слив — на своём потоке, экран отключается до конца потока
    cap = (SRC / 'CaptureService.java').read_text(encoding='utf-8')
    rot = cap[cap.index('    private void rotateSegment('):cap.index('    private void segmentDrained(')]
    assert 'drain.post(() -> {' in rot and 'drainsPending++' in rot
    end = cap[cap.index('    private void endVideo(boolean unused) {'):cap.index('    private void finishVideo(')]
    assert end.index('restoreReaderSurface()') < end.index('drain.post(') and 'current.finish' in end
    assert 'drainsPending == 0 && SystemClock.elapsedRealtime() - owner.startedAtMs() >= VideoCodecs.SEGMENT_MS' in cap
    assert 'SEGMENT_MS = 30_000' in (SRC / 'VideoCodecs.java').read_text(encoding='utf-8')
    # 21.12: шаг набора замораживает пары переодевания; возврат накупает отмены всех переносов
    runner_src = (SRC / 'ScriptRunner.java').read_text(encoding='utf-8')
    assert 'st.has("pairs")' in runner_src and 'inlinePairsState' in runner_src, 'шаг набора со своими парами'
    exec_src = (SRC / 'GearRotationExecutor.java').read_text(encoding='utf-8')
    assert 'pendingRestore' in exec_src, 'возврат накупает отмены переносов набора'
    helper_src = (ROOT / 'asylum_helper_apk/assets/helper.html').read_text(encoding='utf-8')
    assert 'setsPairsBrief' in helper_src and 'setsStepsOf' in helper_src, 'пары шага видны и переживают перезагрузку'
    print('OK  static checks')


def main():
    static_checks()
    wanted = {'android/graphics/Bitmap.java', 'android/content/res/AssetManager.java', 'android/content/Context.java', 'android/util/AtomicFile.java'}
    stubs = {}
    for n in ast.walk(ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr == 'write_text' and n.args:
            dest = n.func.value
            if isinstance(dest, ast.BinOp) and isinstance(dest.right, ast.Constant) and dest.right.value in wanted:
                stubs[dest.right.value] = ast.literal_eval(n.args[0])
    assert set(stubs) == wanted
    with tempfile.TemporaryDirectory(prefix='helper-scripts-') as temp:
        work = Path(temp)
        for name, text in stubs.items():
            p = work / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text)
        fx = ROOT / 'scripts/fixtures'
        for name, path in (('territory', fx / 'return_to_world/territory.png'), ('world', fx / 'return_to_world/world.png'),
                           ('roster', fx / 'return_to_world/roster.png'),
                           ('city_clean_1208', fx / 'live59_banner/city_clean_1208.jpg'),
                           ('world_clean_1211', fx / 'live59_banner/world_clean_1211.jpg')):
            write_raw_rgb(Image.open(path).convert('RGB'), work / f'{name}.raw')
        # Real 1.0.65 sweep pairs (14.12): moved over featureless snow vs. truly at the bottom edge.
        man = json.loads((fx / 'city_sweep65/manifest.json').read_text())
        for name, digest in man['sha256'].items():
            p = fx / 'city_sweep65' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('sweep65_' + p.stem + '.raw'))
        (work / 'sweep65_pairs.txt').write_text(''.join(
            f"{Path(q['from']).stem} {Path(q['to']).stem} {1 if q['moved'] else 0}\n" for q in man['pairs']))
        # Real 1.0.66 phone frames (15.12, 720x1560): bottom edge with animations, exit dialog, recon frames.
        man = json.loads((fx / 'city_phone66/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'city_phone66' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('phone66_' + p.stem + '.raw'))
        (work / 'phone66_pairs.txt').write_text(''.join(
            f"{Path(q['from']).stem} {Path(q['to']).stem} {1 if q['moved'] else 0}\n" for q in man['pairs']))
        (work / 'phone66_dialog.txt').write_text(''.join(f"{Path(n).stem} 1\n" for n in man['exit_dialog']['yes'])
                                                + ''.join(f"{Path(n).stem} 0\n" for n in man['exit_dialog']['no']))
        # Real 1.0.67 BlueStacks frames (15.12): recon ring on «Статуя лорда», exit dialog, ring closed by an empty-spot tap.
        man = json.loads((fx / 'city_bs67/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'city_bs67' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('bs67_' + p.stem + '.raw'))
        # Player's video 14.12 (phone 720x1552): profile window, «Подробности мощи», «Усиление», a popup without a cross.
        man = json.loads((fx / 'profile_phone14/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'profile_phone14' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('prof14_' + p.stem + '.raw'))
        # Player's video 14.12: route windows (statues, Hall of honour, survivors, «Усиление») and two city views.
        man = json.loads((fx / 'route_phone14/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'route_phone14' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('route14_' + p.stem + '.raw'))
        # Helper 1.0.69 report (BlueStacks 15.12): route windows and the city with a scrolling banner over the avatar.
        man = json.loads((fx / 'route_bs69/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'route_bs69' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('bs69_' + p.stem + '.raw'))
        # Helper 1.0.70 report (BlueStacks 15.12): city under a ticker (HUD must stay CITY), clean city, economy opened at the end.
        man = json.loads((fx / 'route_bs70/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'route_bs70' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('bs70_' + p.stem + '.raw'))
        # Player's screenshots 16.12 (BlueStacks): «Зал специализации» of the lord statue and the skill tree (bottom/top).
        man = json.loads((fx / 'lord_bs16/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'lord_bs16' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('lord16_' + p.stem + '.raw'))
        # Player's videos 08.12 (phone) and 16.12 (BlueStacks): relic hall, raven nest, lab windows, lab ring, city views (v13).
        man = json.loads((fx / 'buildings_v16/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'buildings_v16' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('bld16_' + p.stem + '.raw'))
        # Helper 1.0.71 report (BlueStacks 16.12): relic overview with «!» icons, UR gallery (lit + dark), lord hall, crow ring, lab after «←».
        man = json.loads((fx / 'report_bs71/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'report_bs71' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('bs71_' + p.stem + '.raw'))
        # Report 1.0.72 (BlueStacks 16.12): titles under the news ticker, the last lab row, lab branches by place.
        man = json.loads((fx / 'report_bs72/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'report_bs72' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('bs72_' + p.stem + '.raw'))
        # Report 1.0.72 (phone 16.12): crow gear tab, power details, Strange Bazaar instead of the Sanctuary ring, residence «send».
        man = json.loads((fx / 'report_phone72/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'report_phone72' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('ph72_' + p.stem + '.raw'))
        # Player's video 17.12: city crown → VIP window (level, points, VIP time left; nothing but «←» is tapped)
        man = json.loads((fx / 'vip17/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'vip17' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('vip17_' + p.stem + '.raw'))
        # Report 1.0.73 (17.12 13:52–13:59, 720x1280): lab «Economy» tree frames, lab overview toast, lord tree bottom→top
        man = json.loads((fx / 'report17/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'report17' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('r17_' + p.stem + '.raw'))
        # Helper snapshots 02.12 (lab branch trees, relic windows) and report r75 16.12: player 17.12 — every branch node, relic parts.
        man = json.loads((fx / 'lab_tree17/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'lab_tree17' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('lt17_' + p.stem + '.raw'))
        # Player's video 14.12: Sanctuary «Усиление» tabs (battle/economy lists, two rows expanded, shield tab).
        man = json.loads((fx / 'boost_phone14/manifest.json').read_text(encoding='utf-8'))
        for name, digest in man['sha256'].items():
            p = fx / 'boost_phone14' / name
            assert hashlib.sha256(p.read_bytes()).hexdigest() == digest, p
            write_raw_rgb(Image.open(p).convert('RGB'), work / ('boost14_' + p.stem + '.raw'))
        # Synthetic (labelled): camera moved by half a screen; same view with sensor noise + a small animation.
        city = np.asarray(Image.open(fx / 'return_to_world/territory.png').convert('RGB')).astype(np.int16)
        h, w = city.shape[:2]
        moved = np.roll(city, -w // 2, axis=1)
        write_raw_rgb(Image.fromarray(moved.astype(np.uint8)), work / 'territory_moved.raw')
        rng = np.random.default_rng(14)
        noise = city + rng.normal(0, 6, city.shape).round().astype(np.int16)
        noise[int(.40 * h):int(.44 * h), int(.30 * w):int(.36 * w)] = 255  # a snow puff / walking survivor
        write_raw_rgb(Image.fromarray(np.clip(noise, 0, 255).astype(np.uint8)), work / 'territory_noise.raw')
        sha = subprocess.run(['git', 'hash-object', str(ROOT / 'helper_scripts/city_sweep.json')], capture_output=True, text=True, check=True).stdout.strip()
        classes = work / 'classes'; classes.mkdir()
        files = [str(p) for p in work.rglob('*.java')]
        files += [str(SRC / (n + '.java')) for n in ('ErrorPlate', 'HeroScreen', 'DigitOcr', 'CnnOps', 'HeroIdCnn', 'SceneUiCnn', 'HelperScript', 'BuildingPlates', 'BuildingId', 'CityLocator', 'RuTextOcrCnn', 'RouteReader', 'BoostReader', 'ResidenceReader', 'CityStats', 'VipBadge', 'LordReader', 'TextMatch', 'OutlineDigits', 'LabReader', 'RelicReader', 'CrowReader', 'PowerDetailsReader', 'ProfileDb', 'LabTreeReader', 'RelicBonus', 'VipWindow', 'StepJournal')]
        files += [str(ROOT / 'scripts/tests/HelperScriptTest.java')]
        subprocess.run(['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn', '-cp', str(JAR), '-d', str(classes), *files], check=True)
        subprocess.run(['java', '-cp', f'{classes}:{JAR}', 'ru.doublejoy.asylumhelper.HelperScriptTest',
                        str(ROOT / 'asylum_helper_apk/assets'), str(work), str(ROOT / 'helper_scripts'),
                        str(ROOT / 'asylum_helper_apk/assets/scripts'), sha], check=True)


if __name__ == '__main__':
    main()
