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
    private String visibilityOwnerId;
    private TransferJob job;
    private TextView status;
    private boolean resumed, showingResult;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        status = new TextView(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        status.setTextColor(0xffedf4fb);
        status.setTextSize(15);
        status.setBackgroundColor(0xe618222e);
        status.setText("Подготовка…");
        setContentView(status);
        visibilityOwnerId = state != null ? state.getString(OverlayService.SCAN_VISIBILITY_EXTRA) : null;
        if (visibilityOwnerId == null && getIntent() != null)
            visibilityOwnerId = getIntent().getStringExtra(OverlayService.SCAN_VISIBILITY_EXTRA);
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
        out.putString(OverlayService.SCAN_VISIBILITY_EXTRA, visibilityOwnerId);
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
        if (isFinishing() && !isChangingConfigurations()) releaseVisibility();
        super.onDestroy();
    }
    private void updateJob() {
        if (!resumed || isFinishing() || isDestroyed() || job == null) return;
        status.setText(job.message);
        if (job.done && !showingResult) {
            showingResult = true;
            showGameDialog(job.ok ? "Готово" : "Операция не завершена", job.message);
        }
    }
    private void showGameDialog(String titleText, String bodyText) {
        float d = getResources().getDisplayMetrics().density;
        int p14 = Math.round(14 * d), p12 = Math.round(12 * d), p10 = Math.round(10 * d);
        android.widget.LinearLayout card = new android.widget.LinearLayout(this);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable cardBg = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xff27384b, 0xff1e2c3b});
        cardBg.setCornerRadius(13 * d);
        cardBg.setStroke(Math.round(2 * d), 0xff546a82);
        card.setBackground(cardBg);

        TextView hdr = new TextView(this);
        hdr.setText(titleText);
        hdr.setTextSize(17);
        hdr.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        hdr.setTextColor(job != null && job.ok ? 0xffffcf5c : 0xfffda4af);
        hdr.setShadowLayer(3f, 0f, 2f, 0xe0121a24);
        hdr.setPadding(p14, p12, p14, p12);
        android.graphics.drawable.GradientDrawable hdrBg = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xff53677d, 0xff364658});
        hdrBg.setCornerRadii(new float[]{12 * d, 12 * d, 12 * d, 12 * d, 0, 0, 0, 0});
        hdr.setBackground(hdrBg);
        card.addView(hdr, new android.widget.LinearLayout.LayoutParams(-1, -2));

        TextView msg = new TextView(this);
        msg.setText(bodyText);
        msg.setTextSize(14.5f);
        msg.setTextColor(0xffedf4fb);
        msg.setPadding(p14, p14, p14, p12);
        card.addView(msg, new android.widget.LinearLayout.LayoutParams(-1, -2));

        android.widget.Button btn = new android.widget.Button(this);
        btn.setText("Закрыть");
        btn.setAllCaps(false);
        btn.setTextSize(14);
        btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btn.setTextColor(0xffffffff);
        btn.setShadowLayer(2.5f, 0f, 1.5f, 0xe0102846);
        android.graphics.drawable.GradientDrawable btnBg = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xff6db5fa, 0xff3575c6});
        btnBg.setCornerRadius(10 * d);
        btnBg.setStroke(Math.round(1.5f * d), 0xff1b3f6e);
        btn.setBackground(btnBg);
        android.widget.LinearLayout.LayoutParams bp = new android.widget.LinearLayout.LayoutParams(-1, Math.round(44 * d));
        bp.setMargins(p14, p10 / 2, p14, p14);
        card.addView(btn, bp);

        final AlertDialog dlg = new AlertDialog.Builder(this)
            .setView(card)
            .setOnCancelListener(di -> finishAndRestore())
            .create();
        btn.setOnClickListener(v -> { dlg.dismiss(); finishAndRestore(); });
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
        }
        dlg.show();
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
    private void releaseVisibility() {
        String id = visibilityOwnerId;
        visibilityOwnerId = null;
        OverlayService.releaseScanVisibility(id);
    }
    private void finishAndRestore() { releaseVisibility(); finish(); }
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
            if (!ProfileUploader.beginManualExport(dir)) throw new java.io.IOException("Другая отправка или экспорт уже выполняется");
            try {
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
            } finally { ProfileUploader.endManualExport(); }
        }
    }
}
