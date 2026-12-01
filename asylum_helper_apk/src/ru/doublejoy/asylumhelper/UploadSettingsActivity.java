package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** Настройка без передачи токена в чат или в исходники. */
public class UploadSettingsActivity extends Activity {
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);int p=(int)(16*getResources().getDisplayMetrics().density);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(p,p,p,p);
        TextView title=new TextView(this);title.setText("Отправка снимков на GitHub");title.setTextSize(20);root.addView(title);
        TextView info=new TextView(this);info.setText("Репозиторий: Slim-Sam/-Last-Asylum, папка helper_data/scans. Нужен токен с правом Contents: Read and write. Он хранится в данных приложения на устройстве и может быть извлечён при компрометации устройства. Не отправляй токен в чат. Проверяй снимки перед отправкой.");root.addView(info);
        EditText token=new EditText(this);token.setSingleLine(true);token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);token.setHint(ProfileUploader.hasToken(this)?"Токен сохранён; введи новый для замены":"Вставь GitHub токен");root.addView(token);
        Button save=new Button(this);save.setText("Сохранить токен");root.addView(save);save.setOnClickListener(v->{String s=token.getText().toString().trim();if(s.isEmpty()){Toast.makeText(this,"Вставь токен",Toast.LENGTH_SHORT).show();return;}ProfileUploader.saveToken(this,s);token.setText("");Toast.makeText(this,"Токен сохранён на устройстве",Toast.LENGTH_SHORT).show();finish();});
        Button clear=new Button(this);clear.setText("Удалить токен");root.addView(clear);clear.setOnClickListener(v->{ProfileUploader.clearToken(this);token.setText("");Toast.makeText(this,"Токен удалён",Toast.LENGTH_SHORT).show();finish();});
        Button close=new Button(this);close.setText("Назад");root.addView(close);close.setOnClickListener(v->finish());setContentView(root);
    }
}
