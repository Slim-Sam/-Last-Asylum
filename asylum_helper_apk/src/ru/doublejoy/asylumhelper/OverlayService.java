package ru.doublejoy.asylumhelper;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;

/** Перемещаемое окно категорий поверх игры. Все снимки сохраняются локально. */
public class OverlayService extends Service {
    public static volatile boolean running;
    private static OverlayService instance;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout root;
    private TextView title, selectedText;
    private GridLayout grid;
    private boolean expanded = true;
    private int scrollOffset = 0;
    private String selected = "heroes";
    private final String[] keys = {"heroes", "buildings", "troops", "research", "resources", "gear", "relics", "crow_drone", "era_lord", "events", "vip_alliance", "shop"};
    private final String[] labels = {"Герои", "Здания", "Войска", "Исследования", "Сумка и ресурсы", "Снаряжение", "Реликвии", "Ворон и дрон", "Эра и лорд", "События", "VIP и альянс", "Магазин и наборы"};
    private int dp(float x) { return (int)(x * getResources().getDisplayMetrics().density + .5f); }
    private GradientDrawable bg(int color, int border, int radius) {
        GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius));
        if (border != 0) g.setStroke(dp(1), border); return g;
    }
    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color); return t;
    }
    private Button button(String value) {
        Button b = new Button(this); b.setText(value); b.setTextSize(12); b.setAllCaps(false); b.setTextColor(Color.WHITE);
        b.setMinHeight(0); b.setMinimumHeight(0); b.setPadding(dp(8),0,dp(8),0);
        b.setBackground(bg(Color.rgb(44,70,82), Color.rgb(74,107,116), 9)); return b;
    }
    @Override public void onCreate() {
        super.onCreate(); instance = this; running = true; wm = (WindowManager)getSystemService(WINDOW_SERVICE);
        try {
            NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(new NotificationChannel("helper_overlay","Плавающее окно",NotificationManager.IMPORTANCE_LOW));
            Notification.Builder nb=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,"helper_overlay"):new Notification.Builder(this);
            Notification n=nb.setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Помощник Last Asylum").setContentText("Плавающее окно включено").build();
            if(Build.VERSION.SDK_INT>=34)startForeground(51,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(51,n);
        } catch(Exception e) { running=false; instance=null; stopSelf(); return; }
        int screenW = getResources().getDisplayMetrics().widthPixels;
        lp = new WindowManager.LayoutParams(Math.min(dp(360), screenW - dp(24)), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START; lp.x = dp(12); lp.y = dp(100);
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(10),dp(9),dp(10),dp(10));
        root.setBackground(bg(Color.rgb(16,31,44), Color.rgb(92,155,154), 15));
        try { wm.addView(root, lp); render(); } catch (Exception e) { running = false; instance = null; stopSelf(); }
    }
    private void render() {
        if (root == null) return;
        lp.width = expanded ? Math.min(dp(360), getResources().getDisplayMetrics().widthPixels-dp(24)) : dp(165);
        try { wm.updateViewLayout(root,lp); } catch(Exception ignored) {}
        root.removeAllViews();
        LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER_VERTICAL);
        title = text(expanded ? "☰  Помощник" : "☰  Снимки", 15, Color.rgb(143,222,218)); title.setTypeface(null,Typeface.BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0,dp(42),1));
        Button minimize = button(expanded ? "−" : "+");
        bar.addView(minimize, new LinearLayout.LayoutParams(dp(42),dp(40)));
        Button close = button("×"); LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(42),dp(40)); cl.leftMargin=dp(5); bar.addView(close,cl);
        root.addView(bar);
        title.setOnTouchListener(new View.OnTouchListener() {
            int downX, downY, sx, sy; boolean moved;
            public boolean onTouch(View v, MotionEvent ev) {
                if(ev.getActionMasked()==MotionEvent.ACTION_DOWN){ downX=(int)ev.getRawX(); downY=(int)ev.getRawY(); sx=lp.x; sy=lp.y; moved=false; return true; }
                if(ev.getActionMasked()==MotionEvent.ACTION_MOVE){ int dx=(int)ev.getRawX()-downX,dy=(int)ev.getRawY()-downY; if(Math.abs(dx)+Math.abs(dy)>dp(8))moved=true;
                    int sw=getResources().getDisplayMetrics().widthPixels,sh=getResources().getDisplayMetrics().heightPixels;
                    lp.x=Math.max(0,Math.min(sw-root.getWidth(),sx+dx)); lp.y=Math.max(0,Math.min(sh-dp(50),sy+dy));
                    try{wm.updateViewLayout(root,lp);}catch(Exception ignored){} return true; }
                if(ev.getActionMasked()==MotionEvent.ACTION_UP){ if(!moved && !expanded){expanded=true;render();} return true; } return false;
            }
        });
        minimize.setOnClickListener(v->{ expanded=!expanded; render(); }); close.setOnClickListener(v->stopSelf());
        if(!expanded) return;
        TextView heading=text("Снимки по категориям",17,Color.WHITE); heading.setTypeface(null,Typeface.BOLD); heading.setPadding(0,dp(9),0,dp(4)); root.addView(heading);
        TextView hint=text("Выбери раздел, затем добавь снимки",12,Color.rgb(162,184,198)); root.addView(hint);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(false);
        grid=new GridLayout(this); grid.setColumnCount(2); grid.setPadding(0,dp(8),0,0);
        for(int i=0;i<keys.length;i++){
            final String key=keys[i]; Button b=button(labels[i]+(selected.equals(key)?" ✓":""));
            b.setBackground(bg(selected.equals(key)?Color.rgb(39,89,94):Color.rgb(32,51,67),Color.rgb(70,100,110),9));
            GridLayout.LayoutParams p=new GridLayout.LayoutParams(); p.width=0;p.height=dp(47);p.columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f);p.setMargins(dp(2),dp(3),dp(2),dp(3)); grid.addView(b,p);
            b.setOnClickListener(v->{selected=key;scrollOffset=scroll.getScrollY();render();});
        }
        scroll.addView(grid); root.addView(scroll,new LinearLayout.LayoutParams(-1,dp(218)));
        scroll.post(() -> scroll.scrollTo(0,scrollOffset));
        selectedText=text("Выбрано: "+label(selected)+" · снимков: "+countScans(),12,Color.rgb(185,207,216)); selectedText.setPadding(0,dp(5),0,dp(7)); root.addView(selectedText);
        LinearLayout actions=new LinearLayout(this);
        Button capture=button("Сделать снимок"); capture.setBackground(bg(Color.rgb(70,166,160),0,9));
        actions.addView(capture,new LinearLayout.LayoutParams(0,dp(44),1));
        Button gallery=button("Из галереи"); LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(0,dp(44),1);gp.leftMargin=dp(6);actions.addView(gallery,gp); root.addView(actions);
        capture.setOnClickListener(v->launch("capture")); gallery.setOnClickListener(v->launch("gallery"));
        Button export=button("Сохранить все снимки в ZIP"); LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(-1,dp(39));ep.topMargin=dp(6);root.addView(export,ep);export.setOnClickListener(v->launch("export"));
        TextView privacy=text("Отправка только по твоей команде",11,Color.rgb(153,179,188));privacy.setPadding(0,dp(6),0,0);root.addView(privacy);
    }
    private String label(String key){for(int i=0;i<keys.length;i++)if(keys[i].equals(key))return labels[i];return "Другое";}
    private int countScans(){File dir=getExternalFilesDir("scan");File[] files=dir==null?null:dir.listFiles((d,n)->n.startsWith(selected+"_"));return files==null?0:files.length;}
    private void launch(String action){
        try { root.setVisibility(View.INVISIBLE); Intent i=new Intent(this,ScanActivity.class);i.setAction(action);i.putExtra("category",selected);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i); }
        catch(Exception e){root.setVisibility(View.VISIBLE);Toast.makeText(this,"Не удалось открыть: "+e.getMessage(),Toast.LENGTH_LONG).show();}
    }
    public static void restore(){if(instance!=null && instance.root!=null){instance.root.post(()->{if(instance!=null){instance.root.setVisibility(View.VISIBLE);instance.render();}});}}
    @Override public void onDestroy(){running=false;instance=null;if(root!=null&&wm!=null)try{wm.removeView(root);}catch(Exception ignored){} super.onDestroy();}
    @Override public int onStartCommand(Intent i,int f,int id){return START_NOT_STICKY;}
    @Override public IBinder onBind(Intent i){return null;}
}
