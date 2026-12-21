package ru.doublejoy.asylumhelper;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** Компактная карточка и свёрнутый значок по образцу плавающего окна решалки. */
public class OverlayService extends Service {
    public static volatile boolean running;
    private static volatile OverlayService instance;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    // Only the operation that acquired touch passthrough can release it.
    private Object touchOwner;
    // A restore queued before a later hide must not show that later capture.
    private final java.util.concurrent.atomic.AtomicLong visibilityEpoch = new java.util.concurrent.atomic.AtomicLong();
    private static final Object visibilityLock = new Object();
    private static final java.util.Map<Object,Object> processVisibilityOwners = new java.util.IdentityHashMap<>();
    private final java.util.Set<Object> visibilityOwners = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Object,Boolean>());
    static final String SCAN_VISIBILITY_EXTRA = "overlay_visibility_id";
    // External screens can outlive this particular Service instance.
    private static final Object externalVisibilityLock = new Object();
    private static final java.util.Map<String,Object> scanVisibilityOwners = new java.util.HashMap<>();
    private static final java.util.Map<String,Object> installVisibilityOwners = new java.util.HashMap<>();
    private LinearLayout root;
    private boolean preserveCaptureOnDestroy;
    private boolean collapsed;
    /** Открытый список: 0 нет, 1 разделы, 2 герои, 3 категории героя, 4 подраздел (ветка лаборатории / вкладка Ворона / реликвия). */
    private int menu;
    private String selected="heroes";
    private final String[] keys={"heroes","lessons","buildings","troops","research","resources","gear","relics","crow_drone","era_lord","events","vip_alliance","shop"};
    private final String[] labels={"Герои","Обучение (уроки)","Здания","Войска","Лаборатория","Сумка и ресурсы","Снаряжение","Реликвии","Ворон","Эра и лорд","События","VIP и альянс","Магазин и наборы"};
    /** Герои с наблюдениями в ProfileDb, без зашитого списка открытых. */
    private final List<String> heroNames=new ArrayList<>();
    private final HashSet<String> awaken=new HashSet<>(),weapon=new HashSet<>();
    private String hero,heroCat="stats";
    private static final String[] HERO_CAT_KEYS={"stats","gear","skills","awaken","weapon"};
    private static final String[] HERO_CAT_LABELS={"Характеристики","Снаряжение","Навыки","Пробуждение","Доп. оружие"};
    /** Подразделы — полный справочник веток и вкладки Ворона, без предположений о прогрессе аккаунта. */
    private final List<String> labKeys=new ArrayList<>(),labNames=new ArrayList<>(),labHints=new ArrayList<>();
    private static final String[] CROW_KEYS={"stats","gear","growth","epigraph"};
    private static final String[] CROW_LABELS={"Характеристики","Снаряжение ворона","Развитие Ворона","Чертеж эпиграфа"};
    /** relics → только «Обзор» Зала реликвий (relics_overview): уровни и фрагменты ассистент восстанавливает сам. */
    private static final String RELIC_HINT=" › Обзор (общая мощь и «Детали бонусов реликвий»)";
    private String labSub="overview",crowSub="stats";
    private interface Pick{void at(int index);}
    /** Автопроход: обучение маршруту и его повтор — AutoRoute; menu==5 — меню «Авто». */
    private AutoRoute.Teacher teacher;
    private AutoRoute.Player player;
    private AutoRoute.HeroSweep heroSweep;
    private HeroInspectorRunner cnnInspector;
    private ScriptRunner scriptRunner;
    private int armDelete=-1;
    private boolean reportCaptureBusy;
    private Object reportHideOwner;
    private Runnable reportHideTimeout;
    /** Дежурство: задания ассистента из GitHub → запуск записанных маршрутов → отчёты (Duty). */
    private Duty duty;
    /** Уроки: название вводит игрок; ключ файлов lesson_<латиница>_<хеш>. typing — открыта клавиатура, окно временно фокусируемое. */
    private String lesson,lessonKey;
    private boolean typing,customLesson;
    /** Наборы скриптов (17.12): источник «Обхода города» — "auto" (как раньше) или id набора. Редактор набора. */
    private String citySweepSource="auto";
    private boolean setEditor;
    private String setTitle="";
    private final List<String> setOrder=new ArrayList<>();
    /** Каталог уроков ассистента (03.12.2026): каждый урок — путь к экрану с данными; из урока делается маршрут, по которому Помощник сам снимает и шлёт эти данные.
     *  Ключ постоянный (lesson_<код>), чтобы повторные записи одного урока складывались вместе. Последний пункт — «Своё…» с полем ввода. */
    static final String[] LESSON_KEYS={"lesson_heroes","lesson_squads","lesson_troops","lesson_buildings","lesson_research","lesson_crow","lesson_relics","lesson_bag","lesson_power",
        "lesson_lord","lesson_era","lesson_events","lesson_duel","lesson_alliance","lesson_survivors","lesson_tavern","lesson_expedition","lesson_workshops","lesson_vip","lesson_mail","lesson_daily"};
    static final String[] LESSON_TITLES={"Обход героев","Отряды и оборона","Войска и лазарет","Уровни зданий","Лаборатория","Ворон","Реликвии","Сумка","Мощь и усиление",
        "Лорд и специализация","Эпоха: день и печь","События и таймеры","Дуэль альянсов","Альянс","Выжившие и Клиника","Таверна и найм","Экспедиция и обмен","Мастерские","VIP и бесплатное","Отчёты боёв","Ежедневные дела"};
    static final String[] LESSON_HINTS={
        "список героев до конца → герой → Характеристики (+окна источников), Снаряжение, Навыки, Пробуждение, Доп. оружие → следующий герой (показывай вручную: автоматический обход временно выключен)",
        "все 3 отряда: состав, мощь, войска, чертёж эпиграфов; оборона города",
        "казарма (T9/T10 в городе и вне), обучение и таймер, лазарет и раненые",
        "Выжившие → «Отправить» до конца (уровни всех зданий), стены, печь",
        "«Обзор» веток, ветки в работе, текущее исследование и таймер",
        "4 вкладки Ворона: характеристики, снаряжение, развитие, эпиграфы и чертежи",
        "«Обзор» реликвий, карточки с фрагментами",
        "все вкладки сумки: ресурсы, ускорения, герой, снаряжение, прочее",
        "«Подробности мощи» и окно «Усиление» все вкладки",
        "специализация, дерево навыков, активные навыки и их таймеры",
        "«Прогресс эпохи»: день Эры, задания, печь и температура",
        "список активных событий: день, очки, таймеры, награды",
        "Дуэль альянсов: день недели, задания дня, очки",
        "технологии альянса, должность, помощь и подарки",
        "обзор выживших, Клиника: звёзды и бонусы",
        "этап таверны, фрагменты, бесплатный найм и таймер",
        "Экспедиция, значки, магазины обмена",
        "мастерские эпиграфов и снаряжения: сумка, запасные вещи, материалы",
        "уровень VIP, ежедневные бесплатные награды",
        "почта → отчёты боёв целиком (урон, потери)",
        "что делаешь каждый день: сбор, помощь альянсу, бесплатные награды, задания"};
    private int dp(float x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
    private static int shade(int argb,float mul){
        int a=(argb>>>24)&255,r=Math.min(255,Math.max(0,Math.round(((argb>>>16)&255)*mul))),
            g=Math.min(255,Math.max(0,Math.round(((argb>>>8)&255)*mul))),
            b=Math.min(255,Math.max(0,Math.round((argb&255)*mul)));
        return (a<<24)|(r<<16)|(g<<8)|b;
    }
    private GradientDrawable bg(int color,int stroke,int radius){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{shade(color,1.16f),shade(color,0.86f)});
        g.setCornerRadius(dp(radius));g.setStroke(dp(1.5f),stroke);return g;
    }
    private TextView text(String value,int size,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setShadowLayer(2f,0f,1.2f,0xd00d151e);return t;}
    private Button button(String value,int fill,int border){
        Button b=new Button(this);b.setText(value);b.setTextSize(11);b.setAllCaps(false);b.setTextColor(0xfff8fbff);
        b.setTypeface(Typeface.DEFAULT_BOLD);b.setShadowLayer(2.5f,0f,1.5f,0xe00e1722);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(0);b.setMinimumHeight(0);b.setPadding(dp(5),0,dp(5),0);
        b.setBackground(bg(fill,border,8));return b;
    }
    private void add(LinearLayout row,View v,int width,int height){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(width,dp(height));p.leftMargin=dp(3);row.addView(v,p);}
    @Override public void onCreate(){
        super.onCreate();instance=this;running=true;wm=(WindowManager)getSystemService(WINDOW_SERVICE);
        try{NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(new NotificationChannel("helper_overlay","Плавающее окно",NotificationManager.IMPORTANCE_LOW));
            Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,"helper_overlay"):new Notification.Builder(this);
            Notification n=b.setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Помощник Last Asylum").setContentText("Плавающее окно включено").build();
            if(Build.VERSION.SDK_INT>=34)startForeground(51,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(51,n);
        }catch(Exception e){running=false;instance=null;stopSelf();return;}
        int type=Build.VERSION.SDK_INT>=26?WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY:WindowManager.LayoutParams.TYPE_PHONE;
        lp=new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.WRAP_CONTENT,type,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,PixelFormat.TRANSLUCENT);
        lp.gravity=Gravity.TOP|Gravity.START;lp.x=dp(12);lp.y=dp(85);
        if(Build.VERSION.SDK_INT>=28)lp.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        loadHeroes();
        JSONArray ls=ProfileUploader.lessons(this);JSONObject last=ls.optJSONObject(0);if(last!=null){lesson=last.optString("title",null);lessonKey=last.optString("key",null);}
        citySweepSource=getSharedPreferences("script_settings",0).getString("city_sweep_source","auto");
        duty=new Duty(this,new Duty.Host(){
            public boolean runRoute(JSONObject route,Duty.Done done){org.json.JSONArray one=new org.json.JSONArray();one.put(route);return play(one,done,false);}
            public void changed(){render();}
        });
        if (deferOverlayDuringCapture()) return;
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        try{wm.addView(root,lp);render();}catch(Exception e){running=false;instance=null;stopSelf();}
    }
    /** Never introduce a new visible window into a frame already being acquired. */
    private boolean deferOverlayDuringCapture(){
        if(!CaptureVisibilityGuard.busy())return false;
        preserveCaptureOnDestroy=true;
        Toast.makeText(this,"Захват или системное окно ещё открыто. Дождись завершения и снова открой окно. Если ожидание затянулось, принудительно останови Помощник в настройках Android и запусти снова.",Toast.LENGTH_LONG).show();
        stopSelf();return true;
    }
    /** Обновление таймера записи раз в секунду, пока идёт видео. */
    private final Runnable tick=new Runnable(){public void run(){if(root==null)return;if(CaptureService.isVideoMode()){render();root.postDelayed(this,1000);}}};
    /** 16.12: плашки «■ Стоп» перерисовываются каждую секунду (таймер записи, статус обхода). Перерисовка
     *  посреди касания удаляла нажатую View: она получала ACTION_CANCEL, ACTION_UP терялся, «Стоп» не срабатывал.
     *  Пока палец на плашке — окно не перестраиваем, отложенная перерисовка — после отпускания. */
    private boolean touchHeld,renderPending;private long touchDownMs;
    private void render(){
        if(root==null||typing)return; // пока вводится название урока, окно не перестраиваем
        if(touchHeld&&android.os.SystemClock.uptimeMillis()-touchDownMs<8000){renderPending=true;return;} // 8 с — страховка от потерянного UP
        touchHeld=false;renderPending=false;
        root.removeAllViews();
        if(duty!=null&&duty.isOn())lp.flags|=WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;else lp.flags&=~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON; // дежурство: экран не гаснет
        if(teacher!=null){root.setVisibility(View.GONE);return;} // во время обучения на экране только слой обучения
        if(player!=null&&player.running()){
            root.setPadding(0,0,0,0);root.setBackground(null);
            TextView pill=text("■ Стоп авто · "+player.status(),12,0xffffffff);pill.setTypeface(null,Typeface.BOLD);pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(10),0,dp(10),0);pill.setBackground(bg(0xf2b45309,0xfffcd34d,18));
            root.addView(pill,new LinearLayout.LayoutParams(-2,dp(36)));
            attachDrag(pill,false,()->{if(player!=null)player.stop("Автопроход остановлен тобой");});
            try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
            return;
        }
        if(heroSweep!=null&&heroSweep.running()){
            root.setPadding(0,0,0,0);root.setBackground(null);
            TextView pill=text("■ Стоп обхода героев · "+heroSweep.status(),12,0xffffffff);pill.setTypeface(null,Typeface.BOLD);pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(10),0,dp(10),0);pill.setBackground(bg(0xf27c3aed,0xffc4b5fd,18));
            root.addView(pill,new LinearLayout.LayoutParams(-2,dp(36)));
            attachDrag(pill,false,()->{if(heroSweep!=null)heroSweep.stop("Остановлен тобой");});
            try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
            return;
        }
        if(scriptRunner!=null&&scriptRunner.running()){
            root.setPadding(0,0,0,0);root.setBackground(null);
            String st=scriptRunner.status();if(st!=null&&st.length()>44)st=st.substring(0,44)+"…";
            LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(10),dp(4),dp(6),dp(4));bar.setBackground(bg(0xf4364a3a,0xff86c49b,12));
            TextView lbl=text(st==null?"скрипт…":st,11,0xfff1fcf4);lbl.setTypeface(null,Typeface.BOLD);
            bar.addView(lbl,new LinearLayout.LayoutParams(-2,dp(28)));
            Button stopBtn=button("■ Стоп",0xffb83228,0xfffca5a5);
            add(bar,stopBtn,dp(64),28);
            stopBtn.setOnClickListener(v->{if(scriptRunner!=null)scriptRunner.stopByUser();});
            holdRenderWhilePressed(stopBtn);
            attachDrag(lbl,false,()->{if(scriptRunner!=null)scriptRunner.stopByUser();});
            root.addView(bar,new LinearLayout.LayoutParams(-2,-2));
            try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
            return;
        }
        if(cnnInspector!=null&&cnnInspector.running()){
            root.setPadding(0,0,0,0);root.setBackground(null);
            String st=cnnInspector.status();if(st!=null&&st.length()>44)st=st.substring(0,44)+"…";
            LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(dp(10),dp(4),dp(6),dp(4));bar.setBackground(bg(0xf434465a,0xff8ba6c4,12));
            TextView lbl=text("Обход · "+(st==null?"чтение…":st),11,0xfff1f6fc);lbl.setTypeface(null,Typeface.BOLD);
            bar.addView(lbl,new LinearLayout.LayoutParams(-2,dp(28)));
            Button stopBtn=button("■ Стоп",0xffb83228,0xfffca5a5);
            add(bar,stopBtn,dp(64),28);
            stopBtn.setOnClickListener(v->{if(cnnInspector!=null)startOrStopCnnSweep();});
            holdRenderWhilePressed(stopBtn);
            attachDrag(lbl,false,()->{if(cnnInspector!=null)startOrStopCnnSweep();});
            root.addView(bar,new LinearLayout.LayoutParams(-2,-2));
            try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
            return;
        }
        if(CaptureService.isVideoMode()){
            // Во время записи (и паузы автопродолжения между частями) — только маленькая красная плашка.
            root.setPadding(0,0,0,0);root.setBackground(null);
            long sec=Math.max(0,CaptureService.recordingElapsedSeconds());
            int part=CaptureService.videoPartNumber();
            TextView pill=text(String.format(Locale.ROOT,"■ Стоп  %d:%02d · %s · часть %d · к отправке %d",sec/60,sec%60,CaptureService.videoStatus(),part,ProfileUploader.pendingCount(this,null)),12,0xffffffff);pill.setTypeface(null,Typeface.BOLD);pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(10),0,dp(10),0);pill.setBackground(bg(0xf2b91c1c,0xfffca5a5,18));
            root.addView(pill,new LinearLayout.LayoutParams(-2,dp(36)));
            attachDrag(pill,false,()->{if(!CaptureService.stopVideo())Toast.makeText(this,"Захват экрана уже остановлен",Toast.LENGTH_LONG).show();});
            root.removeCallbacks(tick);root.postDelayed(tick,1000);
            try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
            return;
        }
        if(collapsed){
            root.setPadding(0,0,0,0);root.setBackground(null);
            TextView badge=text("LA",15,0xfffac846);badge.setTypeface(null,Typeface.BOLD);badge.setGravity(Gravity.CENTER);
            badge.setBackground(bg(0xf436485c,0xffefae32,24));
            root.addView(badge,new LinearLayout.LayoutParams(dp(46),dp(46)));attachDrag(badge,true);
        }else{
            int panelWidth=Math.min(dp(384),getResources().getDisplayMetrics().widthPixels-dp(12));
            int qCnt=countScans();
            root.setPadding(dp(6),dp(6),dp(6),dp(6));root.setBackground(bg(0xf5394c61,0xff8ba6c4,14));
            LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);root.addView(card,new LinearLayout.LayoutParams(panelWidth, -2));
            LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
            header.setBackground(bg(0xf223303f,0xff4a6078,9));header.setPadding(dp(5),dp(3),dp(4),dp(3));
            TextView laTag=text("LA",11,0xfffff8e6);laTag.setTypeface(null,Typeface.BOLD);laTag.setGravity(Gravity.CENTER);
            laTag.setBackground(bg(0xffd68e1c,0xffffdf85,6));
            header.addView(laTag,new LinearLayout.LayoutParams(dp(26),dp(22)));
            TextView title=text("  Помощник · Карта профиля",11,0xffedf4fb);title.setTypeface(null,Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,dp(28),1));attachDrag(title,false);
            Button auto=button(menu==5?"Ещё ▲":"Ещё ▼",0xff4a5f76,0xff8da8c4);add(header,auto,dp(54),26);auto.setOnClickListener(v->{menu=menu==5?0:5;armDelete=-1;render();});
            Button main=button("↗",0xff4182d1,0xff93c5fd),min=button("−",0xff4a5f76,0xff9cb4cc),close=button("×",0xffa62c38,0xfffca5a5);
            add(header,main,dp(30),26);add(header,min,dp(30),26);add(header,close,dp(30),26);card.addView(header);
            main.setOnClickListener(v->openMain());min.setOnClickListener(v->{collapsed=true;menu=0;render();});close.setOnClickListener(v->stopSelf());
            // Главный однострочный ряд кнопок в стиле Last Asylum: Скрипт ▼ · Снимок · Видео · Отпр.
            // 15.12 (игрок): одна кнопка «Скрипт» со списком наших скриптов вместо отдельных кнопок запуска.
            LinearLayout actions=new LinearLayout(this);LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(-1,dp(36));ap.topMargin=dp(5);card.addView(actions,ap);
            Button sweepQuick=button(menu==7?"Скрипт ▲":"Скрипт ▼",0xff3f83d4,0xff245596);
            Button capture=button("Снимок",0xff546b84,0xff34465a),video=button("● Видео",0xff546b84,0xff34465a),send=button(qCnt>0?("Отпр. ("+qCnt+")"):"Отпр.",0xff469c33,0xff28661b);
            actions.addView(sweepQuick,new LinearLayout.LayoutParams(0,-1,1.30f));addWeighted(actions,capture,.92f);addWeighted(actions,video,.96f);addWeighted(actions,send,1.02f);
            sweepQuick.setOnClickListener(v->{menu=menu==7?0:7;armDelete=-1;render();});
            capture.setOnClickListener(v->{if(needLesson())return;if(!CaptureService.takeScreenshot(captureKey()))Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();});
            video.setOnClickListener(v->{if(needLesson())return;menu=0;if(!CaptureService.startVideo(captureKey()))Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();});
            send.setOnClickListener(v->launch("upload"));
            // Компактная строка выбора раздела ручного снимка в светло-стальном стиле игры
            LinearLayout catRow=new LinearLayout(this);catRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams crp=new LinearLayout.LayoutParams(-1,dp(28));crp.topMargin=dp(4);card.addView(catRow,crp);
            TextView catLbl=text("Раздел снимка: ",10,0xffc9d8e8);catRow.addView(catLbl,new LinearLayout.LayoutParams(-2,-2));
            Button cats=button(label(selected)+(menu==1?" ▲":" ▼"),0xffdce5ef,0xff96aec7);cats.setTextColor(0xff223244);cats.setShadowLayer(0f,0f,0f,0);
            catRow.addView(cats,new LinearLayout.LayoutParams(0,dp(26),1f));
            Button gallery=button("Файл",0xff4a5f76,0xff849eb8);add(catRow,gallery,dp(48),26);
            cats.setOnClickListener(v->{menu=menu==1?0:1;render();});gallery.setOnClickListener(v->launch("gallery"));
            if("heroes".equals(selected)&&hero==null)loadHeroes();
            boolean heroPath="heroes".equals(selected)&&hero!=null,subPath=hasSub();
            if(heroPath){
                LinearLayout pick=new LinearLayout(this);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(34));pp.topMargin=dp(4);card.addView(pick,pp);
                Button heroBtn=button("Герой: "+hero+(menu==2?" ▲":" ▼"),0xff314356,0xff647d97),catBtn=button(catLabel(heroCat)+(menu==3?" ▲":" ▼"),0xff314356,0xff647d97);
                pick.addView(heroBtn,new LinearLayout.LayoutParams(0,-1,1f));addWeighted(pick,catBtn,1f);
                heroBtn.setOnClickListener(v->{menu=menu==2?0:2;render();});catBtn.setOnClickListener(v->{menu=menu==3?0:3;render();});
            }
            if(subPath){
                LinearLayout pick=new LinearLayout(this);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(34));pp.topMargin=dp(4);card.addView(pick,pp);
                Button subBtn=button(("research".equals(selected)?"Ветка: ":"Вкладка: ")+subLabel()+(menu==4?" ▲":" ▼"),0xff314356,0xff647d97);
                pick.addView(subBtn,new LinearLayout.LayoutParams(0,-1,1f));subBtn.setOnClickListener(v->{menu=menu==4?0:4;render();});
            }
            boolean lessonPath="lessons".equals(selected);
            if(lessonPath&&!customLesson){
                LinearLayout pick=new LinearLayout(this);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(34));pp.topMargin=dp(4);card.addView(pick,pp);
                Button lb=button("Урок: "+(lesson==null?"выбери из списка":lesson)+(menu==6?" ▲":" ▼"),0xff314356,0xff647d97);
                pick.addView(lb,new LinearLayout.LayoutParams(0,-1,1f));lb.setOnClickListener(v->{menu=menu==6?0:6;render();});
            }
            if(lessonPath&&customLesson){
                LinearLayout pick=new LinearLayout(this);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(36));pp.topMargin=dp(4);card.addView(pick,pp);
                final EditText edit=new EditText(this);edit.setText(lesson==null?"":lesson);edit.setHint("Название урока");edit.setTextSize(12);edit.setTextColor(0xfff8fafc);edit.setHintTextColor(0xff94a3b8);
                edit.setSingleLine(true);edit.setImeOptions(EditorInfo.IME_ACTION_DONE);edit.setBackground(bg(0xff0f172a,0xff64748b,7));edit.setPadding(dp(8),0,dp(8),0);
                Button ok=button("OK",0xff059669,0xff6ee7b7);pick.addView(edit,new LinearLayout.LayoutParams(0,-1,1f));add(pick,ok,dp(46),36);
                Button back=button("Список",0xff171f30,0xff64748b);add(pick,back,dp(64),36);back.setOnClickListener(v->{customLesson=false;menu=6;render();});
                edit.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_UP&&!typing)startTyping(edit);return false;});
                edit.setOnEditorActionListener((v,id,ev)->{finishTyping(edit.getText().toString(),true);return true;});
                edit.setOnKeyListener((v,code,ev)->{if(code==KeyEvent.KEYCODE_BACK){if(ev.getAction()==KeyEvent.ACTION_UP)finishTyping(null,false);return true;}return false;});
                ok.setOnClickListener(v->finishTyping(edit.getText().toString(),true));
            }
            String path=lessonPath?"Обучение › "+(customLesson?"введи своё название и нажми OK":lesson==null?"выбери урок":"«"+lesson+"»"+lessonHint()+" — жми «● Видео» и показывай"):heroPath?"Герои › "+hero+" › "+catLabel(heroCat):subPath?label(selected)+" › "+subLabel()+subHint():"relics".equals(selected)?label(selected)+RELIC_HINT:label(selected);
            TextView status=text("Путь: "+path+" · к отправке: "+countScans(),10,0xffcbd5e1);status.setPadding(dp(3),dp(4),0,0);card.addView(status);
            if(menu==1){String[] names=new String[keys.length];for(int i=0;i<keys.length;i++)names[i]=labels[i];
                options(card,names,label(selected),i->{selected=keys[i];menu=0;render();});}
            else if(menu==2&&heroPath){loadHeroes();final String[] names=heroNames.toArray(new String[0]);
                options(card,names,hero,i->{hero=names[i];if(!heroCats().contains(heroCat))heroCat="stats";menu=0;render();});}
            else if(menu==3&&heroPath){final List<String> hcats=heroCats();String[] names=new String[hcats.size()];for(int i=0;i<names.length;i++)names[i]=catLabel(hcats.get(i));
                options(card,names,catLabel(heroCat),i->{heroCat=hcats.get(i);menu=0;render();});}
            else if(menu==5)autoMenu(card,path);
            else if(menu==7)scriptList(card);
            else if(menu==8)setsMenu(card);
            else if(menu==6&&lessonPath){final List<String> titles=new ArrayList<>(),lkeys=new ArrayList<>();
                for(int i=0;i<LESSON_KEYS.length;i++){titles.add(LESSON_TITLES[i]);lkeys.add(LESSON_KEYS[i]);}
                JSONArray ls=ProfileUploader.lessons(this); // свои уроки игрока, записанные раньше
                for(int i=0;i<ls.length();i++){JSONObject o=ls.optJSONObject(i);if(o==null)continue;String k=o.optString("key",""),t=o.optString("title","");if(k.isEmpty()||t.isEmpty()||lkeys.contains(k))continue;titles.add(t);lkeys.add(k);}
                titles.add("✎ Своё…");lkeys.add("");
                options(card,titles.toArray(new String[0]),lesson==null?"":lesson,i->{
                    if(lkeys.get(i).isEmpty()){customLesson=true;menu=0;render();return;}
                    lesson=titles.get(i);lessonKey=lkeys.get(i);customLesson=false;ProfileUploader.saveLesson(this,lessonKey,lesson);menu=0;render();});}
            else if(menu==4&&subPath){final boolean lab="research".equals(selected);
                final String[] names=lab?labNames.toArray(new String[0]):CROW_LABELS;
                options(card,names,subLabel(),i->{if(lab)labSub=labKeys.get(i);else crowSub=CROW_KEYS[i];menu=0;render();});}
        }
        try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
    }
    /** Manual experimental icon search: no game clicks, OCR or screen claim. */
    private void captureReport() {
        if (reportCaptureBusy) { Toast.makeText(this,"Снимок отчёта уже выполняется",Toast.LENGTH_SHORT).show(); return; }
        if (!CaptureService.isReady() || CaptureService.isVideoMode()) {
            Toast.makeText(this,"Нужен захват экрана; сначала останови видео",Toast.LENGTH_LONG).show(); return;
        }
        reportCaptureBusy = true;
        final Object owner = new Object();
        reportHideOwner = owner;
        if (!hideForCapture(owner)) { failReportCapture(owner); return; }
        reportHideTimeout = () -> failReportCapture(owner);
        if (!root.postDelayed(reportHideTimeout, 15000)) { failReportCapture(owner); return; }
        if (!root.postDelayed(() -> captureReportFrame(owner,0), 600)) failReportCapture(owner);
    }
    private void releaseReportHide(Object owner) {
        if (reportHideOwner != owner) return;
        reportHideOwner = null;
        if (root != null && reportHideTimeout != null) root.removeCallbacks(reportHideTimeout);
        reportHideTimeout = null;
        restore(owner);
    }
    private void failReportCapture(Object owner) {
        if (reportHideOwner != owner) return;
        releaseReportHide(owner);
        reportCaptureBusy=false;
        if (instance == this) Toast.makeText(this,"Захват недоступен: отчёт не создан",Toast.LENGTH_LONG).show();
    }
    private void captureReportFrame(Object owner, int attempt) {
        if (reportHideOwner != owner) return;
        if (instance != this || root == null) { releaseReportHide(owner); reportCaptureBusy=false; return; }
        boolean asked = CaptureService.grabReportFrame(bitmap -> {
            if (instance != this || reportHideOwner != owner) { if(bitmap!=null)bitmap.recycle(); releaseReportHide(owner); return; }
            if (bitmap == null && attempt < 3 && CaptureService.isReady() && !CaptureService.isVideoMode()) {
                if (!root.postDelayed(() -> captureReportFrame(owner,attempt+1), 200)) failReportCapture(owner);
                return;
            }
            releaseReportHide(owner);
            if (bitmap == null) { reportCaptureBusy=false; Toast.makeText(this,"Кадр не получен: отчёт не создан",Toast.LENGTH_LONG).show(); return; }
            new Thread(() -> {
                String message;
                DecisionReportStore reportStore=null;String reportSession=null;
                try {
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,bytes)) throw new java.io.IOException("Не удалось сжать кадр");
                    byte[] jpeg=bytes.toByteArray();
                    // Analyse the saved JPEG itself so report coordinates refer to that image.
                    String seen=inspectChartCandidates(jpeg);
                    DecisionReportStore store=new DecisionReportStore(getFilesDir());
                    reportStore=store;
                    String session=store.createActiveSession();reportSession=session;
                    int n=store.begin(session,jpeg,bitmap.getWidth(),bitmap.getHeight(),seen,
                        "Экспериментальная модель может ошибаться; экран и маршрут не подтверждены. Нажатие запрещено.","none","Нет разрешённой цели для нажатия");
                    store.finish(session,n,"none",null,"not_applicable","Действий в игре не было. Продолжение остановлено: автоматический маршрут не готов.");
                    message="Шаг отчёта сохранён. Открой «Скан» → «Отчёты» в Помощнике.";
                } catch (Exception | OutOfMemoryError e) {
                    message="Не удалось сохранить отчёт; автоматических действий не было.";
                } finally {
                    if(reportStore!=null)try {reportStore.closeSession(reportSession);}catch(java.io.IOException ignored){}
                    bitmap.recycle();
                }
                final String result=message;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { reportCaptureBusy=false; Toast.makeText(OverlayService.this,result,Toast.LENGTH_LONG).show(); });
            },"helper-report-save").start();
        });
        if (!asked) failReportCapture(owner);
    }

    private String inspectChartCandidates(byte[] jpeg) {
        android.graphics.Bitmap decoded=null;
        try {
            decoded=android.graphics.BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
            if(decoded==null) throw new java.io.IOException("Кадр не декодирован");
            int w=decoded.getWidth(),h=decoded.getHeight();
            if(w<64||h<64||w>4096||h>4096||(long)w*h>4_000_000) throw new java.io.IOException("Геометрия не поддерживается");
            int[] pixels=new int[w*h];decoded.getPixels(pixels,0,w,0,0,w,h);
            ExperimentalIconDetector model=ExperimentalIconDetector.load(getAssets().open(ExperimentalIconDetector.ASSET));
            ExperimentalIconDetector.Result result=model.scan(w,h,pixels);
            return ExperimentalIconDetector.describe(result,w,h);
        } catch(Exception | OutOfMemoryError e) {
            return "Экран не подтверждён. Экспериментальная модель не выполнилась: кандидаты неизвестны. Возможны перекрытия.";
        } finally { if(decoded!=null)decoded.recycle(); }
    }

    /** Teacher completion may not reveal another operation's hidden capture. */
    private void finishTeaching(AutoRoute.Teacher owner) {
        if (instance != this || teacher != owner) return;
        teacher = null;
        synchronized (visibilityLock) {
            if (root != null && visibilityOwners.isEmpty()) root.setVisibility(View.VISIBLE);
        }
        render();
    }
    private void startTeaching(String name) {
        if (instance != this || teacher != null) return;
        final AutoRoute.Teacher[] owner = new AutoRoute.Teacher[1];
        owner[0] = new AutoRoute.Teacher(this,name,captureKey(),()->finishTeaching(owner[0]));
        teacher = owner[0];
        render();
        if (!owner[0].start()) finishTeaching(owner[0]);
    }

    /** Меню «Авто»: служба, «Научить» для текущего пути, список маршрутов с ▶ / удалением, «▶ Все», автоотправка. */
    private void autoMenu(LinearLayout card,String path){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,-2);bp.topMargin=dp(4);card.addView(box,bp);
        boolean svc=AutoTapService.enabled(),cap=CaptureService.isReady();
        TextView st=text((svc?"✓ Служба автопрохода включена":"✗ Служба автопрохода выключена")+" · "+(cap?"✓ захват экрана":"✗ захват: нажми «В игру»"),10,svc&&cap?0xff86efac:0xfffca5a5);st.setPadding(dp(3),0,0,dp(3));box.addView(st);
        LinearLayout row=new LinearLayout(this);box.addView(row,new LinearLayout.LayoutParams(-1,dp(34)));
        if(!svc){Button on=button("Включить службу",0xff334155,0xff94a3b8);addWeighted(row,on,1f);on.setOnClickListener(v->{try{Intent i=new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);
            Toast.makeText(this,"Спецвозможности → «Помощник: автопроход» → включить. Если пункт серый: Настройки → Приложения → Помощник → ⋮ → «Разрешить ограниченные настройки».",Toast.LENGTH_LONG).show();}catch(Exception e){Toast.makeText(this,"Открой Настройки → Спецвозможности вручную",Toast.LENGTH_LONG).show();}});}
        Button teach=button("＋ Научить: "+path,0xff065f46,0xff6ee7b7);addWeighted(row,teach,svc?1f:1.4f);
        teach.setOnClickListener(v->{
            if(!AutoTapService.enabled()){Toast.makeText(this,"Сначала включи службу автопрохода",Toast.LENGTH_LONG).show();return;}
            if(!CaptureService.isReady()){Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();return;}
            if(CaptureService.isRecording()){Toast.makeText(this,"Сначала останови видео",Toast.LENGTH_LONG).show();return;}
            if(scriptRunner!=null||cnnInspector!=null||player!=null){Toast.makeText(this,"Другой режим автопрохода уже запущен",Toast.LENGTH_LONG).show();return;}
            menu=0;String name=path.length()>60?path.substring(0,60):path;
            startTeaching(name);
        });
        // Скрипты запускаются только из «Скрипт ▼» на главном ряду (15.12); здесь — кадр в отчёт и сети.
        LinearLayout brow=new LinearLayout(this);LinearLayout.LayoutParams bp2=new LinearLayout.LayoutParams(-1,dp(34));bp2.topMargin=dp(4);box.addView(brow,bp2);
        Button repBtn=button("Кадр в отчёт",0xff4a5f76,0xff8ba6c4);
        brow.addView(repBtn,new LinearLayout.LayoutParams(-1,-1));
        repBtn.setOnClickListener(v->captureReport());
        modelsMenu(box);
        if(duty!=null){
            LinearLayout drow=new LinearLayout(this);LinearLayout.LayoutParams dp1=new LinearLayout.LayoutParams(-1,dp(34));dp1.topMargin=dp(4);box.addView(drow,dp1);
            boolean don=duty.isOn();Button dbtn=button(don?"Дежурство: ВКЛ":"Дежурство: выкл",don?0xff7c3aed:0xff334155,don?0xffc4b5fd:0xff94a3b8),rbtn=button("Отчёт сейчас",0xff1e3a8a,0xff60a5fa);
            drow.addView(dbtn,new LinearLayout.LayoutParams(0,-1,1.2f));addWeighted(drow,rbtn,1f);
            dbtn.setOnClickListener(v->{duty.setOn(!duty.isOn());render();});rbtn.setOnClickListener(v->{duty.sendReport("по кнопке игрока");Toast.makeText(this,"Отчёт отправляется ассистенту",Toast.LENGTH_SHORT).show();});
            TextView ds=text(duty.status(),10,0xffddd6fe);ds.setPadding(dp(3),dp(3),0,0);box.addView(ds);
        }
        LinearLayout urow=new LinearLayout(this);LinearLayout.LayoutParams up1=new LinearLayout.LayoutParams(-1,dp(34));up1.topMargin=dp(4);box.addView(urow,up1);
        Button ubtn=button(AppUpdater.isRunning()?"⏳ Проверка / загрузка APK…":"🔄 Проверить и обновить APK Помощника",0xff065f46,0xff34d399);
        urow.addView(ubtn,new LinearLayout.LayoutParams(-1,-1));
        ubtn.setOnClickListener(v->{AppUpdater.start(OverlayService.this,new AppUpdater.Listener(){public void onStatus(String m,boolean b,boolean e){if(instance==OverlayService.this&&menu==5)render();}});render();});
        final org.json.JSONArray routes=AutoRoute.load(this);
        if(routes.length()==0){TextView t=text("Маршрутов нет. Открой в игре стартовый экран (например, город), выбери путь в Помощнике и нажми «Научить»: пройди путь сам, в нужных местах жми «📷 Снимок», в конце вернись на стартовый экран «◀ Назад» и «✔ Сохранить».",10,0xffcbd5e1);t.setPadding(dp(3),dp(4),0,0);box.addView(t);return;}
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);scroll.addView(list);
        for(int i=0;i<routes.length();i++){final int index=i;JSONObject r=routes.optJSONObject(i);if(r==null)continue;
            LinearLayout line=new LinearLayout(this);LinearLayout.LayoutParams lpp=new LinearLayout.LayoutParams(-1,dp(34));lpp.topMargin=dp(3);list.addView(line,lpp);
            Button play=button("▶ "+r.optString("name")+" · "+AutoRoute.count(r,null)+" ш., "+AutoRoute.count(r,"shot")+" сн. · "+r.optString("created"),0xff171f30,0xff64748b);play.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            Button del=button(armDelete==i?"Точно?":"✖",0xff7f1d1d,0xfff87171);
            line.addView(play,new LinearLayout.LayoutParams(0,-1,1f));add(line,del,dp(armDelete==i?64:36),34);
            play.setOnClickListener(v->{org.json.JSONArray one=new org.json.JSONArray();one.put(r);play(one,null,true);});
            del.setOnClickListener(v->{if(armDelete==index){AutoRoute.delete(this,index);armDelete=-1;}else armDelete=index;render();});
        }
        box.addView(scroll,new LinearLayout.LayoutParams(-1,dp(Math.min(150,routes.length()*37+4))));
        LinearLayout bottom=new LinearLayout(this);LinearLayout.LayoutParams lb=new LinearLayout.LayoutParams(-1,dp(34));lb.topMargin=dp(4);box.addView(bottom,lb);
        Button all=button("▶ Пройти все ("+routes.length()+")",0xffb45309,0xfffcd34d);boolean send=AutoRoute.autoSend(this);
        Button sendBtn=button(send?"Отправлять сразу: да":"Отправлять сразу: нет",send?0xff059669:0xff334155,send?0xff6ee7b7:0xff94a3b8);
        bottom.addView(all,new LinearLayout.LayoutParams(0,-1,1f));addWeighted(bottom,sendBtn,1f);
        all.setOnClickListener(v->play(routes,null,true));sendBtn.setOnClickListener(v->{AutoRoute.setAutoSend(this,!AutoRoute.autoSend(this));render();});
        TextView hint=text("Запускай с того же экрана, с которого учил. Каждый маршрут должен кончаться на стартовом экране. Экран не совпал или игра закрылась — стоп без нажатий.",9,0xff94a3b8);hint.setPadding(dp(3),dp(3),0,0);box.addView(hint);
    }
    /** hook — кому сообщить итог (дежурство); loud — показывать подсказки о причинах отказа. */
    private boolean play(org.json.JSONArray routes,Duty.Done hook,boolean loud){
        if(player!=null||teacher!=null||heroSweep!=null||cnnInspector!=null||scriptRunner!=null)return false;
        if(!AutoTapService.enabled()){if(loud)Toast.makeText(this,"Сначала включи службу автопрохода",Toast.LENGTH_LONG).show();return false;}
        if(!CaptureService.isReady()){if(loud)Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();return false;}
        if(CaptureService.isRecording()){if(loud)Toast.makeText(this,"Сначала останови видео",Toast.LENGTH_LONG).show();return false;}
        if(loud){menu=0;armDelete=-1;}
        player=new AutoRoute.Player(this,routes,new AutoRoute.Player.Listener(){
            public void changed(){render();}
            public void ended(String message,int shots){
                player=null;render();
                Toast.makeText(OverlayService.this,message+". Снимков: "+shots,Toast.LENGTH_LONG).show();
                if(hook!=null)hook.done(message,shots);
                if(shots>0&&AutoRoute.autoSend(OverlayService.this)&&ProfileUploader.hasToken(OverlayService.this)){
                    boolean started=ProfileUploader.start(OverlayService.this,new ProfileUploader.Callback(){
                        public void progress(int sent,int total,String status){}
                        public void done(boolean success,String text){Toast.makeText(getApplicationContext(),(success?"✓ Отправлено ассистенту. ":"")+text,Toast.LENGTH_LONG).show();if(instance!=null)render();}
                    });
                    Toast.makeText(OverlayService.this,started?"Отправляю снимки ассистенту…":"Отправка уже идёт",Toast.LENGTH_SHORT).show();
                }
            }
        });
        render();
        if (!player.start()) {
            player=null;render();
            if(loud)Toast.makeText(this,"Не удалось запустить маршрут: очередь недоступна",Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }
    private void options(LinearLayout card,String[] names,String current,Pick pick){
        ScrollView scroll=new ScrollView(this);GridLayout grid=new GridLayout(this);grid.setColumnCount(2);
        for(int i=0;i<names.length;i++){final int index=i;boolean on=names[i].equals(current);Button b=button(names[i]+(on?" ✓":""),on?0xff065f46:0xff171f30,0xff64748b);
            GridLayout.LayoutParams p=new GridLayout.LayoutParams();p.width=0;p.height=dp(34);p.columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f);p.setMargins(dp(2),dp(2),dp(2),dp(2));grid.addView(b,p);b.setOnClickListener(v->pick.at(index));}
        scroll.addView(grid);int rows=(names.length+1)/2;LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,dp(Math.min(160,rows*38+4)));sp.topMargin=dp(4);card.addView(scroll,sp);
    }
    private void loadHeroes(){
        try(InputStream in=getAssets().open("helper_data.json")){
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);
            JSONObject d=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            heroNames.clear();awaken.clear();weapon.clear();
            JSONArray owned=ProfileDb.get(this).verifiedHeroesUiJson().optJSONArray("heroes");JSONObject systems=d.optJSONObject("hero_systems");
            if(owned!=null)for(int i=0;i<owned.length();i++){JSONObject observed=owned.optJSONObject(i);String name=observed==null?"":observed.optString("name","");if(name.isEmpty()||heroNames.contains(name))continue;heroNames.add(name);
                JSONObject sys=systems==null?null:systems.optJSONObject(name);if(sys!=null){if(sys.has("awaken"))awaken.add(name);if(sys.has("weapon"))weapon.add(name);}}
            labKeys.clear();labNames.clear();labHints.clear();
            labKeys.add("overview");labNames.add("Обзор веток");labHints.add(" (список веток и % «Исследовано»)");
            JSONArray lab=d.optJSONArray("lab_branches"); // Полный каталог: прогресс аккаунта не подставляем.
            if(lab!=null)for(int i=0;i<lab.length();i++){JSONObject br=lab.optJSONObject(i);if(br==null)continue;String key=br.optString("key","");if(!key.matches("[a-z0-9_]{1,30}"))continue;
                JSONArray t=br.optJSONArray("techs");labKeys.add(key);labNames.add(br.optString("name",key));labHints.add(" · "+(t==null?0:t.length())+" техн., до "+br.optInt("levels")+" ур.");}
        }catch(Exception ignored){}
        if(hero==null||!heroNames.contains(hero))hero=heroNames.isEmpty()?null:heroNames.get(0);
    }
    /** Клавиатура для оверлея: на время ввода снимаем FLAG_NOT_FOCUSABLE, после — возвращаем (иначе окно отнимало бы ввод у игры). */
    private void startTyping(EditText edit){
        typing=true;lp.flags&=~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        lp.flags|=WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH; // касание мимо окна уходит в игру и закрывает ввод
        root.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_OUTSIDE){finishTyping(null,false);return true;}return false;});
        try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
        edit.requestFocus();edit.postDelayed(()->{InputMethodManager imm=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(imm!=null)imm.showSoftInput(edit,InputMethodManager.SHOW_IMPLICIT);},120);
    }
    private void finishTyping(String text,boolean save){
        InputMethodManager imm=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(imm!=null&&root!=null)imm.hideSoftInputFromWindow(root.getWindowToken(),0);
        lp.flags|=WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;lp.flags&=~(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL|WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
        if(root!=null)root.setOnTouchListener(null);if(!typing&&!save)return;typing=false;
        if(save&&text!=null){String t=text.trim().replaceAll("\\s+"," ");if(t.length()>80)t=t.substring(0,80);
            if(t.isEmpty())Toast.makeText(this,"Название урока пустое",Toast.LENGTH_SHORT).show();
            else{lesson=t;lessonKey=lessonKeyFor(t);customLesson=false;ProfileUploader.saveLesson(this,lessonKey,t);Toast.makeText(this,"Урок «"+t+"». Жми «● Видео» и показывай; в конце «■ Стоп» и «Отправить».",Toast.LENGTH_LONG).show();}}
        render();
    }
    private boolean needLesson(){if("lessons".equals(selected)&&lessonKey==null){Toast.makeText(this,"Сначала выбери урок из списка (или «✎ Своё…» и OK)",Toast.LENGTH_LONG).show();return true;}return false;}
    /** Подсказка, что показать в уроке из каталога; для своего урока — пусто. */
    private String lessonHint(){for(int i=0;i<LESSON_KEYS.length;i++)if(LESSON_KEYS[i].equals(lessonKey))return ": "+LESSON_HINTS[i];return "";}
    /** lesson_<до 36 знаков латиницей>_<4 hex хеша названия>: одинаковое начало у разных уроков не смешивается. */
    static String lessonKeyFor(String title){
        String from="абвгдеёжзийклмнопрстуфхцчшщъыьэюя";String[] to={"a","b","v","g","d","e","e","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","h","c","ch","sh","sch","","y","","e","yu","ya"};
        StringBuilder b=new StringBuilder();for(char ch:title.toLowerCase(Locale.ROOT).toCharArray()){int i=from.indexOf(ch);
            if(i>=0)b.append(to[i]);else if((ch>='a'&&ch<='z')||(ch>='0'&&ch<='9'))b.append(ch);else if(b.length()>0&&b.charAt(b.length()-1)!='_')b.append('_');}
        String s=b.toString().replaceAll("_+$","");if(s.length()>36)s=s.substring(0,36).replaceAll("_+$","");if(s.isEmpty())s="urok";
        return "lesson_"+s+"_"+String.format(Locale.ROOT,"%04x",title.trim().toLowerCase(Locale.ROOT).hashCode()&0xffff);
    }
    /** Пробуждение и доп. оружие предлагаются только героям, у которых эта система есть. */
    private List<String> heroCats(){List<String> r=new ArrayList<>();for(String k:HERO_CAT_KEYS){if(k.equals("awaken")&&!awaken.contains(hero))continue;if(k.equals("weapon")&&!weapon.contains(hero))continue;r.add(k);}return r;}
    private static String catLabel(String key){for(int i=0;i<HERO_CAT_KEYS.length;i++)if(HERO_CAT_KEYS[i].equals(key))return HERO_CAT_LABELS[i];return key;}
    private boolean hasSub(){return "crow_drone".equals(selected)||("research".equals(selected)&&!labKeys.isEmpty());}
    private String subLabel(){if("research".equals(selected)){int i=labKeys.indexOf(labSub);return i<0?labSub:labNames.get(i);}
        for(int i=0;i<CROW_KEYS.length;i++)if(CROW_KEYS[i].equals(crowSub))return CROW_LABELS[i];return crowSub;}
    private String subHint(){
        if(!"research".equals(selected))return "";int i=labKeys.indexOf(labSub);return i<0?"":labHints.get(i);}
    /** Ключ подборки = имя файла: heroes_<герой>_<вкладка>, research_<ветка>, crow_drone_<вкладка>, relics_overview; по нему понятно, что на снимке. */
    private void startOrStopCnnSweep(){
        if(cnnInspector!=null){
            if(cnnInspector.running())cnnInspector.stopByUser();
            else Toast.makeText(this,"Предыдущий обход ещё завершает отчёт и очистку. Дождись сообщения о завершении; если оно долго не появляется, перезапусти Помощник.",Toast.LENGTH_LONG).show();
            return;
        }
        if(player!=null||teacher!=null||scriptRunner!=null){Toast.makeText(this,"Другой режим автопрохода уже запущен",Toast.LENGTH_LONG).show();return;}
        if(!AutoTapService.enabled()){Toast.makeText(this,"Сначала включи службу автопрохода (Ещё ▼ → Включить службу)",Toast.LENGTH_LONG).show();return;}
        if(!CaptureService.isReady()){Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();return;}
        if(CaptureService.isRecording()){Toast.makeText(this,"Сначала останови видео",Toast.LENGTH_LONG).show();return;}
        menu=0;collapsed=true;
        final HeroInspectorRunner[] owner = new HeroInspectorRunner[1];
        owner[0]=new HeroInspectorRunner(this,new HeroInspectorRunner.Callback(){
            public boolean onOverlayHide(Object hideOwner){return instance==OverlayService.this&&cnnInspector==owner[0]&&hideForCapture(hideOwner);}
            public void onOverlayRestore(Object hideOwner){restore(hideOwner);}
            public void onStatusChanged(String status){if(instance==OverlayService.this&&root!=null&&root.getVisibility()==View.VISIBLE)render();}
            public void onFinished(boolean clean,String msg,int saved){
                if (cnnInspector != owner[0]) return; // an old delayed cleanup cannot stop a newer run
                cnnInspector=null;
                if (instance != OverlayService.this) return; // never restore a replacement overlay
                // The run bar must go away: without render() it stayed on screen after a stop
                // that happened while the window was visible (since 1.0.57, when restore() left here).
                if (root != null) render();
                Toast.makeText(OverlayService.this,(clean?"✓ ":"⏹ ")+msg+" · героев обновлено: "+saved,Toast.LENGTH_LONG).show();
            }
        });
        cnnInspector=owner[0];
        render();
        // start() also completes asynchronously on failure. Keep ownership until
        // onFinished so its error message is not discarded as an old callback.
        cnnInspector.start();
    }
    /**
     * «Скрипт ▼» (15.12, игрок: «кнопка Скрипт с выпадающим списком, там список наших скриптов, другие с плашки убрать»).
     * Скрипты: «Обход героев» (встроенный нейрообход), «Обход города» (city_sweep — встроенный или новее из
     * GitHub) и с 16.12 «Король демонов» (пока только план состава и вещей). Чужие id в список не попадают.
     * Повторное нажатие на идущий — стоп.
     */
    static final String[] SCRIPT_IDS={"city_sweep","city_profile","city_temple","city_hall","city_res","city_sanct","city_lord","city_relics","city_crow","city_lab","gear_transfer","gear_restore"};
    private void scriptList(LinearLayout card){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,-2);bp.topMargin=dp(4);card.addView(box,bp);
        boolean runningCnn=cnnInspector!=null&&cnnInspector.running(),finishingCnn=cnnInspector!=null&&!runningCnn;
        LinearLayout hrow=new LinearLayout(this);box.addView(hrow,new LinearLayout.LayoutParams(-1,dp(36)));
        Button heroes=button(finishingCnn?"Завершение обхода…":runningCnn?"■ Остановить: Обход героев":"▶ Обход героев",
            runningCnn?0xff7f1d1d:0xff166534,runningCnn?0xfff87171:0xff86efac);
        heroes.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);hrow.addView(heroes,new LinearLayout.LayoutParams(-1,-1));
        heroes.setOnClickListener(v->startOrStopCnnSweep());
        boolean city=false;
        for(HelperScript sc0:RemoteScripts.available(this)){
            if(!java.util.Arrays.asList(SCRIPT_IDS).contains(sc0.id))continue;
            final HelperScript sc=sc0;city=true;
            LinearLayout row=new LinearLayout(this);LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(36));rp.topMargin=dp(4);box.addView(row,rp);
            boolean mine=scriptRunner!=null&&scriptRunner.running()&&sc.title.equals(scriptRunner.title());
            Button run=button(mine?"■ Остановить: "+sc.title:"▶ "+sc.title+" · v"+sc.version,mine?0xff7f1d1d:0xff166534,mine?0xfff87171:0xff86efac);
            run.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);row.addView(run,new LinearLayout.LayoutParams(-1,-1));
            run.setOnClickListener(v->{
                // Источник «Обход города»: если задан набор — запускаем его, иначе сам city_sweep (как раньше).
                HelperScript toRun=sc;
                if("city_sweep".equals(sc.id)&&!"auto".equals(citySweepSource)){
                    for(HelperScript s:ScriptSets.load(this)) if(s.id.equals(citySweepSource)){toRun=s;break;}
                }
                startOrStopScript(toRun);
            });
        }
        if(!city){TextView t=text("«Обход города» не загружен (скрипт новее этого APK) — обнови скрипты или APK",10,0xfffca5a5);t.setPadding(dp(3),dp(4),0,0);box.addView(t);}
        // 16.12 (игрок): «Король демонов» — Помощник сам решает пятёрку отряда 1 и раскладку мечей/наручей.
        LinearLayout krow=new LinearLayout(this);LinearLayout.LayoutParams kp=new LinearLayout.LayoutParams(-1,dp(36));kp.topMargin=dp(4);box.addView(krow,kp);
        Button king=button(demonPlanBusy?"⏳ Король демонов: считаю…":demonPlanText!=null?"▲ Король демонов: план":"👑 Король демонов: план",0xff5b21b6,0xffc4b5fd);
        king.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);krow.addView(king,new LinearLayout.LayoutParams(-1,-1));
        king.setOnClickListener(v->{if(demonPlanBusy)return;if(demonPlanText!=null){demonPlanText=null;render();return;}computeDemonPlan();});
        if(demonPlanText!=null){
            ScrollView ks=new ScrollView(this);TextView kt=text(demonPlanText,10,0xffe9d5ff);kt.setPadding(dp(4),dp(3),dp(4),dp(3));ks.addView(kt);
            LinearLayout.LayoutParams ksp=new LinearLayout.LayoutParams(-1,dp(220));ksp.topMargin=dp(2);box.addView(ks,ksp);
        }
        // 16.12 (игрок): после обхода сказать, сколько солдат за раз и как быстро, скорость лечения, дерево в час (CityStats).
        LinearLayout crow=new LinearLayout(this);LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,dp(36));cp.topMargin=dp(4);box.addView(crow,cp);
        Button cityBtn=button(cityStatsText!=null?"▲ Город: обучение, лечение, добыча":"🏙 Город: обучение, лечение, добыча",0xff1e3a8a,0xff93c5fd);
        cityBtn.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);crow.addView(cityBtn,new LinearLayout.LayoutParams(-1,-1));
        cityBtn.setOnClickListener(v->{if(cityStatsText!=null){cityStatsText=null;render();return;}cityStatsText=cityStatsNow(getApplicationContext());render();});
        if(cityStatsText!=null){
            ScrollView cs=new ScrollView(this);TextView ct=text(cityStatsText,10,0xffdbeafe);ct.setPadding(dp(4),dp(3),dp(4),dp(3));cs.addView(ct);
            LinearLayout.LayoutParams csp=new LinearLayout.LayoutParams(-1,dp(200));csp.topMargin=dp(2);box.addView(cs,csp);
        }
        LinearLayout lrow=new LinearLayout(this);LinearLayout.LayoutParams lp2=new LinearLayout.LayoutParams(-1,dp(36));lp2.topMargin=dp(4);box.addView(lrow,lp2);
        Button lordBtn=button(lordText!=null?"▲ Лорд: навыки специализации":"👑 Лорд: навыки специализации",0xff3b2a0a,0xfffcd34d);
        lordBtn.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);lrow.addView(lordBtn,new LinearLayout.LayoutParams(-1,-1));
        lordBtn.setOnClickListener(v->{if(lordText!=null){lordText=null;render();return;}lordText=lordNow(getApplicationContext());render();});
        if(lordText!=null){
            ScrollView ls=new ScrollView(this);TextView lt=text(lordText,10,0xfffef3c7);lt.setPadding(dp(4),dp(3),dp(4),dp(3));ls.addView(lt);
            LinearLayout.LayoutParams lsp=new LinearLayout.LayoutParams(-1,dp(220));lsp.topMargin=dp(2);box.addView(ls,lsp);
        }
        LinearLayout drow=new LinearLayout(this);LinearLayout.LayoutParams dp2=new LinearLayout.LayoutParams(-1,dp(32));dp2.topMargin=dp(4);box.addView(drow,dp2);
        Button dl=button(RemoteScripts.isRunning()?"⏳ Загрузка…":"⬇ Обновить скрипты из GitHub",0xff334155,0xff94a3b8);
        drow.addView(dl,new LinearLayout.LayoutParams(-1,-1));dl.setOnClickListener(v->fetchScripts());
        LinearLayout setrow=new LinearLayout(this);LinearLayout.LayoutParams spr=new LinearLayout.LayoutParams(-1,dp(34));spr.topMargin=dp(4);box.addView(setrow,spr);
        Button setsBtn=button(setsMenuLabel(),0xff334155,0xff94a3b8);setsBtn.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);setrow.addView(setsBtn,new LinearLayout.LayoutParams(-1,-1));
        setsBtn.setOnClickListener(v->{menu=8;render();});
        TextView hint=text("Запуск с карточки героя (герои) или из города (город). Нажатие на идущий скрипт — стоп.",9,0xff94a3b8);hint.setPadding(dp(3),dp(3),0,0);box.addView(hint);
    }
    /** Подпись кнопки «Наборы скриптов»: сколько наборов + текущий источник обхода города. */
    private String setsMenuLabel(){
        List<HelperScript> sets=ScriptSets.load(this);
        String src=ScriptSets.sourceLabel(this,citySweepSource);
        return "🧩 Наборы скриптов · "+sets.size()+" · обход города: "+src;
    }
    /** Все запускаемые скрипты: загруженные (подскрипты города, «Обход города») + наборы игрока. */
    private List<HelperScript> runnableScripts(){
        List<HelperScript> out=new ArrayList<>(RemoteScripts.available(this));
        for(HelperScript s:ScriptSets.load(this)) if(!containsId(out,s.id)) out.add(s);
        return out;
    }
    private static boolean containsId(List<HelperScript> l,String id){for(HelperScript s:l)if(s.id.equals(id))return true;return false;}

    /** «Настройки скриптов»: источник обхода города, список наборов (запуск/редактирование/удаление), создание. */
    private void setsMenu(LinearLayout card){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,-2);bp.topMargin=dp(4);card.addView(box,bp);
        if(setEditor){setEditorBox(box);return;}
        // Источник «Обход города»
        TextView srcLbl=text("Источник «Обход города»:",11,0xffcbd5e1);srcLbl.setPadding(dp(3),dp(3),0,0);box.addView(srcLbl);
        String[] srcNames=new String[ScriptSets.load(this).size()+1];
        srcNames[0]="Авто (как раньше)";
        List<HelperScript> sets=ScriptSets.load(this);
        for(int i=0;i<sets.size();i++)srcNames[i+1]=sets.get(i).title;
        String curSrc="auto".equals(citySweepSource)?"Авто (как раньше)":String.valueOf(citySweepSource);
        final String[] curSrcArr={curSrc};
        for(int i=0;i<srcNames.length;i++){final int idx=i;
            LinearLayout row=new LinearLayout(this);LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(32));rp.topMargin=dp(2);box.addView(row,rp);
            boolean on=srcNames[i].equals(curSrcArr[0]);
            Button b=button(srcNames[i]+(on?" ✓":""),on?0xff065f46:0xff171f30,0xff64748b);b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);row.addView(b,new LinearLayout.LayoutParams(-1,-1));
            b.setOnClickListener(v->{
                if(idx==0)citySweepSource="auto";else citySweepSource=sets.get(idx-1).id;
                saveCitySweepSource();Toast.makeText(this,"Источник обхода города: "+ScriptSets.sourceLabel(this,citySweepSource),Toast.LENGTH_SHORT).show();render();
            });
        }
        // Список наборов
        TextView lbl=text("Наборы (запускаются по порядку):",11,0xffcbd5e1);lbl.setPadding(dp(3),dp(6),0,dp(2));box.addView(lbl);
        List<HelperScript> all=ScriptSets.load(this);
        if(all.isEmpty()){TextView e=text("Наборов ещё нет. Жми «＋ Создать набор».",10,0xff94a3b8);e.setPadding(dp(3),dp(3),0,0);box.addView(e);}
        for(HelperScript s:all){
            final String sid=s.id;
            LinearLayout row=new LinearLayout(this);LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(34));rp.topMargin=dp(3);box.addView(row,rp);
            Button run=button("▶ "+s.title,0xff166534,0xff86efac);run.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);row.addView(run,new LinearLayout.LayoutParams(0,-1,1.4f));
            run.setOnClickListener(v->startOrStopScript(s));
            Button edit=button("✎",0xff334155,0xff94a3b8);add(row,edit,dp(40),34);
            edit.setOnClickListener(v->{setEditor=true;setTitle=s.title;setOrder.clear();loadSetOrder(sid);menu=8;render();});
            Button del=button("✕",0xff7f1d1d,0xfff87171);add(row,del,dp(40),34);
            del.setOnClickListener(v->{ScriptSets.remove(this,sid);Toast.makeText(this,"Набор «"+s.title+"» удалён",Toast.LENGTH_SHORT).show();render();});
        }
        LinearLayout crow=new LinearLayout(this);LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,dp(34));cp.topMargin=dp(6);box.addView(crow,cp);
        Button add=button("＋ Создать набор",0xff065f46,0xff6ee7b7);add.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);crow.addView(add,new LinearLayout.LayoutParams(-1,-1));
        add.setOnClickListener(v->{setEditor=true;setTitle="";setOrder.clear();menu=8;render();});
        TextView hint=text("Подскрипты обхода города — в списке «Скрипт ▼» выше. Набор — это упорядоченный список скриптов.",9,0xff94a3b8);hint.setPadding(dp(3),dp(4),0,0);box.addView(hint);
    }
    /** Редактор набора: название + список скриптов в порядке выполнения. */
    private void setEditorBox(LinearLayout box){
        LinearLayout trow=new LinearLayout(this);trow.setGravity(Gravity.CENTER_VERTICAL);LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(-1,dp(36));tp.topMargin=dp(4);box.addView(trow,tp);
        final EditText edit=new EditText(this);edit.setText(setTitle);edit.setHint("Название набора");edit.setTextSize(12);edit.setTextColor(0xfff8fafc);edit.setHintTextColor(0xff94a3b8);
        edit.setSingleLine(true);edit.setImeOptions(EditorInfo.IME_ACTION_NEXT);edit.setBackground(bg(0xff0f172a,0xff64748b,7));edit.setPadding(dp(8),0,dp(8),0);
        Button back=button("← Наборы",0xff171f30,0xff64748b);trow.addView(back,new LinearLayout.LayoutParams(dp(70),dp(36)));
        trow.addView(edit,new LinearLayout.LayoutParams(0,-1,1f));
        back.setOnClickListener(v->{setEditor=false;menu=8;render();});
        edit.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_UP&&!typing)startTyping(edit);return false;});
        // Список скриптов в порядке: перемещение вверх/вниз, удаление
        TextView lbl=text("Порядок выполнения (▲▼ — порядок, ✕ — убрать):",11,0xffcbd5e1);lbl.setPadding(dp(3),dp(6),0,dp(2));box.addView(lbl);
        for(int i=0;i<setOrder.size();i++){final int idx=i;final String sid=setOrder.get(i);
            LinearLayout row=new LinearLayout(this);LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(32));rp.topMargin=dp(2);box.addView(row,rp);
            HelperScript h=findScript(sid);
            Button up=button("▲",0xff334155,0xff94a3b8),dn=button("▼",0xff334155,0xff94a3b8),rm=button("✕",0xff7f1d1d,0xfff87171);
            row.addView(up,new LinearLayout.LayoutParams(dp(34),dp(32)));row.addView(dn,new LinearLayout.LayoutParams(dp(34),dp(32)));
            Button nm=button((h==null?sid:h.title),0xff171f30,0xff64748b);nm.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);row.addView(nm,new LinearLayout.LayoutParams(0,-1,1f));
            row.addView(rm,new LinearLayout.LayoutParams(dp(34),dp(32)));
            up.setOnClickListener(v->{if(idx>0){setOrder.add(idx-1,setOrder.remove(idx));render();}});
            dn.setOnClickListener(v->{if(idx<setOrder.size()-1){setOrder.add(idx+1,setOrder.remove(idx));render();}});
            rm.setOnClickListener(v->{setOrder.remove(idx);render();});
        }
        // Доступные скрипты для добавления
        TextView addLbl=text("Добавить скрипт:",11,0xffcbd5e1);addLbl.setPadding(dp(3),dp(6),0,dp(2));box.addView(addLbl);
        ScrollView sv=new ScrollView(this);LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,dp(150));sp.topMargin=dp(2);box.addView(sv,sp);
        LinearLayout grid=new LinearLayout(this);grid.setOrientation(LinearLayout.VERTICAL);sv.addView(grid);
        for(HelperScript h:runnableScripts()){final String sid=h.id;
            if(setOrder.contains(sid))continue;
            Button b=button("＋ "+h.title,0xff1e3a8a,0xff60a5fa);b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(-1,dp(28));gp.topMargin=dp(2);grid.addView(b,gp);
            b.setOnClickListener(v->{setOrder.add(sid);render();});
        }
        // Сохранить / отмена
        LinearLayout srow=new LinearLayout(this);LinearLayout.LayoutParams sp2=new LinearLayout.LayoutParams(-1,dp(34));sp2.topMargin=dp(6);box.addView(srow,sp2);
        Button save=button("💾 Сохранить набор",0xff059669,0xff6ee7b7);save.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);srow.addView(save,new LinearLayout.LayoutParams(0,-1,1.3f));
        Button cancel=button("Отмена",0xff334155,0xff94a3b8);add(srow,cancel,dp(70),34);
        save.setOnClickListener(v->{
            String t=edit.getText().toString().trim();
            if(t.isEmpty()){Toast.makeText(this,"Название набора пустое",Toast.LENGTH_SHORT).show();return;}
            if(setOrder.isEmpty()){Toast.makeText(this,"Сначала добавьте скрипты в набор",Toast.LENGTH_SHORT).show();return;}
            HelperScript ns=ScriptSets.create(t,new ArrayList<>(setOrder));
            List<HelperScript> all=ScriptSets.load(this);all.add(ns);ScriptSets.save(this,all);
            setEditor=false;Toast.makeText(this,"Набор «"+ns.title+"» создан ("+setOrder.size()+" скриптов)",Toast.LENGTH_LONG).show();render();
        });
        cancel.setOnClickListener(v->{setEditor=false;menu=8;render();});
    }
    /** Загрузить порядок существующего набора (id скриптов из его шагов run). */
    private void loadSetOrder(String setId){
        for(HelperScript s:ScriptSets.load(this)) if(s.id.equals(setId)){
            org.json.JSONArray st=s.steps;
            for(int i=0;i<st.length();i++){org.json.JSONObject o=st.optJSONObject(i);if(o!=null&&"run".equals(o.optString("op")))setOrder.add(o.optString("id",""));}
            return;
        }
    }
    private HelperScript findScript(String id){
        for(HelperScript s:runnableScripts())if(s.id.equals(id))return s;
        return null;
    }
    private void saveCitySweepSource(){getSharedPreferences("script_settings",0).edit().putString("city_sweep_source",citySweepSource).apply();}
    private String cityStatsText;
    /** Расчёт города по профилю (только чтение базы, ничего не нажимает). */
    static String cityStatsNow(android.content.Context app){
        try{ProfileDb db=ProfileDb.get(app);return CityStats.text(CityStats.compute(db.routeSummary(),db.cnnVerifiedSummary()));}
        catch(Throwable e){return "Не удалось посчитать город: "+e.getMessage();}
    }
    private String lordText;
    /** Дерево лорда: что увидел обход (account_route.lord) + описания узлов (helper_data.json lord_skills). Только чтение. */
    static String lordNow(android.content.Context app){
        try(InputStream in=app.getAssets().open("helper_data.json")){
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);
            JSONObject data=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            JSONObject route=ProfileDb.get(app).routeSummary();
            return LordReader.text(route==null?null:route.optJSONObject("lord"),data.optJSONObject("lord_skills"));
        }catch(Throwable e){return "Не удалось показать дерево лорда: "+e.getMessage();}
    }
    private volatile boolean demonPlanBusy;
    private String demonPlanText;
    /** План «Король демонов» в фоне (перебор ~98 тыс. пятёрок); только расчёт, ничего не нажимает. */
    private void computeDemonPlan(){
        demonPlanBusy=true;render();
        final android.content.Context app=getApplicationContext();
        new Thread(()->{
            String text;
            try(InputStream in=app.getAssets().open("helper_data.json")){
                ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)out.write(b,0,n);
                JSONObject data=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
                DemonKingPlanner pl=new DemonKingPlanner(ProfileDb.get(app).cnnVerifiedSummary(),data);
                List<DemonKingPlanner.Plan> plans=pl.planAll();
                text=pl.formatAll(plans);
                JSONObject j=pl.toJson(plans);j.put("at",System.currentTimeMillis());
                app.getSharedPreferences(DEMON_PLAN_PREFS,0).edit().putString("last",j.toString()).apply();
            }catch(Throwable e){text="Не удалось посчитать план: "+e.getMessage();}
            final String result=text;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{demonPlanBusy=false;demonPlanText=result;if(instance==OverlayService.this&&root!=null)render();});
        },"demon-king-plan").start();
    }
    static final String DEMON_PLAN_PREFS="demon_king_plan";
    /** Меню «Ещё» → сети: загрузка новых весов без APK и возврат встроенных. */
    private void modelsMenu(LinearLayout box){
        LinearLayout mrow=new LinearLayout(this);LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-1,dp(34));mp.topMargin=dp(4);box.addView(mrow,mp);
        boolean mbusy=ModelUpdates.isRunning();
        Button mdl=button(mbusy?"⏳ Проверка сетей…":"⬇ Сети",0xff334155,0xff94a3b8);addWeighted(mrow,mdl,1f);
        mdl.setOnClickListener(v->fetchModels());
        if(ModelUpdates.hasUpdates(this)){
            Button mback=button(armModelRollback?"Точно?":"↩ Встроенные",0xff7f1d1d,0xfff87171);addWeighted(mrow,mback,1f);
            mback.setOnClickListener(v->{
                if(!armModelRollback){armModelRollback=true;render();return;}
                armModelRollback=false;ModelUpdates.rollback(this);
                Toast.makeText(this,"Возвращены встроенные сети",Toast.LENGTH_LONG).show();render();
            });
        }
        TextView ms=text(ModelUpdates.status(this),10,0xffcbd5e1);ms.setPadding(dp(3),dp(2),0,0);box.addView(ms);
    }
    private boolean armModelRollback;
    private void fetchModels(){
        if(!ProfileUploader.hasToken(this)){Toast.makeText(this,"Нет токена GitHub — открой настройки отправки",Toast.LENGTH_LONG).show();return;}
        boolean started=ModelUpdates.fetch(this,(ok,msg)->{
            Toast.makeText(getApplicationContext(),(ok?"":"✗ ")+msg,Toast.LENGTH_LONG).show();
            if(instance==OverlayService.this&&root!=null)render();
        });
        if(!started)Toast.makeText(this,"Проверка сетей уже идёт",Toast.LENGTH_SHORT).show();
        render();
    }
    private void fetchScripts(){
        if(!ProfileUploader.hasToken(this)){Toast.makeText(this,"Нет токена GitHub — открой настройки отправки",Toast.LENGTH_LONG).show();return;}
        boolean started=RemoteScripts.fetch(this,(ok,msg)->{
            Toast.makeText(getApplicationContext(),(ok?"✓ ":"✗ ")+msg,Toast.LENGTH_LONG).show();
            if(instance==OverlayService.this&&root!=null)render();
        });
        if(!started)Toast.makeText(this,"Загрузка уже идёт",Toast.LENGTH_SHORT).show();
        render();
    }
    private void startOrStopScript(HelperScript sc){
        if(scriptRunner!=null){
            if(scriptRunner.running())scriptRunner.stopByUser();
            else Toast.makeText(this,"Предыдущий скрипт ещё сохраняет снимки",Toast.LENGTH_SHORT).show();
            return;
        }
        if(player!=null||teacher!=null||heroSweep!=null||cnnInspector!=null){Toast.makeText(this,"Другой режим автопрохода уже запущен",Toast.LENGTH_LONG).show();return;}
        if(!AutoTapService.enabled()){Toast.makeText(this,"Сначала включи службу автопрохода",Toast.LENGTH_LONG).show();return;}
        if(!CaptureService.isReady()){Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();return;}
        if(CaptureService.isRecording()){Toast.makeText(this,"Сначала останови видео",Toast.LENGTH_LONG).show();return;}
        menu=0;collapsed=true;
        final ScriptRunner[] owner=new ScriptRunner[1];
        owner[0]=new ScriptRunner(this,sc,new ScriptRunner.Callback(){
            public boolean onOverlayHide(Object hideOwner){return instance==OverlayService.this&&scriptRunner==owner[0]&&hideForCapture(hideOwner);}
            public void onOverlayRestore(Object hideOwner){restore(hideOwner);}
            public void onStatusChanged(String status){if(instance==OverlayService.this&&root!=null&&root.getVisibility()==View.VISIBLE)render();}
            public void onFinished(boolean clean,String msg,int shots){
                if(scriptRunner!=owner[0])return;
                scriptRunner=null;
                if(instance!=OverlayService.this)return;
                if("city_sweep".equals(sc.id))cityStatsText=cityStatsNow(getApplicationContext()); // игрок 16.12: сказать сразу после обхода
                if(root!=null)render();
                Toast.makeText(OverlayService.this,(clean?"✓ ":"⏹ ")+msg+" · снимков: "+shots,Toast.LENGTH_LONG).show();
                if(shots>0&&AutoRoute.autoSend(OverlayService.this)&&ProfileUploader.hasToken(OverlayService.this)){
                    boolean started=ProfileUploader.start(OverlayService.this,new ProfileUploader.Callback(){
                        public void progress(int sent,int total,String status){}
                        public void done(boolean success,String text){Toast.makeText(getApplicationContext(),(success?"✓ Отправлено ассистенту. ":"")+text,Toast.LENGTH_LONG).show();if(instance!=null)render();}
                    });
                    Toast.makeText(OverlayService.this,started?"Отправляю снимки ассистенту…":"Отправка уже идёт",Toast.LENGTH_SHORT).show();
                }
            }
        });
        scriptRunner=owner[0];
        render();
        scriptRunner.start(); // a startup failure is reported through onFinished
    }
    private String captureKey(){
        if("heroes".equals(selected)&&hero!=null)return "heroes_"+translit(hero)+"_"+heroCat;
        if("research".equals(selected)&&hasSub())return "research_"+labSub;
        if("crow_drone".equals(selected))return "crow_drone_"+crowSub;
        if("relics".equals(selected))return "relics_overview";
        if("lessons".equals(selected))return lessonKey!=null?lessonKey:"lesson_urok";
        return selected;}
    private static String translit(String s){
        String from="абвгдеёжзийклмнопрстуфхцчшщъыьэюя";String[] to={"a","b","v","g","d","e","e","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","h","c","ch","sh","sch","","y","","e","yu","ya"};
        StringBuilder b=new StringBuilder();for(char c:s.toLowerCase(Locale.ROOT).toCharArray()){int i=from.indexOf(c);if(i>=0)b.append(to[i]);else if((c>='a'&&c<='z')||(c>='0'&&c<='9'))b.append(c);}
        String r=b.length()>20?b.substring(0,20):b.toString();return r.isEmpty()?"x":r;
    }
    private void addWeighted(LinearLayout row,View v,float weight){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,weight);p.leftMargin=dp(3);row.addView(v,p);}
    private void attachDrag(View v,boolean expandOnTap){attachDrag(v,expandOnTap,null);}
    private void attachDrag(View v,boolean expandOnTap,Runnable onTap){v.setOnTouchListener(new View.OnTouchListener(){int sx,sy;float tx,ty;boolean moved;
        public boolean onTouch(View view,MotionEvent event){switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:sx=lp.x;sy=lp.y;tx=event.getRawX();ty=event.getRawY();moved=false;touchHeld=true;touchDownMs=android.os.SystemClock.uptimeMillis();return true;
            case MotionEvent.ACTION_MOVE:int dx=Math.round(event.getRawX()-tx),dy=Math.round(event.getRawY()-ty);if(Math.abs(dx)>dp(4)||Math.abs(dy)>dp(4))moved=true;
                if(moved){int w=getResources().getDisplayMetrics().widthPixels,h=getResources().getDisplayMetrics().heightPixels;lp.x=Math.max(0,Math.min(w-dp(48),sx+dx));lp.y=Math.max(0,Math.min(h-dp(44),sy+dy));try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}}return true;
            case MotionEvent.ACTION_UP:releaseTouch();if(!moved&&onTap!=null){onTap.run();return true;}if(!moved&&expandOnTap){collapsed=false;render();}return true;
            case MotionEvent.ACTION_CANCEL:releaseTouch();return true;}return false;}});}
    /** Кнопка «■ Стоп» на перерисовываемой плашке: пока нажата, окно не перестраивается (клик не теряется). */
    private void holdRenderWhilePressed(View v){v.setOnTouchListener((view,event)->{int m=event.getActionMasked();
        if(m==MotionEvent.ACTION_DOWN){touchHeld=true;touchDownMs=android.os.SystemClock.uptimeMillis();}
        else if(m==MotionEvent.ACTION_UP||m==MotionEvent.ACTION_CANCEL){view.post(this::releaseTouch);}
        return false;});}
    private void releaseTouch(){touchHeld=false;if(renderPending){renderPending=false;if(root!=null)root.post(this::render);}}
    private String label(String key){for(int i=0;i<keys.length;i++)if(keys[i].equals(key))return labels[i];return "Другое";}
    private int countScans(){return ProfileUploader.pendingCount(this,captureKey());}
    private void openMain(){Intent i=new Intent(this,MainActivity.class);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP);startActivity(i);}
    private void launch(String action){
        if(instance!=this)return;
        final String id=java.util.UUID.randomUUID().toString();
        final Object owner=new Object();
        final boolean hidden;
        synchronized(externalVisibilityLock){scanVisibilityOwners.put(id,owner);hidden=hideForCapture(owner);}
        if(!hidden){
            releaseScanVisibility(id);
            Toast.makeText(this,"Не удалось скрыть окно Помощника",Toast.LENGTH_LONG).show();return;
        }
        try{
            Intent i=new Intent(this,ScanActivity.class);i.setAction(action);i.putExtra("category",captureKey());
            i.putExtra(SCAN_VISIBILITY_EXTRA,id);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);
        }catch(Exception e){releaseScanVisibility(id);Toast.makeText(this,"Не удалось открыть: "+e.getMessage(),Toast.LENGTH_LONG).show();}
    }
    static void releaseScanVisibility(String id){
        if(id==null)return;
        final Object owner;
        synchronized(externalVisibilityLock){owner=scanVisibilityOwners.remove(id);}
        if(owner!=null)restore(owner);
    }
    /** Автопроход: на время касания окно Помощника пропускает пальцы насквозь, чтобы касание по точке под плашкой ушло в игру. */
    public static void passTouches(final boolean pass, final Object owner){
        final OverlayService target=instance;
        if(target==null || owner==null)return;
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()){
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> target.applyTouchOwnership(pass, owner));
            return;
        }
        target.applyTouchOwnership(pass, owner);
    }
    private void applyTouchOwnership(boolean pass, Object owner){
        if(instance!=this||root==null||lp==null||wm==null)return;
        if(pass)touchOwner=owner;
        else {if(touchOwner!=owner)return;touchOwner=null;}
        if(pass)lp.flags|=WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;else lp.flags&=~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        try{wm.updateViewLayout(root,lp);}catch(Throwable ignored){}
    }
    /** Installer broadcasts share an opaque per-session key, not another operation's owner. */
    // 0: refused, 1: acquired, 2: already acquired by this session.
    static int hideInstallVisibility(String id){
        if(id==null||id.isEmpty()||android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())return 0;
        final Object owner;
        synchronized(externalVisibilityLock){
            if(installVisibilityOwners.containsKey(id))return 2;
            owner=new Object();installVisibilityOwners.put(id,owner);
            if(!hideForCapture(owner)){installVisibilityOwners.remove(id);return 0;}
            return 1;
        }
    }
    static void releaseInstallVisibility(String id){
        if(id==null)return;
        final Object owner;
        synchronized(externalVisibilityLock){owner=installVisibilityOwners.remove(id);}
        if(owner!=null)restore(owner);
    }
    /** Update controls without releasing any operation's visibility ownership. */
    public static void refresh(){
        final OverlayService s=instance;if(s==null||s.root==null)return;
        Runnable update=()->{if(instance==s&&s.root!=null)s.render();};
        if (!s.root.post(update)) {
            if (android.os.Looper.myLooper()==android.os.Looper.getMainLooper()) update.run();
            else new android.os.Handler(android.os.Looper.getMainLooper()).post(update);
        }
    }
    /** Every operation supplies its own identity; there is no unowned restore API. */
    public static boolean hideForCapture(final Object owner){
        // Acquiring and hiding are atomic against background releases. Only the UI
        // thread may hide, so onCreate's guard check and addView cannot race it.
        if(owner==null||android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())return false;
        synchronized(visibilityLock){
            if(processVisibilityOwners.containsKey(owner))return true;
            Object barrier=new Object();processVisibilityOwners.put(owner,barrier);
            CaptureVisibilityGuard.begin(barrier);
            final OverlayService s=instance;if(s==null||s.root==null)return true;
            s.visibilityEpoch.incrementAndGet();s.visibilityOwners.add(owner);
            try{s.root.setVisibility(View.INVISIBLE);}
            catch(RuntimeException e){s.visibilityOwners.remove(owner);processVisibilityOwners.remove(owner);CaptureVisibilityGuard.end(barrier);return false;}
            return true;
        }
    }
    public static void restore(Object owner){
        if(owner==null)return;
        synchronized(visibilityLock){
            Object barrier=processVisibilityOwners.remove(owner);if(barrier==null)return;
            CaptureVisibilityGuard.end(barrier);
            final OverlayService s=instance;if(s==null||s.root==null)return;
            if(!s.visibilityOwners.remove(owner)||!s.visibilityOwners.isEmpty())return;
            final long epoch=s.visibilityEpoch.get();
            Runnable show=()->{synchronized(visibilityLock){
                if(instance==s&&s.root!=null&&s.visibilityEpoch.get()==epoch&&s.visibilityOwners.isEmpty()){s.root.setVisibility(View.VISIBLE);s.render();}
            }};
            if (!s.root.post(show)) {
                if (android.os.Looper.myLooper()==android.os.Looper.getMainLooper()) show.run();
                else new android.os.Handler(android.os.Looper.getMainLooper()).post(show);
            }
        }
    }
    @Override public void onDestroy(){
        if(reportHideOwner!=null){releaseReportHide(reportHideOwner);reportCaptureBusy=false;}
        if(duty!=null)duty.destroy();if(cnnInspector!=null)cnnInspector.stopByUser();if(scriptRunner!=null)scriptRunner.stopByUser();if(player!=null)player.stop("Плавающее окно закрыто");if(teacher!=null)teacher.finish(false);if(heroSweep!=null)heroSweep.stop("Плавающее окно закрыто");
        boolean currentOrNone=instance==this||instance==null;
        if(instance==this){running=false;instance=null;}
        if(root!=null)root.removeCallbacks(tick);
        if(currentOrNone&&!preserveCaptureOnDestroy)stopService(new Intent(this,CaptureService.class));
        if(root!=null&&wm!=null)try{wm.removeView(root);}catch(Exception ignored){}super.onDestroy();
    }
    @Override public int onStartCommand(Intent i,int f,int id){return START_NOT_STICKY;}
    @Override public IBinder onBind(Intent i){return null;}
}
