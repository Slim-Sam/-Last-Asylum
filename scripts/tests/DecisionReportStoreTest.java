package ru.doublejoy.asylumhelper;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

public class DecisionReportStoreTest {
    interface Call { void run() throws Exception; }
    static void fail(Call c) throws Exception {try {c.run();throw new AssertionError("Expected IOException");}catch(java.io.IOException expected){}}
    static void ok(boolean b,String msg){if(!b)throw new AssertionError(msg);}
    public static void main(String[] args)throws Exception {
        File files=new File(args[0]); DecisionReportStore r=new DecisionReportStore(files);
        // Storage validates JPEG signature and hash; the source must supply an actual bitmap.
        byte[] before={(byte)0xff,(byte)0xd8,(byte)0xff,1,2}, after={(byte)0xff,(byte)0xd8,(byte)0xff,3,4};
        String id=r.createSession();
        int n=r.begin(id,before,720,1280,"экран неизвестен","распознавания нет","none","нет цели");
        ok(n==1,"step number");
        DecisionReportStore reopened=new DecisionReportStore(files);
        JSONArray steps=reopened.steps(id);
        ok(steps.length()==1 && steps.getJSONObject(0).getBoolean("pending"),"unfinished step missing");
        java.io.ByteArrayOutputStream incompleteZip=new java.io.ByteArrayOutputStream(); reopened.exportZip(id,incompleteZip);
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(incompleteZip.toByteArray()))) {
          ok(zin.getNextEntry().getName().equals("report.txt"),"missing pending report");
          java.io.ByteArrayOutputStream text=new java.io.ByteArrayOutputStream();byte[] buf=new byte[1024];int len;while((len=zin.read(buf))!=-1)text.write(buf,0,len);
          ok(text.toString("UTF-8").contains("шаг не завершён"),"pending outcome falsely reported");
        }

        fail(()->reopened.begin(id,before,720,1280,"x","y","none","нет"));
        fail(()->reopened.finish(id,n,"executed",after,"confirmed","ok"));
        reopened.finish(id,n,"none",null,"not_applicable","Остановлено: нет распознавания");
        fail(()->reopened.finish(id,n,"none",null,"not_applicable","Повтор"));
        JSONObject result=reopened.steps(id).getJSONObject(0).getJSONObject("outcome");
        ok(result.getString("actual").equals("none"),"no action mislabeled");
        ok(Arrays.equals(before,reopened.image(id,1,false)),"before image");
        fail(()->reopened.image(id,1,true));
        int second=reopened.begin(id,before,720,1280,"вкладка","нажать для проверки","tap","x=0.2 y=0.3");
        fail(()->reopened.finish(id,second,"executed",null,"confirmed","якобы открыт"));
        reopened.finish(id,second,"executed",after,"confirmed","окно подтверждено");
        ok(Arrays.equals(after,reopened.image(id,2,true)),"after image");
        java.io.ByteArrayOutputStream zipBytes=new java.io.ByteArrayOutputStream(); reopened.exportZip(id,zipBytes);
        java.util.HashSet<String> names=new java.util.HashSet<>(); String reportText="";
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zipBytes.toByteArray()))) {
          java.util.zip.ZipEntry entry; while((entry=zin.getNextEntry())!=null) {names.add(entry.getName());
            if(entry.getName().equals("report.txt")){java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();byte[] buf=new byte[1024];int len;while((len=zin.read(buf))!=-1)out.write(buf,0,len);reportText=out.toString("UTF-8");}
          }
        }
        ok(names.contains("report.json") && names.contains("steps/000001_before.jpg") && names.contains("steps/000002_after.jpg"),"zip missing files");
        ok(reportText.contains("Шаг 1") && reportText.contains("Остановлено") && reportText.contains("Шаг 2"),"zip text incomplete");
        int third=reopened.begin(id,before,720,1280,"?","пробный план","tap","x=0.4 y=0.5");
        reopened.finish(id,third,"executed",null,"unverified","кадр после отсутствует");
        fail(()->reopened.begin(id,before,720,1280,"x","y","tap","x"));
        String cancelled=reopened.createSession();
        int cancelledStep=reopened.begin(cancelled,before,720,1280,"?","попытаться открыть","tap","x=0.4 y=0.5");
        reopened.finish(cancelled,cancelledStep,"not_dispatched",null,"not_applicable","Не удалось отправить касание");
        fail(()->reopened.begin(cancelled,before,720,1280,"x","y","tap","x"));
        fail(()->reopened.steps("../outside"));
        fail(()->reopened.begin(id,new byte[]{1,2,3},720,1280,"x","y","none","нет"));
        Files.write(new File(files,"decision_reports/"+id+"/000001/before.jpg").toPath(),new byte[]{1,2});
        fail(()->reopened.steps(id));
        ok(reopened.sessions().length()==2,"session missing");
        System.out.println("OK persistent reports; pending before dispatch; no action; verified/unverified outcome; corruption; fail closed (JVM)");
    }
}
