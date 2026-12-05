package ru.doublejoy.asylumhelper;
import java.io.*;
import java.util.Arrays;
public class ExperimentalIconDetectorTest {
    interface Call { void run() throws Exception; }
    static void fails(Call c)throws Exception {try{c.run();throw new AssertionError("expected IOException");}catch(IOException expected){}}
    static void ok(boolean x,String why){if(!x)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception {
        byte[] asset=java.nio.file.Files.readAllBytes(new File(args[0]).toPath());
        ExperimentalIconDetector model=ExperimentalIconDetector.load(new ByteArrayInputStream(asset));
        byte[] bad=asset.clone();bad[bad.length/2]^=1;
        fails(()->ExperimentalIconDetector.load(new ByteArrayInputStream(bad)));
        fails(()->ExperimentalIconDetector.load(new ByteArrayInputStream(Arrays.copyOf(asset,100))));
        fails(()->ExperimentalIconDetector.load(new ByteArrayInputStream(Arrays.copyOf(asset,asset.length+1))));
        float[] patch=new float[768];double a=model.score(patch),b=model.score(patch);
        ok(a==b && a>=0 && a<=1,"non-deterministic score");
        int[] pix=new int[360*640]; Arrays.fill(pix,0xff000000);
        ExperimentalIconDetector.Result r=model.scan(360,640,pix),s=model.scan(360,640,pix);
        ok(r.windows>0 && r.windows==s.windows && r.candidates.size()==s.candidates.size(),"non-deterministic scan");
        java.util.List<ExperimentalIconDetector.Candidate> sample=new java.util.ArrayList<>();
        sample.add(new ExperimentalIconDetector.Candidate(12,23,31,.999));
        String desc=ExperimentalIconDetector.describe(new ExperimentalIconDetector.Result(sample,10,false),360,640);
        ok(desc.contains("[12,23,43,54]") && desc.contains("не подтверждены") && desc.contains("ложные"),"unsafe description");
        String empty=ExperimentalIconDetector.describe(new ExperimentalIconDetector.Result(java.util.Collections.emptyList(),10,false),360,640);
        ok(empty.contains("не доказывает отсутствие"),"false negative certainty");
        fails(()->model.scan(360,640,new int[1]));
        fails(()->model.scan(10,10,new int[100]));
        fails(()->model.scan(360,640,null));
        System.out.println("OK model checksum, bounded input, deterministic local inference (JVM)");
    }
}
