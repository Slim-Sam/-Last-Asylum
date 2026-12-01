package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

/** Одна сессия MediaProjection для нескольких кадров до закрытия плавающего окна. */
public class CaptureService extends Service {
    private static volatile CaptureService instance;
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private int density, width, height, tries;
    private String category="scan";
    private boolean closing, capturing;
    private final MediaProjection.Callback callback=new MediaProjection.Callback(){
        @Override public void onStop(){
            toast("Захват экрана остановлен системой");
            stopService(new Intent(CaptureService.this,OverlayService.class));
            cleanup(); stopSelf();
        }
        @Override public void onCapturedContentResize(int w,int h){
            if(w<=0||h<=0||display==null||(w==width&&h==height))return;
            ImageReader old=reader;
            try{
                ImageReader next=ImageReader.newInstance(w,h,PixelFormat.RGBA_8888,2);
                display.resize(w,h,density);display.setSurface(next.getSurface());
                reader=next;width=w;height=h;
                if(old!=null)old.close();
            }catch(Exception e){toast("Не удалось изменить размер захвата: "+e.getMessage());}
        }
    };
    public static boolean isReady(){CaptureService s=instance;return s!=null&&s.projection!=null&&s.reader!=null&&!s.closing;}
    /** Вызывается только после согласия Android. */
    public static void begin(Activity a,int result,Intent permission){
        Intent i=new Intent(a,CaptureService.class);i.putExtra("result",result);i.putExtra("permission",permission);
        if(Build.VERSION.SDK_INT>=26)a.startForegroundService(i);else a.startService(i);
    }
    public static boolean takeScreenshot(String key){
        CaptureService s=instance;if(s==null||!isReady())return false;
        s.main.post(()->s.requestFrame(key));return true;
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        try{
            if(intent==null){stopSelf();return START_NOT_STICKY;}
            NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(new NotificationChannel("helper_capture","Захват экрана",NotificationManager.IMPORTANCE_LOW));
            Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,"helper_capture"):new Notification.Builder(this);
            Notification n=b.setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Помощник: захват экрана")
                .setContentText("Завершится при закрытии плавающего окна").build();
            if(Build.VERSION.SDK_INT>=29)startForeground(52,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);else startForeground(52,n);
            if(projection!=null)return START_NOT_STICKY;
            Intent permission=intent.getParcelableExtra("permission");int result=intent.getIntExtra("result",Activity.RESULT_CANCELED);
            if(permission==null||result!=Activity.RESULT_OK)throw new IllegalStateException("Разрешение не получено");
            MediaProjectionManager pm=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
            projection=pm.getMediaProjection(result,permission);if(projection==null)throw new IllegalStateException("Разрешение не получено");
            projection.registerCallback(callback,main);
            DisplayMetrics dm=new DisplayMetrics();((android.view.WindowManager)getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm);
            density=dm.densityDpi;width=dm.widthPixels;height=dm.heightPixels;
            reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2);
            display=projection.createVirtualDisplay("asylum-scan",width,height,density,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader.getSurface(),null,main);
            if(display==null)throw new IllegalStateException("Экран недоступен");
            instance=this;
        }catch(Exception e){toast("Ошибка захвата: "+e.getMessage());stopService(new Intent(this,OverlayService.class));cleanup();stopSelf();}
        return START_NOT_STICKY;
    }
    private void requestFrame(String key){
        if(closing||reader==null){OverlayService.restore();return;}
        if(capturing){toast("Снимок уже создаётся");return;}
        capturing=true;tries=0;category=key!=null&&key.matches("[a-z0-9_]{1,60}")?key:"scan";
        OverlayService.hideForCapture();
        // Отбрасываем предыдущий кадр; ждём новый кадр после скрытия окна.
        try{Image old=reader.acquireLatestImage();if(old!=null)old.close();}catch(Exception ignored){}
        main.postDelayed(this::grab,350);
    }
    private void grab(){
        if(closing||reader==null){capturing=false;OverlayService.restore();return;}
        Image img=null;boolean retry=false;
        try{
            img=reader.acquireLatestImage();
            if(img==null){if(++tries<10){retry=true;main.postDelayed(this::grab,250);return;}throw new IllegalStateException("Кадр не получен");}
            int w=img.getWidth(),h=img.getHeight();Image.Plane p=img.getPlanes()[0];int pixel=p.getPixelStride(),row=p.getRowStride();
            if(pixel<4)throw new IllegalStateException("Неподдерживаемый формат кадра");
            ByteBuffer buffer=p.getBuffer();int base=buffer.position();int[] colors=new int[w*h];
            for(int y=0;y<h;y++)for(int x=0;x<w;x++){
                int at=base+y*row+x*pixel;int r=buffer.get(at)&255,g=buffer.get(at+1)&255,b=buffer.get(at+2)&255;
                colors[y*w+x]=0xff000000|(r<<16)|(g<<8)|b;
            }
            Bitmap bitmap=Bitmap.createBitmap(colors,w,h,Bitmap.Config.ARGB_8888);
            File dir=getExternalFilesDir("scan");if(dir==null)throw new IllegalStateException("Хранилище недоступно");
            File file=new File(dir,category+"_"+System.currentTimeMillis()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)+".png");
            File tmp=new File(dir,file.getName()+".tmp");
            try{try(FileOutputStream out=new FileOutputStream(tmp)){if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,out))throw new IllegalStateException("Ошибка записи PNG");}
                if(!tmp.renameTo(file))throw new IllegalStateException("Не удалось завершить запись PNG");}
            finally{tmp.delete();bitmap.recycle();}
            toast("Снимок сохранён: "+category);
            MainActivity a=MainActivity.get();if(a!=null)a.notifyScanDone(category,file.getName());
        }catch(Exception e){toast("Не удалось сохранить снимок: "+e.getMessage());}
        finally{if(img!=null)img.close();if(!retry){capturing=false;OverlayService.restore();}}
    }
    private void cleanup(){
        if(closing)return;closing=true;instance=null;main.removeCallbacksAndMessages(null);
        if(display!=null){try{display.release();}catch(Exception ignored){}display=null;}
        if(reader!=null){try{reader.close();}catch(Exception ignored){}reader=null;}
        if(projection!=null){try{projection.unregisterCallback(callback);projection.stop();}catch(Exception ignored){}projection=null;}
        OverlayService.restore();stopForeground(true);
    }
    private void toast(String message){Toast.makeText(this,message,Toast.LENGTH_LONG).show();}
    @Override public void onDestroy(){cleanup();super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
