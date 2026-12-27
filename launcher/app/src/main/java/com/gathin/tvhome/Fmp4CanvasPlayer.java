package com.gathin.tvhome;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java zero-disk-cache fMP4 H.264 looping player using hardware MediaCodec directly.
 *
 * Bypasses Android 10's libmp4extractor.so (which crashes with SIGABRT 'ubsan: add-overflow'
 * inside MPEG4Source::fragmentedRead on Apple Music's trun v1 fragmented MP4 streams!).
 *
 * Memory profile: holds only the single ~480-700 KB MP4 byte[] in RAM while Now Playing Hub
 * is open (capped at 3 MB), zero disk writes, zero external libraries, zero AudioFocus impact.
 */
final class Fmp4CanvasPlayer {
    private static final String TAG = "TvHomeCanvas";
    private static final int MAX_BYTES = 1800 * 1024; // ~1.8 MB hard safety cap; falls back to static cover if heavier
    private static final byte[] ANNEX_B = {0, 0, 0, 1};

    interface Listener {
        void onFirstFrame(int width, int height);
        void onError(String reason);
    }

    private static final class Sample {
        final int offset;
        final int size;
        final long dtsUs;
        final long ptsUs;
        final long durUs;
        final boolean sync;

        Sample(int offset, int size, long dtsUs, long ptsUs, long durUs, boolean sync) {
            this.offset = offset;
            this.size = size;
            this.dtsUs = dtsUs;
            this.ptsUs = ptsUs;
            this.durUs = durUs;
            this.sync = sync;
        }
    }

    private static final class ParsedFmp4 {
        int width;
        int height;
        int nalLenSize = 4;
        long timescale = 24000L;
        long defaultSampleDur = 1001L;
        int defaultSampleSize = 0;
        int defaultSampleFlags = 0;
        byte[] sps;
        byte[] pps;
        long totalDurUs;
        final List<Sample> samples = new ArrayList<>();
    }

    private final String url;
    private final Surface surface;
    private final Listener listener;

    private volatile boolean stopped;
    private volatile boolean playing = true;
    private Thread worker;

    Fmp4CanvasPlayer(String url, Surface surface, Listener listener) {
        this.url = url;
        this.surface = surface;
        this.listener = listener;
    }

    void start(boolean initiallyPlaying) {
        this.playing = initiallyPlaying;
        worker = new Thread(this::runLoop, "tvhome-canvas-decode");
        worker.setDaemon(true);
        worker.start();
    }

    void setPlaying(boolean play) {
        this.playing = play;
    }

    void stop() {
        stopped = true;
        Thread w = worker;
        if (w != null) {
            w.interrupt();
        }
    }

    private void runLoop() {
        MediaCodec codec = null;
        try {
            byte[] data = download(url);
            if (stopped) return;
            if (data == null || data.length < 64) {
                notifyError("empty download");
                return;
            }
            ParsedFmp4 p = parseFmp4(data);
            if (p.width <= 0 || p.height <= 0 || p.sps == null || p.pps == null || p.samples.isEmpty()) {
                notifyError("invalid fmp4 w=" + p.width + " h=" + p.height + " n=" + p.samples.size());
                return;
            }
            Log.i(TAG, "fMP4 parsed OK: " + p.width + "x" + p.height
                    + " samples=" + p.samples.size()
                    + " bytes=" + data.length
                    + " durMs=" + (p.totalDurUs / 1000L));

            MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, p.width, p.height);
            fmt.setByteBuffer("csd-0", wrapAnnexB(p.sps));
            fmt.setByteBuffer("csd-1", wrapAnnexB(p.pps));

            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(fmt, surface, null, 0);
            codec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] scratch = new byte[Math.max(32768, maxSampleSize(p.samples) + 128)];
            int sampleIdx = 0;
            long basePtsUs = 0L;
            long loopDurUs = Math.max(100_000L, p.totalDurUs);
            boolean firstFrameSent = false;
            long anchorRealUs = -1L;
            long anchorPtsUs = 0L;
            long pausedAccumUs = 0L;
            long pauseStartRealUs = -1L;
            long pendingWaitUntilUs = -1L;
            int heldOutIdx = -1;
            long heldOutPtsUs = 0L;

            while (!stopped) {
                if (!playing) {
                    if (pauseStartRealUs < 0L) pauseStartRealUs = SystemClock.elapsedRealtime() * 1000L;
                    try { Thread.sleep(40L); } catch (InterruptedException ie) { break; }
                    continue;
                } else if (pauseStartRealUs >= 0L) {
                    pausedAccumUs += Math.max(0L, SystemClock.elapsedRealtime() * 1000L - pauseStartRealUs);
                    pauseStartRealUs = -1L;
                }

                // 1. Feed up to 4 ready input slots non-blocking so the HW decoder never starves during pacing!
                for (int fed = 0; fed < 4 && !stopped; fed++) {
                    int inIdx = codec.dequeueInputBuffer(0L);
                    if (inIdx < 0) break;
                    Sample s = p.samples.get(sampleIdx);
                    int annexLen = convertToAnnexB(data, s.offset, s.size, p.nalLenSize, scratch);
                    // Prepend SPS/PPS before keyframe at loop boundary for rock-solid Amlogic OMX looping
                    boolean addCsd = (sampleIdx == 0 && basePtsUs > 0L);
                    ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                    if (inBuf != null) {
                        inBuf.clear();
                        int csdNeed = addCsd ? (8 + p.sps.length + p.pps.length) : 0;
                        if (inBuf.capacity() >= annexLen + csdNeed) {
                            if (addCsd) {
                                inBuf.put(ANNEX_B).put(p.sps).put(ANNEX_B).put(p.pps);
                            }
                            inBuf.put(scratch, 0, annexLen);
                            int flags = s.sync ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                            long pts = basePtsUs + Math.max(0L, s.ptsUs);
                            codec.queueInputBuffer(inIdx, 0, annexLen + csdNeed, pts, flags);
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, basePtsUs + Math.max(0L, s.ptsUs), 0);
                        }
                    }
                    sampleIdx++;
                    if (sampleIdx >= p.samples.size()) {
                        sampleIdx = 0;
                        basePtsUs += loopDurUs;
                    }
                }

                // 2. Render held frame if its exact presentation time has arrived
                if (heldOutIdx >= 0) {
                    long nowUs = SystemClock.elapsedRealtime() * 1000L;
                    if (nowUs >= pendingWaitUntilUs) {
                        codec.releaseOutputBuffer(heldOutIdx, true);
                        heldOutIdx = -1;
                        if (!firstFrameSent) {
                            firstFrameSent = true;
                            Log.i(TAG, "Canvas first frame rendered: " + p.width + "x" + p.height);
                            if (listener != null) listener.onFirstFrame(p.width, p.height);
                        }
                    } else {
                        long sleepMs = Math.min(12L, Math.max(1L, (pendingWaitUntilUs - nowUs) / 1000L));
                        try { Thread.sleep(sleepMs); } catch (InterruptedException ie) { break; }
                        continue;
                    }
                }

                // 3. Dequeue next decoded frame (short timeout so input queue stays topped up)
                int outIdx = codec.dequeueOutputBuffer(info, 4_000L);
                if (outIdx >= 0) {
                    if (stopped) {
                        codec.releaseOutputBuffer(outIdx, false);
                        break;
                    }
                    long nowUs = SystemClock.elapsedRealtime() * 1000L;
                    if (anchorRealUs < 0L) {
                        anchorRealUs = nowUs;
                        anchorPtsUs = info.presentationTimeUs;
                        pendingWaitUntilUs = nowUs;
                    } else {
                        long targetRealUs = anchorRealUs + pausedAccumUs + (info.presentationTimeUs - anchorPtsUs);
                        long waitUs = targetRealUs - nowUs;
                        if (waitUs < -450_000L || waitUs > 1_000_000L) {
                            // Re-anchor cleanly if system slept or clock shifted
                            anchorRealUs = nowUs - pausedAccumUs;
                            anchorPtsUs = info.presentationTimeUs;
                            pendingWaitUntilUs = nowUs;
                        } else {
                            pendingWaitUntilUs = targetRealUs;
                        }
                    }
                    heldOutIdx = outIdx;
                    heldOutPtsUs = info.presentationTimeUs;
                    if (pendingWaitUntilUs <= nowUs + 1_500L) {
                        codec.releaseOutputBuffer(heldOutIdx, true);
                        heldOutIdx = -1;
                        if (!firstFrameSent) {
                            firstFrameSent = true;
                            Log.i(TAG, "Canvas first frame rendered: " + p.width + "x" + p.height);
                            if (listener != null) listener.onFirstFrame(p.width, p.height);
                        }
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    int ow = outFmt.containsKey(MediaFormat.KEY_WIDTH) ? outFmt.getInteger(MediaFormat.KEY_WIDTH) : p.width;
                    int oh = outFmt.containsKey(MediaFormat.KEY_HEIGHT) ? outFmt.getInteger(MediaFormat.KEY_HEIGHT) : p.height;
                    Log.i(TAG, "Canvas output format: " + ow + "x" + oh);
                }
            }
            if (heldOutIdx >= 0) {
                try { codec.releaseOutputBuffer(heldOutIdx, false); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            if (!stopped) {
                Log.w(TAG, "Fmp4CanvasPlayer error: " + t.getMessage());
                notifyError(t.getMessage());
            }
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) {}
                try { codec.release(); } catch (Throwable ignored) {}
            }
            if (surface != null) {
                try { surface.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private void notifyError(String reason) {
        if (!stopped && listener != null) listener.onError(reason);
    }

    private byte[] download(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        try {
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            int contentLen = conn.getContentLength();
            if (contentLen > MAX_BYTES) {
                throw new IllegalStateException("canvas exceeds 3MB cap: " + contentLen);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(contentLen > 0 ? contentLen : 262144);
            byte[] buf = new byte[16384];
            int total = 0;
            try (InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (stopped) return null;
                    total += n;
                    if (total > MAX_BYTES) throw new IllegalStateException("canvas exceeds 3MB cap");
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static ByteBuffer wrapAnnexB(byte[] nal) {
        ByteBuffer b = ByteBuffer.allocate(4 + nal.length);
        b.put(ANNEX_B);
        b.put(nal);
        b.flip();
        return b;
    }

    private static int maxSampleSize(List<Sample> list) {
        int m = 0;
        for (Sample s : list) if (s.size > m) m = s.size;
        return m;
    }

    private static int convertToAnnexB(byte[] src, int off, int size, int nalLenSize, byte[] dst) {
        int p = off;
        int end = Math.min(src.length, off + size);
        int outPos = 0;
        while (p + nalLenSize <= end) {
            int nalLen = 0;
            for (int i = 0; i < nalLenSize; i++) {
                nalLen = (nalLen << 8) | (src[p + i] & 0xFF);
            }
            p += nalLenSize;
            if (nalLen <= 0 || p + nalLen > end) break;
            if (outPos + 4 + nalLen > dst.length) break;
            dst[outPos++] = 0;
            dst[outPos++] = 0;
            dst[outPos++] = 0;
            dst[outPos++] = 1;
            System.arraycopy(src, p, dst, outPos, nalLen);
            outPos += nalLen;
            p += nalLen;
        }
        return outPos;
    }

    // ---- Pure-Java fMP4 box parser (64-bit safe, zero ubsan overflow!) ----

    private static ParsedFmp4 parseFmp4(byte[] b) {
        ParsedFmp4 p = new ParsedFmp4();
        int off = 0;
        long runningDts = 0L;
        while (off + 8 <= b.length) {
            long sz = u32(b, off);
            String type = boxType(b, off + 4);
            int hdr = 8;
            if (sz == 1L && off + 16 <= b.length) {
                sz = u64(b, off + 8);
                hdr = 16;
            } else if (sz == 0L) {
                sz = b.length - off;
            }
            if (sz < hdr || off + sz > b.length) break;
            int boxStart = off;
            int boxEnd = (int) (off + sz);

            if ("moov".equals(type)) {
                parseContainer(b, off + hdr, boxEnd, p);
            } else if ("moof".equals(type)) {
                runningDts = parseMoof(b, boxStart, off + hdr, boxEnd, p, runningDts);
            }
            off = boxEnd;
        }
        // Normalize PTS cleanly so negative B-frame composition offsets never distort frame spacing
        long minPts = Long.MAX_VALUE;
        long sumDurUs = 0L;
        for (Sample s : p.samples) {
            if (s.ptsUs < minPts) minPts = s.ptsUs;
            sumDurUs += Math.max(10_000L, s.durUs);
        }
        if (minPts != Long.MAX_VALUE && minPts != 0L) {
            List<Sample> norm = new ArrayList<>(p.samples.size());
            for (Sample s : p.samples) {
                norm.add(new Sample(s.offset, s.size, s.dtsUs, Math.max(0L, s.ptsUs - minPts), s.durUs, s.sync));
            }
            p.samples.clear();
            p.samples.addAll(norm);
        }
        p.totalDurUs = Math.max(sumDurUs, Math.max(0L, toUs(runningDts, p.timescale)));
        return p;
    }

    private static void parseContainer(byte[] b, int start, int end, ParsedFmp4 p) {
        int off = start;
        while (off + 8 <= end) {
            long sz = u32(b, off);
            String type = boxType(b, off + 4);
            int hdr = 8;
            if (sz == 1L && off + 16 <= end) {
                sz = u64(b, off + 8);
                hdr = 16;
            } else if (sz == 0L) {
                sz = end - off;
            }
            if (sz < hdr || off + sz > end) break;
            int cStart = off + hdr;
            int cEnd = (int) (off + sz);

            if ("trak".equals(type) || "mdia".equals(type) || "minf".equals(type)
                    || "stbl".equals(type) || "mvex".equals(type)) {
                parseContainer(b, cStart, cEnd, p);
            } else if ("mdhd".equals(type) && cStart + 24 <= cEnd) {
                int ver = b[cStart] & 0xFF;
                int tsOff = cStart + (ver == 1 ? 20 : 12);
                if (tsOff + 4 <= cEnd) {
                    long ts = u32(b, tsOff);
                    if (ts > 0) p.timescale = ts;
                }
            } else if ("trex".equals(type) && cStart + 24 <= cEnd) {
                p.defaultSampleDur = u32(b, cStart + 12);
                p.defaultSampleSize = (int) u32(b, cStart + 16);
                p.defaultSampleFlags = (int) u32(b, cStart + 20);
            } else if ("stsd".equals(type) && cStart + 8 <= cEnd) {
                parseContainer(b, cStart + 8, cEnd, p);
            } else if (("avc1".equals(type) || "avc3".equals(type)) && cStart + 78 <= cEnd) {
                p.width = u16(b, cStart + 24);
                p.height = u16(b, cStart + 26);
                parseContainer(b, cStart + 78, cEnd, p);
            } else if ("avcC".equals(type) && cStart + 7 <= cEnd) {
                parseAvcC(b, cStart, cEnd, p);
            }
            off = cEnd;
        }
    }

    private static void parseAvcC(byte[] b, int start, int end, ParsedFmp4 p) {
        p.nalLenSize = (b[start + 4] & 0x03) + 1;
        int nSps = b[start + 5] & 0x1F;
        int q = start + 6;
        for (int i = 0; i < nSps && q + 2 <= end; i++) {
            int len = u16(b, q);
            q += 2;
            if (q + len <= end && p.sps == null) {
                p.sps = new byte[len];
                System.arraycopy(b, q, p.sps, 0, len);
            }
            q += len;
        }
        if (q + 1 <= end) {
            int nPps = b[q++] & 0xFF;
            for (int i = 0; i < nPps && q + 2 <= end; i++) {
                int len = u16(b, q);
                q += 2;
                if (q + len <= end && p.pps == null) {
                    p.pps = new byte[len];
                    System.arraycopy(b, q, p.pps, 0, len);
                }
                q += len;
            }
        }
    }

    private static long parseMoof(byte[] b, int moofStart, int start, int end, ParsedFmp4 p, long runningDts) {
        int off = start;
        while (off + 8 <= end) {
            long sz = u32(b, off);
            String type = boxType(b, off + 4);
            int hdr = 8;
            if (sz < hdr || off + sz > end) break;
            int cStart = off + hdr;
            int cEnd = (int) (off + sz);
            if ("traf".equals(type)) {
                runningDts = parseTraf(b, moofStart, cStart, cEnd, p, runningDts);
            }
            off = cEnd;
        }
        return runningDts;
    }

    private static long parseTraf(byte[] b, int moofStart, int start, int end, ParsedFmp4 p, long runningDts) {
        long baseDataOff = moofStart;
        long defDur = p.defaultSampleDur > 0 ? p.defaultSampleDur : 1001L;
        int defSize = p.defaultSampleSize;
        int defFlags = p.defaultSampleFlags;
        long tfdt = runningDts;
        boolean hasTfdt = false;

        int off = start;
        while (off + 8 <= end) {
            long sz = u32(b, off);
            String type = boxType(b, off + 4);
            int hdr = 8;
            if (sz < hdr || off + sz > end) break;
            int q = off + hdr;
            int cEnd = (int) (off + sz);

            if ("tfhd".equals(type) && q + 8 <= cEnd) {
                int flags = u24(b, q + 1);
                q += 8; // ver(1)+flags(3)+trackId(4)
                if ((flags & 0x000001) != 0 && q + 8 <= cEnd) { baseDataOff = u64(b, q); q += 8; }
                if ((flags & 0x000002) != 0 && q + 4 <= cEnd) { q += 4; }
                if ((flags & 0x000008) != 0 && q + 4 <= cEnd) { defDur = u32(b, q); q += 4; }
                if ((flags & 0x000010) != 0 && q + 4 <= cEnd) { defSize = (int) u32(b, q); q += 4; }
                if ((flags & 0x000020) != 0 && q + 4 <= cEnd) { defFlags = (int) u32(b, q); q += 4; }
            } else if ("tfdt".equals(type) && q + 8 <= cEnd) {
                int ver = b[q] & 0xFF;
                tfdt = (ver == 1 && q + 12 <= cEnd) ? u64(b, q + 4) : u32(b, q + 4);
                hasTfdt = true;
            } else if ("trun".equals(type) && q + 8 <= cEnd) {
                int ver = b[q] & 0xFF;
                int flags = u24(b, q + 1);
                int count = (int) u32(b, q + 4);
                q += 8;
                long samplePos = baseDataOff;
                if ((flags & 0x000001) != 0 && q + 4 <= cEnd) {
                    samplePos = baseDataOff + s32(b, q);
                    q += 4;
                }
                int firstSampleFlags = defFlags;
                boolean hasFirstFlags = (flags & 0x000004) != 0;
                if (hasFirstFlags && q + 4 <= cEnd) {
                    firstSampleFlags = (int) u32(b, q);
                    q += 4;
                }
                long dts = hasTfdt ? tfdt : runningDts;
                for (int i = 0; i < count; i++) {
                    long dur = defDur;
                    int sSize = defSize;
                    int sFlags = (i == 0 && hasFirstFlags) ? firstSampleFlags : defFlags;
                    long cto = 0L;
                    if ((flags & 0x000100) != 0 && q + 4 <= cEnd) { dur = u32(b, q); q += 4; }
                    if ((flags & 0x000200) != 0 && q + 4 <= cEnd) { sSize = (int) u32(b, q); q += 4; }
                    if ((flags & 0x000400) != 0 && q + 4 <= cEnd) { sFlags = (int) u32(b, q); q += 4; }
                    if ((flags & 0x000800) != 0 && q + 4 <= cEnd) {
                        cto = (ver == 1) ? s32(b, q) : u32(b, q);
                        q += 4;
                    }
                    if (samplePos >= 0L && sSize > 0 && samplePos + sSize <= b.length) {
                        boolean isSync = (sFlags & 0x00010000) == 0;
                        long dtsUs = toUs(dts, p.timescale);
                        long ptsUs = toUs(dts + cto, p.timescale);
                        long durUs = toUs(dur, p.timescale);
                        p.samples.add(new Sample((int) samplePos, sSize, dtsUs, ptsUs, durUs, isSync));
                    }
                    samplePos += sSize;
                    dts += dur;
                }
                runningDts = dts;
            }
            off = cEnd;
        }
        return runningDts;
    }

    private static long toUs(long ticks, long timescale) {
        if (timescale <= 0L) return ticks * 40L;
        return (ticks * 1_000_000L) / timescale;
    }

    private static String boxType(byte[] b, int off) {
        return new String(new char[]{
                (char) (b[off] & 0xFF),
                (char) (b[off + 1] & 0xFF),
                (char) (b[off + 2] & 0xFF),
                (char) (b[off + 3] & 0xFF)
        });
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int u24(byte[] b, int off) {
        return ((b[off] & 0xFF) << 16) | ((b[off + 1] & 0xFF) << 8) | (b[off + 2] & 0xFF);
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24)
                | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8)
                | ((long) (b[off + 3] & 0xFF));
    }

    private static int s32(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static long u64(byte[] b, int off) {
        return (u32(b, off) << 32) | u32(b, off + 4);
    }
}
