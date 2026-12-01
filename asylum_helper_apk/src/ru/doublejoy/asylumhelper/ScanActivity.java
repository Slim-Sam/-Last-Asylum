package ru.doublejoy.asylumhelper;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Системные диалоги: разрешение экрана, выбор изображений и явный экспорт. */
public class ScanActivity extends Activity {
    private static final int CAPTURE=1, GALLERY=2, EXPORT=3;
    private String category="scan";
    private boolean awaitingCapture;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null){ category=state.getString("category","scan"); awaitingCapture=state.getBoolean("awaitingCapture"); return; }
        String key=getIntent().getStringExtra("category"); if(key!=null && key.matches("[a-z_]{1,40}"))category=key;
        try{
            String action=getIntent().getAction();
            if("capture".equals(action)){
                MediaProjectionManager pm=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
                startActivityForResult(pm.createScreenCaptureIntent(),CAPTURE);
            }else if("gallery".equals(action)){
                Intent i=new Intent(Intent.ACTION_GET_CONTENT); i.setType("image/*"); i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true); i.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(Intent.createChooser(i,"Выбери снимки игры"),GALLERY);
            }else if("upload".equals(action)){
                if(!ProfileUploader.hasToken(this)){
                    new android.app.AlertDialog.Builder(this).setTitle("Настройка GitHub")
                        .setMessage("Для отправки архива в приватный -Last-Asylum нужен токен с правом записи. Токен вводится только на устройстве, не в чат.")
                        .setPositiveButton("Настроить",(d,w)->{startActivity(new Intent(this,UploadSettingsActivity.class));finishAndRestore();})
                        .setNegativeButton("Отмена",(d,w)->finishAndRestore()).setOnCancelListener(d->finishAndRestore()).show();
                }else{
                    new android.app.AlertDialog.Builder(this).setTitle("Отправить снимки?")
                        .setMessage("В приватный репозиторий -Last-Asylum будут отправлены ВСЕ новые снимки из всех категорий одним ZIP. Проверь, что на них нет паролей и кодов. Уже отправленные файлы повторно не включаются.")
                        .setPositiveButton("Отправить",(d,w)->{
                            final android.app.ProgressDialog progress=new android.app.ProgressDialog(this);
                            progress.setMessage("Архив создаётся и отправляется…");progress.setCancelable(false);
                            boolean started=ProfileUploader.start(this,(ok,message)->{
                                if(!isFinishing())progress.dismiss();
                                new android.app.AlertDialog.Builder(this).setTitle(ok ? "Готово" : "Ошибка отправки")
                                    .setMessage(message).setPositiveButton("Закрыть",(dd,ww)->finishAndRestore())
                                    .setOnCancelListener(dd->finishAndRestore()).show();
                            });
                            if(!started){toast("Отправка уже выполняется");finishAndRestore();}else progress.show();
                        }).setNeutralButton("Настройки",(d,w)->{startActivity(new Intent(this,UploadSettingsActivity.class));finishAndRestore();})
                        .setNegativeButton("Отмена",(d,w)->finishAndRestore()).setOnCancelListener(d->finishAndRestore()).show();
                }
            }else if("export".equals(action)){
                File dir=getExternalFilesDir("scan"); File[] fs=dir==null?null:dir.listFiles();
                if(fs==null||fs.length==0){toast("Снимков пока нет");finishAndRestore();return;}
                Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("application/zip");i.putExtra(Intent.EXTRA_TITLE,"last-asylum-snimki.zip");startActivityForResult(i,EXPORT);
            }else finishAndRestore();
        }catch(Exception e){toast("Не удалось открыть: "+e.getMessage());finishAndRestore();}
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString("category",category);out.putBoolean("awaitingCapture",awaitingCapture);}
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(result!=RESULT_OK||data==null){finishAndRestore();return;}
        if(req==CAPTURE){
            try{Intent i=new Intent(this,CaptureService.class);i.putExtra("category",category);i.putExtra("result",result);i.putExtra("permission",data);awaitingCapture=true;
                if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);finish();
            }catch(Exception e){toast("Не удалось запустить снимок: "+e.getMessage());finishAndRestore();}
        }else if(req==GALLERY){
            toast("Сохранение выбранных снимков…");
            new Thread(() -> {
                int count=0,failed=0;
                if(data.getClipData()!=null){for(int k=0;k<data.getClipData().getItemCount();k++){if(copy(data.getClipData().getItemAt(k).getUri()))count++;else failed++;}}
                else if(data.getData()!=null){if(copy(data.getData()))count++;else failed++;}
                final int saved=count, errors=failed;
                runOnUiThread(()->{toast("Сохранено: "+saved+(errors>0?", ошибок: "+errors:""));finishAndRestore();});
            }).start();
        }else if(req==EXPORT){
            toast("Создание архива…");
            new Thread(() -> {
                String message;
                try{export(data.getData());message="Архив сохранён. Прикрепи его вручную.";}
                catch(Exception e){message="Не удалось сохранить архив: "+e.getMessage();}
                final String resultMessage=message;
                runOnUiThread(()->{toast(resultMessage);finishAndRestore();});
            }).start();
        }else finishAndRestore();
    }
    private boolean copy(Uri uri){
        if(uri==null)return false;
        File dir=getExternalFilesDir("scan");if(dir==null)return false;
        String type=getContentResolver().getType(uri);String ext=".img";
        if("image/png".equals(type))ext=".png";else if("image/jpeg".equals(type))ext=".jpg";else if("image/webp".equals(type))ext=".webp";
        File out=new File(dir,category+"_"+System.currentTimeMillis()+"_"+java.util.UUID.randomUUID().toString().substring(0,8)+ext);
        try(InputStream in=getContentResolver().openInputStream(uri);OutputStream os=new FileOutputStream(out)){if(in==null)throw new java.io.IOException("Нет доступа");byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)os.write(b,0,n);return true;}
        catch(Exception e){out.delete();return false;}
    }
    private void export(Uri uri)throws Exception{
        if(uri==null)throw new java.io.IOException("Файл не выбран");File dir=getExternalFilesDir("scan");File[] files=dir==null?null:dir.listFiles(File::isFile);
        OutputStream raw=getContentResolver().openOutputStream(uri,"w");if(raw==null)throw new java.io.IOException("Нет доступа");
        try(ZipOutputStream zip=new ZipOutputStream(raw)){if(files!=null)for(File f:files){zip.putNextEntry(new ZipEntry(f.getName()));try(InputStream in=new FileInputStream(f)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)zip.write(b,0,n);}zip.closeEntry();}}
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void finishAndRestore(){OverlayService.restore();finish();}
    @Override public void onBackPressed(){finishAndRestore();}
}
