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
    private LinearLayout root;
    private boolean collapsed;
    /** Открытый список: 0 нет, 1 разделы, 2 герои, 3 категории героя, 4 подраздел (ветка лаборатории / вкладка Ворона / реликвия). */
    private int menu;
    private String selected="heroes";
    private final String[] keys={"heroes","buildings","troops","research","resources","gear","relics","crow_drone","era_lord","events","vip_alliance","shop"};
    private final String[] labels={"Герои","Здания","Войска","Лаборатория","Сумка и ресурсы","Снаряжение","Реликвии","Ворон и дрон","Эра и лорд","События","VIP и альянс","Магазин и наборы"};
    /** Только открытые у игрока герои (helper_data.json → account_heroes); неоткрытые не показываем. */
    private final List<String> heroNames=new ArrayList<>();
    private final HashSet<String> awaken=new HashSet<>(),weapon=new HashSet<>();
    private String hero,heroCat="stats";
    private static final String[] HERO_CAT_KEYS={"stats","gear","skills","awaken","weapon"};
    private static final String[] HERO_CAT_LABELS={"Характеристики","Снаряжение","Навыки","Пробуждение","Доп. оружие"};
    /** Подразделы разделов: research → «Обзор веток» + 18 веток (helper_data.json → lab_branches), crow_drone → вкладки Ворона и дрон. */
    private final List<String> labKeys=new ArrayList<>(),labNames=new ArrayList<>(),labHints=new ArrayList<>();
    private static final String[] CROW_KEYS={"stats","gear","growth","epigraph","drone"};
    private static final String[] CROW_LABELS={"Характеристики","Снаряжение ворона","Развитие Ворона","Чертеж эпиграфа","Дрон"};
    /** relics → «Обзор» и три вкладки галереи; в подсказке — открытые реликвии с полоской фрагментов (helper_data.json → account_relics + relics). */
    private final List<String> relicKeys=new ArrayList<>(),relicNames=new ArrayList<>(),relicHints=new ArrayList<>();
    private String labSub="overview",crowSub="stats",relicSub="overview";
    private interface Pick{void at(int index);}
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
        loadHeroes();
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
            main.setOnClickListener(v->openMain());min.setOnClickListener(v->{collapsed=true;menu=0;render();});close.setOnClickListener(v->stopSelf());
            LinearLayout actions=new LinearLayout(this);LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(-1,dp(36));ap.topMargin=dp(4);card.addView(actions,ap);
            Button cats=button(label(selected)+(menu==1?" ▲":" ▼"),0xff171f30,0xff64748b);
            Button capture=button("Снимок",0xff0284c7,0xff7dd3fc),gallery=button("Галерея",0xff1e3a8a,0xff60a5fa),send=button("Отправить",0xff059669,0xff6ee7b7);
            actions.addView(cats,new LinearLayout.LayoutParams(0,-1,1.25f));addWeighted(actions,capture,1.0f);addWeighted(actions,gallery,.9f);addWeighted(actions,send,1.05f);
            cats.setOnClickListener(v->{menu=menu==1?0:1;render();});capture.setOnClickListener(v->{if(!CaptureService.takeScreenshot(captureKey()))Toast.makeText(this,"Сначала нажми «В игру» и разреши захват экрана",Toast.LENGTH_LONG).show();});gallery.setOnClickListener(v->launch("gallery"));send.setOnClickListener(v->launch("upload"));
            boolean heroPath="heroes".equals(selected)&&hero!=null,subPath=hasSub();
            if(heroPath){
                LinearLayout pick=new LinearLayout(this);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(34));pp.topMargin=dp(4);card.addView(pick,pp);
                Button heroBtn=button("Герой: "+hero+(menu==2?" ▲":" ▼"),0xff171f30,0xff64748b),catBtn=button(catLabel(heroCat)+(menu==3?" ▲":" ▼"),0xff171f30,0xff64748b);
                pick.addView(heroBtn,new LinearLayout.LayoutParams(0,-1,1f));addWeighted(pick,catBtn,1f);
                heroBtn.setOnClickListener(v->{menu=menu==2?0:2;render();});catBtn.setOnClickListener(v->{menu=menu==3?0:3;render();});
            }
            if(subPath){
                LinearLayout pick=new LinearLayout(this);LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(34));pp.topMargin=dp(4);card.addView(pick,pp);
                Button subBtn=button(("research".equals(selected)?"Ветка: ":"relics".equals(selected)?"Что: ":"Вкладка: ")+subLabel()+(menu==4?" ▲":" ▼"),0xff171f30,0xff64748b);
                pick.addView(subBtn,new LinearLayout.LayoutParams(0,-1,1f));subBtn.setOnClickListener(v->{menu=menu==4?0:4;render();});
            }
            String path=heroPath?"Герои › "+hero+" › "+catLabel(heroCat):subPath?label(selected)+" › "+subLabel()+subHint():label(selected);
            TextView status=text("Путь: "+path+" · к отправке: "+countScans(),10,0xffcbd5e1);status.setPadding(dp(3),dp(4),0,0);card.addView(status);
            if(menu==1){String[] names=new String[keys.length];for(int i=0;i<keys.length;i++)names[i]=labels[i];
                options(card,names,label(selected),i->{selected=keys[i];menu=0;render();});}
            else if(menu==2&&heroPath){final String[] names=heroNames.toArray(new String[0]);
                options(card,names,hero,i->{hero=names[i];if(!heroCats().contains(heroCat))heroCat="stats";menu=0;render();});}
            else if(menu==3&&heroPath){final List<String> hcats=heroCats();String[] names=new String[hcats.size()];for(int i=0;i<names.length;i++)names[i]=catLabel(hcats.get(i));
                options(card,names,catLabel(heroCat),i->{heroCat=hcats.get(i);menu=0;render();});}
            else if(menu==4&&subPath){final boolean lab="research".equals(selected),rel="relics".equals(selected);
                final String[] names=lab?labNames.toArray(new String[0]):rel?relicNames.toArray(new String[0]):CROW_LABELS;
                options(card,names,subLabel(),i->{if(lab)labSub=labKeys.get(i);else if(rel)relicSub=relicKeys.get(i);else crowSub=CROW_KEYS[i];menu=0;render();});}
        }
        try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}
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
            JSONArray owned=d.optJSONArray("account_heroes");JSONObject systems=d.optJSONObject("hero_systems");
            if(owned!=null)for(int i=0;i<owned.length();i++){String name=owned.optString(i,"");if(name.isEmpty()||heroNames.contains(name))continue;heroNames.add(name);
                JSONObject sys=systems==null?null:systems.optJSONObject(name);if(sys!=null){if(sys.has("awaken"))awaken.add(name);if(sys.has("weapon"))weapon.add(name);}}
            loadRelics(d);
            labKeys.add("overview");labNames.add("Обзор веток");labHints.add(" (список веток и % «Исследовано»)");
            JSONArray lab=d.optJSONArray("lab_branches");
            if(lab!=null)for(int i=0;i<lab.length();i++){JSONObject br=lab.optJSONObject(i);if(br==null)continue;String key=br.optString("key","");if(!key.matches("[a-z0-9_]{1,30}"))continue;
                JSONArray t=br.optJSONArray("techs");labKeys.add(key);labNames.add(br.optString("name",key));labHints.add(" · "+(t==null?0:t.length())+" техн., до "+br.optInt("levels")+" ур.");}
        }catch(Exception ignored){}
        hero=heroNames.isEmpty()?null:heroNames.get(0);
    }
    private void addRelic(String key,String name,String hint){relicKeys.add(key);relicNames.add(name);relicHints.add(hint);}
    /** Общего разбора хватает: «Обзор» + три вкладки галереи (уровни Lv). Отдельные пункты карточек не нужны —
     *  в подсказке вкладки перечислены открытые реликвии с полоской фрагментов: их карточку открыть и снять там же
     *  (на карточке точные N/M и значение). Остальные значения однозначно следуют из уровня. */
    private void loadRelics(JSONObject d){
        JSONArray all=d.optJSONArray("relics"),owned=d.optJSONArray("account_relics");
        java.util.HashMap<Integer,JSONObject> byId=new java.util.HashMap<>();
        if(all!=null)for(int i=0;i<all.length();i++){JSONObject r=all.optJSONObject(i);if(r!=null)byId.put(r.optInt("id"),r);}
        java.util.HashMap<String,StringBuilder> frag=new java.util.HashMap<>();
        if(owned!=null)for(int i=0;i<owned.length();i++){JSONObject o=owned.optJSONObject(i);if(o==null)continue;JSONObject r=byId.get(o.optInt("id"));if(r==null)continue;
            JSONArray st=r.optJSONArray("star_levels");boolean bar=false;if(st!=null)for(int j=0;j<st.length();j++)if(st.optInt(j)==o.optInt("level"))bar=true;
            if(!bar)continue;String q=r.optString("quality","");StringBuilder sb=frag.get(q);if(sb==null){sb=new StringBuilder();frag.put(q,sb);}
            if(sb.length()>0)sb.append(", ");sb.append(r.optString("name",""));}
        addRelic("overview","Обзор"," (общая мощь и «Детали бонусов реликвий»)");
        for(String[] g:new String[][]{{"ur","UR"},{"ssr","SSR"},{"sr","SR"}}){StringBuilder sb=frag.get(g[1]);
            addRelic(g[0],"Галерея "+g[1]," (вся вкладка с прокруткой"+(sb==null?")":"; плюс открыть карточку: "+sb+")"));}
    }
    /** Пробуждение и доп. оружие предлагаются только героям, у которых эта система есть. */
    private List<String> heroCats(){List<String> r=new ArrayList<>();for(String k:HERO_CAT_KEYS){if(k.equals("awaken")&&!awaken.contains(hero))continue;if(k.equals("weapon")&&!weapon.contains(hero))continue;r.add(k);}return r;}
    private static String catLabel(String key){for(int i=0;i<HERO_CAT_KEYS.length;i++)if(HERO_CAT_KEYS[i].equals(key))return HERO_CAT_LABELS[i];return key;}
    private boolean hasSub(){return "crow_drone".equals(selected)||("research".equals(selected)&&!labKeys.isEmpty())||("relics".equals(selected)&&!relicKeys.isEmpty());}
    private String subLabel(){if("research".equals(selected)){int i=labKeys.indexOf(labSub);return i<0?labSub:labNames.get(i);}
        if("relics".equals(selected)){int i=relicKeys.indexOf(relicSub);return i<0?relicSub:relicNames.get(i);}for(int i=0;i<CROW_KEYS.length;i++)if(CROW_KEYS[i].equals(crowSub))return CROW_LABELS[i];return crowSub;}
    private String subHint(){if("relics".equals(selected)){int i=relicKeys.indexOf(relicSub);return i<0?"":relicHints.get(i);}
        if(!"research".equals(selected))return "";int i=labKeys.indexOf(labSub);return i<0?"":labHints.get(i);}
    /** Ключ подборки = имя файла: heroes_<герой>_<вкладка>, research_<ветка>, crow_drone_<вкладка>, relics_<overview|ur|ssr|sr>; по нему понятно, что на снимке. */
    private String captureKey(){
        if("heroes".equals(selected)&&hero!=null)return "heroes_"+translit(hero)+"_"+heroCat;
        if("research".equals(selected)&&hasSub())return "research_"+labSub;
        if("crow_drone".equals(selected))return "crow_drone_"+crowSub;
        if("relics".equals(selected)&&hasSub())return "relics_"+relicSub;
        return selected;}
    private static String translit(String s){
        String from="абвгдеёжзийклмнопрстуфхцчшщъыьэюя";String[] to={"a","b","v","g","d","e","e","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","h","c","ch","sh","sch","","y","","e","yu","ya"};
        StringBuilder b=new StringBuilder();for(char c:s.toLowerCase(Locale.ROOT).toCharArray()){int i=from.indexOf(c);if(i>=0)b.append(to[i]);else if((c>='a'&&c<='z')||(c>='0'&&c<='9'))b.append(c);}
        String r=b.length()>20?b.substring(0,20):b.toString();return r.isEmpty()?"x":r;
    }
    private void addWeighted(LinearLayout row,View v,float weight){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-1,weight);p.leftMargin=dp(3);row.addView(v,p);}
    private void attachDrag(View v,boolean expandOnTap){v.setOnTouchListener(new View.OnTouchListener(){int sx,sy;float tx,ty;boolean moved;
        public boolean onTouch(View view,MotionEvent event){switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:sx=lp.x;sy=lp.y;tx=event.getRawX();ty=event.getRawY();moved=false;return true;
            case MotionEvent.ACTION_MOVE:int dx=Math.round(event.getRawX()-tx),dy=Math.round(event.getRawY()-ty);if(Math.abs(dx)>dp(4)||Math.abs(dy)>dp(4))moved=true;
                if(moved){int w=getResources().getDisplayMetrics().widthPixels,h=getResources().getDisplayMetrics().heightPixels;lp.x=Math.max(0,Math.min(w-dp(48),sx+dx));lp.y=Math.max(0,Math.min(h-dp(44),sy+dy));try{wm.updateViewLayout(root,lp);}catch(Exception ignored){}}return true;
            case MotionEvent.ACTION_UP:if(!moved&&expandOnTap){collapsed=false;render();}return true;}return false;}});}
    private String label(String key){for(int i=0;i<keys.length;i++)if(keys[i].equals(key))return labels[i];return "Другое";}
    private int countScans(){return ProfileUploader.pendingCount(this,captureKey());}
    private void openMain(){Intent i=new Intent(this,MainActivity.class);i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP);startActivity(i);}
    private void launch(String action){try{root.setVisibility(View.INVISIBLE);Intent i=new Intent(this,ScanActivity.class);i.setAction(action);i.putExtra("category",captureKey());i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(i);}catch(Exception e){root.setVisibility(View.VISIBLE);Toast.makeText(this,"Не удалось открыть: "+e.getMessage(),Toast.LENGTH_LONG).show();}}
    public static void hideForCapture(){OverlayService s=instance;if(s!=null&&s.root!=null)s.root.setVisibility(View.INVISIBLE);}
    public static void restore(){OverlayService s=instance;if(s!=null&&s.root!=null)s.root.post(()->{if(instance==s){s.root.setVisibility(View.VISIBLE);s.render();}});}
    @Override public void onDestroy(){running=false;instance=null;stopService(new Intent(this,CaptureService.class));if(root!=null&&wm!=null)try{wm.removeView(root);}catch(Exception ignored){}super.onDestroy();}
    @Override public int onStartCommand(Intent i,int f,int id){return START_NOT_STICKY;}
    @Override public IBinder onBind(Intent i){return null;}
}
