package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import android.content.Context;
import java.io.*;
import java.util.*;

/** Finding 38 on recorded report JPEGs: roster tiles and hero cards through the shipped HeroIdCnn. */
public class HeroIdLouisTest {
    static File dir;
    static HeroIdCnn hero;
    static void ok(boolean b,String why){if(!b)throw new AssertionError(why);System.out.println("OK  "+why);}
    static Bitmap load(String n)throws Exception{try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(dir,n+".raw"))))){int w=in.readInt(),h=in.readInt();int[] p=new int[w*h];for(int i=0;i<p.length;i++)p[i]=0xff000000|in.readUnsignedByte()<<16|in.readUnsignedByte()<<8|in.readUnsignedByte();return new Bitmap(w,h,p);}}
    /** Names of the scan in reading order (the scan sorts rows, then columns). */
    static List<String> names(String frame){
        List<String> r=new ArrayList<>();
        try{for(HeroIdCnn.GridDetection d:hero.scanHeroListGrid(load(frame),.78f))r.add(d.match.nameRu);}catch(Exception e){throw new RuntimeException(e);}
        return r;
    }
    static void roster(String frame,String expected,String why){
        List<String> got=names(frame),want=Arrays.asList(expected.split(","));
        System.out.println("    "+frame+": "+got);
        ok(got.equals(want),why);
    }
    static void card(String frame,String name,float min){
        HeroIdCnn.HeroMatch m;
        try{m=hero.identifyPersonalCard(load(frame));}catch(Exception e){throw new RuntimeException(e);}
        System.out.println(String.format("    %s: %s %.3f",frame,m.nameRu,m.confidence));
        ok(m.nameRu.equals(name)&&m.confidence>=min,frame+": card portrait = «"+name+"» (≥ "+min+")");
    }
    public static void main(String[] a)throws Exception{
        Context c=new Context(new File(a[0]));hero=HeroIdCnn.get(c);dir=new File(a[1]);

        // 1. 13.12 roster (power order), every visible tile named as the walk later confirmed on the cards.
        String top="Марлена,Даскал,Артур,Зоя,Харпер,Синтия,Красная Леди,Анни,Шэдоу,Клэр,Луи,Джокер,Ульфрид,Белла,Люциус,Хастар";
        roster("top62_01",top,"b5939146 (1.0.62, hold-out session): Луи is «Луи», the real Анни stays «Анни», all 16 tiles right");
        roster("roster_top_01",top,"3c5e9692 (1.0.61): the same 16 tiles");
        List<String> scrolled=names("top62_02");
        System.out.println("    top62_02: "+scrolled);
        ok(scrolled.contains("Луи")&&!scrolled.contains("Анни")&&scrolled.indexOf("Луи")==scrolled.indexOf("Клэр")+1
            &&scrolled.indexOf("Джокер")==scrolled.indexOf("Луи")+1,"b5939146 scrolled: «Луи» between Клэр and Джокер, no «Анни» on screen");

        // 2. 16:9 phone, Луи after Джокер — a layout the training rule never marked; the walk confirmed Луи there.
        roster("roster169_1aae9a2b_002","Марлена,Даскал,Артур,Зоя,Харпер,Синтия,Анни,Клэр,Красная Леди,Шэдоу,Джокер,Луи",
            "1aae9a2b (16:9): Луи recognized in its other position, Анни unchanged");
        roster("roster169_a3d55f7e_002","Красная Леди,Шэдоу,Джокер,Луи,Ульфрид,Белла,Люциус,Хастар,Селия,Гриффит,Эш,Стеллар",
            "a3d55f7e (16:9, scrolled): Луи recognized");

        // 3. Before Луи was owned: nothing becomes «Луи».
        roster("roster_ec0ade5c_005","Марлена,Даскал,Артур,Зоя,Харпер,Синтия,Анни,Клэр,Красная Леди,Шэдоу,Джокер,Ульфрид,Белла,Люциус,Гриффит,Хастар",
            "ec0ade5c (earlier roster): all 16 tiles as before, the real Анни is «Анни»");

        // 4. Card portraits (identifyPersonalCard) keep their identity and the engine thresholds (.85/.90/.92).
        card("kler_skill_204","Клэр",.92f);
        card("louis_stats_b5939146_019","Луи",.92f);
        card("joker_stats_b5939146_020","Джокер",.92f);
        card("marlena_skill_71498a49_001","Марлена",.92f);
        card("louis_223","Луи",.85f);
        card("city_88a16978_001","UNKNOWN",.90f);
    }
}
