package ru.doublejoy.asylumhelper;

/** Pure state/PTS policy. All mutations belong to the capture worker, never UI callbacks. */
final class VideoTimeline {
    static final long ROTATE_BYTES = 10L * 1024 * 1024;
    static final long HARD_BYTES = 14L * 1024 * 1024;
    static final long STALL_MS = 6000;
    private long originUs = -1, lastUs = -1;
    volatile long frames;
    volatile long lastOutputMs;
    VideoTimeline(long nowMs) { lastOutputMs = nowMs; }
    long timestamp(long inputUs, long nowMs) {
        if (originUs < 0) originUs = inputUs;
        long pts = Math.max(lastUs + 1, Math.max(0, inputUs - originUs));
        lastUs = pts;
        lastOutputMs = nowMs;
        frames++;
        return pts;
    }
    boolean stalled(long nowMs) { return nowMs - lastOutputMs >= STALL_MS; }
    static boolean belongs(Object active, Object callback, boolean running) {
        return running && active != null && active == callback;
    }
}
