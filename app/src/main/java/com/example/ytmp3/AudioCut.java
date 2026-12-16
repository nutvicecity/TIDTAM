package com.example.ytmp3;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * Lossless cutting of MP3 and WAV files (no re-encoding, no Android classes: plain Java).
 * MP3: the file is split on frame boundaries (about 26 ms steps). WAV: PCM samples are copied
 * and a new header is written. Ranges are in seconds.
 */
public final class AudioCut {

    private AudioCut() {}

    public static final class Info {
        public String kind;          // "mp3" or "wav"
        public double durationSec;
        // mp3
        long[] frameOffset;          // start of each audio frame
        int[] frameSize;
        double[] frameTime;          // start time of each frame (seconds)
        boolean skipFirst;           // first frame is a Xing/Info/VBRI header, not audio
        double secondsPerFrame;
        // wav
        long dataOffset, dataSize;
        int byteRate, blockAlign, bits, channels, format;
        byte[] fmt;
    }

    private static final int[][] BITRATE = {
        // MPEG1 layer III, MPEG2/2.5 layer III (kbps)
        {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0},
        {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0},
    };
    private static final int[][] RATE = { {44100, 48000, 32000, 0}, {22050, 24000, 16000, 0}, {11025, 12000, 8000, 0} };

    // ---- probing ---------------------------------------------------------------------------

    public static Info probe(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            byte[] h = new byte[12];
            r.seek(0);
            int n = r.read(h);
            if (n >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' && h[8] == 'W' && h[9] == 'A' && h[10] == 'V' && h[11] == 'E') {
                return probeWav(r);
            }
            return probeMp3(r);
        }
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    private static int le16(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8;
    }

    private static Info probeWav(RandomAccessFile r) throws IOException {
        Info in = new Info();
        in.kind = "wav";
        long pos = 12, len = r.length();
        byte[] hdr = new byte[8];
        while (pos + 8 <= len) {
            r.seek(pos);
            r.readFully(hdr);
            long size = le32(hdr, 4) & 0xFFFFFFFFL;
            String id = new String(hdr, 0, 4, "ISO-8859-1");
            if (id.equals("fmt ")) {
                byte[] fmt = new byte[(int) Math.min(size, 64)];
                r.readFully(fmt);
                in.fmt = fmt;
                in.format = le16(fmt, 0);
                in.channels = le16(fmt, 2);
                in.byteRate = le32(fmt, 8);
                in.blockAlign = le16(fmt, 12);
                in.bits = le16(fmt, 14);
            } else if (id.equals("data")) {
                in.dataOffset = pos + 8;
                in.dataSize = (size == 0 || in.dataOffset + size > len) ? len - in.dataOffset : size;
                break;
            }
            pos += 8 + size + (size & 1);
        }
        if (in.fmt == null || in.dataOffset == 0 || in.byteRate <= 0 || in.blockAlign <= 0) throw new IOException("bad wav");
        in.durationSec = (double) in.dataSize / in.byteRate;
        return in;
    }

    private static Info probeMp3(RandomAccessFile r) throws IOException {
        long len = r.length();
        long pos = 0;
        byte[] id3 = new byte[10];
        r.seek(0);
        if (r.read(id3) == 10 && id3[0] == 'I' && id3[1] == 'D' && id3[2] == '3') {
            pos = 10 + ((id3[6] & 0x7F) << 21 | (id3[7] & 0x7F) << 14 | (id3[8] & 0x7F) << 7 | (id3[9] & 0x7F));
        }
        List<long[]> frames = new ArrayList<>();
        double total = 0, spf = 0;
        byte[] h = new byte[4];
        int bad = 0;
        while (pos + 4 <= len) {
            r.seek(pos);
            r.readFully(h);
            int size = frameSize(h);
            if (size <= 0 || pos + size > len + 1) {
                // not on a frame: look for the next sync, at most ~64 KB away
                if (++bad > 65536) break;
                pos++;
                continue;
            }
            bad = 0;
            int version = (h[1] >> 3) & 3, rate = RATE[version == 3 ? 0 : version == 2 ? 1 : 2][(h[2] >> 2) & 3];
            spf = (version == 3 ? 1152.0 : 576.0) / rate;
            frames.add(new long[] {pos, size});
            pos += size;
        }
        if (frames.isEmpty()) throw new IOException("no mp3 frames");
        Info in = new Info();
        in.kind = "mp3";
        in.secondsPerFrame = spf;
        int n = frames.size();
        in.frameOffset = new long[n];
        in.frameSize = new int[n];
        in.frameTime = new double[n];
        for (int i = 0; i < n; i++) {
            in.frameOffset[i] = frames.get(i)[0];
            in.frameSize[i] = (int) frames.get(i)[1];
            in.frameTime[i] = i * spf;
        }
        // first frame carrying a Xing/Info/VBRI tag is a header, not audio
        byte[] first = new byte[Math.min(in.frameSize[0], 64)];
        r.seek(in.frameOffset[0]);
        r.readFully(first);
        String s = new String(first, "ISO-8859-1");
        in.skipFirst = s.contains("Xing") || s.contains("Info") || s.contains("VBRI");
        in.durationSec = (in.skipFirst ? n - 1 : n) * spf;
        if (in.skipFirst) for (int i = 0; i < n; i++) in.frameTime[i] = (i - 1) * spf;
        return in;
    }

    /** Size in bytes of the MPEG Layer III frame with this header, or 0 when it isn't one. */
    private static int frameSize(byte[] h) {
        if ((h[0] & 0xFF) != 0xFF || (h[1] & 0xE0) != 0xE0) return 0;
        int version = (h[1] >> 3) & 3;          // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
        int layer = (h[1] >> 1) & 3;            // 1 = layer III
        if (version == 1 || layer != 1) return 0;
        int br = (h[2] >> 4) & 0xF, sr = (h[2] >> 2) & 3, pad = (h[2] >> 1) & 1;
        if (br == 0 || br == 15 || sr == 3) return 0;
        int kbps = BITRATE[version == 3 ? 0 : 1][br];
        int rate = RATE[version == 3 ? 0 : version == 2 ? 1 : 2][sr];
        return (version == 3 ? 144 : 72) * kbps * 1000 / rate + pad;
    }

    // ---- cutting ---------------------------------------------------------------------------

    /** Writes the given [start, end) ranges (seconds, in order) of {@code in} to {@code out} as one file. */
    public static void cut(File inFile, File out, double[][] ranges) throws IOException {
        Info info = probe(inFile);
        try (RandomAccessFile src = new RandomAccessFile(inFile, "r");
             RandomAccessFile dst = new RandomAccessFile(out, "rw")) {
            dst.setLength(0);
            if (info.kind.equals("wav")) cutWav(info, src, dst, ranges); else cutMp3(info, src, dst, ranges);
        }
    }

    private static void copy(RandomAccessFile src, long from, long length, RandomAccessFile dst) throws IOException {
        byte[] buf = new byte[256 * 1024];
        src.seek(from);
        while (length > 0) {
            int n = src.read(buf, 0, (int) Math.min(buf.length, length));
            if (n < 0) throw new IOException("unexpected end of file");
            dst.write(buf, 0, n);
            length -= n;
        }
    }

    private static void cutMp3(Info in, RandomAccessFile src, RandomAccessFile dst, double[][] ranges) throws IOException {
        int n = in.frameOffset.length, firstAudio = in.skipFirst ? 1 : 0;
        for (double[] r : ranges) {
            int a = (int) Math.round(r[0] / in.secondsPerFrame) + firstAudio;
            int b = (int) Math.round(r[1] / in.secondsPerFrame) + firstAudio;   // exclusive
            a = Math.max(firstAudio, Math.min(a, n));
            b = Math.max(a, Math.min(b, n));
            if (b <= a) continue;
            long from = in.frameOffset[a];
            long to = in.frameOffset[b - 1] + in.frameSize[b - 1];
            copy(src, from, to - from, dst);
        }
    }

    private static void cutWav(Info in, RandomAccessFile src, RandomAccessFile dst, double[][] ranges) throws IOException {
        long[][] spans = new long[ranges.length][2];
        long total = 0;
        for (int i = 0; i < ranges.length; i++) {
            long a = (long) Math.floor(ranges[i][0] * in.byteRate / in.blockAlign) * in.blockAlign;
            long b = (long) Math.floor(ranges[i][1] * in.byteRate / in.blockAlign) * in.blockAlign;
            a = Math.max(0, Math.min(a, in.dataSize));
            b = Math.max(a, Math.min(b, in.dataSize));
            spans[i][0] = a; spans[i][1] = b;
            total += b - a;
        }
        int fmtLen = in.fmt.length, pad = fmtLen & 1;
        byte[] head = new byte[12 + 8 + fmtLen + pad + 8];
        put(head, 0, "RIFF"); put32(head, 4, (int) (head.length - 8 + total + (total & 1)));
        put(head, 8, "WAVE"); put(head, 12, "fmt "); put32(head, 16, fmtLen);
        System.arraycopy(in.fmt, 0, head, 20, fmtLen);
        put(head, 20 + fmtLen + pad, "data"); put32(head, 24 + fmtLen + pad, (int) total);
        dst.write(head);
        for (long[] s : spans) if (s[1] > s[0]) copy(src, in.dataOffset + s[0], s[1] - s[0], dst);
        if ((total & 1) == 1) dst.write(0);
    }

    private static void put(byte[] b, int o, String s) {
        for (int i = 0; i < 4; i++) b[o + i] = (byte) s.charAt(i);
    }

    private static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    // ---- waveform --------------------------------------------------------------------------

    /**
     * Rough waveform for drawing: {@code bins} values in 0..1. WAV: real sample peaks (sampled
     * windows, so it's fast on big files). MP3: bytes per frame (a loudness/complexity proxy);
     * the app replaces it with decoded peaks when the phone can decode the file.
     */
    public static float[] peaks(File f, Info info, int bins) throws IOException {
        float[] p = new float[bins];
        if (info.kind.equals("mp3")) {
            int n = info.frameSize.length, first = info.skipFirst ? 1 : 0, cnt = n - first;
            if (cnt <= 0) return p;
            for (int i = 0; i < bins; i++) {
                int a = first + (int) ((long) i * cnt / bins), b = Math.max(a + 1, first + (int) ((long) (i + 1) * cnt / bins));
                long sum = 0; int c = 0;
                for (int k = a; k < b && k < n; k++) { sum += info.frameSize[k]; c++; }
                p[i] = c == 0 ? 0 : (float) sum / c;
            }
            return normalize(p);
        }
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            int win = Math.max(info.blockAlign * 256, 1024);
            win -= win % info.blockAlign;
            byte[] buf = new byte[win];
            int bytesPerSample = Math.max(1, info.bits / 8);
            for (int i = 0; i < bins; i++) {
                long at = info.dataOffset + (long) ((double) i / bins * info.dataSize);
                at -= at % info.blockAlign;
                long remain = info.dataOffset + info.dataSize - at;
                if (remain <= 0) break;
                r.seek(at);
                int got = r.read(buf, 0, (int) Math.min(win, remain));
                int peak = 0;
                for (int o = 0; o + bytesPerSample <= got; o += info.blockAlign) {
                    int v;
                    if (info.bits == 8) v = Math.abs((buf[o] & 0xFF) - 128) << 8;
                    else if (info.bits == 24) v = Math.abs(((buf[o + 2] << 8) | (buf[o + 1] & 0xFF)));
                    else if (info.bits == 32 && info.format == 3) {
                        float fv = Float.intBitsToFloat(le32(buf, o));
                        v = (int) (Math.min(1f, Math.abs(fv)) * 32767);
                    } else if (info.bits == 32) v = Math.abs(le32(buf, o) >> 16);
                    else v = Math.abs((short) le16(buf, o));
                    if (v > peak) peak = v;
                }
                p[i] = peak;
            }
            return normalize(p);
        }
    }

    private static float[] normalize(float[] p) {
        float max = 0;
        for (float v : p) if (v > max) max = v;
        if (max <= 0) return p;
        for (int i = 0; i < p.length; i++) p[i] /= max;
        return p;
    }
}
