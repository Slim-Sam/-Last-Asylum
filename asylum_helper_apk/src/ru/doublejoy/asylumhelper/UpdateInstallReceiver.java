package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/**
 * Принимает результат сессии PackageInstaller при самообновлении APK Помощника:
 * при STATUS_PENDING_USER_ACTION открывает стандартное системное окно подтверждения «Обновить?».
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    static final String VISIBILITY_ID_EXTRA = "install_visibility_id";
    private static String visibilityId(Intent intent) {
        String id = intent.getStringExtra(VISIBILITY_ID_EXTRA);
        if (id != null && !id.isEmpty()) return "request:" + id;
        int session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        return session >= 0 ? "session:" + session : null;
    }
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String visibilityId = visibilityId(intent);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                int hidden = 0;
                try {
                    hidden = OverlayService.hideInstallVisibility(visibilityId);
                    if (hidden == 0) throw new IllegalStateException("Не удалось безопасно скрыть окно для установки");
                    if (hidden == 2) return; // duplicate pending callback; do not release its existing owner
                    Activity fg = MainActivity.get();
                    if (fg != null && !fg.isFinishing() && !fg.isDestroyed() && fg.hasWindowFocus()) {
                        fg.startActivity(confirm);
                    } else {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        context.startActivity(confirm);
                    }
                    AppUpdater.notifyUi("Подтверди установку обновления в системном окне Android", false, false);
                } catch (Throwable e) {
                    if (hidden == 1) OverlayService.releaseInstallVisibility(visibilityId);
                    String msg = "Не удалось открыть окно установки: " + e.getClass().getSimpleName();
                    AppUpdater.notifyUi(msg, false, true);
                    Toast.makeText(context.getApplicationContext(), msg, Toast.LENGTH_LONG).show();
                }
            }
            return;
        }
        OverlayService.releaseInstallVisibility(visibilityId);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            String okMsg = "✓ Помощник успешно обновлён!";
            AppUpdater.notifyUi(okMsg, false, false);
            Toast.makeText(context.getApplicationContext(), okMsg, Toast.LENGTH_LONG).show();
            return;
        }
        String extra = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String errMsg = status == PackageInstaller.STATUS_FAILURE_ABORTED
            ? "Установка обновления отменена"
            : ("Ошибка установки обновления (код " + status + ")" + (extra == null || extra.isEmpty() ? "" : (": " + extra)));
        AppUpdater.notifyUi(errMsg, false, true);
        Toast.makeText(context.getApplicationContext(), errMsg, Toast.LENGTH_LONG).show();
    }
}
