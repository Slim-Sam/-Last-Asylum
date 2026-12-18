#!/usr/bin/env python3
"""Actual teacher start/end with visibility owners and deterministic JVM doubles, not Android."""
from pathlib import Path
import shutil, subprocess, tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'asylum_helper_apk/src/ru/doublejoy/asylumhelper/OverlayService.java').read_text()
a=s.index('    private void finishTeaching(');b=s.index('    /** Меню «Авто»:',a)
methods=s[a:b]
code='''package ru.doublejoy.asylumhelper;
import java.util.*;
class View {static final int VISIBLE=0,INVISIBLE=4,GONE=8;int visibility=VISIBLE;void setVisibility(int v){visibility=v;}}
class AutoRoute {static class Teacher {static boolean accept=true;final Runnable done;Teacher(Object c,String n,String k,Runnable r){done=r;}boolean start(){return accept;}void finish(){done.run();}}}
class OverlayService {static OverlayService instance;View root=new View();AutoRoute.Teacher teacher;final Set<Object> visibilityOwners=Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());final Object visibilityLock=new Object();
 String captureKey(){return "heroes";}void render(){if(teacher!=null)root.setVisibility(View.GONE);}void hide(Object o){visibilityOwners.add(o);root.setVisibility(View.INVISIBLE);}void release(Object o){visibilityOwners.remove(o);if(visibilityOwners.isEmpty())root.setVisibility(View.VISIBLE);}void start(String name){startTeaching(name);}
''' + methods + '''
}
class TeacherVisibilityTest {static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}public static void main(String[]a){
 OverlayService s=new OverlayService();OverlayService.instance=s;s.start("x");AutoRoute.Teacher t=s.teacher;Object capture=new Object();s.hide(capture);t.finish();
 ok(s.root.visibility!=View.VISIBLE&&s.teacher==null,"teacher completion must not show a capture-owned hide");s.release(capture);ok(s.root.visibility==View.VISIBLE,"capture releases normally");
 s.start("x");t=s.teacher;t.finish();ok(s.root.visibility==View.VISIBLE&&s.teacher==null,"normal finish shows controls");
 AutoRoute.Teacher stale=t;s.start("new");AutoRoute.Teacher current=s.teacher;stale.finish();ok(s.teacher==current&&s.root.visibility==View.GONE,"late callback cannot stop new teacher");current.finish();
 AutoRoute.Teacher.accept=false;s.hide(capture);s.start("failure");ok(s.teacher==null&&s.root.visibility!=View.VISIBLE,"failed start cannot reveal another owner's hide");s.release(capture);s.start("failure");ok(s.teacher==null&&s.root.visibility==View.VISIBLE,"failed start restores controls without owners");AutoRoute.Teacher.accept=true;
 s.start("old");t=s.teacher;OverlayService replacement=new OverlayService();OverlayService.instance=replacement;replacement.start("replacement");current=replacement.teacher;t.finish();ok(replacement.teacher==current&&replacement.root.visibility==View.GONE,"old instance callback cannot affect replacement");
 System.out.println("PASS actual teacher visibility: capture owner, normal/failure, stale teacher and replacement instance");}}
'''
with tempfile.TemporaryDirectory(prefix='teacher-visibility-') as t:
 p=Path(t);f=p/'ru/doublejoy/asylumhelper/Test.java';f.parent.mkdir(parents=True);f.write_text(code)
 subprocess.run([shutil.which('javac'),'-encoding','UTF-8','-d',str(p/'classes'),str(f)],check=True)
 subprocess.run([shutil.which('java'),'-cp',str(p/'classes'),'ru.doublejoy.asylumhelper.TeacherVisibilityTest'],check=True)
