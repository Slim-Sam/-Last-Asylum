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

    private Button gameBtn(String label, int topCol, int botCol, int strokeCol, float d) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13.5f);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setTextColor(0xffffffff);
        b.setShadowLayer(2.5f, 0f, 1.5f, 0xe00e1722);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{topCol, botCol});
        bg.setCornerRadius(10 * d);
        bg.setStroke(Math.max(1, Math.round(1.5f * d)), strokeCol);
        b.setBackground(bg);
        return b;
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        try {
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xff18222e));
            getWindow().setStatusBarColor(0xff314052);
            getWindow().setNavigationBarColor(0xff131c26);
        } catch (Throwable ignored) {}
        float d = getResources().getDisplayMetrics().density;
        int p = Math.round(14 * d), m8 = Math.round(8 * d);
        ScrollView scroll=new ScrollView(this);
        scroll.setBackgroundColor(0xff18222e);
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);outer.setPadding(p,p,p,p);scroll.addView(outer);

        LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable cardBg=new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xff27384b,0xff1f2d3c});
        cardBg.setCornerRadius(13*d);cardBg.setStroke(Math.round(2*d),0xff4f657d);
        card.setBackground(cardBg);outer.addView(card);

        TextView title=new TextView(this);title.setText("🔐 Настройки GitHub");title.setTextSize(17);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);title.setTextColor(0xffffcf5c);
        title.setShadowLayer(3f,0f,2f,0xe0121a24);title.setPadding(p,Math.round(11*d),p,Math.round(11*d));
        android.graphics.drawable.GradientDrawable hdrBg=new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xff53677d,0xff364658});
        hdrBg.setCornerRadii(new float[]{12*d,12*d,12*d,12*d,0,0,0,0});
        title.setBackground(hdrBg);card.addView(title);

        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(p,p,p,p);card.addView(root);
        TextView info=new TextView(this);
        info.setTextColor(0xffb5c8dc);info.setTextSize(13f);
        info.setText("Снимки, видео, журнал и отчёты направляются только в приватный Slim-Sam/-Last-Asylum. Проверка здесь выполняется с телефона, а не через ассистента.\n\nЕсли видишь HTTP 404, можно указать другой токен GitHub с доступом к этому репозиторию и правом Contents: Read and write. Не отправляй токен в чат. Проверка не отправляет снимки.\n\nТокен хранится в закрытых настройках приложения на телефоне без шифрования; встроенный в APK токен можно извлечь из APK. Не передавай APK посторонним.");
        root.addView(info);
        status=new TextView(this);status.setTextColor(0xffffcf5c);status.setTextSize(13.5f);status.setPadding(0,Math.round(10*d),0,Math.round(8*d));root.addView(status);refresh();
        input=new EditText(this);input.setSingleLine(true);input.setHint("Новый токен (необязательно)");
        input.setTextColor(0xffedf4fb);input.setHintTextColor(0xff7c95ae);input.setTextSize(14f);
        android.graphics.drawable.GradientDrawable inBg=new android.graphics.drawable.GradientDrawable();
        inBg.setColor(0xff15202c);inBg.setCornerRadius(9*d);inBg.setStroke(Math.max(1,Math.round(1.5f*d)),0xff455b72);
        input.setBackground(inBg);input.setPadding(Math.round(11*d),Math.round(10*d),Math.round(11*d),Math.round(10*d));
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);input.setSaveEnabled(false);
        if(android.os.Build.VERSION.SDK_INT>=26)input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        root.addView(input);

        LinearLayout.LayoutParams bp;
        check=gameBtn("Проверить текущий доступ",0xff6eb6fa,0xff3474c4,0xff1b3f6e,d);
        bp=new LinearLayout.LayoutParams(-1,Math.round(44*d));bp.topMargin=Math.round(12*d);root.addView(check,bp);check.setOnClickListener(v->verify(false));

        save=gameBtn("Проверить и сохранить новый токен",0xfffad05c,0xffd68315,0xff693c06,d);
        bp=new LinearLayout.LayoutParams(-1,Math.round(44*d));bp.topMargin=m8;root.addView(save,bp);save.setOnClickListener(v->verify(true));

        reset=gameBtn("Вернуть встроенный токен",0xff566c82,0xff344456,0xff1f2b37,d);
        bp=new LinearLayout.LayoutParams(-1,Math.round(42*d));bp.topMargin=m8;root.addView(reset,bp);reset.setOnClickListener(v->{if(ProfileUploader.isRunning()){status.setText("Дождись окончания отправки.");return;}status.setText(ProfileUploader.clearToken(this)?"Выбран встроенный токен; его доступ ещё не проверен.":"Не удалось сохранить настройки.");});

        Button close=gameBtn("← Назад в Помощник",0xff46596d,0xff2d3c4c,0xff1c2632,d);
        bp=new LinearLayout.LayoutParams(-1,Math.round(42*d));bp.topMargin=m8;root.addView(close,bp);close.setOnClickListener(v->finish());
        setContentView(scroll);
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
