package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.Files;

/** Exact production CnnOps/SceneUiCnn FP16 loading and dynamic forward parity.
 * The Python runner supplies raw RGB plus expected probabilities from quantized
 * JAX inference. This is not an Android or successful hero-route acceptance test.
 */
public class SceneMultiscaleExportTest {
    public static void main(String[] args) throws Exception {
        SceneUiCnn model = SceneUiCnn.fromBytes(Files.readAllBytes(new File(args[0]).toPath()));
        float maximum = 0; int count;
        try (DataInputStream input = new DataInputStream(new FileInputStream(args[1]))) {
            count = input.readInt();
            for (int n = 0; n < count; n++) {
                String tag = input.readUTF();
                int width = input.readInt(), w = input.readInt(), h = input.readInt();
                int[] pixels = new int[w*h];
                for (int i = 0; i < pixels.length; i++)
                    pixels[i] = 0xff000000 | input.readUnsignedByte()<<16 | input.readUnsignedByte()<<8 | input.readUnsignedByte();
                Bitmap bitmap = new Bitmap(w,h,pixels);
                SceneUiCnn.SceneResult result = model.forwardCoordInput(
                    SceneUiCnn.makeCoordConvInput(bitmap,width),false,false,width);
                for (int j = 0; j < 19; j++) {
                    float expected = input.readFloat();
                    float actual = j < 13 ? result.sceneProbs[j] : result.flagProbs[j-13];
                    float delta = Math.abs(expected-actual);
                    if (!Float.isFinite(actual) || delta > .00005f)
                        throw new AssertionError(tag+" width="+width+" output="+j+" expected="+expected+" actual="+actual);
                    maximum = Math.max(maximum,delta);
                }
                for (java.util.List<SceneUiCnn.UiBox> boxes : result.boxesByClass.values())
                    for (SceneUiCnn.UiBox box : boxes)
                        if (box.x0<0 || box.y0<0 || box.x1>1 || box.y1>1 || box.x0>box.x1 || box.y0>box.y1)
                            throw new AssertionError("Invalid normalized box: "+tag);
                bitmap.recycle();
            }
            if (input.read()!=-1) throw new AssertionError("Trailing parity data");
        }
        System.out.println("PASS Java FP16 export parity: cases="+count+" max_probability_error="+maximum+" normalized_boxes=true");
    }
}
