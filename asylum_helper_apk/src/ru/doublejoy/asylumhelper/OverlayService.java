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

/** Компактная карточка и свёрнутый значок по образцу плавающего окна решалки. */
public class OverlayService extends Service {
    public static volatile boolean running;
    private static OverlayService instance;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout root;
    private boolean collapsed, categoriesOpen;
    private String selected="heroes";
    private final String[] keys={"heroes","buildings","troops","research","resources","gear","relics","crow_drone","era_lord","events","vip_alliance","shop"};
    private final String[] labels={"Герои","Здания","Войска","Исследования","Сумка и ресурсы","Снаряжение","Реликвии","Ворон и дрон","Эра и лорд","События","VIP и альянс","Магазин и наборы"};
    private int dp(float x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
    private GradientDrawable bg(int color,int stroke,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));g.setStroke(dp(1),stroke);return g;}
    private TextView text(String value,int size,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);return t;}
    private Button button(String value,int fill,int border){Button b=new Button(this);b.setText(value);b.setTextSize(11);b.setAllCaps(false);b.setTextColor(0xfff8fafc);b.setTypeface(Typeface.DEFAULT_BOLD);b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(0);b.setMinimumHeight(0);b.setPadding(dp(4),0,dp(4),0);b.setBackground(bg(fill,border,7));return b;}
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
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        try{wm.addView(root,lp);render();}catch(Exception e){running=false;instance=null;stopSelf();}
    }
    private void render(){
        if(root==null)return;root.removeAllViews();
        if(collapsed){
            root.setPadding(0,0,0,0);root.setBackground(null);
            ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.ic_launcher);icon.setPadding(dp(4),dp(4),dp(4),dp(4));icon.setBackground(bg(0xf20b1324,0xffd97706,24));
            root.addView(icon,new LinearLayout.LayoutParams(dp(48),dp(48)));attachDrag(icon,true);
        }else{
            int panelWidth=Math.min(dp(390),getResources().getDisplayMetrics().widthPixels-dp(12));
            root.setPadding(dp(5),dp(5),dp(5),dp(5));root.setBackground(bg(0xee0b1324,0xff475569,12));
            LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);root.addView(card,new LinearLayout.LayoutParams(panelWidth, -2));
            LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
            TextView title=text("☰  ПОМОЩНИК",12,0xfff8fafc);title.setTypeface(null,Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,dp(32),1));attachDrag(title,false);
            Button main=button("↗",0xff1e3a8a,0xff60a5fa),min=button("−",0xff334155,0xff94a3b8),close=button("×",0xff7f1d1d,0xfff87171);
            add(header,main,dp(36),32);add(header,min,dp(36),32);add(header,close,dp(36),32);card.addView(header);
            main.setOnClickListener(v->openMain());min.setOnClickListener(v->{collapsed=true;categoriesOpen=false;render();});close.setOnClickListener(v->stopSelf());
            LinearLayout actions=new LinearLayout(this);LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(-1,dp(36));ap.topMargin=dp(4);card.addView(actions,ap);
            Button cats=button(label(selected)+(categoriesOpen?" ▲":" ▼"),0xff171f30,0xff64748b);
            Button capture=button("Снимок",0xff0284c7,0xff7dd3fc),gallery=button("Галерея",0xff1e3a8a,0xff60a5fa),send=button("Отправить",0xff059669,0xff6ee7b7);
            actions.addView(cats,new LinearLayout.LayoutParams(0,-1,1.25f));addWeighted(actions,capture,1.0f);addWeighted(actions,gallery,.9f);addWeighted(actions,send,1.05f);
            cats.setOnClickListener(v->{categoriesOpen=!categoriesOpen;render();});capture.setOnClickListener(v->{if(!CaptureService.takeScreenshot(selected))Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();});gallery.setOnClickListener(v->launch("gallery"));send.setOnClickListener(v->launch("upload"));
            TextView status=text("Категория: "+label(selected)+" · снимков: "+countScans(),10,0xffcbd5e1);status.setPadding(dp(3),dp(4),0,0);card.addView(status);
            if(categoriesOpen){ScrollView scroll=new ScrollView(this);GridLayout grid=new GridLayout(this);grid.setColumnCount(2);
                for(int i=0;i<keys.length;i++){final String key=keys[i];Button cat=button(labels[i]+(key.equals(selected)?" ✓":""),key.equals(selected)?0xff065f46:0xff171f30,0xff64748b);
                    GridLayout.LayoutParams p=new GridLayout.LayoutParams();p.width=0;p.height=dp(34);p.columnSpec=GridLayout.spec(GridLayout.UNDEFINED,1f);p.setMargins(dp(2),dp(2),dp(2),dp(2));grid.addView(cat,p);cat.setOnClickListener(v->{selected=key;categoriesOpen=false;render();});}
                scroll.addView(grid);LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,dp(160));sp.topMargin=dp(4);card.addView(scroll,sp);}
        }
        try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
    }
    private void addWeighted(LinearLayout row,View v,float weight){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,weight);p.leftMargin=dp(3);row.addView(v,p);}
    private void attachDrag(View v,boolean expandOnTap){v.setOnTouchListener(new View.OnTouchListener(){int sx,sy;float tx,ty;boolean moved;
        public boolean onTouch(View view,MotionEvent event){switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:sx=lp.x;sy=lp.y;tx=event.getRawX();ty=event.getRawY();moved=false;return true;
            case MotionEvent.ACTION_MOVE:int dx=Math.round(event.getRawX()-tx),dy=Math.round(event.getRawY()-ty);if(Math.abs(dx)>dp(4)||Math.abs(dy)>dp(4))moved=true;
                if(moved){int w=getResources().getDisplayMetrics().widthPixels,h=getResources().getDisplayMetrics().heightPixels;lp.x=Math.max(0,Math.min(w-dp(48),sx+dx));lp.y=Math.max(0,Math.min(h-dp(44),sy+dy));try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}}return true;
            case MotionEvent.ACTION_UP:if(!moved&&expandOnTap){collapsed=false;render();}return true;}return false;}});}
    private String label(String key){for(int i=0;i<keys.length;i++)if(keys[i].equals(key))return labels[i];return "Другое";}
    private int countScans(){File d=getExternalFilesDir("scan");File[] f=d==null?null:d.listFiles((dir,name)->name.startsWith(selected+"_"));return f==null?0:f.length;}
    private void openMain(){Intent i=new Intent(this,MainActivity.class);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP);startActivity(i);}
    private void launch(String action){try{root.setVisibility(View.INVISIBLE);Intent i=new Intent(this,ScanActivity.class);i.setAction(action);i.putExtra("category",selected);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);}catch(Exception e){root.setVisibility(View.VISIBLE);Toast.makeText(this,"Не удалось открыть: "+e.getMessage(),Toast.LENGTH_LONG).show();}}
    public static void hideForCapture(){if(instance!=null&&instance.root!=null)instance.root.setVisibility(View.INVISIBLE);}
    public static void restore(){if(instance!=null&&instance.root!=null)instance.root.post(()->{if(instance!=null){instance.root.setVisibility(View.VISIBLE);instance.render();}});}
    @Override public void onDestroy(){running=false;instance=null;stopService(new Intent(this,CaptureService.class));if(root!=null&&wm!=null)try{wm.removeView(root);}catch(Exception ignored){}super.onDestroy();}
    @Override public int onStartCommand(Intent i,int f,int id){return START_NOT_STICKY;}
    @Override public IBinder onBind(Intent i){return null;}
}
