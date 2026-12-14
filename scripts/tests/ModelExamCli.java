package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** Тот же экзамен, что делает телефон перед установкой сети. args: model file rawFramesDir. Код выхода 0 — сдано. */
public class ModelExamCli {
    public static void main(String[] a) throws Exception {
        Map<String, Bitmap> frames = new HashMap<>();
        for (String[] c : ModelChecks.CASES) frames.put(c[0], ModelChecksTest.load(new File(a[2], c[0] + ".raw")));
        String r = ModelChecks.check(a[0], Files.readAllBytes(new File(a[1]).toPath()), frames);
        System.out.println(r == null ? "СДАНО: " + a[0] : "НЕ СДАНО: " + r);
        System.exit(r == null ? 0 : 1);
    }
}
