package ru.doublejoy.asylumhelper;
import java.io.*; import java.util.*; import javax.imageio.ImageIO; import java.awt.image.BufferedImage;
public class PlatesDump { public static void main(String[] a) throws Exception {
  StringBuilder sb=new StringBuilder("{");
  boolean first=true;
  for (String p: a) { BufferedImage im=ImageIO.read(new File(p)); int w=im.getWidth(),h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w);
    List<BuildingPlates.Target> t=BuildingPlates.plan(px,w,h);
    sb.append(first?"":",").append("\n\"").append(p).append("\":["); first=false;
    for (int i=0;i<t.size();i++){BuildingPlates.Target g=t.get(i); sb.append(i==0?"":",").append("["+g.x0+","+g.y0+","+g.x1+","+g.y1+","+(g.skip?1:0)+"]");}
    sb.append("]"); }
  sb.append("}"); System.out.println(sb); } }
