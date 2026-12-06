package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Выбор изображений/ZIP. Задача живёт независимо от Activity и переживает её пересоздание. */
public class ScanActivity extends Activity {
    private static final int GALLERY = 2, EXPORT = 3;
    private String category = "scan", phase = "new";
    private TransferJob job;
    private TextView status;
    private boolean resumed, showingResult;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        status = new TextView(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        status.setTextColor(0xfff8fafc);
        status.setBackgroundColor(0xff14242b);
        status.setText("Подготовка…");
        setContentView(status);
        if (state != null) {
            category = state.getString("category", "scan");
            phase = state.getString("phase", "new");
        } else {
            String key = getIntent().getStringExtra("category");
            if (key != null && key.matches("[a-z0-9_]{1,60}")) category = key;
        }
        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof TransferJob) {
            job = (TransferJob) retained;
            phase = "working";
            status.setText(job.message);
            return;
        }
        if ("working".equals(phase)) {
            // Процесс был убит: нельзя молча повторить импорт или перезаписать выбранный ZIP.
            status.setText("Android прервал операцию. Сохранённые снимки остаются в приложении. "
                    + "Проверь результат и повтори действие вручную; незавершённый ZIP может быть неполным. Нажми «Назад» для выхода.");
            return;
        }
        if ("picker".equals(phase)) {
            status.setText("Ожидается выбор файла в системном окне…");
            return; // Android доставит результат уже открытому новому экземпляру Activity.
        }
        try {
            String action = getIntent().getAction();
            if ("capture".equals(action)) {
                if (!CaptureService.takeScreenshot(category)) toast("Сначала нажми «В игру» и разреши захват экрана");
                finishAndRestore();
            } else if ("gallery".equals(action)) {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("*/*");
                // Видео экрана (mp4) тоже принимается; ролик больше 16 МБ отправка пропустит как слишком большой.
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/mp4"});
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                phase = "picker";
                startActivityForResult(Intent.createChooser(i, "Выбери снимки игры"), GALLERY);
            } else if ("upload".equals(action)) {
                if (!ProfileUploader.hasToken(this)) {
                    status.setText("В этой сборке нет токена отправки. Нужна сборка с настроенным доступом. Нажми «Назад».");
                } else {
                    job = new TransferJob(getApplicationContext(), category);
                    phase = "working";
                    job.startUpload();
                }
            } else if ("export".equals(action)) {
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/zip");
                i.putExtra(Intent.EXTRA_TITLE, "last-asylum-snimki.zip");
                phase = "picker";
                startActivityForResult(i, EXPORT);
            } else finishAndRestore();
        } catch (Exception e) { toast("Не удалось открыть: " + e.getMessage()); finishAndRestore(); }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("category", category);
        out.putString("phase", phase);
    }
    @Override public Object onRetainNonConfigurationInstance() { return job; }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (job != null) job.attach(this);
    }
    @Override protected void onPause() {
        resumed = false;
        if (job != null) job.detach(this);
        super.onPause();
    }
    @Override protected void onDestroy() {
        if (job != null) job.detach(this);
        super.onDestroy();
    }
    private void updateJob() {
        if (!resumed || isFinishing() || isDestroyed() || job == null) return;
        status.setText(job.message);
        if (job.done && !showingResult) {
            showingResult = true;
            new AlertDialog.Builder(this).setTitle(job.ok ? "Готово" : "Операция не завершена")
                    .setMessage(job.message).setPositiveButton("Закрыть", (d, w) -> finishAndRestore())
                    .setOnCancelListener(d -> finishAndRestore()).show();
        }
    }
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (result != RESULT_OK || data == null) { finishAndRestore(); return; }
        if (req != GALLERY && req != EXPORT) { finishAndRestore(); return; }
        ArrayList<Uri> uris = new ArrayList<>();
        if (req == GALLERY && data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        } else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) { toast("Файл не выбран"); finishAndRestore(); return; }
        job = new TransferJob(getApplicationContext(), category);
        phase = "working";
        if (resumed) job.attach(this);
        job.startFiles(req, uris);
    }
    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
    private void finishAndRestore() { OverlayService.restore(); finish(); }
    @Override public void onBackPressed() {
        if (job != null && !job.done) { toast("Операция ещё выполняется — дождись завершения."); return; }
        finishAndRestore();
    }

    /** Не хранит Activity/диалог; текущий экран подключается через слабую ссылку только на UI-потоке. */
    private static final class TransferJob {
        private final Context app;
        private final String category;
        private final Handler main = new Handler(Looper.getMainLooper());
        private WeakReference<ScanActivity> owner = new WeakReference<>(null);
        private boolean done, ok;
        private String message = "Подготовка…";
        TransferJob(Context context, String key) { app = context; category = key; }
        void attach(ScanActivity a) { owner = new WeakReference<>(a); a.updateJob(); }
        void detach(ScanActivity a) { if (owner.get() == a) owner.clear(); }
        private void publish(String text, boolean complete, boolean success) {
            main.post(() -> {
                message = text;
                done = complete;
                ok = success;
                ScanActivity a = owner.get();
                if (a != null) a.updateJob();
            });
        }
        void startUpload() {
            boolean started = ProfileUploader.start(app, new ProfileUploader.Callback() {
                @Override public void progress(int sent, int total, String text) { publish(text, false, false); }
                @Override public void done(boolean success, String text) { publish(text, true, success); }
            });
            if (!started) publish("Отправка уже выполняется. Дождись завершения, затем проверь очередь.", true, false);
        }
        void startFiles(int kind, ArrayList<Uri> uris) {
            publish(kind == GALLERY ? "Сохранение выбранных снимков…" : "Создание архива…", false, false);
            new Thread(() -> {
                try {
                    if (kind == GALLERY) {
                        int saved = 0, failed = 0;
                        for (Uri uri : uris) {
                            try {
                                final String name = copy(uri);
                                saved++;
                                main.post(() -> {
                                    MainActivity a = MainActivity.get();
                                    if (a != null) a.notifyScanDone(category, name);
                                });
                            } catch (Exception e) { failed++; }
                        }
                        publish("Сохранено: " + saved + (failed > 0 ? ", ошибок: " + failed + ". Не сохранённые оригиналы не изменены." : ""), true, failed == 0);
                    } else {
                        export(uris.get(0));
                        publish("Архив сохранён. Прикрепи его вручную.", true, true);
                    }
                } catch (Exception e) {
                    publish("Не удалось завершить: " + e.getMessage() + ". Снимки сохранены; выбранный ZIP может быть неполным.", true, false);
                }
            }, "helper-file-transfer").start();
        }
        private String copy(Uri uri) throws Exception {
            if (uri == null) throw new java.io.IOException("Файл не выбран");
            File dir = app.getExternalFilesDir("scan");
            if (dir == null) throw new java.io.IOException("Хранилище недоступно");
            String type = app.getContentResolver().getType(uri), ext = ".img";
            if ("image/png".equals(type)) ext = ".png";
            else if ("image/jpeg".equals(type)) ext = ".jpg";
            else if ("image/webp".equals(type)) ext = ".webp";
            else if ("video/mp4".equals(type)) ext = ".mp4";
            File out = new File(dir, category + "_" + System.currentTimeMillis() + "_" + java.util.UUID.randomUUID().toString().substring(0, 8) + ext);
            File tmp = new File(dir, out.getName() + ".tmp");
            try {
                try (InputStream in = app.getContentResolver().openInputStream(uri); OutputStream os = new FileOutputStream(tmp)) {
                    if (in == null) throw new java.io.IOException("Нет доступа");
                    byte[] b = new byte[8192]; int n;
                    while ((n = in.read(b)) != -1) os.write(b, 0, n);
                }
                if (!tmp.renameTo(out)) throw new java.io.IOException("Не удалось завершить запись");
                return out.getName();
            } finally { tmp.delete(); }
        }
        private void export(Uri uri) throws Exception {
            File dir = app.getExternalFilesDir("scan");
            File[] files = dir == null ? null : dir.listFiles(f -> f.isFile() && !f.getName().endsWith(".tmp"));
            if (files == null) throw new java.io.IOException("Папка снимков недоступна");
            if (files.length == 0) throw new java.io.IOException("Снимков пока нет");
            OutputStream raw = app.getContentResolver().openOutputStream(uri, "wt");
            if (raw == null) throw new java.io.IOException("Нет доступа");
            try (ZipOutputStream zip = new ZipOutputStream(raw)) {
                for (File f : files) {
                    zip.putNextEntry(new ZipEntry(f.getName()));
                    try (InputStream in = new FileInputStream(f)) {
                        byte[] b = new byte[8192]; int n;
                        while ((n = in.read(b)) != -1) zip.write(b, 0, n);
                    }
                    zip.closeEntry();
                }
            }
        }
    }
}
