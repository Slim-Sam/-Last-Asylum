package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.util.ArrayList;

/** Консервативная проверка вкладок карточки: при сомнении автопроход должен остановиться. */
final class HeroScreen {
    private HeroScreen() {}
    /** Имя файла должно удовлетворять формату категории CaptureService. */
    static String safeName(String name) {
        if (name == null || name.isEmpty() || "?".equals(name)) return "unknown";
        String alphabet = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя";
        String[] latin = {"a","b","v","g","d","e","e","zh","z","i","y","k","l","m","n","o","p","r","s","t","u","f","h","ts","ch","sh","sch","","y","","e","yu","ya"};
        StringBuilder out = new StringBuilder();
        for (char c : name.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            int i = alphabet.indexOf(c);
            if (i >= 0) out.append(latin[i]);
            else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) out.append(c);
        }
        if (out.length() == 0) return "unknown";
        return out.substring(0, Math.min(30, out.length()));
    }
    private static boolean light(int c) {
        int r=(c>>16)&255,g=(c>>8)&255,b=c&255;
        return r>150 && g>155 && b>165 && Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))<60;
    }
    private static boolean button(int c) {
        int r=(c>>16)&255,g=(c>>8)&255,b=c&255;
        return (r>45&&r<105&&g>50&&g<115&&b>65&&b<140)||light(c);
    }
    /** Границы кнопок в нижней полосе. Возвращает null при неоднозначном экране. */
    static int[][] tabs(Bitmap bm) {
        if(bm==null)return null;
        int w=bm.getWidth(),h=bm.getHeight();
        int y0=Math.round(.982f*h),y1=Math.min(h,Math.round(.998f*h));
        if(w<20||y1<=y0)return null;
        int[] pixels=new int[w*(y1-y0)];bm.getPixels(pixels,0,w,0,y0,w,y1-y0);
        ArrayList<int[]> cols=new ArrayList<>();int start=-1;
        for(int x=0;x<=w;x++){
            int n=0;
            if(x<w)for(int y=0;y<y1-y0;y++)if(button(pixels[y*w+x]))n++;
            boolean on=x<w&&n*100 >= (y1-y0)*65;
            if(on&&start<0)start=x;
            if(!on&&start>=0){if(x-start>=Math.round(.11f*w))cols.add(new int[]{start,x});start=-1;}
        }
        if(cols.size()<2||cols.size()>4)return null;
        for(int[] c:cols){float size=(c[1]-c[0])/(float)w;if(size<.11f||size>.50f)return null;}
        return cols.toArray(new int[0][]);
    }
    /** Номер активной вкладки, -1 если уверенно не определена. */
    static int active(Bitmap bm,int[][] cols) {
        if(bm==null||cols==null)return -1;
        int w=bm.getWidth(),h=bm.getHeight(),y0=Math.round(.982f*h),y1=Math.min(h,Math.round(.998f*h));
        if(y1<=y0)return -1;
        int[] pixels=new int[w*(y1-y0)];bm.getPixels(pixels,0,w,0,y0,w,y1-y0);
        int active=-1;
        for(int i=0;i<cols.length;i++){
            int width=cols[i][1]-cols[i][0];int a=cols[i][0]+width/4,b=cols[i][1]-width/4;
            if(a<0||b>w||b<=a)return -1;
            int n=0;for(int y=0;y<y1-y0;y++)for(int x=a;x<b;x++)if(light(pixels[y*w+x]))n++;
            int total=(b-a)*(y1-y0);
            if(n*100>=total*70){if(active>=0)return -1;active=i;}
        }
        return active;
    }
    /** Positive loading-placeholder evidence, NOT a general portrait confidence test.
     * A blue/grey, low-detail silhouette must never be classified as a real hero.
     * False positives only cause bounded waits/STOP; never select another identity. */
    static boolean loadingPortrait(Bitmap bm) {
        if(bm==null || bm.getWidth()<100 || bm.getHeight()<200)return false;
        int w=bm.getWidth(),h=bm.getHeight();
        int x0=Math.round(.40f*w),x1=Math.round(.60f*w);
        int y0=Math.round(.20f*h),y1=Math.round(.40f*h);
        int[] px=new int[(x1-x0)*(y1-y0)];
        bm.getPixels(px,0,x1-x0,x0,y0,x1-x0,y1-y0);
        int blue=0;int[] lo={255,255,255},hi={0,0,0};
        for(int c:px){int r=(c>>16)&255,g=(c>>8)&255,b=c&255;
            if(g-r>=20 && b-g>=8 && r>=45 && b<=215)blue++;
            int[] rgb={r,g,b};for(int i=0;i<3;i++){lo[i]=Math.min(lo[i],rgb[i]);hi[i]=Math.max(hi[i],rgb[i]);}
        }
        return blue>=px.length*.95f && hi[0]-lo[0]<=80 && hi[1]-lo[1]<=80 && hi[2]-lo[2]<=80;
    }

    /** Цвет буквы редкости: 0 = UR (золото), 1 = SSR (малиновый), 2 = SR (голубой), -1 = другое. */
    static int rarityLetterClass(int c) {
        int r=(c>>16)&255,g=(c>>8)&255,b=c&255;
        int mx=Math.max(r,Math.max(g,b)),mn=Math.min(r,Math.min(g,b)),d=mx-mn;
        if(mx<140 || d*100<mx*45)return -1;
        float h;
        if(mx==r){h=60f*(g-b)/d;if(h<0)h+=360f;}
        else if(mx==g)h=60f*(b-r)/d+120f;
        else h=60f*(r-g)/d+240f;
        if(h>=35f&&h<=60f)return 0;
        if(h>=285f&&h<=335f)return 1;
        if(h>=180f&&h<=205f)return 2;
        return -1;
    }

    /** Надпись редкости «UR / SSR / SR» в левом верхнем углу карточки героя.
     * Только для показа (иконка после возвышения); правила обхода по-прежнему берут
     * редкость из HeroIdCnn. Вызывать только на уже опознанной карточке:
     * на списке героев золотая рамка первой плитки тоже даёт «UR». null — не уверены. */
    static String cardRarityBadge(Bitmap bm) {
        if(bm==null||bm.getWidth()<100||bm.getHeight()<200)return null;
        int w=bm.getWidth(),h=bm.getHeight();
        int x0=Math.round(.02f*w),x1=Math.round(.21f*w),y0=Math.round(.08f*h),y1=Math.round(.24f*h);
        int W=x1-x0,H=y1-y0;
        if(W<=0||H<=0)return null;
        int[] px=new int[W*H];bm.getPixels(px,0,W,x0,y0,W,H);
        int[][] rows=new int[H][3];
        for(int y=0;y<H;y++)for(int x=0;x<W;x++){int k=rarityLetterClass(px[y*W+x]);if(k>=0)rows[y][k]++;}
        int thr=Math.max(2,Math.round(.02f*w));
        int bestN=-1,bestK=-1,bestS=0,bestE=0,bestO=0;
        for(int k=0;k<3;k++){
            int y=0;
            while(y<H){
                if(rows[y][k]<thr){y++;continue;}
                int s=y,n=0,o=0;
                while(y<H&&rows[y][k]>=thr){n+=rows[y][k];for(int j=0;j<3;j++)if(j!=k)o+=rows[y][j];y++;}
                if(n>bestN){bestN=n;bestK=k;bestS=s;bestE=y;bestO=o;}
            }
        }
        if(bestK<0)return null;
        float bandH=(bestE-bestS)/(float)w;
        if((long)bestN*1000L<4L*w*w||bestN<4*bestO||bandH<.035f||bandH>.11f)return null;
        return bestK==0?"UR":(bestK==1?"SSR":"SR");
    }

    static float[] nextButton(Bitmap bm) {
            int W = bm.getWidth(), H = bm.getHeight();
            int X0 = Math.round(0.900f * W), X1 = Math.round(0.960f * W);
            int Y0 = Math.round(0.45f * H), Y1 = Math.round(0.505f * H);
            int[] buf = new int[(X1 - X0) * (Y1 - Y0)];
            bm.getPixels(buf, 0, X1 - X0, X0, Y0, X1 - X0, Y1 - Y0);
            int minX = -1, maxX = -1, minY = -1, maxY = -1, n = 0;
            for (int i = 0; i < buf.length; i++) {
                int c = buf[i];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int mn = Math.min(r, Math.min(g, b)), mx = Math.max(r, Math.max(g, b));
                if (r >= 170 && g >= 170 && b >= 170 && mx - mn <= 60) {
                    int x = X0 + i % (X1 - X0), y = Y0 + i / (X1 - X0);
                    if (minX < 0 || x < minX) minX = x;
                    if (maxX < x) maxX = x;
                    if (minY < 0 || y < minY) minY = y;
                    if (maxY < y) maxY = y;
                    n++;
                }
            }
            int bw = maxX - minX + 1, bh = maxY - minY + 1;
            if (n < W * (long) H / 8500 || bw < .025f * W || bw > .055f * W || bh < .02f * H || bh > .045f * H
                    || minX <= X0 || maxX >= X1 - 1 || minY <= Y0 || maxY >= Y1 - 1) return blueChevron(buf, W, H, X0, X1, Y0, Y1);
            return new float[]{(minX + maxX) / (2f * W), (minY + maxY) / (2f * H)};
        }

    /** Finding 36 fallback: the game's «>» is light blue-white (b−r ≈ 37 on 13.12 frames), while a white
     * object of the hero art may touch it (Джокер's playing card: grey-white, b−r ≈ −7) and push the
     * plain white box out of the window. Only the blue-white pixels, the same size/edge limits, plus a
     * chevron profile: the right edge reaches its maximum in the middle third and recedes to the top and
     * bottom. Used only when the plain check failed; a missing arrow (last hero) stays null. */
    private static float[] blueChevron(int[] buf, int W, int H, int X0, int X1, int Y0, int Y1) {
        int ww = X1 - X0, hh = Y1 - Y0, minX = -1, maxX = -1, minY = -1, maxY = -1, n = 0;
        int[] right = new int[hh];
        java.util.Arrays.fill(right, -1);
        for (int i = 0; i < buf.length; i++) {
            int c = buf[i], r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            if (r < 170 || g < 170 || b < 170 || b - r < 15 || b - r > 80) continue;
            int x = X0 + i % ww, y = i / ww;
            if (minX < 0 || x < minX) minX = x;
            if (maxX < x) maxX = x;
            if (minY < 0 || y < minY) minY = y;
            if (maxY < y) maxY = y;
            if (right[y] < x) right[y] = x;
            n++;
        }
        if (n == 0) return null;
        int bw = maxX - minX + 1, bh = maxY - minY + 1;
        if (n < W * (long) H / 8500 || bw < .025f * W || bw > .055f * W || bh < .02f * H || bh > .045f * H
                || minX <= X0 || maxX >= X1 - 1 || minY <= 0 || maxY >= hh - 1) return null;
        int peak = -1;
        for (int y = minY; y <= maxY; y++) if (right[y] == maxX) { peak = y; break; }
        if (peak < minY + bh / 3 || peak > maxY - bh / 3) return null;
        int top = -1, bottom = -1;
        for (int y = minY; y < minY + Math.max(1, bh / 6); y++) top = Math.max(top, right[y]);
        for (int y = maxY; y > maxY - Math.max(1, bh / 6); y--) bottom = Math.max(bottom, right[y]);
        if (top < 0 || bottom < 0 || maxX - top < .35f * bw || maxX - bottom < .35f * bw) return null;
        return new float[]{(minX + maxX) / (2f * W), (Y0 + (minY + maxY) / 2f) / H};
    }

    /** Предупреждение на случай, когда кадр пришёл раньше скрытия плашки. */
    static boolean helperOverlay(Bitmap bm) {
        if(bm==null)return false;
        int w=bm.getWidth(),h=bm.getHeight(),x0=Math.round(.20f*w),x1=Math.round(.75f*w),y0=Math.round(.015f*h),y1=Math.round(.08f*h);
        int ww=x1-x0,hh=y1-y0;if(ww<=0||hh<=0)return false;
        int[] p=new int[ww*hh];bm.getPixels(p,0,ww,x0,y0,ww,hh);int n=0;
        for(int c:p){int r=(c>>16)&255,g=(c>>8)&255,b=c&255;if(r>70&&r<180&&g<100&&b>150&&b>r+25)n++;}
        return n*100>p.length*20;
    }

    // Moved from RuTextOcrCnn (unchanged, pixel-only) so SceneUiCnn can check the news ticker in builds and
    // parity tests that compile the scene model without the OCR class. RuTextOcrCnn delegates here.
    /** Positive scrolling-banner text evidence. A dark card header alone is NOT
     * a banner (notably clean awakening cards). Keep legacy OCR veto separate. */
    static boolean hasScrollingTopBanner(Bitmap bm) {
        if(bm==null)return false;
        if(hasTallTickerRules(bm))return true;
        if(!hasTopBannerOcclusion(bm))return false;
        int w=bm.getWidth(),h=bm.getHeight(),rows=0;
        // Finding 34: on 20:9 (720x1560) the ticker text sits at y≈0.100–0.110, below the 16:9 band,
        // so it was never seen there (13.12: Луи skill tab, roster). Taller frames scan to 0.125.
        boolean is169=(w/(float)h)>0.51f;
        int y0=Math.round(.03f*h),height=Math.round((is169?.10f:.125f)*h)-y0;
        int[] pixels=new int[w*height];bm.getPixels(pixels,0,w,0,y0,w,height);
        for(int y=0;y<height;y++) {
            int[] bands=new int[12];
            for(int x=0;x<w;x++) {
                int c=pixels[y*w+x],r=(c>>16)&255,g=(c>>8)&255,b=c&255;
                if(Math.min(r,Math.min(g,b))>=165 && Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))<=50)
                    bands[Math.min(11,x*12/w)]++;
            }
            int count=0,left=0,right=0;
            for(int k=0;k<12;k++)if(bands[k]>=Math.max(2,w/240)) {
                count++;if(k<3)left++;if(k>=9)right++;
            }
            if(count>=7 && left>0 && right>0)rows++;
        }
        return rows>=Math.max(2,h/500);
    }

    /** Finding 34, 20:9 only: the ticker strip is framed by two thin full-width gold rules
     * (13.12 phone, 720x1560: y≈0.084 and ≈0.120). The text may only
     * be entering from the right, and the translucent strip need not pass the dark-patch gate.
     * 124 frames of the 13.12 20:9 reports: all 14 strips found, no other frame (cards, dialogs, lists, map, city);
     * 459 archived 20:9 scans: only the 14 real tickers (Клэр/Синтия gear, 02.12). */
    static boolean hasTallTickerRules(Bitmap bm) {
        int w=bm.getWidth(),h=bm.getHeight();
        if(w<64 || h<64)return false;
        // Отчёт 1.0.70 (BlueStacks 720x1280, 15.12): на 16:9 та же полоса выше — рамки y≈46/104 (0.036h/0.081h),
        // текст часто только въезжает справа, и тогда HUD города не подтверждался («Назад» на городе, стоп Храма).
        // 408 кадров 16:9 из архива: найдены только 11 настоящих бегущих строк, других срабатываний нет.
        boolean is169=(w/(float)h)>0.51f;
        int y0=Math.round((is169?.02f:.06f)*h),y1=Math.round((is169?.12f:.14f)*h),x0=Math.round(.02f*w),x1=Math.round(.98f*w),n=x1-x0;
        int[] row=new int[n];float[] frac=new float[y1-y0];
        for(int y=y0;y<y1;y++) {
            bm.getPixels(row,0,n,x0,y,n,1);int gold=0;
            for(int c:row){int r=(c>>16)&255,g=(c>>8)&255,b=c&255;if(r>=150&&g>=110&&b<=120&&r-b>=60)gold++;}
            frac[y-y0]=gold/(float)n;
        }
        // One rule clearly golden (≥0.45; real strips 0.57–0.66, other frames ≤0.22) and its partner
        // at the strip height at least 0.20 (a portrait may cover part of it: 0.24–0.55 observed); the
        // strip between them is dark, not gold (a solid gold panel, e.g. the research lab, is not a ticker).
        int minGap=Math.round(.028f*h),maxGap=Math.round(.048f*h);
        for(int a=0;a<frac.length;a++)
            for(int b=a+minGap;b<=Math.min(frac.length-1,a+maxGap);b++)
                if(Math.max(frac[a],frac[b])>=.45f && Math.min(frac[a],frac[b])>=.20f && frac[(a+b)/2]<.10f)return true;
        return false;
    }

    static boolean hasTopBannerOcclusion(Bitmap bm) {
        int w = bm.getWidth();
        int h = bm.getHeight();
        int y0 = (int) (0.015f * h);
        int y1 = (int) (0.125f * h);
        if (y1 <= y0 + 4) return false;
        int lx0 = (int) (0.15f * w), lw = Math.max(1, (int) (0.25f * w) - lx0);
        int rx0 = (int) (0.75f * w), rw = Math.max(1, (int) (0.85f * w) - rx0);
        int bh = y1 - y0;
        int[] lBuf = new int[lw * bh];
        int[] rBuf = new int[rw * bh];
        bm.getPixels(lBuf, 0, lw, lx0, y0, lw, bh);
        bm.getPixels(rBuf, 0, rw, rx0, y0, rw, bh);

        int darkRows = 0;
        for (int ry = 0; ry < bh; ry++) {
            float lSum = 0f;
            for (int x = 0; x < lw; x++) {
                int c = lBuf[ry * lw + x];
                lSum += (((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255)) / 3f;
            }
            float rSum = 0f;
            for (int x = 0; x < rw; x++) {
                int c = rBuf[ry * rw + x];
                rSum += (((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255)) / 3f;
            }
            if ((lSum / lw) < 84f && (rSum / rw) < 84f) darkRows++;
        }
        return darkRows >= Math.max(8, (int) (0.22f * bh));
    }
}
