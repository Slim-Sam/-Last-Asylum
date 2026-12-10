#!/usr/bin/env python3
"""Known-negative Player race probe; nonzero means an old task cancels a newer touch lease.

Uses actual AutoRoute.Player and deterministic queues. A new gesture is represented
by a stubbed passTouches(true), not an Android gesture or proof of real reachability.
"""
from pathlib import Path
import subprocess, sys, tempfile
root=Path(__file__).resolve().parents[2]
s=(root/'scripts/test_recorded_route_safety.py').read_text()
s=s.replace('ROOT = Path(__file__).resolve().parents[1]',f'ROOT = Path({str(root)!r})')
needle='class OverlayService {static void passTouches(boolean v){}}'
assert s.count(needle)==1
s=s.replace(needle,'class OverlayService {static boolean pass;static void passTouches(boolean v){pass=v;}}')
needle='void run(){int n=0;while(!q.isEmpty())'
assert s.count(needle)==1
s=s.replace(needle,'void one(){Entry e=q.remove();now=e.at;e.r.run();}void run(){int n=0;while(!q.isEmpty())')
needle=' public static void main(String[] a)throws Exception {String valid='
insert=''' static void staleRelease()throws Exception {
  AutoRoute.main=new Handler();AutoTapService.fg="game";CaptureService.switchOnThumb=false;CaptureService.thumb=new byte[648];
  JSONObject step=new JSONObject().put("type","tap").put("thumb",Base64.getEncoder().encodeToString(new byte[648])).put("x0",.2).put("x1",.2).put("y0",.2).put("y1",.2);
  AutoRoute.Player old=new AutoRoute.Player(new Context(),new JSONArray().put(new JSONObject().put("steps",new JSONArray().put(step))),new AutoRoute.Player.Listener(){public void changed(){}public void ended(String m,int n){}});
  old.start();AutoRoute.main.one();AutoRoute.main.one();ok(OverlayService.pass,"old player armed touch passthrough");
  old.stop("stop");OverlayService.passTouches(true); // Simulate the next operation taking ownership.
  AutoRoute.main.one();ok(OverlayService.pass,"stale stopped player must not release next operation's passthrough");
 }
'''
assert s.count(needle)==1
s=s.replace(needle,insert+needle).replace('for(String type:new String[]{"tap","swipe","back","shot"})race(type,true,false);','staleRelease();for(String type:new String[]{"tap","swipe","back","shot"})race(type,true,false);')
with tempfile.TemporaryDirectory(prefix='stale-release-probe-') as tmp:
 p=Path(tmp)/'run.py';p.write_text(s);sys.exit(subprocess.run([sys.executable,str(p)]).returncode)
