package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Один архив новых снимков через GitHub Contents API; токен вводится пользователем. */
public final class ProfileUploader {
    private static final String REPO="Slim-Sam/-Last-Asylum", BRANCH="master", DIR="helper_data/scans";
    private static final String SETTINGS="helper_upload_settings", SENT="helper_uploaded_files";
    private static final long MAX_TOTAL=16L*1024*1024;
    private static final AtomicBoolean RUNNING=new AtomicBoolean(false);
    private ProfileUploader() {}
    public interface Callback { void done(boolean success,String text); }
    public static void saveToken(Context c,String value){c.getSharedPreferences(SETTINGS,0).edit().putString("pat",value.trim()).apply();}
    public static void clearToken(Context c){c.getSharedPreferences(SETTINGS,0).edit().remove("pat").apply();}
    public static boolean hasToken(Context c){return !c.getSharedPreferences(SETTINGS,0).getString("pat","").isEmpty();}
    public static boolean isRunning(){return RUNNING.get();}
    public static boolean start(Context ctx,Callback callback){
        if(!RUNNING.compareAndSet(false,true))return false;
        Context c=ctx.getApplicationContext();
        new Thread(()->{
            boolean ok=false;String text;
            try{text=upload(c);ok=true;}
            catch(Exception e){text="Не отправлено: "+(e.getMessage()==null?"ошибка сети":e.getMessage());}
            finally{RUNNING.set(false);}
            final boolean result=ok;final String message=text;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->callback.done(result,message));
        },"helper-upload").start();return true;
    }
    private static String upload(Context c)throws Exception{
        String token=c.getSharedPreferences(SETTINGS,0).getString("pat","").trim();
        if(token.isEmpty())throw new Exception("сначала настрой GitHub в приложении");
        SharedPreferences prefs=c.getSharedPreferences(SENT,0);
        Set<String> already=new HashSet<>(prefs.getStringSet("files",Collections.emptySet()));
        File dir=c.getExternalFilesDir("scan");File[] all=dir==null?null:dir.listFiles(File::isFile);
        List<File> candidates=new ArrayList<>();
        if(all!=null)for(File f:all)if(!already.contains(f.getName()))candidates.add(f);
        if(candidates.isEmpty())return "Новых снимков для отправки нет";
        Collections.sort(candidates,(a,b)->a.getName().compareTo(b.getName()));
        List<File> pending=new ArrayList<>();long total=0;
        for(File f:candidates){
            if(f.length()>MAX_TOTAL)throw new Exception("снимок больше 16 МБ: "+f.getName()+"; его нужно уменьшить перед отправкой");
            if(total+f.length()>MAX_TOTAL)break;
            pending.add(f);total+=f.length();
        }
        int remaining=candidates.size()-pending.size();
        // Не отправляем личные изображения, если репозиторий стал публичным.
        Response repo=call("GET","https://api.github.com/repos/"+REPO,token,null);
        if(repo.code!=200)throw new Exception("проверка доступа GitHub: HTTP "+repo.code);
        if(!new JSONObject(repo.body).optBoolean("private",false))throw new Exception("репозиторий не является приватным; отправка остановлена");
        ByteArrayOutputStream raw=new ByteArrayOutputStream();JSONArray entries=new JSONArray();
        try(ZipOutputStream zip=new ZipOutputStream(raw)){
            for(File f:pending){
                String name=f.getName();String category=categoryFor(name);
                JSONObject item=new JSONObject();item.put("file","screens/"+name);item.put("category_key",category);item.put("file_modified_ms",f.lastModified());entries.put(item);
                zip.putNextEntry(new ZipEntry("screens/"+name));try(InputStream in=new FileInputStream(f)){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1)zip.write(b,0,n);}zip.closeEntry();
            }
            JSONObject manifest=new JSONObject();manifest.put("format",1);manifest.put("description","Снимки по выбранным категориям; проверять содержание вручную");manifest.put("created_utc_ms",System.currentTimeMillis());manifest.put("screens",entries);
            zip.putNextEntry(new ZipEntry("manifest.json"));zip.write(manifest.toString(2).getBytes(StandardCharsets.UTF_8));zip.closeEntry();
        }
        byte[] archive=raw.toByteArray();String timestamp=new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date());
        String name="screens_"+timestamp+"_"+UUID.randomUUID().toString().substring(0,8)+".zip";
        JSONObject body=new JSONObject();body.put("message","Снимки Помощника: "+pending.size());body.put("branch",BRANCH);body.put("content",Base64.encodeToString(archive,Base64.NO_WRAP));
        Response result=call("PUT","https://api.github.com/repos/"+REPO+"/contents/"+DIR+"/"+name,token,body.toString().getBytes(StandardCharsets.UTF_8));
        if(result.code!=201){if(result.code==401)throw new Exception("GitHub отклонил токен (401)");if(result.code==403||result.code==404)throw new Exception("GitHub: нет доступа или прав записи ("+result.code+")");throw new Exception("GitHub вернул HTTP "+result.code);}
        for(File f:pending)already.add(f.getName());
        if(!prefs.edit().putStringSet("files",already).commit())throw new Exception("архив загружен, но отметки не сохранены; проверь GitHub перед повтором");
        return "Отправлено: "+pending.size()+" снимков, "+(archive.length/1024)+" КБ · "+name+(remaining>0?". Осталось "+remaining+" снимков — нажми «Отправить» ещё раз.":"");
    }
    private static String categoryFor(String name){
        String[] keys={"heroes","buildings","troops","research","resources","gear","relics","crow_drone","era_lord","events","vip_alliance","shop"};
        for(String key:keys)if(name.startsWith(key+"_"))return key;
        return "other"; // Снимки старого чек-листа сохраняются без ложного определения.
    }
    private static class Response{int code;String body;Response(int c,String b){code=c;body=b;}}
    private static Response call(String method,String url,String token,byte[] body)throws Exception{
        HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
        try{conn.setConnectTimeout(30000);conn.setReadTimeout(120000);conn.setRequestMethod(method);conn.setRequestProperty("Authorization","Bearer "+token);conn.setRequestProperty("Accept","application/vnd.github+json");conn.setRequestProperty("X-GitHub-Api-Version","2022-11-28");conn.setRequestProperty("User-Agent","last-asylum-helper");
            if(body!=null){conn.setDoOutput(true);conn.setRequestProperty("Content-Type","application/json; charset=utf-8");conn.setFixedLengthStreamingMode(body.length);try(OutputStream out=conn.getOutputStream()){out.write(body);}}
            int code=conn.getResponseCode();InputStream in=code>=400?conn.getErrorStream():conn.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream();if(in!=null)try(InputStream i=in){byte[] b=new byte[4096];int n;while((n=i.read(b))!=-1&&out.size()<65536)out.write(b,0,n);}
            return new Response(code,out.toString("UTF-8"));
        }finally{conn.disconnect();}
    }
}
