package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class HeroScreenTest {
    static void check(boolean v, String message) { if (!v) throw new AssertionError(message); }
    static Bitmap image(String p) throws Exception { return new Bitmap(ImageIO.read(new File(p))); }
    static BufferedImage screen(int count, int selected) {
        BufferedImage b = new BufferedImage(720, 1280, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g=b.createGraphics();
        for (int i=0; i<count; i++) {
            g.setColor(i==selected ? new java.awt.Color(200,205,215) : new java.awt.Color(70,80,95));
            g.fillRect(20+i*680/count,1250,680/count-12,29);
        }
        g.dispose(); return b;
    }
    public static void main(String[] args) throws Exception {
        check(HeroScreen.safeName("Марлена").equals("marlena") && HeroScreen.safeName("?").equals("unknown") && HeroScreen.safeName("Ёж").equals("ezh"),"safe names");
        check(Math.abs(DigitOcr.dist(new float[]{0,0},new float[]{.3f,.4f})-.7f)<.0001f,"fractional distances");
        BufferedImage raw=new BufferedImage(4,3,BufferedImage.TYPE_INT_RGB); raw.setRGB(2,1,0xffffff);
        DigitOcr.Mask m=DigitOcr.band(new Bitmap(raw),0,0,1,1,1);
        for(int y=0;y<3;y++) for(int x=0;x<4;x++) check(m.get(x,y)==(x==2&&y==1),"row-major Bitmap -> column-major mask");
        Bitmap blank=new Bitmap(new BufferedImage(720,1280,BufferedImage.TYPE_INT_RGB));
        check(HeroScreen.tabs(blank)==null && !HeroScreen.locked(blank) && HeroScreen.nextButton(blank)==null,"blank rejected");
        for(int n=2;n<=4;n++) for(int i=0;i<n;i++) {
            Bitmap b=new Bitmap(screen(n,i));int[][] t=HeroScreen.tabs(b);
            check(t!=null && t.length==n && HeroScreen.active(b,t)==i,"synthetic active tab "+n+"/"+i);
        }
        Bitmap ambiguous=new Bitmap(screen(3,-1));check(HeroScreen.active(ambiguous,HeroScreen.tabs(ambiguous))==-1,"no active tab");
        if(args.length==41) {
            for(int i=1;i<=40;i++) {
                Bitmap b=image(args[i]); int[][] t=HeroScreen.tabs(b);
                check(t!=null && HeroScreen.active(b,t)==0,"step "+(i+1)+" active characteristics");
                check(HeroScreen.locked(b)==(i>=25),"step "+(i+1)+" locked marker");
                check(t.length==(i>=28?2:(i==1||i==3||i==6||i==7?4:3)),"step "+(i+1)+" tab count");
                BufferedImage enlarged = new BufferedImage(720,1280,BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = enlarged.createGraphics();
                g.drawImage(ImageIO.read(new File(args[i])),0,0,720,1280,null);g.dispose();
                check((HeroScreen.nextButton(new Bitmap(enlarged)) != null) == (i<31),"step "+(i+1)+" next arrow");
            }
            String[] powers={"4454627","4292807","3730343","3598589","3247993","2823880"};
            for(int i=0;i<powers.length;i++) {
                Bitmap b=image(args[i+1]);float[] reject=new float[1];
                String actual=DigitOcr.read(b,.40f,.544f,.75f,.578f,0,reject);
                check(actual.equals(powers[i])&&reject[0]<=DigitOcr.GOLD_REJECT,"power sample "+(i+2)+": "+actual);
            }
            System.out.println("Archive: 40 cards classified; six power crops read. Not a full route or Android test.");
        }
        System.out.println("OK OCR mask/distance; active and ambiguous tabs; empty screen");
    }
}
