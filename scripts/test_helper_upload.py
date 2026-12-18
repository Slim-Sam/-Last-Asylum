#!/usr/bin/env python3
"""Изолированный JVM-тест очереди Помощника с локальным HTTP-сервером.

Запуск: python3 scripts/test_helper_upload.py /путь/к/json-20240303.jar
Нужны javac/java и org.json (Maven org.json:json:20240303). Android-заглушки,
копия uploader и тестовые снимки создаются в системном временном каталоге.
Это не сборка APK и не тест на Android или реальном GitHub.
"""
from pathlib import Path
import subprocess
import sys
import tempfile

if len(sys.argv) != 2:
    raise SystemExit('Передайте путь к org.json jar')
jar = Path(sys.argv[1]).resolve()
if not jar.is_file():
    raise SystemExit('org.json jar не найден')
repo = Path(__file__).resolve().parents[1]
STUBS = {
    'android/util/Base64.java': 'package android.util; public class Base64 {public static final int NO_WRAP=2,DEFAULT=0;public static String encodeToString(byte[] b,int flags){return java.util.Base64.getEncoder().encodeToString(b);}public static byte[] decode(String s,int flags){return java.util.Base64.getMimeDecoder().decode(s);}}\n',
    'android/os/Handler.java': 'package android.os; public class Handler {public Handler(Looper l){} public boolean post(Runnable r){r.run();return true;} public boolean postDelayed(Runnable r,long n){return true;} public void removeCallbacks(Runnable r){}}\n',
    'android/os/Looper.java': 'package android.os; public class Looper {public static Looper getMainLooper(){return new Looper();}}\n',
    'android/content/Context.java': 'package android.content;\nimport java.io.File;\npublic abstract class Context {public abstract Context getApplicationContext();public abstract File getExternalFilesDir(String k);public abstract File getFilesDir();public abstract SharedPreferences getSharedPreferences(String k,int mode);public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}public String getPackageName(){return "test";}}\n',
    'android/content/SharedPreferences.java': 'package android.content;\nimport java.util.Set;\npublic interface SharedPreferences {String getString(String k,String d);Set<String> getStringSet(String k,Set<String> d);boolean getBoolean(String k,boolean d);Editor edit();interface Editor{Editor putBoolean(String k,boolean v);Editor putString(String k,String v);Editor putStringSet(String k,Set<String> v);Editor remove(String k);boolean commit();void apply();}}\n',
    'android/content/pm/PackageManager.java': 'package android.content.pm; public class PackageManager {public PackageInfo getPackageInfo(String n,int f){return new PackageInfo();}}\n',
    'android/content/pm/PackageInfo.java': 'package android.content.pm; public class PackageInfo {public String versionName="test";}\n',
    'android/os/Build.java': 'package android.os; public class Build {public static String MODEL="test";public static class VERSION {public static String RELEASE="test";}}\n',
    'ru/doublejoy/asylumhelper/AutoTapService.java': 'package ru.doublejoy.asylumhelper; class AutoTapService {static boolean enabled(){return false;}static String foreground(){return "";}}\n',
    'ru/doublejoy/asylumhelper/CaptureService.java': 'package ru.doublejoy.asylumhelper; class CaptureService {interface Shot {void done(boolean saved);}static boolean isReady(){return false;}static boolean isRecording(){return false;}static boolean takeScreenshot(String s,Shot cb){return false;}}\n',
    'ru/doublejoy/asylumhelper/AutoRoute.java': 'package ru.doublejoy.asylumhelper; import android.content.Context;import org.json.*;class AutoRoute {static final String GAME="game";static JSONArray load(Context c){return new JSONArray();}static int count(JSONObject o,String s){return 0;}}\n',
    # ProfileUploader добавляет city_stats (CityStats) и план Короля демонов (OverlayService) — здесь тест очереди, не расчётов.
    'ru/doublejoy/asylumhelper/CityStats.java': 'package ru.doublejoy.asylumhelper; import org.json.*;class CityStats {static JSONObject compute(JSONObject r,JSONArray h){return null;}}\n',
    'ru/doublejoy/asylumhelper/OverlayService.java': 'package ru.doublejoy.asylumhelper; class OverlayService {static final String DEMON_PLAN_PREFS="demon_king_plan";}\n',
    'ru/doublejoy/asylumhelper/BuiltinToken.java': 'package ru.doublejoy.asylumhelper; public class BuiltinToken {public static String value(){return "test-token";}}\n',
}
# Тестовый сервер различает архивы снимков и отдельный журнал; реальные данные не используются.
STUBS['ru/doublejoy/asylumhelper/UploadTest.java'] = (repo / 'scripts/tests/UploadTest.java').read_text(encoding='utf-8')
STUBS['ru/doublejoy/asylumhelper/ProfileDb.java'] = """package ru.doublejoy.asylumhelper;
import android.content.Context; import org.json.JSONArray;
public class ProfileDb { public static ProfileDb get(Context c){return new ProfileDb();}
 public JSONArray recentChanges(int n){return new JSONArray();} public JSONArray heroSummary(){return new JSONArray();}
 public JSONArray recentTaps(){return new JSONArray();} public JSONArray recentSteps(){return new JSONArray();} }
"""
with tempfile.TemporaryDirectory(prefix="helper-upload-test-") as tmp:
    root = Path(tmp)
    src, classes = root / "src", root / "classes"
    classes.mkdir()
    for name, text in STUBS.items():
        path = src / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    original = repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/ProfileUploader.java"
    text = original.read_text(encoding="utf-8")
    assert text.count("https://api.github.com") >= 2
    local = src / "ru/doublejoy/asylumhelper/ProfileUploader.java"
    local.write_text(text.replace("https://api.github.com", "http://127.0.0.1:19148"), encoding="utf-8")
    duty = (repo / "asylum_helper_apk/src/ru/doublejoy/asylumhelper/Duty.java").read_text(encoding="utf-8")
    (src / "ru/doublejoy/asylumhelper/Duty.java").write_text(duty.replace("https://api.github.com", "http://127.0.0.1:19148"), encoding="utf-8")
    store = repo / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper/DecisionReportStore.java'
    (src / 'ru/doublejoy/asylumhelper/DecisionReportStore.java').write_text(store.read_text(), encoding='utf-8')
    java_files = sorted(str(p) for p in src.rglob("*.java"))
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", str(jar), "-d", str(classes), *java_files], check=True)
    subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", f"{classes}:{jar}", "ru.doublejoy.asylumhelper.UploadTest"], check=True)
