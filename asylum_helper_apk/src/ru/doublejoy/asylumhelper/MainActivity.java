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
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * «Помощник Last Asylum» — главный экран (WebView SPA: Справочник/Таймеры/Оптимайзер/Профиль/Скан).
 */
public class MainActivity extends Activity {

    private static MainActivity instance;
    private WebView web;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Ключ пункта чек-листа, для которого сейчас делается скрин. */
    public static volatile String pendingScanKey = "scan";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(true);
        web.getSettings().setAllowFileAccessFromFileURLs(true);
        web.getSettings().setAllowUniversalAccessFromFileURLs(false);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Host(), "AndroidHost");
        setContentView(web);
        web.loadUrl("file:///android_asset/helper.html");

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 41);
        }
    }

    public static MainActivity get() { return instance; }

    public WebView web() { return web; }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private final class Host {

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
            try {
                FileOutputStream fo = openFileOutput("profile.json", MODE_PRIVATE);
                fo.write(json.getBytes("UTF-8"));
                fo.close();
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public String loadProfile() {
            try {
                java.io.FileInputStream fi = openFileInput("profile.json");
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = fi.read(buf)) > 0) bo.write(buf, 0, n);
                fi.close();
                return bo.toString("UTF-8");
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String getScans() {
            try{return ProfileUploader.pendingNames(MainActivity.this).toString();}catch(Exception e){return "null";}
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
            try {
                pendingScanKey = (key == null || key.length() == 0) ? "scan" : key;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                startActivityForResult(Intent.createChooser(i, "Выбери скриншот игры"), 78);
                return true;
            } catch (Exception e) { return false; }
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
        public void toast(String s) {
            Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onResume(){
        super.onResume();
        if(web!=null)web.evaluateJavascript("window.refreshScans && window.refreshScans();",null);
    }

    private void goToGame() {
        if(!android.provider.Settings.canDrawOverlays(this)){
            toast("Разреши отображение поверх других приложений, затем нажми «В игру» снова");
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:"+getPackageName())));
            return;
        }
        if(OverlayService.running && CaptureService.isReady()){launchGame();return;}
        try{
            MediaProjectionManager pm=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(pm.createScreenCaptureIntent(),77);
        }catch(Exception e){toast("Не удалось запросить разрешение захвата");}
    }
    private void launchGame() {
        Intent game=getPackageManager().getLaunchIntentForPackage("com.phs.global");
        if(game!=null){try{startActivity(game);return;}catch(Exception ignored){}}
        toast("Открой Last Asylum вручную — плавающее окно готово");
        moveTaskToBack(true);
    }

    /** Колбэк из CaptureService/галереи: скрин для пункта чек-листа сохранён. */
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
        final String key = pendingScanKey;
        if (requestCode == 77) {
            if(resultCode != RESULT_OK || data == null){toast("Захват экрана отменён");return;}
            try{
                CaptureService.begin(this,resultCode,data);
                Intent overlay=new Intent(this,OverlayService.class);
                if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(overlay);else startService(overlay);
                launchGame();
            }catch(Exception e){stopService(new Intent(this,CaptureService.class));toast("Не удалось запустить окно: "+e.getMessage());}
        } else if (requestCode == 78 && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            try {
                File dir = getExternalFilesDir("scan");
                if(dir==null||uri==null)throw new java.io.IOException("Хранилище недоступно");
                String safe=key.matches("[a-z0-9_]{1,60}")?key:"scan";
                String name=safe+"_"+System.currentTimeMillis()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)+".img";
                File tmp=new File(dir,name+".tmp"),outFile=new File(dir,name);
                try{try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(tmp)){
                    if(in==null)throw new java.io.IOException("Нет доступа к изображению");
                    byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
                }
                if(!tmp.renameTo(outFile))throw new java.io.IOException("Не удалось завершить запись");}
                finally{tmp.delete();}
                toast("Скриншот сохранён: " + key);
                notifyScanDone(key, name);
            } catch (Exception e) {
                toast("Не удалось сохранить: " + e.getMessage());
            }
        }
    }
}
