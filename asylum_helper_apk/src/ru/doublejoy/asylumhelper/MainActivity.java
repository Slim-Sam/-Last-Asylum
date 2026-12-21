package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.util.AtomicFile;
import java.io.ByteArrayInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * «Помощник Last Asylum» — главный экран (WebView SPA: Справочник/Таймеры/Оптимайзер/Профиль/Скан).
 */
public class MainActivity extends Activity {

    private static MainActivity instance;
    private WebView web;
    private boolean resumed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private static final Object PROFILE_LOCK = new Object();
    private String reportToExport;
    private static final String HELPER_PAGE = "file:///android_asset/helper.html";

    // Оставляем прежний origin, чтобы не потерять localStorage установленного приложения.
    static boolean isHelperPage(String url) {
        return url != null && HELPER_PAGE.equals(url.split("#", 2)[0]);
    }

    private static WebResourceResponse blockedResource() {
        return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                java.util.Collections.singletonMap("Cache-Control", "no-store"),
                new ByteArrayInputStream(new byte[0]));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) reportToExport = savedInstanceState.getString("reportToExport");
        instance = this;
        try {
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xff18222e));
            getWindow().setStatusBarColor(0xff314052);
            getWindow().setNavigationBarColor(0xff131c26);
        } catch (Throwable ignored) {}
        initWebView();

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 41);
        }
    }

    private void initWebView() {
        if (web != null) return;
        WebView created = new WebView(this);
        created.setBackgroundColor(0xff18222e);
        created.getSettings().setJavaScriptEnabled(true);
        created.getSettings().setDomStorageEnabled(true);
        created.getSettings().setAllowFileAccess(false);
        created.getSettings().setAllowContentAccess(false);
        created.getSettings().setBlockNetworkLoads(true);
        created.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        created.getSettings().setGeolocationEnabled(false);
        created.getSettings().setAllowFileAccessFromFileURLs(false);
        created.getSettings().setAllowUniversalAccessFromFileURLs(false);
        created.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !isHelperPage(url);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isHelperPage(request.getUrl().toString());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return isHelperPage(url) ? null : blockedResource();
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return isHelperPage(request.getUrl().toString()) ? null : blockedResource();
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                if (!isHelperPage(url)) {
                    view.stopLoading();
                    view.removeJavascriptInterface("AndroidHost");
                }
            }
            @Override public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
                boolean crashed = false;
                if (android.os.Build.VERSION.SDK_INT >= 26 && detail != null) {
                    crashed = detail.didCrash();
                }
                try {
                    ProfileDb.get(MainActivity.this).addChange(
                        "WebView renderer завершён системой в фоне (crash=" + crashed + ") — процесс Помощника сохранён"
                    );
                } catch (Throwable ignored) {}
                try {
                    if (web == view) {
                        web = null;
                        setContentView(new android.view.View(MainActivity.this));
                    }
                    if (view != null) {
                        view.removeJavascriptInterface("AndroidHost");
                        view.destroy();
                    }
                } catch (Throwable ignored) {}
                if (resumed && !isFinishing() && !isDestroyed()) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (resumed && !isFinishing() && !isDestroyed() && web == null) {
                                initWebView();
                            }
                        }
                    });
                }
                // Возврат true запрещает Android убивать процесс приложения (OverlayService + CaptureService)!
                return true;
            }
        });
        created.addJavascriptInterface(new Host(), "AndroidHost");
        web = created;
        setContentView(created);
        created.loadUrl(HELPER_PAGE);
    }

    public static MainActivity get() { return instance; }

    public WebView web() { return web; }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private final class Host {

        @JavascriptInterface
        public boolean heroScriptCleanupEnabled() {
            return getSharedPreferences("script_settings", 0).getBoolean("heroes_cleanup_success", true);
        }

        @JavascriptInterface
        public boolean setHeroScriptCleanupEnabled(boolean enabled) {
            return getSharedPreferences("script_settings", 0).edit()
                .putBoolean("heroes_cleanup_success", enabled).commit();
        }

        /** Портрет героя как data:-URI (CSP страницы разрешает только img-src data:). "" — нет файла. */
        @JavascriptInterface
        public String heroIcon(String key) {
            String path = HeroIcons.assetPath(key);
            if (path == null) return "";
            try (InputStream in = getAssets().open(path)) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > HeroIcons.MAX_BYTES) return "";
                }
                byte[] bytes = bo.toByteArray();
                if (!HeroIcons.isSafeWebp(bytes)) return "";
                return "data:image/webp;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String loadData() {
            try {
                InputStream in = getAssets().open("helper_data.json");
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                return bo.toString("UTF-8");
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface
        public boolean saveProfile(String json) {
            synchronized (PROFILE_LOCK) {
                AtomicFile file = new AtomicFile(new File(getFilesDir(), "profile.json"));
                FileOutputStream out = null;
                try {
                    new JSONObject(json); // Не заменять рабочую копию невалидным JSON.
                    out = file.startWrite();
                    out.write(json.getBytes("UTF-8"));
                    file.finishWrite(out);
                    return true;
                } catch (Exception e) {
                    file.failWrite(out);
                    return false;
                }
            }
        }

        @JavascriptInterface
        public String loadProfile() {
            synchronized (PROFILE_LOCK) {
                AtomicFile file = new AtomicFile(new File(getFilesDir(), "profile.json"));
                try (InputStream in = file.openRead();
                     java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    return out.toString("UTF-8");
                } catch (Exception e) { return ""; }
            }
        }

        @JavascriptInterface
        public String testEquipmentStorage() {
            try {
                EquipmentStorageSelfTest.run(getCacheDir());
                return "Проверка пройдена: две тестовые записи сохранены и прочитаны, пропуск выключен. Игровые данные не изучались.";
            } catch (Exception e) {
                return "Проверка не пройдена: " + e.getClass().getSimpleName() + ". Профиль и очередь не изменялись.";
            }
        }

        // Local-only report reader. No upload and no mutation of the scan queue.
        @JavascriptInterface
        public String reportSessions() {
            try { return new JSONObject().put("ok",true).put("sessions",new DecisionReportStore(getFilesDir()).sessions()).toString(); }
            catch(Exception e) { return "{\"ok\":false,\"error\":\"Не удалось прочитать отчёты\"}"; }
        }
        @JavascriptInterface
        public String reportSteps(String id) {
            try { return new JSONObject().put("ok",true).put("steps",new DecisionReportStore(getFilesDir()).steps(id)).toString(); }
            catch(Exception e) { return "{\"ok\":false,\"error\":\"Не удалось прочитать отчёт или снимок повреждён\"}"; }
        }
        @JavascriptInterface
        public String reportImage(String id, int n, boolean after) {
            try { return "data:image/jpeg;base64,"+android.util.Base64.encodeToString(new DecisionReportStore(getFilesDir()).image(id,n,after),android.util.Base64.NO_WRAP); }
            catch(Exception e) { return ""; }
        }

        @JavascriptInterface
        public void exportDecisionReport(String id) {
            runOnUiThread(() -> {
                if (reportToExport != null) { toast("Выбор файла отчёта уже открыт"); return; }
                try {
                    if (new DecisionReportStore(getFilesDir()).steps(id).length()==0) throw new java.io.IOException("Нет шагов");
                    Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/zip");
                    intent.putExtra(Intent.EXTRA_TITLE,"last-asylum-report.zip");
                    reportToExport=id;
                    startActivityForResult(intent,78);
                } catch(Exception e) { reportToExport=null; toast("Не удалось открыть сохранение отчёта"); }
            });
        }

        @JavascriptInterface
        public String getScans() {
            try{return ProfileUploader.pendingNames(MainActivity.this).toString();}catch(Exception e){return "null";}
        }

        /** Настройки и состояние переодевания (19.12): общий файл «script_settings» с плашкой. */
        @JavascriptInterface
        public String gearRotationLoad() {
            try {
                JSONObject out = new JSONObject();
                JSONObject st = GearRotationStore.load(MainActivity.this);
                if (st != null && st.optJSONObject("draft") != null) {
                    // После запуска набора карточка показывает свои (черновиковые) пары, статус — общий.
                    JSONObject dr = st.optJSONObject("draft");
                    JSONObject uiState = new JSONObject(st.toString());
                    if (dr.optJSONObject("config") != null) uiState.put("config", dr.optJSONObject("config"));
                    if (dr.optJSONObject("snapshot") != null) {
                        uiState.put("snapshot", dr.optJSONObject("snapshot"));
                        uiState.put("expected", dr.optJSONObject("snapshot"));
                    }
                    st = uiState;
                }
                out.put("ok", true);
                out.put("state", st == null ? JSONObject.NULL : st);
                if (st != null) {
                    JSONObject cfg = st.optJSONObject("config");
                    JSONObject snap = st.optJSONObject("snapshot");
                    out.put("plan", HeroGearRotationPlan.transferPlan(cfg, snap));
                } else {
                    out.put("plan", new org.json.JSONArray());
                }
                return out.toString();
            } catch (Exception e) {
                try {
                    return new JSONObject().put("ok", false).put("error", String.valueOf(e)).toString();
                } catch (Exception e2) {
                    return "{\"ok\":false}";
                }
            }
        }

        /**
         * Сохранение двух пятёрок: валидация (ровно пять, без повторов и пересечений), снимок
         * исходного состояния из базы и состояние «готово». Ошибка возвращается с причиной.
         */
        @JavascriptInterface
        public String gearRotationSave(String sourcesJson, String recipientsJson) {
            try {
                JSONObject old = GearRotationStore.load(MainActivity.this);
                if (old != null) {
                    String ph = old.optString("phase", "");
                    if (HeroGearRotationPlan.PH_TRANSFERRING.equals(ph)
                            || HeroGearRotationPlan.PH_RESTORING.equals(ph)) {
                        return gearErr("операция переодевания выполняется — дождись завершения или останови её (запуск прерванного скрипта пометит его остановленным)");
                    }
                }
                JSONObject cfg = new JSONObject();
                cfg.put("sources", new JSONArray(sourcesJson));
                cfg.put("recipients", new JSONArray(recipientsJson));
                JSONObject heroesUi = ProfileDb.get(MainActivity.this).verifiedHeroesUiJson();
                String bad = HeroGearRotationPlan.validateConfig(cfg, heroesUi);
                if (bad != null) return gearErr(bad);
                JSONObject snap;
                try {
                    snap = HeroGearRotationPlan.buildSnapshot(cfg, heroesUi);
                } catch (IllegalArgumentException e) {
                    return gearErr(e.getMessage());
                }
                JSONObject state = HeroGearRotationPlan.newState(cfg, snap);
                if (!GearRotationStore.save(MainActivity.this, state)) {
                    return gearErr("не удалось сохранить настройки в хранилище Помощника");
                }
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("state", state);
                out.put("plan", HeroGearRotationPlan.transferPlan(cfg, snap));
                return out.toString();
            } catch (Exception e) {
                return gearErr("сбой сохранения: " + e);
            }
        }

        private String gearErr(String msg) {
            try {
                return new JSONObject().put("ok", false).put("error", msg).toString();
            } catch (Exception e) {
                return "{\"ok\":false}";
            }
        }

        /** Наборы скриптов (21.12): общий JSON с плашкой (script_settings: sets + city_sweep_source). */
        @JavascriptInterface
        public String scriptSetsLoad() {
            try {
                android.content.SharedPreferences p = getSharedPreferences("script_settings", 0);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("sets", new org.json.JSONArray(p.getString("sets", "[]")));
                out.put("source", p.getString("city_sweep_source", "auto"));
                return out.toString();
            } catch (Exception e) {
                try {
                    return new JSONObject().put("ok", false).put("error", String.valueOf(e)).toString();
                } catch (Exception e2) {
                    return "{\"ok\":false}";
                }
            }
        }

        /**
         * Полная запись наборов и источника обхода города. Каждый набор валидируется
         * HelperScript.parse (схема 6, шаги run) — битый JSON не записывается.
         */
        @JavascriptInterface
        public String scriptSetsSave(String setsJson, String source) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(setsJson == null ? "[]" : setsJson);
                java.util.ArrayList<String> ids = new java.util.ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) return gearErr("набор " + (i + 1) + ": не объект");
                    HelperScript parsed = HelperScript.parse(o.optString("text", ""), "набор");
                    if (parsed == null || parsed.id == null || parsed.id.isEmpty()) {
                        return gearErr("набор " + (i + 1) + ": нет id");
                    }
                    ids.add(parsed.id);
                }
                String src = (source == null || source.isEmpty()) ? "auto" : source;
                if (!"auto".equals(src) && !ids.contains(src)) {
                    return gearErr("источник обхода города не среди наборов");
                }
                android.content.SharedPreferences.Editor ed = getSharedPreferences("script_settings", 0).edit();
                ed.putString("sets", arr.toString());
                ed.putString("city_sweep_source", src);
                ed.apply();
                return new JSONObject().put("ok", true).toString();
            } catch (Exception e) {
                try {
                    return new JSONObject().put("ok", false).put("error", String.valueOf(e)).toString();
                } catch (Exception e2) {
                    return "{\"ok\":false}";
                }
            }
        }

        /** Пул скриптов для редактора наборов: загруженные из GitHub + сами наборы игрока. */
        @JavascriptInterface
        public String scriptList() {
            try {
                org.json.JSONArray out = new org.json.JSONArray();
                java.util.ArrayList<String> seen = new java.util.ArrayList<>();
                for (HelperScript sc : RemoteScripts.available(MainActivity.this)) {
                    out.put(new JSONObject().put("id", sc.id).put("title", sc.title));
                    seen.add(sc.id);
                }
                for (HelperScript sc : ScriptSets.load(MainActivity.this)) {
                    if (seen.contains(sc.id)) continue;
                    out.put(new JSONObject().put("id", sc.id).put("title", sc.title));
                }
                return new JSONObject().put("ok", true).put("scripts", out).toString();
            } catch (Exception e) {
                try {
                    return new JSONObject().put("ok", false).put("error", String.valueOf(e)).toString();
                } catch (Exception e2) {
                    return "{\"ok\":false}";
                }
            }
        }

        @JavascriptInterface
        public String getVerifiedHeroes() {
            try {
                return ProfileDb.get(MainActivity.this).verifiedHeroesUiJson().toString();
            } catch (Exception e) {
                return "{\"ok\":false,\"cnn_count\":0,\"total_count\":0,\"heroes\":[]}";
            }
        }

        /** Данные аккаунта, прочитанные Помощником с экранов игры; "null" — ещё ничего не прочитано («Не считано»). */
        @JavascriptInterface
        public String getAccountObservations() {
            try {
                return ProfileDb.get(MainActivity.this).accountObservationsJson();
            } catch (Exception e) {
                return "null";
            }
        }

        @JavascriptInterface
        public boolean makeScan() {
            return makeScanFor("scan");
        }

        @JavascriptInterface
        public boolean makeScanFor(String key) {
            final String safeKey=(key==null||key.isEmpty())?"scan":key;
            if(!CaptureService.takeScreenshot(safeKey)){
                runOnUiThread(()->toast("Сначала нажми «В игру» и разреши захват экрана"));
                return false;
            }
            return true;
        }

        @JavascriptInterface
        public boolean pickScreenshot() { return pickFor("scan"); }

        @JavascriptInterface
        public boolean pickFor(String key) {
            final String category = key != null && key.matches("[a-z0-9_]{1,60}") ? key : "scan";
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, ScanActivity.class);
                i.setAction("gallery");
                i.putExtra("category", category);
                startActivity(i);
            });
            return true;
        }

        @JavascriptInterface
        public boolean toggleOverlay() {
            runOnUiThread(MainActivity.this::goToGame);
            return true;
        }

        @JavascriptInterface
        public boolean overlayRunning() { return OverlayService.running; }

        @JavascriptInterface
        public void uploadToGithub() {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, ScanActivity.class);
                i.setAction("upload");
                startActivity(i);
            });
        }

        @JavascriptInterface
        public void exportScans() {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, ScanActivity.class);
                i.setAction("export");
                startActivity(i);
            });
        }

        @JavascriptInterface
        public void uploadSettings() {
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, UploadSettingsActivity.class)));
        }

        @JavascriptInterface
        public boolean updateApk() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    AppUpdater.start(MainActivity.this, null);
                }
            });
            return true;
        }

        @JavascriptInterface
        public void toast(String s) {
            Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show();
        }
    }

    public void notifyUpdateStatus(final String text, final boolean busy, final boolean error) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (web != null) {
                    String safe = JSONObject.quote(text == null ? "" : text);
                    web.evaluateJavascript(
                        "window.onUpdateStatus && window.onUpdateStatus(" + safe + "," + busy + "," + error + ");",
                        null
                    );
                }
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (reportToExport != null) out.putString("reportToExport",reportToExport);
    }

    @Override protected void onResume(){
        super.onResume();
        resumed = true;
        if (web == null) {
            initWebView();
        } else {
            web.evaluateJavascript("window.refreshScans && window.refreshScans(); window.refreshVerifiedHeroes && window.refreshVerifiedHeroes();", null);
        }
        AppUpdater.resumeIfPermitted(this);
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    private void goToGame() {
        if(!android.provider.Settings.canDrawOverlays(this)){
            toast("Разреши отображение поверх других приложений, затем нажми «В игру» снова");
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:"+getPackageName())));
            } catch (Exception e1) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
                } catch (Exception e2) {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:"+getPackageName())));
                    } catch (Exception ignored) {}
                }
            }
            return;
        }
        if(OverlayService.running && CaptureService.isReady()){launchGame();return;}
        try{
            MediaProjectionManager pm=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
            if (pm == null) { toast("Служба захвата экрана недоступна на этом устройстве"); return; }
            startActivityForResult(pm.createScreenCaptureIntent(),77);
        }catch(Exception e){toast("Не удалось запросить разрешение захвата: "+e.getClass().getSimpleName());}
    }
    private void launchGame() {
        Intent game=getPackageManager().getLaunchIntentForPackage("com.phs.global");
        if(game!=null){try{startActivity(game);return;}catch(Exception ignored){}}
        toast("Открой Last Asylum вручную — плавающее окно готово");
        moveTaskToBack(true);
    }

    /** Колбэк из CaptureService/галереи: скрин для пункта чек-листа сохранён. */
    /** Профиль аккаунта обновлён с экрана игры — страница перечитывает getAccountObservations(). */
    public void notifyAccountUpdated() {
        main.post(() -> {
            if (web != null) web.evaluateJavascript("window.onAccountUpdated && window.onAccountUpdated();", null);
        });
    }

    public void notifyScanDone(final String key, final String fname) {
        main.post(() -> {
            if (web != null) {
                String k = key.replace("'", "").replace("\\", "");
                String f = fname.replace("'", "").replace("\\", "");
                web.evaluateJavascript("window.onScanForKey && window.onScanForKey('" + k + "','" + f + "');", null);
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 78) {
            final String session=reportToExport; reportToExport=null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || session == null) { toast("Сохранение отчёта отменено"); return; }
            final Uri uri=data.getData(); final android.content.Context app=getApplicationContext();
            toast("Сохраняю выбранный отчёт…");
            new Thread(() -> {
                String result;
                try {
                    java.io.OutputStream rawOut = null;
                    try { rawOut = app.getContentResolver().openOutputStream(uri, "wt"); }
                    catch (Exception ignoredMode) { rawOut = app.getContentResolver().openOutputStream(uri); }
                    if (rawOut == null) throw new java.io.IOException("Нет доступа к файлу");
                    try (java.io.OutputStream out = rawOut) {
                        new DecisionReportStore(app.getFilesDir()).exportZip(session, out);
                    }
                    result="Отчёт сохранён. Отправки не было; очередь не изменена.";
                } catch(Exception e) { result="Отчёт не сохранён полностью. Исходный отчёт сохранён; выбранный ZIP может быть неполным."; }
                final String message=result;
                new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(app,message,Toast.LENGTH_LONG).show());
            },"helper-report-export").start();
            return;
        }
        if (requestCode == 77) {
            if(resultCode != RESULT_OK || data == null){toast("Захват экрана отменён");return;}
            try{
                CaptureService.begin(this,resultCode,data);
                Intent overlay=new Intent(this,OverlayService.class);
                if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(overlay);else startService(overlay);
                launchGame();
            }catch(Exception e){stopService(new Intent(this,CaptureService.class));toast("Не удалось запустить окно: "+e.getMessage());}
        }
    }

    @Override protected void onDestroy() {
        if (instance == this) instance = null;
        if (web != null) {
            web.removeJavascriptInterface("AndroidHost");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
