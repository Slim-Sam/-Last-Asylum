package ru.doublejoy.asylumhelper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Порядок кодеров H.264 для записи с экрана (14.12, «видео не работает»).
 *
 * На BlueStacks (журнал 08.12, 1.0.49) первый по списку кодер OMX.google.h264.encoder принимал кадры, но не
 * отдавал ни одного до конца записи: через 6 секунд — «Нет выходных видеокадров», стоп. Поэтому: аппаратные
 * кодеры первыми, затем программный Codec2 (c2.android.*), старый OMX.google.* — последним; кодер, который
 * уже молчал на этом устройстве, — в самый конец. Если молчат все варианты со входной поверхностью — тот же
 * кодер со входом через буферы: кадры из ImageReader (см. YuvFrames). Чистая логика, без Android: тестируется на JVM.
 */
final class VideoCodecs {
    private VideoCodecs() { }

    /** Через сколько мс без единого выходного кадра кодер считается «молчащим» и меняется на следующий. */
    static final long FIRST_OUTPUT_MS = 3000;

    static int rank(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith("omx.google.")) return 3;
        if (n.startsWith("c2.android.")) return 2;
        if (n.contains(".sw.") || n.endsWith(".sw")) return 1;
        return 0; // аппаратный
    }

    /** Частота подачи кадров в режиме буфера (кадр из ImageReader каждые 100 мс, статичный экран — повтор). */
    static final int BUFFER_FPS = 10;
    static final String SURFACE = "surface", BUFFER = "buffer", SEGMENT = "segment";

    /**
     * Режим коротких кусков (журнал BlueStacks 15.12, 1.0.66): OMX.google.h264.encoder и с поверхностью, и с буферами
     * не отдаёт НИ ОДНОГО кадра, пока не получит конец потока, — а по концу потока отдаёт все (53 кадра за 6 с).
     * Поэтому кодер перезапускается каждые SEGMENT_MS: новый кодер получает экран, старый — конец потока и
     * сливается до SEGMENT_DRAIN_MS. Каждый кусок — отдельная часть MP4.
     * 16.12 (BlueStacks, 1.0.69): куски по 5 с выходили ПУСТЫМИ (0 кадров), а их codec.stop() висел ~26 с;
     * куски по ~30 с (столько длился тот слив) давали 9–14 кадров каждый. Поэтому кусок — 30 с.
     */
    static final long SEGMENT_MS = 30_000;
    static final long SEGMENT_DRAIN_MS = 6000;
    /** Сколько пустых кусков подряд — и режим коротких кусков считается молчащим. */
    static final int SEGMENT_EMPTY_LIMIT = 2;

    /** Кандидаты одного режима по порядку попыток. */
    static List<String> order(Collection<String> encoders, Collection<String> silent) {
        List<String> good = new ArrayList<>(), bad = new ArrayList<>();
        for (String e : encoders) {
            if (e == null || e.isEmpty() || good.contains(e) || bad.contains(e)) continue;
            if (silent != null && silent.contains(e)) bad.add(e); else good.add(e);
        }
        java.util.Comparator<String> byRank = (a, b) -> Integer.compare(rank(a), rank(b));
        good.sort(byRank); // стабильная сортировка: внутри одного ранга — порядок системы
        bad.sort(byRank);
        good.addAll(bad);
        return good;
    }

    /**
     * Попытки «кодер|режим»: сначала поверхность (дёшево), затем короткие куски с поверхностью, затем буфер.
     * silent — попытки, которые уже молчали на этом устройстве: они в самом конце, так что после первого
     * провала следующая запись сразу начинается с рабочего варианта. Пустые списки — «|surface» (выбор системы).
     */
    static List<String> attempts(Collection<String> surfaceEncoders, Collection<String> bufferEncoders, Collection<String> silent) {
        List<String> good = new ArrayList<>(), bad = new ArrayList<>();
        for (String e : order(surfaceEncoders, null)) add(e + "|" + SURFACE, silent, good, bad);
        // Короткие куски — раньше буфера: на BlueStacks буфер ещё и давал чёрный экран игры (15.12).
        for (String e : order(surfaceEncoders, null)) add(e + "|" + SEGMENT, silent, good, bad);
        for (String e : order(bufferEncoders, null)) add(e + "|" + BUFFER, silent, good, bad);
        if (good.isEmpty() && bad.isEmpty()) good.add("|" + SURFACE);
        good.addAll(bad);
        return good;
    }
    private static void add(String a, Collection<String> silent, List<String> good, List<String> bad) {
        if (good.contains(a) || bad.contains(a)) return;
        if (silent != null && silent.contains(a)) bad.add(a); else good.add(a);
    }
    static String codec(String attempt) { int i = attempt.indexOf('|'); String n = i < 0 ? attempt : attempt.substring(0, i); return n.isEmpty() ? null : n; }
    static boolean buffer(String attempt) { return attempt.endsWith("|" + BUFFER); }
    static boolean segment(String attempt) { return attempt.endsWith("|" + SEGMENT); }

    /** Есть ли куда переключиться после кандидата index. */
    static boolean hasNext(List<String> order, int index) { return index + 1 < order.size(); }
}
