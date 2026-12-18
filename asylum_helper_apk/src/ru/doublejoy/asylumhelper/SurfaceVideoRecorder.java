package ru.doublejoy.asylumhelper;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Surface;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.UUID;

/** One encoder/input surface for the whole session. Only muxers rotate, at an encoded keyframe.
 * Called exclusively by CaptureService's worker. No timers/restarts or game actions here. */
final class SurfaceVideoRecorder {
    interface Listener { void saved(File file, int part); }
    static final long EOS_DRAIN_MS = 4000;
    private final Context context;
    private final File dir;
    private final String category, session = UUID.randomUUID().toString();
    private final int maxParts;
    private final Listener listener;
    private final VideoTimeline timeline = new VideoTimeline(SystemClock.elapsedRealtime());
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private MediaCodec codec;
    private Surface surface;
    private MediaFormat format;
    private MediaMuxer muxer;
    private File tmp, file;
    private int track, part;
    private long bytes, partOriginUs, partLastUs, lastSyncMs, lastProgressMs, startedAtMs;
    private boolean started, closed, eos, rotating;
    private boolean finishedOk = true;
    /** Вход через буферы (кадры из ImageReader → YuvFrames), а не через поверхность. 0 — режим поверхности. */
    private int bufferColor;
    private int width, height;
    private long lastInputUs = -1;
    private int inputFrames;
    /** Кусок записи коротких кусков: молчание до конца потока — норма, проверки «нет кадров» не действуют. */
    private boolean segmented;

    SurfaceVideoRecorder(Context c, File dir, String category, int w, int h, int maxParts, Listener l) throws Exception {
        this(c, dir, category, w, h, maxParts, null, false, l);
    }
    /** codecName — конкретный кодер из {@link VideoCodecs#attempts}; null — выбор системы.
     * buffer — кадры подаёт CaptureService через {@link #queueFrame} (BUFFER_FPS), поверхности нет. */
    SurfaceVideoRecorder(Context c, File dir, String category, int w, int h, int maxParts, String codecName,
                         boolean buffer, Listener l) throws Exception {
        this.context = c; this.dir = dir; this.category = category; this.maxParts = maxParts; this.listener = l;
        this.width = w; this.height = h;
        int fps = buffer ? VideoCodecs.BUFFER_FPS : 30;
        event("prepare", (buffer ? "buffer" : "surface") + " H264 " + w + "x" + h + " fps=" + fps
                + " bitrate=2000000 maxParts=" + maxParts);
        try {
            codec = codecName == null ? MediaCodec.createEncoderByType("video/avc") : MediaCodec.createByCodecName(codecName);
            event("codec", codec.getName());
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
            if (buffer) {
                bufferColor = YuvFrames.pickColorFormat(
                        codec.getCodecInfo().getCapabilitiesForType("video/avc").colorFormats);
                if (bufferColor == 0) throw new IllegalStateException("Кодер не принимает YUV 4:2:0");
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, bufferColor);
                event("buffer_color", Integer.toHexString(bufferColor));
            } else {
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                // Repeat static content: output progress remains observable even while user pauses.
                f.setLong("repeat-previous-frame-after", 200_000L);
            }
            f.setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            if (!buffer) surface = codec.createInputSurface();
        } catch (Exception e) { release(); throw e; }
    }
    boolean buffered() { return bufferColor != 0; }
    /** Включить режим куска (до start): кодер отдаёт кадры только по концу потока (BlueStacks, 15.12). */
    void segmentMode() { segmented = true; }
    boolean segmented() { return segmented; }
    long startedAtMs() { return startedAtMs; }
    int inputFrames() { return inputFrames; }
    /** Подать один кадр в режиме буфера. false — у кодера нет свободного входного буфера (кадр пропущен). */
    boolean queueFrame(YuvFrames f, long ptsUs) {
        if (!buffered() || closed || !started) return false;
        if (f.w != width || f.h != height) throw new IllegalStateException("Размер кадра " + f.w + "x" + f.h);
        int index = codec.dequeueInputBuffer(0);
        if (index < 0) return false;
        long pts = Math.max(lastInputUs + 1, ptsUs);
        int size;
        android.media.Image img = null;
        try { img = codec.getInputImage(index); } catch (Exception ignored) { }
        if (img != null) {
            android.media.Image.Plane[] p = img.getPlanes();
            YuvFrames.writePlane(f.y, f.w, f.h, p[0].getBuffer(), p[0].getRowStride(), p[0].getPixelStride());
            YuvFrames.writePlane(f.u, f.w / 2, f.h / 2, p[1].getBuffer(), p[1].getRowStride(), p[1].getPixelStride());
            YuvFrames.writePlane(f.v, f.w / 2, f.h / 2, p[2].getBuffer(), p[2].getRowStride(), p[2].getPixelStride());
            size = f.w * f.h * 3 / 2;
        } else {
            ByteBuffer b = codec.getInputBuffer(index);
            if (b == null) throw new IllegalStateException("Нет входного буфера кодера");
            b.clear();
            size = f.writeContiguous(b, bufferColor == YuvFrames.NV12 ? YuvFrames.NV12 : YuvFrames.I420);
        }
        codec.queueInputBuffer(index, 0, size, pts, 0);
        lastInputUs = pts; inputFrames++;
        return true;
    }
    Surface surface() { return surface; }
    String codecName() { try { return codec == null ? "" : codec.getName(); } catch (Exception e) { return ""; } }
    /** Кодер работает ≥ FIRST_OUTPUT_MS и не отдал ни одного кадра — молчит (BlueStacks, OMX.google 08.12). */
    boolean silentSinceStart(long nowMs) {
        return started && !closed && !segmented && part == 0 && timeline.frames == 0 && nowMs - startedAtMs >= VideoCodecs.FIRST_OUTPUT_MS;
    }
    /** Бросить молчащий кодер без слива: частей нет, сохранять нечего; поверхность и кодер освобождаются. */
    void abandon(String reason) {
        if (closed) return;
        closed = true; finishedOk = true;
        event("abandon", reason);
        release();
    }
    int part() { return Math.max(1, part); }
    long frames() { return timeline.frames; }
    boolean waitingForFrames() { return SystemClock.elapsedRealtime() - timeline.lastOutputMs >= 2000; }
    void event(String type, String detail) { VideoDiagnostics.event(context, session, type, detail); }
    void start() { codec.start(); startedAtMs = timeline.lastOutputMs = SystemClock.elapsedRealtime(); started = true; event("start", "encoder running"); }

    /** Nonblocking bounded drain. The worker remains available for stop/projection callbacks. */
    void pump() throws Exception {
        drain(false);
        long now = SystemClock.elapsedRealtime();
        if (eos) throw new IllegalStateException("Кодер неожиданно завершил поток");
        if (segmented) {
            if (now - lastProgressMs >= 5000) { event("progress", "segment frames=" + timeline.frames + " bytes=" + bytes); lastProgressMs = now; }
            return;
        }
        if (timeline.stalled(now)) throw new IllegalStateException("Нет выходных видеокадров 6 секунд");
        if (part == 0 && now - startedAtMs >= VideoTimeline.STALL_MS)
            throw new IllegalStateException("Нет первого ключевого кадра 6 секунд");
        if (now - timeline.lastOutputMs >= 2000 && now - lastSyncMs >= 1000) requestSync(now);
        if (now - lastProgressMs >= 5000) {
            event("progress", "part=" + part + " frames=" + timeline.frames + " bytes=" + bytes
                    + (buffered() ? " input=" + inputFrames : "")
                    + " last_output_age_ms=" + (now - timeline.lastOutputMs));
            lastProgressMs = now;
        }
    }
    private void requestSync(long now) {
        lastSyncMs = now;
        try {
            Bundle b = new Bundle(); b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            codec.setParameters(b); event("request_keyframe", "part=" + part);
        } catch (Exception e) { event("request_keyframe_failed", e.toString()); }
    }
    private void drain(boolean finishing) throws Exception {
        for (int n = 0; n < 96; n++) {
            int index = codec.dequeueOutputBuffer(info, finishing ? 10_000 : (n == 0 ? 2_000 : 0));
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return;
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (format != null) throw new IllegalStateException("Формат кодера изменился внутри записи");
                format = codec.getOutputFormat(); event("format", format.toString()); continue;
            }
            if (index < 0) continue;
            try {
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    long now = SystemClock.elapsedRealtime();
                    long pts = timeline.timestamp(info.presentationTimeUs, now);
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    if (muxer == null && !key) { if (now - lastSyncMs >= 1000) requestSync(now); continue; }
                    if (rotating && key) {
                        closePart();
                        if (part >= maxParts) throw new IllegalStateException("Достигнут предел частей записи");
                    }
                    if (muxer == null) openPart(pts);
                    if (bytes + info.size > VideoTimeline.HARD_BYTES)
                        throw new IllegalStateException("Кодер не выдал ключевой кадр для смены файла");
                    ByteBuffer buffer = codec.getOutputBuffer(index);
                    if (buffer == null) throw new IllegalStateException("Нет буфера видеокадра");
                    buffer.position(info.offset); buffer.limit(info.offset + info.size);
                    MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
                    sample.set(info.offset, info.size, pts - partOriginUs, info.flags);
                    muxer.writeSampleData(track, buffer, sample);
                    bytes += info.size; partLastUs = pts;
                    if (bytes >= VideoTimeline.ROTATE_BYTES && !rotating) {
                        rotating = true; requestSync(now);
                    }
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) { eos = true; return; }
            } finally { codec.releaseOutputBuffer(index, false); }
        }
    }
    private void openPart(long pts) throws Exception {
        if (format == null) throw new IllegalStateException("Нет выходного формата кодера");
        file = new File(dir, category + "_" + System.currentTimeMillis() + "_"
                + UUID.randomUUID().toString().substring(0, 8) + ".mp4");
        tmp = new File(dir, file.getName() + ".tmp");
        muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        track = muxer.addTrack(format); muxer.start();
        part++; bytes = 0; partOriginUs = partLastUs = pts; rotating = false;
        event("part_open", "part=" + part + " file=" + file.getName() + " origin_us=" + pts);
    }
    private void closePart() throws Exception {
        if (muxer == null) return;
        MediaMuxer m = muxer; muxer = null;
        try { m.stop(); }
        catch (Exception e) { event("part_finalize_failed", "retained_tmp=" + tmp.getName() + " " + e); throw e; }
        finally { m.release(); }
        if (tmp.length() <= 0 || !tmp.renameTo(file))
            throw new IllegalStateException("Не удалось завершить MP4, временный файл сохранён");
        event("part_saved", "part=" + part + " file=" + file.getName() + " bytes=" + file.length()
                + " frames_total=" + timeline.frames + " duration_us=" + (partLastUs - partOriginUs));
        listener.saved(file, part);
    }
    /** EOS drain is bounded. Always preserve previously completed parts and release surface/codec. */
    boolean finish(String reason) {
        if (closed) return finishedOk;
        closed = true; event("stop", reason);
        try {
            if (started && !eos) {
                if (buffered()) {
                    int index = codec.dequeueInputBuffer(100_000);
                    if (index >= 0) codec.queueInputBuffer(index, 0, 0, lastInputUs + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    else event("eos_no_input", "нет входного буфера для конца потока");
                } else codec.signalEndOfInputStream();
                // BlueStacks 15.12: OMX.google начал отдавать кадры через 1,47 с после конца потока — 1,5 с мало.
                long wait = segmented ? VideoCodecs.SEGMENT_DRAIN_MS : EOS_DRAIN_MS;
                long deadline = SystemClock.elapsedRealtime() + wait;
                while (!eos && SystemClock.elapsedRealtime() < deadline) drain(true);
                if (!eos) event("eos_timeout", (wait / 1000.0) + " seconds; finalizing received samples");
            }
        } catch (Exception e) { finishedOk = false; event("drain_failed", e.toString()); }
        finally {
            try { closePart(); } catch (Exception e) { finishedOk = false; event("finalize_failed", e.toString()); }
            long releaseStart = SystemClock.elapsedRealtime();
            release(); // BlueStacks 16.12: codec.stop() пустого куска висел ~26 с — время в отчёте
            event("closed", "frames=" + timeline.frames + " parts=" + part + " finalized=" + finishedOk
                    + " release_ms=" + (SystemClock.elapsedRealtime() - releaseStart));
        }
        return finishedOk;
    }
    private void release() {
        if (codec != null) {
            try { if (started) codec.stop(); } catch (Exception e) { event("codec_stop_failed", e.toString()); }
            try { codec.release(); } catch (Exception ignored) { }
            codec = null;
        }
        if (surface != null) { surface.release(); surface = null; }
    }
}
