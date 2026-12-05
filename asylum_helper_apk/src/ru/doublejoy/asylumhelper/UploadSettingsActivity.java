package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Информация об авторизации сборки; сохранённые ранее данные не удаляются. */
public class UploadSettingsActivity extends Activity {
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        int p=(int)(16*getResources().getDisplayMetrics().density);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(p,p,p,p);
        TextView title=new TextView(this);title.setText("Отправка снимков на GitHub");title.setTextSize(20);root.addView(title);
        TextView info=new TextView(this);
        info.setText("Снимки, видео, журнал и отчёты дежурства отправляются в приватный Slim-Sam/-Last-Asylum: helper_data/scans, videos, logs и reports соответственно. Токен для отправки встроен в эту сборку: "+(ProfileUploader.hasToken(this)?"доступ настроен.":"доступ не настроен.")+" Изменить или удалить встроенный токен через приложение нельзя. Любой, кто получит APK, может извлечь токен и использовать его права. Проверяй содержимое перед отправкой.");
        root.addView(info);
        Button close=new Button(this);close.setText("Назад");root.addView(close);close.setOnClickListener(v->finish());setContentView(root);
    }
}
