package ru.doublejoy.asylumhelper;
import android.content.Context;
import java.io.*;import java.nio.*;import java.nio.file.*;import java.lang.reflect.*;

public final class CnnModelValidationTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 static void rejected(Throwing f,String s)throws Exception{try{f.run();}catch(IOException|IllegalArgumentException e){return;}throw new AssertionError("accepted "+s);}
 interface Throwing {void run()throws Exception;}
 static void reset(Class<?> cls)throws Exception {Field f=cls.getDeclaredField("cachedInstance");f.setAccessible(true);f.set(null,null);}
 static Object load(Class<?> cls,File dir)throws Exception {try{return cls.getDeclaredMethod("get",Context.class).invoke(null,new Context(dir));}catch(InvocationTargetException e){Throwable t=e.getCause();if(t instanceof Exception)throw (Exception)t;throw e;}}
 static void from(Class<?> cls,byte[] b)throws Exception {try{cls.getDeclaredMethod("fromBytes",byte[].class).invoke(null,(Object)b);}catch(InvocationTargetException e){Throwable t=e.getCause();if(t instanceof Exception)throw (Exception)t;throw e;}}
 static byte[] legacyScene(byte[] raw){ByteBuffer in=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);ok(in.getInt(12)==16,"scene has residual");int sum=0;for(int i=0;i<14;i++)sum+=in.getInt(16+i*4);byte[] out=new byte[16+14*4+2*sum];System.arraycopy(raw,0,out,0,16+14*4);ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(12,14);System.arraycopy(raw,16+16*4,out,16+14*4,sum*2);return out;}
 static byte[] shapeDamage(byte[] raw){byte[] copy=raw.clone();ByteBuffer b=ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN);b.putInt(16,b.getInt(16)-1);b.putInt(20,b.getInt(20)+1);return copy;}
 public static void main(String[] args)throws Exception {
  File original=new File(args[0]),working=new File(args[1]);ok(working.mkdir(),"mkdir");
  Class<?>[] classes={HeroIdCnn.class,SceneUiCnn.class,RuTextOcrCnn.class};
  String[] names={"hero_id_cnn.bin","scene_ui_cnn.bin","ru_ocr_cnn.bin"};
  for(int i=0;i<classes.length;i++){
   final Class<?> cls=classes[i];byte[] good=Files.readAllBytes(new File(original,names[i]).toPath());File asset=new File(working,names[i]);
   from(cls,good);if(cls==SceneUiCnn.class)from(cls,legacyScene(good));
   byte[] research=good.clone();research[research.length-2]^=1;from(cls,research); // fromBytes intentionally allows other finite research weights
   rejected(()->from(cls,shapeDamage(good)),names[i]+" wrong tensor dimensions with same total length");
   byte[] invalid=good.clone();invalid[0]^=1;rejected(()->from(cls,invalid),names[i]+" magic");
   byte[] truncated=java.util.Arrays.copyOf(good,good.length-1);rejected(()->from(cls,truncated),names[i]+" truncated");
   byte[] nan=good.clone();int off=16+4*ByteBuffer.wrap(nan).order(ByteOrder.LITTLE_ENDIAN).getInt(12);nan[off]=0;nan[off+1]=0x7c;rejected(()->from(cls,nan),names[i]+" non-finite weight");
   reset(cls);Files.write(asset.toPath(),good);ok(load(cls,working)!=null,names[i]+" valid asset loads");
   reset(cls);byte[] changed=good.clone();changed[changed.length-2]^=1;Files.write(asset.toPath(),changed);rejected(()->load(cls,working),names[i]+" modified finite weight");
   reset(cls);Files.write(asset.toPath(),new byte[4*1024*1024+1]);rejected(()->load(cls,working),names[i]+" oversized asset");
   reset(cls);Files.write(asset.toPath(),good);ok(load(cls,working)!=null,names[i]+" retry after invalid asset");
  }
  byte[] header=new byte[16];System.arraycopy("LAHERO01".getBytes("US-ASCII"),0,header,0,8);ByteBuffer b=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);b.putInt(8,1);
  for(int n:new int[]{-1,Integer.MAX_VALUE,0,1000}){b.putInt(12,n);rejected(()->CnnOps.unpackFp16Bytes(header,"LAHERO01",null),"invalid tensor count "+n);}
  android.graphics.Bitmap tiny=new android.graphics.Bitmap(40,40,new int[1600]);float[] reuse=new float[4*4*3];java.util.Arrays.fill(reuse,7f);
  float[] offFrame=CnnOps.resizeCropRgb(tiny,4,4,1.5f,.2f,1.9f,.6f,reuse);for(float v:offFrame)ok(v==0f,"off-frame crop must not return stale reused buffer");
  System.out.println("PASS actual model loaders: dimensions, corrupted bytes, size, finite weights and retry; Android stubs");
 }
}
