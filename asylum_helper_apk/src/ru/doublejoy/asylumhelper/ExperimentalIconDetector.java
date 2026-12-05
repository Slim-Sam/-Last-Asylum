package ru.doublejoy.asylumhelper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Experimental local 16x16 RGB MLP for one chart-icon candidate ONLY.
 * Output is diagnostic, NOT a confirmed UI object and NEVER a tap permission.
 * Uses no Android APIs, network, game/profile changes, or external runtime.
 */
final class ExperimentalIconDetector {
    static final String ASSET = "experimental_stats_icon.bin";
    static final String ASSET_SHA256 = "54a414cb7a93718218461d64c443f9f1b2cc15339979383549212758429aa82f";
    static final double THRESHOLD = .99;
    private static final int SIDE = 16, FEATURES = SIDE * SIDE * 3, HIDDEN = 32;
    private static final int FLOATS = FEATURES*HIDDEN + HIDDEN + HIDDEN + 1;
    private static final int MAX_DIM = 4096, MAX_PIXELS = 4_000_000, MAX_WINDOWS = 12000, MAX_CANDIDATES = 30;
    private static final String MAGIC = "LAICON01";
    private final float[] w0 = new float[FEATURES*HIDDEN], b0 = new float[HIDDEN], w1 = new float[HIDDEN];
    private float b1;

    static final class Candidate {
        final int x, y, side; final double score;
        Candidate(int x,int y,int side,double score) { this.x=x;this.y=y;this.side=side;this.score=score; }
    }
    static final class Result {
        final List<Candidate> candidates; final int windows; final boolean truncated;
        Result(List<Candidate> candidates,int windows,boolean truncated) {this.candidates=candidates;this.windows=windows;this.truncated=truncated;}
    }
    private ExperimentalIconDetector(byte[] bytes) throws IOException {
        if(bytes.length != 8 + FLOATS*4 || !sha(bytes).equals(ASSET_SHA256)) throw new IOException("Вес модели повреждён или не соответствует версии");
        ByteBuffer in=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<8;i++) if(in.get()!=(byte)MAGIC.charAt(i)) throw new IOException("Неверный формат модели");
        for(int i=0;i<w0.length;i++)w0[i]=number(in);
        for(int i=0;i<b0.length;i++)b0[i]=number(in);
        for(int i=0;i<w1.length;i++)w1[i]=number(in);
        b1=number(in);
    }
    static ExperimentalIconDetector load(InputStream input) throws IOException {
        if(input==null)throw new IOException("Модель недоступна");
        byte[] b;
        try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[8192];int n,total=0;
            while((n=in.read(buf))!=-1) { total+=n;if(total>8+FLOATS*4)throw new IOException("Модель слишком большая");out.write(buf,0,n); }
            b=out.toByteArray();
        }
        return new ExperimentalIconDetector(b);
    }
    private static float number(ByteBuffer b) throws IOException {
        float value=b.getFloat(); if(Float.isNaN(value)||Float.isInfinite(value))throw new IOException("Неверные веса модели"); return value;
    }
    private static String sha(byte[] bytes) throws IOException {
        try {byte[] digest=MessageDigest.getInstance("SHA-256").digest(bytes);StringBuilder s=new StringBuilder();for(byte b:digest)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
        catch(Exception e){throw new IOException("SHA-256 недоступен",e);}
    }
    /** Predict a preprocessed RGB patch, each channel in [0,1]. */
    double score(float[] patch) {
        if(patch==null || patch.length!=FEATURES)throw new IllegalArgumentException("Неверный размер фрагмента");
        float[] hidden=b0.clone();
        for(int i=0;i<FEATURES;i++) {
            float value=patch[i]; int off=i*HIDDEN;
            for(int j=0;j<HIDDEN;j++)hidden[j]+=value*w0[off+j];
        }
        float z=b1; for(int j=0;j<HIDDEN;j++)z+=Math.max(0f,hidden[j])*w1[j];
        return 1.0/(1.0+Math.exp(-z));
    }
    /** Pixels are ARGB row-major. Search top quarter at the same five exploratory scales. */
    Result scan(int width,int height,int[] pixels) throws IOException {
        if(width<64 || height<64 || width>MAX_DIM || height>MAX_DIM || (long)width*height>MAX_PIXELS
                || pixels==null || pixels.length!=(long)width*height) throw new IOException("Размер кадра не поддерживается");
        final double[] fractions={.055,.07,.085,.10,.115};
        int budget=0;
        for(double f:fractions) {
            int side=Math.max(4,(int)Math.rint(width*f)); int stride=Math.max(2,(int)Math.rint(side*.28));
            int ymax=Math.min(height-side,(int)Math.rint(height*.25)-side);
            if(ymax>=0 && width>=side)budget+=((width-side)/stride+1)*(ymax/stride+1);
        }
        if(budget==0 || budget>MAX_WINDOWS)throw new IOException("Геометрия кадра вне диапазона эксперимента");
        ArrayList<Candidate> candidates=new ArrayList<>();
        float[] patch=new float[FEATURES]; int visited=0;
        for(double f:fractions) {
            int side=Math.max(4,(int)Math.rint(width*f)); int stride=Math.max(2,(int)Math.rint(side*.28));
            int ymax=Math.min(height-side,(int)Math.rint(height*.25)-side);
            Filter filter=new Filter(side); int[] temp=new int[side*SIDE*3];
            for(int y=0;y<=ymax;y+=stride)for(int x=0;x<=width-side;x+=stride) {
                filter.patch(pixels,width,x,y,temp,patch); double p=score(patch); visited++;
                if(p>=THRESHOLD)candidates.add(new Candidate(x,y,side,p));
            }
        }
        Collections.sort(candidates,Comparator.comparingDouble((Candidate c)->c.score).reversed());
        ArrayList<Candidate> filtered=new ArrayList<>(); boolean truncated=false;
        for(Candidate c:candidates) {
            boolean overlaps=false;for(Candidate old:filtered)if(iou(c,old)>=.3){overlaps=true;break;}
            if(!overlaps) {if(filtered.size()>=MAX_CANDIDATES){truncated=true;break;} filtered.add(c);}
        }
        return new Result(Collections.unmodifiableList(filtered),visited,truncated);
    }
    /** Report candidates only; probabilities are not calibrated confidence or proof. */
    static String describe(Result result, int width, int height) {
        StringBuilder text=new StringBuilder("Экран и его состояние не подтверждены. Экспериментальная нейросеть ищет только возможный значок диаграммы в верхней четверти кадра ")
            .append(width).append("×").append(height).append(". Оценка не является гарантией; возможны ложные рамки. ");
        if(result.candidates.isEmpty()) text.append("Кандидатов не найдено (это не доказывает отсутствие значка).");
        else {
            text.append("Найдено кандидатов: ").append(result.candidates.size()).append(". Координаты на сохранённом снимке (лево, верх, право, низ): ");
            for(int i=0;i<result.candidates.size();i++) {
                Candidate c=result.candidates.get(i);
                text.append(String.format(Locale.ROOT,"#%d [%d,%d,%d,%d] оценка %.4f; ",i+1,c.x,c.y,c.x+c.side,c.y+c.side,c.score));
            }
            if(result.truncated)text.append("Список ограничен 30 рамками. ");
        }
        return text.toString();
    }
    private static double iou(Candidate a,Candidate b) {
        int w=Math.max(0,Math.min(a.x+a.side,b.x+b.side)-Math.max(a.x,b.x));
        int h=Math.max(0,Math.min(a.y+a.side,b.y+b.side)-Math.max(a.y,b.y));
        double intersection=w*h; return intersection/(a.side*a.side+b.side*b.side-intersection);
    }
    /** Separable bilinear reduction with antialiasing. Not Android Bitmap filtering. */
    static final class Filter {
        final int side; final int[][] indices=new int[SIDE][]; final double[][] weights=new double[SIDE][];
        Filter(int side) {
            this.side=side; double scale=(double)side/SIDE, radius=Math.max(1.0,scale);
            for(int out=0;out<SIDE;out++) {
                double center=(out+.5)*scale;
                int lo=Math.max(0,(int)Math.floor(center-radius+.5));
                int hi=Math.min(side,(int)Math.floor(center+radius+.5));
                indices[out]=new int[hi-lo];weights[out]=new double[hi-lo]; double total=0;
                for(int i=lo;i<hi;i++) {indices[out][i-lo]=i; double weight=Math.max(0,1.0-Math.abs((i+.5-center)/radius));weights[out][i-lo]=weight;total+=weight;}
                if(total>0)for(int j=0;j<weights[out].length;j++)weights[out][j]/=total;
            }
        }
        void patch(int[] src,int width,int x,int y,int[] temp,float[] out) {
            for(int row=0;row<side;row++)for(int ox=0;ox<SIDE;ox++) {
                double r=0,g=0,b=0;int[] ix=indices[ox];double[] w=weights[ox];int base=(y+row)*width+x;
                for(int k=0;k<ix.length;k++) {int c=src[base+ix[k]];r+=((c>>>16)&255)*w[k];g+=((c>>>8)&255)*w[k];b+=(c&255)*w[k];}
                int o=(row*SIDE+ox)*3;temp[o]=clamp(r);temp[o+1]=clamp(g);temp[o+2]=clamp(b);
            }
            for(int oy=0;oy<SIDE;oy++)for(int ox=0;ox<SIDE;ox++) {
                double r=0,g=0,b=0;int[] ix=indices[oy];double[] w=weights[oy];
                for(int k=0;k<ix.length;k++){int o=(ix[k]*SIDE+ox)*3;r+=temp[o]*w[k];g+=temp[o+1]*w[k];b+=temp[o+2]*w[k];}
                int i=(oy*SIDE+ox)*3;out[i]=clamp(r)/255f;out[i+1]=clamp(g)/255f;out[i+2]=clamp(b)/255f;
            }
        }
        private static int clamp(double value){return Math.max(0,Math.min(255,(int)Math.floor(value+.5)));}
    }
}
