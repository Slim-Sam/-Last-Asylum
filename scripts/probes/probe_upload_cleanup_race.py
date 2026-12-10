#!/usr/bin/env python3
"""Regression for the former cleanup path-replacement race.

Usage: python3 scripts/probes/probe_upload_cleanup_race.py /path/to/org-json.jar
Compiles the actual uploader with one injected hook immediately after SHA-256:
the hook atomically replaces the hashed test file. No Android or GitHub access.
Exit 0 means the replacement survived (safe); exit nonzero reproduces data loss.
This artificially scheduled replacement does not establish Android reachability.
"""
from pathlib import Path
import subprocess, sys, tempfile
root=Path(__file__).resolve().parents[2]
if len(sys.argv)!=2: raise SystemExit(__doc__)
runner=(root/'scripts/test_helper_upload.py').read_text()
runner=runner.replace('repo = Path(__file__).resolve().parents[1]',f'repo = Path({str(root)!r})')
original=(root/'scripts/tests/UploadTest.java').read_text()
hook=''' static boolean raceInjected;
 static void replaceAfterHash(File f)throws Exception {if(f.getName().equals("race.jpg") && !raceInjected){raceInjected=true;java.nio.file.Path p=f.toPath().resolveSibling("race.jpg.tmp");Files.write(p,new byte[]{9,9,9});Files.move(p,f.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}}
 static boolean containsRace(File d)throws Exception{File[] files=d.listFiles();if(files==null)return false;for(File f:files){if(f.isDirectory()&&containsRace(f))return true;if(f.isFile()&&Arrays.equals(Files.readAllBytes(f.toPath()),new byte[]{9,9,9}))return true;}return false;}
 static String sha256File(File f)throws Exception{byte[] bytes=MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f.toPath()));StringBuilder b=new StringBuilder();for(byte x:bytes)b.append(String.format("%02x",x&255));return b.toString();}
'''
assert original.count(' static String sha(byte[] b)throws Exception')==1
original=original.replace(' static String sha(byte[] b)throws Exception',hook+' static String sha(byte[] b)throws Exception')
needle='''   File d=Files.createTempDirectory("uploadtest").toFile();C c=new C(d);'''
addition='''
   File race=new File(d,"race.jpg");Files.write(race.toPath(),new byte[]{1,2,3});
   c.getSharedPreferences("helper_uploaded_files",0).edit().putString("verified_route","private_v2").putString("verified",new JSONObject().put("race.jpg",sha256File(race)).toString()).commit();
   java.lang.reflect.Method clean=ProfileUploader.class.getDeclaredMethod("cleanup",File.class,android.content.SharedPreferences.class);clean.setAccessible(true);clean.invoke(null,d,c.getSharedPreferences("helper_uploaded_files",0));
   check(containsRace(d),"replacement after hash must never be deleted, even if renamed for recovery");
   for(File f:d.listFiles())if(f.isFile()&&Arrays.equals(Files.readAllBytes(f.toPath()),new byte[]{9,9,9}))f.delete(); // test fixture only

'''
assert original.count(needle)==1
original=original.replace(needle,needle+addition)
needle='''    assert text.count("https://api.github.com") >= 2'''
inject='''    needle='return hex(d.digest());}'
    assert text.count(needle)==1
    text=text.replace(needle,'String result=hex(d.digest());UploadTest.replaceAfterHash(f);return result;}')
'''
assert runner.count(needle)==1
runner=runner.replace(needle,inject+needle)
with tempfile.TemporaryDirectory(prefix='upload-cleanup-probe-') as tmp:
 p=Path(tmp); test=p/'UploadTest.java';test.write_text(original)
 needle="(repo / 'scripts/tests/UploadTest.java').read_text(encoding='utf-8')"
 assert runner.count(needle)==1
 runner=runner.replace(needle,f'Path({str(test)!r}).read_text(encoding="utf-8")')
 script=p/'run.py';script.write_text(runner)
 sys.exit(subprocess.run([sys.executable,str(script),sys.argv[1]]).returncode)
