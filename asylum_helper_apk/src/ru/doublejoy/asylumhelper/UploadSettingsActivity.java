package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Проверка и замена токена без передачи его через чат или сохранения в репозиторий. */
public class UploadSettingsActivity extends Activity {
    private TextView status;
    private EditText input;
    private Button check, save, reset;
    private boolean busy;

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        int p=(int)(16*getResources().getDisplayMetrics().density);
        ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(p,p,p,p);scroll.addView(root);
        TextView title=new TextView(this);title.setText("Настройки GitHub");title.setTextSize(20);root.addView(title);
        TextView info=new TextView(this);
        info.setText("Снимки, видео, журнал и отчёты направляются только в приватный Slim-Sam/-Last-Asylum. Проверка здесь выполняется с телефона, а не через ассистента.\n\nЕсли видишь HTTP 404, можно указать другой токен GitHub с доступом к этому репозиторию и правом Contents: Read and write. Не отправляй токен в чат. Проверка не отправляет снимки.\n\nТокен хранится в закрытых настройках приложения на телефоне без шифрования; встроенный в APK токен можно извлечь из APK. Не передавай APK посторонним.");
        root.addView(info);
        status=new TextView(this);root.addView(status);refresh();
        input=new EditText(this);input.setSingleLine(true);input.setHint("Новый токен (необязательно)");input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);input.setSaveEnabled(false);
        if(android.os.Build.VERSION.SDK_INT>=26)input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        root.addView(input);
        check=new Button(this);check.setText("Проверить текущий доступ");root.addView(check);check.setOnClickListener(v->verify(false));
        save=new Button(this);save.setText("Проверить и сохранить новый токен");root.addView(save);save.setOnClickListener(v->verify(true));
        reset=new Button(this);reset.setText("Вернуть встроенный токен");root.addView(reset);reset.setOnClickListener(v->{if(ProfileUploader.isRunning()){status.setText("Дождись окончания отправки.");return;}status.setText(ProfileUploader.clearToken(this)?"Выбран встроенный токен; его доступ ещё не проверен.":"Не удалось сохранить настройки.");});
        Button close=new Button(this);close.setText("Назад");root.addView(close);close.setOnClickListener(v->finish());setContentView(scroll);
    }
    private void refresh(){status.setText(ProfileUploader.hasOverride(this)?"Выбран токен, сохранённый на телефоне.":"Выбран встроенный токен; наличие токена не подтверждает доступ.");}
    private void setBusy(boolean b){busy=b;check.setEnabled(!b);save.setEnabled(!b);reset.setEnabled(!b);}
    private void verify(boolean replace){
        if(busy)return;
        if(ProfileUploader.isRunning()){status.setText("Дождись окончания отправки.");return;}
        final String candidate=replace?input.getText().toString().trim():ProfileUploader.token(this);
        if(candidate.isEmpty()||candidate.indexOf('\n')>=0||candidate.indexOf('\r')>=0){status.setText("Введи токен без пробелов и переносов строки.");return;}
        setBusy(true);status.setText("Проверяем доступ к приватному репозиторию…");
        new Thread(()->{
            String result;
            try{
                ProfileUploader.checkWritable(candidate);
                if(replace&&!ProfileUploader.saveToken(getApplicationContext(),candidate))throw new Exception("не удалось сохранить настройки");
                result=replace?"Токен проверен и сохранён. Доступ к приватному репозиторию и право записи подтверждены по данным GitHub; отправку файлов ещё нужно проверить.":"GitHub подтвердил доступ к приватному репозиторию и право записи; отправку файлов ещё нужно проверить.";
            }catch(Exception e){result="Проверка не прошла: "+(e.getMessage()==null?"ошибка сети":e.getMessage())+". Прежние настройки и снимки сохранены.";}
            final String text=result;
            runOnUiThread(()->{if(isFinishing()||isDestroyed())return;setBusy(false);if(replace&&text.startsWith("Токен проверен"))input.setText("");status.setText(text);});
        },"helper-token-check").start();
    }
}
