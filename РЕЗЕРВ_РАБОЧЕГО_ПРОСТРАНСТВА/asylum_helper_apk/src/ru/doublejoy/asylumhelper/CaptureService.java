package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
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

/** Один кадр после системного согласия; никаких сетевых отправок. */
public class CaptureService extends Service {
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private String category="scan";
    private int tries;
    private boolean done;
    private final MediaProjection.Callback callback=new MediaProjection.Callback(){@Override public void onStop(){cleanup();}};
    /** Совместимость с кнопкой в основном экране. */
    public static void begin(Activity a,int result,Intent permission,String key){
        Intent i=new Intent(a,CaptureService.class);i.putExtra("result",result);i.putExtra("permission",permission);i.putExtra("category",key);
        if(Build.VERSION.SDK_INT>=26)a.startForegroundService(i);else a.startService(i);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        try{
            if(intent==null){stopSelf();return START_NOT_STICKY;}
            NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(new NotificationChannel("helper_capture","Захват экрана",NotificationManager.IMPORTANCE_LOW));
            Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,"helper_capture"):new Notification.Builder(this);
            Notification n=b.setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Помощник: снимок экрана").setContentText("Захват только после разрешения").build();
            if(Build.VERSION.SDK_INT>=29)startForeground(52,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);else startForeground(52,n);
            String k=intent.getStringExtra("category");if(k!=null&&k.matches("[a-z0-9_]{1,60}"))category=k;
            Intent permission=intent.getParcelableExtra("permission"); int result=intent.getIntExtra("result",Activity.RESULT_CANCELED);
            if(permission==null || result!=Activity.RESULT_OK)throw new IllegalStateException("Разрешение не получено");
            MediaProjectionManager pm=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
            projection=pm.getMediaProjection(result,permission); if(projection==null)throw new IllegalStateException("Разрешение не получено");
            projection.registerCallback(callback,main);
            DisplayMetrics dm=new DisplayMetrics();getWindowManager().getDefaultDisplay().getRealMetrics(dm);
            reader=ImageReader.newInstance(dm.widthPixels,dm.heightPixels,PixelFormat.RGBA_8888,2);
            display=projection.createVirtualDisplay("asylum-scan",dm.widthPixels,dm.heightPixels,dm.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader.getSurface(),null,main);
            main.postDelayed(this::grab,1400);
        }catch(Exception e){toast("Ошибка захвата: "+e.getMessage());cleanup();}
        return START_NOT_STICKY;
    }
    private android.view.WindowManager getWindowManager(){return (android.view.WindowManager)getSystemService(WINDOW_SERVICE);}
    private void grab(){
        if(done || reader==null)return; Image img=null; boolean retry=false;
        try{
            img=reader.acquireLatestImage();
            if(img==null){if(++tries<10){retry=true;main.postDelayed(this::grab,250);return;}throw new IllegalStateException("Кадр не получен");}
            int w=img.getWidth(),h=img.getHeight();Image.Plane p=img.getPlanes()[0];int pixel=p.getPixelStride(),row=p.getRowStride();
            if(pixel<4)throw new IllegalStateException("Неподдерживаемый формат кадра");
            ByteBuffer buffer=p.getBuffer();int base=buffer.position();int[] colors=new int[w*h];
            for(int y=0;y<h;y++) for(int x=0;x<w;x++){
                int at=base+y*row+x*pixel;
                int r=buffer.get(at)&255,g=buffer.get(at+1)&255,b=buffer.get(at+2)&255;
                colors[y*w+x]=0xff000000|(r<<16)|(g<<8)|b;
            }
            Bitmap bitmap=Bitmap.createBitmap(colors,w,h,Bitmap.Config.ARGB_8888);
            File dir=getExternalFilesDir("scan");if(dir==null)throw new IllegalStateException("Хранилище недоступно");
            File file=new File(dir,category+"_"+System.currentTimeMillis()+".png");
            try(FileOutputStream out=new FileOutputStream(file)){if(!bitmap.compress(Bitmap.CompressFormat.PNG,100,out))throw new IllegalStateException("Ошибка записи PNG");}
            bitmap.recycle();toast("Снимок сохранён: "+category);
            MainActivity a=MainActivity.get();if(a!=null)a.notifyScanDone(category,file.getName());
        }catch(Exception e){toast("Не удалось сохранить снимок: "+e.getMessage());}
        finally{if(img!=null)img.close();if(!retry)cleanup();}
    }
    private void cleanup(){
        if(done)return;done=true;main.removeCallbacksAndMessages(null);
        if(display!=null){try{display.release();}catch(Exception ignored){}display=null;}
        if(reader!=null){try{reader.close();}catch(Exception ignored){}reader=null;}
        if(projection!=null){try{projection.unregisterCallback(callback);projection.stop();}catch(Exception ignored){}projection=null;}
        OverlayService.restore();stopForeground(true);stopSelf();
    }
    private void toast(String message){Toast.makeText(this,message,Toast.LENGTH_LONG).show();}
    @Override public void onDestroy(){cleanup();super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
