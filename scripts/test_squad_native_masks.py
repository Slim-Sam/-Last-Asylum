#!/usr/bin/env python3
"""Exact Android41 masks -> real Java OCR/ProfileDb -> real HTML in jsdom.
JVM Android stubs only: this is NOT a native-device acceptance test.
Usage: python scripts/test_squad_native_masks.py /path/to/json.jar
Requires java/javac, node and jsdom (NODE_PATH if not installed locally).
"""
import ast
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'asylum_helper_apk/src/ru/doublejoy/asylumhelper'
FIXTURE = ROOT / 'scripts/fixtures/squad_native41/observations.json'

def main():
    jar = str(Path(sys.argv[1]).resolve())
    tree = ast.parse((ROOT / 'scripts/test_helper_profile.py').read_text())
    files = next(ast.literal_eval(n.value) for n in ast.walk(tree)
                 if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == 'files' for t in n.targets))
    # Reuse the exact bitmap stub used by the complete CNN/route suite.
    tree = ast.parse((ROOT / 'scripts/test_cnn_vision_and_route.py').read_text())
    bitmap = next(ast.literal_eval(n.args[0]) for n in ast.walk(tree)
                  if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute)
                  and n.func.attr == 'write_text' and 'android/graphics/Bitmap.java' in ast.unparse(n.func.value))
    files = {n: s for n, s in files.items() if not n.endswith('ProfileTest.java')}
    files['android/graphics/Bitmap.java'] = bitmap
    files['ru/doublejoy/asylumhelper/NativeMaskTest.java'] = r'''
package ru.doublejoy.asylumhelper;
import java.io.*;import java.nio.file.*;import org.json.*;import android.content.Context;
public class NativeMaskTest {
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 static class C extends Context {File d;C(File d){this.d=d;}public File getFilesDir(){return d;}public android.content.res.AssetManager getAssets(){return new android.content.res.AssetManager();}}
 static DigitOcr.Mask mask(JSONArray rows)throws Exception{
  DigitOcr.Mask m=new DigitOcr.Mask(rows.getString(0).length(),rows.length());
  for(int y=0;y<m.h;y++)for(int x=0;x<m.w;x++)m.p[x*m.h+y]=rows.getString(y).charAt(x)=='1';return m;
 }
 static DigitOcr.Mask template(int digit){
  float[] f=DigitOcr.Tmpl.WHITE[digit];int h=24,w=Math.round(f[96]*h);
  DigitOcr.Mask m=new DigitOcr.Mask(w,h);
  for(int x=0;x<w;x++)for(int y=0;y<h;y++)m.p[x*h+y]=f[(y*12/h)*8+x*8/w]>.5f;
  return m;
 }
 public static void main(String[]a)throws Exception{
  File dir=new File(a[1]);Files.write(new File(dir,"profile_db.json").toPath(),"{\"heroes\":[],\"gear\":[],\"changes\":[]}".getBytes("UTF-8"));
  ProfileDb db=ProfileDb.get(new C(dir));
  JSONArray rows=new JSONObject(new String(Files.readAllBytes(Paths.get(a[0])),"UTF-8")).getJSONArray("observations");
  int recovered=0;
  for(int i=0;i<rows.length();i++){
   JSONObject row=rows.getJSONObject(i);DigitOcr.Mask m=mask(row.getJSONObject("observation").getJSONArray("mask_rows"));
   DigitOcr.SingleRead old=DigitOcr.readSingleWhite(m),now=DigitOcr.readSquadWhite(m);
   check(DigitOcr.isConfidentSquadDigit(now)&&row.getString("expected").equals(now.value),"Native mask rejected "+i);
   check(old.value.equals(now.value)&&old.error==now.error,"Generic winner/error changed");
   if("2".equals(now.value)){check(old.margin<6&&now.margin>=6,"Must reproduce old2 failure");recovered++;}
   String code=row.getString("hero_code"),name=row.getString("name");
   db.upsertVerifiedHeroByName(code,i+1,name,"UR","150","100","10","20","30","40",new JSONObject());
   check(db.updateSquadFromHeroInspection(code,name,now.value,new JSONObject().put("status","assigned")),"writer rejected native mask");
   check(!db.updateSquadFromHeroInspection(code,name,null,new JSONObject().put("status","unknown")),"unknown applied");
   System.out.println("native "+i+" squad="+now.value+" error="+now.error+" global_margin="+old.margin+" legal_margin="+now.margin);
  }
  check(recovered==10,"Expected ten native2 failures");
  for(int digit=0;digit<=9;digit++){
   DigitOcr.SingleRead r=DigitOcr.readSquadWhite(template(digit));
   if(digit>=1&&digit<=4)check(DigitOcr.isConfidentSquadDigit(r)&&Integer.toString(digit).equals(r.value),"synthetic legal digit "+digit);
   else check(!DigitOcr.isConfidentSquadDigit(r),"invalid digit forced legal "+digit);
  }
  check(!DigitOcr.isConfidentSquadDigit(DigitOcr.readSquadWhite(new DigitOcr.Mask(22,23))),"blank accepted");
  DigitOcr.Mask noise=new DigitOcr.Mask(22,23);java.util.Arrays.fill(noise.p,true);
  check(!DigitOcr.isConfidentSquadDigit(DigitOcr.readSquadWhite(noise)),"solid noise accepted");
  DigitOcr.Mask two=template(2),multi=new DigitOcr.Mask(two.w*2+5,two.h);
  for(int x=0;x<two.w;x++)for(int y=0;y<two.h;y++){multi.p[x*multi.h+y]=two.get(x,y);multi.p[(x+two.w+5)*multi.h+y]=two.get(x,y);}
  check(!DigitOcr.isConfidentSquadDigit(DigitOcr.readSquadWhite(multi)),"multiple glyphs accepted");
  // Deterministic corrupted glyphs: exercise the real feature/margin path,
  // not only manually constructed confidence records.
  java.util.Random rng=new java.util.Random(42);int ambiguous=0,rejected=0;
  for(int i=0;i<2000;i++){
   DigitOcr.Mask damaged=template(2);int flips=1+i%150;
   for(int j=0;j<flips;j++){int pos=rng.nextInt(damaged.p.length);damaged.p[pos]=!damaged.p[pos];}
   DigitOcr.SingleRead r=DigitOcr.readSquadWhite(damaged);
   if(r.value.matches("[1-4]")&&r.margin<6&&r.error<=25){check(!DigitOcr.isConfidentSquadDigit(r),"real ambiguous glyph accepted");ambiguous++;}
   if(r.value.matches("[1-4]")&&r.error>25){check(!DigitOcr.isConfidentSquadDigit(r),"real high-error noise accepted");rejected++;}
  }
  check(ambiguous>0&&rejected>0,"negative glyph generation did not exercise guards");
  System.out.println("negative real-path ambiguous="+ambiguous+" high-error="+rejected);
  check(!DigitOcr.isConfidentSquadDigit(new DigitOcr.SingleRead("2",25.01f,20,1)),"absolute reject ignored");
  check(!DigitOcr.isConfidentSquadDigit(new DigitOcr.SingleRead("2",10,5.99f,1)),"legal ambiguity ignored");
  check(DigitOcr.isConfidentSquadDigit(new DigitOcr.SingleRead("2",25,6,1)),"threshold boundary rejected");
  // A synthetic4 is only test data; no production fixture/composition is seeded.
  db.upsertVerifiedHeroByName("TEST4",99,"TEST_ONLY_FOUR","UR","150","100","10","20","30","40",new JSONObject());
  check(db.updateSquadFromHeroInspection("TEST4","TEST_ONLY_FOUR","4"),"writer rejected4");
  for(String invalid:new String[]{"0","5","6","7","8","9","12"})check(!db.updateSquadFromHeroInspection("TEST4","TEST_ONLY_FOUR",invalid),"writer accepted "+invalid);
  Files.write(new File(dir,"ui.json").toPath(),db.verifiedHeroesUiJson().toString().getBytes("UTF-8"));
  System.out.println("PASS native30/recovered2=10; synthetic0..9; blank/noise/multiple/thresholds; writer4 and invalid guards");
 }
}'''
    js = r'''
const fs=require('fs'),assert=require('assert');const {JSDOM,VirtualConsole}=require('jsdom');
let payload=JSON.parse(fs.readFileSync(process.argv[2],'utf8')),calls=0,fail=false;
const errors=[];const vc=new VirtualConsole();vc.on('jsdomError',e=>errors.push(e.message));
const dom=new JSDOM(fs.readFileSync('asylum_helper_apk/assets/helper.html','utf8'),{url:'https://helper.test/',runScripts:'dangerously',virtualConsole:vc,beforeParse(w){w.AndroidHost={loadData:()=>fs.readFileSync('asylum_helper_apk/assets/helper_data.json','utf8'),loadProfile:()=>'',saveProfile:()=>true,getScans:()=>'[]',getVerifiedHeroes:()=>{calls++;if(fail)throw Error('test bridge failure');return JSON.stringify(payload)},reportSessions:()=>'{}',reportSteps:()=>'{}'};}});
const w=dom.window;const counts=[];
assert.deepStrictEqual([...w.document.querySelectorAll('#squad-tabs [data-sq]')].map(b=>b.dataset.sq),['1','2','3','4']);
for(let n=1;n<=4;n++){w.eval('ACTIVE_SQUAD='+n+';renderSquadView();');const hs=[...w.document.querySelectorAll('#squad-view [data-jump-hero]')];assert.strictEqual(hs.length,n===4?1:5);counts.push(hs.length);}
let before=calls;w.eval("switchTab('map')");assert.strictEqual(calls,before+1,'entry must reload bridge');
payload.heroes.push({name:'INVALID5',squad:'5',squad_source:'hero_inspector'});w.refreshVerifiedHeroes();assert.strictEqual(w.eval("squadIndexOfHero('INVALID5')"),0);
fail=true;w.refreshVerifiedHeroes();assert.match(w.document.querySelector('#squad-view').textContent,/Не удалось обновить профиль/);assert.strictEqual(w.document.querySelectorAll('#squad-view [data-jump-hero]').length,1,'refresh failure must retain loaded data');
assert.deepStrictEqual(errors,[]);console.log('PASS actual HTML with Java export: '+counts.join('/')+'; fourth synthetic only; entry refresh; error notice; invalid5 hidden');dom.window.close();
'''
    with tempfile.TemporaryDirectory(prefix='helper-native-masks-') as temp:
        d=Path(temp);src=d/'src';classes=d/'classes';classes.mkdir()
        for n,s in files.items():
            f=src/n;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(s)
        subprocess.run(['javac','-encoding','UTF-8','-cp',jar,'-d',str(classes),*[str(f) for f in src.rglob('*.java')],str(JAVA/'DigitOcr.java'),str(JAVA/'ProfileDb.java')],check=True)
        subprocess.run(['java','-Dstdout.encoding=UTF-8','-Dfile.encoding=UTF-8','-cp',str(classes)+os.pathsep+jar,'ru.doublejoy.asylumhelper.NativeMaskTest',str(FIXTURE),str(d)],check=True)
        (d/'test.js').write_text(js)
        subprocess.run(['node',str(d/'test.js'),str(d/'ui.json')],cwd=ROOT,check=True)

if __name__=='__main__':main()
