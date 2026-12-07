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

    SurfaceVideoRecorder(Context c, File dir, String category, int w, int h, int maxParts, Listener l) throws Exception {
        this.context = c; this.dir = dir; this.category = category; this.maxParts = maxParts; this.listener = l;
        event("prepare", "surface H264 " + w + "x" + h + " fps=30 bitrate=2000000 maxParts=" + maxParts);
        try {
            MediaFormat f = MediaFormat.createVideoFormat("video/avc", w, h);
            f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            f.setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000);
            f.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            // Repeat static content: output progress remains observable even while user pauses.
            f.setLong("repeat-previous-frame-after", 200_000L);
            codec = MediaCodec.createEncoderByType("video/avc");
            event("codec", codec.getName());
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = codec.createInputSurface();
        } catch (Exception e) { release(); throw e; }
    }
    Surface surface() { return surface; }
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
        if (timeline.stalled(now)) throw new IllegalStateException("Нет выходных видеокадров 6 секунд");
        if (part == 0 && now - startedAtMs >= VideoTimeline.STALL_MS)
            throw new IllegalStateException("Нет первого ключевого кадра 6 секунд");
        if (now - timeline.lastOutputMs >= 2000 && now - lastSyncMs >= 1000) requestSync(now);
        if (now - lastProgressMs >= 5000) {
            event("progress", "part=" + part + " frames=" + timeline.frames + " bytes=" + bytes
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
            int index = codec.dequeueOutputBuffer(info, finishing ? 10_000 : 0);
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
                codec.signalEndOfInputStream();
                long deadline = SystemClock.elapsedRealtime() + 1500;
                while (!eos && SystemClock.elapsedRealtime() < deadline) drain(true);
                if (!eos) event("eos_timeout", "1.5 seconds; finalizing received samples");
            }
        } catch (Exception e) { finishedOk = false; event("drain_failed", e.toString()); }
        finally {
            try { closePart(); } catch (Exception e) { finishedOk = false; event("finalize_failed", e.toString()); }
            release();
            event("closed", "frames=" + timeline.frames + " parts=" + part + " finalized=" + finishedOk);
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
