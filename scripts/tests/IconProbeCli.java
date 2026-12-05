package ru.doublejoy.asylumhelper;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import javax.imageio.ImageIO;

/** JVM image adapter solely for tests, not Android code. */
public class IconProbeCli {
    public static void main(String[] args)throws Exception {
        ExperimentalIconDetector model=ExperimentalIconDetector.load(new FileInputStream(args[0]));
        BufferedImage im=ImageIO.read(new File(args[1]));
        if(im==null)throw new IllegalArgumentException("image unavailable");
        int w=im.getWidth(),h=im.getHeight();int[] pixels=im.getRGB(0,0,w,h,null,0,w);
        if(args.length>2) {
            int x=Integer.parseInt(args[2]),y=Integer.parseInt(args[3]),side=Integer.parseInt(args[4]);
            float[] patch=new float[768];new ExperimentalIconDetector.Filter(side).patch(pixels,w,x,y,new int[side*16*3],patch);
            System.out.printf(java.util.Locale.ROOT,"%.12f%n",model.score(patch));
            for(float f:patch)System.out.print(Math.round(f*255)+" ");
            System.out.println();return;
        }
        ExperimentalIconDetector.Result result=model.scan(w,h,pixels);
        System.out.printf("windows %d truncated %s%n",result.windows,result.truncated);
        for(ExperimentalIconDetector.Candidate c:result.candidates)
            System.out.printf(java.util.Locale.ROOT,"%d %d %d %.12f%n",c.x,c.y,c.side,c.score);
    }
}
