import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerUtils;
import javazoom.jl.decoder.SampleBuffer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 工单 01 的一次性原型，不是生产代码。逐条打印验收条件要的事实，由 run.sh 编译并运行。
 * 「帧」指 PCM 采样帧，MP3 的压缩单位写作「MP3 帧」。
 */
public class DecoderSpike {

    // ---------------------------------------------------------------- 自己的帧头扫描，作为独立于库的参照

    /** 一个 MP3 帧：文件偏移、含帧头的长度、主数据槽字节数。 */
    record Mp3Frame(int offset, int length, int version, int rate, int channels, int frames, int slots, boolean meta) {
        int end() { return offset + length; }
    }

    static final int[][] KBPS = {
            {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},
            {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160}};
    static final int[] RATE1 = {44100, 48000, 32000};

    static Mp3Frame parse(byte[] d, int at) {
        if (at + 4 > d.length) return null;
        int h = (d[at] & 255) << 24 | (d[at + 1] & 255) << 16 | (d[at + 2] & 255) << 8 | d[at + 3] & 255;
        int ver = h >>> 19 & 3, layer = h >>> 17 & 3, br = h >>> 12 & 15, sr = h >>> 10 & 3;
        if (h >>> 21 != 0x7ff || ver == 1 || layer != 1 || br == 0 || br == 15 || sr == 3) return null;
        boolean m1 = ver == 3;
        int rate = RATE1[sr] / (m1 ? 1 : ver == 2 ? 2 : 4);
        int len = (m1 ? 144 : 72) * KBPS[m1 ? 0 : 1][br] * 1000 / rate + (h >>> 9 & 1);
        int ch = (h >>> 6 & 3) == 3 ? 1 : 2;
        int side = m1 ? (ch == 1 ? 17 : 32) : (ch == 1 ? 9 : 17);
        int crc = (h >>> 16 & 1) == 0 ? 2 : 0;
        if (at + len > d.length) return null;
        int mark = at + 4 + side;
        boolean meta = startsWith(d, mark, "Xing") || startsWith(d, mark, "Info") || startsWith(d, at + 36, "VBRI");
        return new Mp3Frame(at, len, ver, rate, ch, m1 ? 1152 : 576, len - 4 - crc - side, meta);
    }

    static int id3v2Size(byte[] d) {
        if (d.length < 10 || d[0] != 'I' || d[1] != 'D' || d[2] != '3') return 0;
        return 10 + ((d[6] & 127) << 21 | (d[7] & 127) << 14 | (d[8] & 127) << 7 | d[9] & 127);
    }

    /** 扫出全部 MP3 帧；meta 只留给开头那一个。 */
    static List<Mp3Frame> scan(byte[] d) {
        List<Mp3Frame> out = new ArrayList<>();
        int at = id3v2Size(d);
        while (at + 4 <= d.length) {
            Mp3Frame f = parse(d, at);
            if (f != null && (f.end() + 4 > d.length || parse(d, f.end()) != null || startsWith(d, f.end(), "TAG") || !out.isEmpty())) {
                out.add(f);
                at = f.end();
            } else {
                at++;
            }
        }
        return out;
    }

    static List<Mp3Frame> audio(byte[] d) {
        List<Mp3Frame> all = scan(d);
        return all.get(0).meta() ? all.subList(1, all.size()) : all;
    }

    static boolean startsWith(byte[] d, int at, String s) {
        for (int i = 0; i < s.length(); i++) if (at + i >= d.length || d[at + i] != s.charAt(i)) return false;
        return true;
    }

    // ---------------------------------------------------------------- 库的用法

    /** 一次 readFrame + decodeFrame 的结果。start 是库实际取用的 MP3 帧的偏移。 */
    record Out(long start, short[] pcm, Throwable error) {}

    /** 生产代码会照抄的那几行。 */
    static final class Lib {
        final Bitstream stream;
        final Decoder decoder = new Decoder();
        SampleBuffer last;

        Lib(InputStream in) { stream = new Bitstream(in); }

        Out next() throws BitstreamException {
            Header h = stream.readFrame();
            if (h == null) return null;
            long start = stream.position() - h.framesize - 4;
            try {
                SampleBuffer b = last = (SampleBuffer) decoder.decodeFrame(h, stream);
                return new Out(start, Arrays.copyOf(b.getBuffer(), b.getBufferLength()), null);
            } catch (Exception e) {
                return new Out(start, new short[0], e);
            } finally {
                stream.closeFrame();
            }
        }
    }

    static List<Out> decodeAll(InputStream in) throws BitstreamException {
        Lib lib = new Lib(in);
        List<Out> out = new ArrayList<>();
        for (Out o; (o = lib.next()) != null; ) out.add(o);
        return out;
    }

    static InputStream from(byte[] d, int at) { return new ByteArrayInputStream(d, at, d.length - at); }

    /** 只把索引里的 MP3 帧首尾相接地喂给库，库永远看不到标签与垃圾。 */
    static InputStream fed(byte[] d, List<Mp3Frame> index) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (Mp3Frame f : index) b.write(d, f.offset(), f.length());
        return new ByteArrayInputStream(b.toByteArray());
    }

    // ---------------------------------------------------------------- 各小节

    static void title(String s) { System.out.println("\n== " + s + " =="); }

    static void p(String f, Object... a) { System.out.println(a.length == 0 ? f : f.formatted(a)); }

    static List<Out> full(byte[] d) throws Exception {
        title("从头解到尾");
        p("JDK %s", Runtime.version());
        List<Mp3Frame> all = scan(d);
        List<Mp3Frame> idx = audio(d);
        p("文件 %d 字节，ID3v2 %d 字节，自扫 MP3 帧 %d 个，其中开头元数据帧 %d 个", d.length, id3v2Size(d), all.size(), all.size() - idx.size());
        TreeMap<String, Integer> kinds = new TreeMap<>();
        for (Mp3Frame f : idx) kinds.merge(f.rate() + " Hz/" + f.channels() + " ch/长 " + f.length() + "/槽 " + f.slots(), 1, Integer::sum);
        p("帧头统计 %s；末帧结束于 %d", kinds, idx.get(idx.size() - 1).end());
        long t = System.nanoTime();
        List<Out> outs = decodeAll(from(d, 0));
        double sec = (System.nanoTime() - t) / 1e9;
        TreeMap<Integer, Integer> lens = new TreeMap<>();
        int errors = 0, misplaced = 0, peak = 0, zeroMp3Frames = 0;
        long n = 0;
        double sq = 0, lag = 0;
        for (int i = 0; i < outs.size(); i++) {
            Out o = outs.get(i);
            lens.merge(o.pcm().length, 1, Integer::sum);
            if (o.error() != null) errors++;
            if (i >= idx.size() || o.start() != idx.get(i).offset()) misplaced++;
            boolean zero = true;
            for (int j = 0; j < o.pcm().length; j++) {
                int s = o.pcm()[j];
                peak = Math.max(peak, Math.abs(s));
                sq += (double) s * s;
                if (j >= 2) lag += (double) s * o.pcm()[j - 2];
                if (s != 0) zero = false;
                n++;
            }
            if (zero) zeroMp3Frames++;
        }
        Lib one = new Lib(from(d, 0));
        Header h = one.stream.readFrame();
        SampleBuffer b = (SampleBuffer) one.decoder.decodeFrame(h, one.stream);
        p("库交出 MP3 帧 %d 个，异常 %d 个，与自扫偏移不一致 %d 个", outs.size(), errors, misplaced);
        p("每个 MP3 帧的 short 数 → 个数：%s；声道 %d，采样率 %d", lens, b.getChannelCount(), b.getSampleFrequency());
        p("总帧数 %d，时长 %.3f 秒，解码耗时 %.2f 秒", n / b.getChannelCount(), n / (double) b.getChannelCount() / b.getSampleFrequency(), sec);
        p("峰值 %d，RMS %.1f，相邻帧自相关 %.3f，全零的 MP3 帧 %d 个", peak, Math.sqrt(sq / n), lag / sq, zeroMp3Frames);
        p("首帧 Header：%s；version=%d layer=%d mode=%d vbr=%b", h, h.version(), h.layer(), h.mode(), h.vbr());
        p("同一个 Decoder 每次返回的是否同一个 SampleBuffer：%b", sameBuffer(d));
        return outs;
    }

    static boolean sameBuffer(byte[] d) throws Exception {
        Bitstream s = new Bitstream(from(d, 0));
        Decoder dec = new Decoder();
        Object a = dec.decodeFrame(s.readFrame(), s);
        s.closeFrame();
        Object b = dec.decodeFrame(s.readFrame(), s);
        return a == b;
    }

    /** 与 ffmpeg 的解码结果对照：找对齐偏移，再比增益与残差。 */
    static void reference(List<Out> outs, Path pcm) throws Exception {
        title("与 ffmpeg 对照（真实曲目）");
        if (!Files.exists(pcm)) { p("没有对照 PCM，跳过"); return; }
        byte[] raw = Files.readAllBytes(pcm);
        short[] ours = concat(outs);
        int m = ours.length / 2, r = raw.length / 4, win = 4000, mid = m / 2;
        int bestOff = 0;
        double best = Double.MAX_VALUE;
        for (int off = -3000; off <= 3000; off++) {
            double e = 0;
            for (int i = 0; i < win; i++) {
                double x = ours[2 * (mid + i)] - le(raw, 2 * (mid + off + i));
                e += x * x;
            }
            if (e < best) { best = e; bestOff = off; }
        }
        double xy = 0, xx = 0;
        for (int i = 0; i < m; i++) {
            int j = i + bestOff;
            if (j < 0 || j >= r) continue;
            for (int c = 0; c < 2; c++) { double a = ours[2 * i + c], b = le(raw, 2 * j + c); xy += a * b; xx += a * a; }
        }
        double fitted = xy / xx, gain = 32768 / 32700.0, worst = 0, sumDirect = 0, sumSwapped = 0;
        long cnt = 0, clipped = 0;
        for (int i = 0; i < m; i++) {
            int j = i + bestOff;
            if (j < 0 || j >= r) continue;
            for (int c = 0; c < 2; c++) {
                if (Math.abs(ours[2 * i + c]) >= 32690) { clipped++; continue; }
                double a = ours[2 * i + c] * gain;
                double e = a - le(raw, 2 * j + c), s = a - le(raw, 2 * j + 1 - c);
                worst = Math.max(worst, Math.abs(e));
                sumDirect += e * e; sumSwapped += s * s; cnt++;
            }
        }
        p("ffmpeg %d 帧，库 %d 帧，对齐偏移 %d；拟合增益 %.6f（库满刻度取 32700，32768/32700=%.6f）", r, m, bestOff, fitted, gain);
        p("按 32768/32700 补偿后残差（除去削顶的 %d 个样本）：最大 %.2f，RMS %.3f；左右对调时 RMS %.1f", clipped, worst, Math.sqrt(sumDirect / cnt), Math.sqrt(sumSwapped / cnt));
    }

    static int le(byte[] raw, int i) { return i < 0 || 2 * i + 1 >= raw.length ? 0 : (short) (raw[2 * i] & 255 | raw[2 * i + 1] << 8); }

    static short[] concat(List<Out> outs) {
        int n = 0;
        for (Out o : outs) n += o.pcm().length;
        short[] all = new short[n];
        n = 0;
        for (Out o : outs) { System.arraycopy(o.pcm(), 0, all, n, o.pcm().length); n += o.pcm().length; }
        return all;
    }

    static void interleave(Path dir) throws Exception {
        title("声道交错（只有左声道有声的样本）");
        Path f = dir.resolve("left-only.mp3");
        if (!Files.exists(f)) { p("没有样本，跳过"); return; }
        int[] peak = new int[2];
        short[] all = concat(decodeAll(from(Files.readAllBytes(f), 0)));
        for (int i = 0; i < all.length; i++) peak[i % 2] = Math.max(peak[i % 2], Math.abs(all[i]));
        p("偶数下标（0,2,4…）峰值 %d，奇数下标峰值 %d", peak[0], peak[1]);
    }

    static void convenienceApi(byte[] d) {
        title("便利方法 Decoder.decodeNextFrame 能不能连续用");
        Bitstream s = new Bitstream(from(d, 0));
        Decoder dec = new Decoder();
        for (int i = 0; i < 3; i++) {
            try {
                SampleBuffer b = dec.decodeNextFrame(s);
                p("第 %d 次：getBufferLength()=%d", i + 1, b.getBufferLength());
            } catch (Exception e) {
                p("第 %d 次：%s", i + 1, e);
                return;
            }
        }
    }

    // ---------------- 合成的静音 MP3 帧

    /** 4 字节帧头加全零：边信息与主数据都是 0。 */
    static byte[] silent(int header) {
        byte[] probe = new byte[4096];
        put(probe, 0, header);
        Mp3Frame f = parse(probe, 0);
        return Arrays.copyOf(probe, f.length());
    }

    static void put(byte[] d, int at, int h) { for (int i = 0; i < 4; i++) d[at + i] = (byte) (h >>> 24 - 8 * i); }

    static byte[] repeat(byte[] one, int n) {
        byte[] d = new byte[one.length * n];
        for (int i = 0; i < n; i++) System.arraycopy(one, 0, d, i * one.length, one.length);
        return d;
    }

    static byte[] join(byte[]... parts) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] x : parts) b.writeBytes(x);
        return b.toByteArray();
    }

    static final int M1_ST = 0xFFFB9000, M1_MO = 0xFFFB90C0, M2_ST = 0xFFF38000, M2_MO = 0xFFF380C0, M25_ST = 0xFFE38000, M25_MO = 0xFFE380C0;

    static void silence() throws Exception {
        title("手工拼的静音 MP3 帧");
        Map<String, Integer> kinds = new java.util.LinkedHashMap<>();
        kinds.put("MPEG-1 双声道", M1_ST); kinds.put("MPEG-1 单声道", M1_MO);
        kinds.put("MPEG-2 双声道", M2_ST); kinds.put("MPEG-2 单声道", M2_MO);
        kinds.put("MPEG-2.5 双声道", M25_ST); kinds.put("MPEG-2.5 单声道", M25_MO);
        for (var e : kinds.entrySet()) {
            byte[] one = silent(e.getValue());
            Mp3Frame f = parse(one, 0);
            for (int n : new int[]{1, 10}) {
                List<Out> outs = decodeAll(from(repeat(one, n), 0));
                TreeSet<Integer> lens = new TreeSet<>();
                boolean zero = true;
                for (Out o : outs) { lens.add(o.pcm().length / f.channels()); for (short s : o.pcm()) zero &= s == 0; }
                p("%s 0x%08X（%d Hz，%d 字节）× %d：库交出 %d 个，每个 %s 帧，全零 %b", e.getKey(), e.getValue(), f.rate(), f.length(), n, outs.size(), lens, zero);
            }
        }
    }

    static void metaFrames(byte[] song) throws Exception {
        title("开头的 Xing / Info / VBRI 帧");
        p("真实曲目的第一个 MP3 帧是元数据帧：%b", scan(song).get(0).meta());
        byte[] one = silent(M1_ST);
        for (String tag : List.of("Xing", "Info", "VBRI")) {
            byte[] meta = one.clone();
            System.arraycopy(tag.getBytes(StandardCharsets.ISO_8859_1), 0, meta, 36, 4);
            int first = decodeAll(from(join(meta, repeat(one, 5)), 0)).size();
            int second = decodeAll(from(join(one, meta, repeat(one, 5)), 0)).size();
            int crc = decodeAll(from(withCrc(join(meta, repeat(one, 5)), one.length), 0)).size();
            p("%s 在开头 + 5 个音频 MP3 帧：库交出 %d 个；放在第二个位置（前后共 6 个音频）：%d 个；帧头带 CRC 时（标记位置不变）：%d 个", tag, first, second, crc);
        }
    }

    static void vbriOffset() throws Exception {
        byte[] one = silent(M1_ST);
        for (int at : new int[]{36, 40}) {
            byte[] meta = one.clone();
            System.arraycopy("VBRI".getBytes(StandardCharsets.ISO_8859_1), 0, meta, at, 4);
            p("VBRI 标记放在 MP3 帧起点后 %d 字节：库交出 %d 个（5 个音频 MP3 帧）", at, decodeAll(from(join(meta, repeat(one, 5)), 0)).size());
        }
    }

    /** 在合成的静音 MP3 帧上改边信息，稳定触发两种坏帧；坏帧放在 10 个里的第 5 个。 */
    static void badFrameRecipes() throws Exception {
        title("合成坏帧的确定做法（下标从 MP3 帧起点算）");
        Map<String, int[][]> recipes = new java.util.LinkedHashMap<>();
        recipes.put("MPEG-1 双声道，big_values=511：[8]=FF [9]=80", new int[][]{{M1_ST}, {8, 0xFF}, {9, 0x80}});
        recipes.put("MPEG-2 双声道，big_values=511：[6]=03 [7]=FE", new int[][]{{M2_ST}, {6, 0x03}, {7, 0xFE}});
        recipes.put("MPEG-1 双声道，main_data_begin=511：[4]=FF [5]=80（放第 1 个）", new int[][]{{M1_ST}, {4, 0xFF}, {5, 0x80}});
        recipes.put("MPEG-2 双声道，main_data_begin=255：[4]=FF（放第 1 个）", new int[][]{{M2_ST}, {4, 0xFF}});
        recipes.put("MPEG-1 双声道，主数据全 FF", new int[][]{{M1_ST}});
        for (var e : recipes.entrySet()) {
            int[][] r = e.getValue();
            byte[] one = silent(r[0][0]), bad = one.clone();
            for (int i = 1; i < r.length; i++) bad[r[i][0]] = (byte) r[i][1];
            if (r.length == 1) Arrays.fill(bad, 36, bad.length, (byte) 0xFF);
            boolean first = e.getKey().contains("放第 1 个");
            byte[] d = first ? join(bad, repeat(one, 9)) : join(repeat(one, 4), bad, repeat(one, 5));
            StringBuilder b = new StringBuilder();
            for (Out o : decodeAll(from(d, 0))) b.append(o.error() != null ? o.error().getClass().getSimpleName() : "" + o.pcm().length).append(' ');
            p("%s → %s", e.getKey(), b);
        }
    }

    static byte[] withCrc(byte[] d, int step) {
        byte[] c = d.clone();
        for (int i = 0; i < c.length; i += step) c[i + 1] &= (byte) 0xFE;
        return c;
    }

    static void surroundings() throws Exception {
        title("MP3 帧周围有别的东西时，库自己的同步会丢什么（10 个静音 MP3 帧）");
        byte[] one = silent(M1_ST), ten = repeat(one, 10);
        byte[] tag = Arrays.copyOf("TAGtitle".getBytes(StandardCharsets.ISO_8859_1), 128);
        byte[] junk = new byte[37];
        Arrays.fill(junk, (byte) 0x55);
        Map<String, byte[]> cases = new java.util.LinkedHashMap<>();
        cases.put("原样", ten);
        cases.put("末尾 ID3v1", join(ten, tag));
        cases.put("第 5、6 个之间夹 37 字节垃圾", join(repeat(one, 5), junk, repeat(one, 5)));
        cases.put("第 6 个是单声道", join(repeat(one, 5), silent(M1_MO), repeat(one, 4)));
        cases.put("第 6 个是 48 kHz", join(repeat(one, 5), silent(M1_ST | 0x400), repeat(one, 4)));
        cases.put("第 6 个换成 320 kbps", join(repeat(one, 5), silent(0xFFFBE000), repeat(one, 4)));
        cases.put("末尾截掉 100 字节", Arrays.copyOf(ten, ten.length - 100));
        for (var e : cases.entrySet()) {
            byte[] d = e.getValue();
            List<Mp3Frame> idx = audio(d);
            Mp3Frame a = idx.get(0);
            List<Mp3Frame> same = idx.stream().filter(f -> f.rate() == a.rate() && f.channels() == a.channels() && f.version() == a.version()).toList();
            p("%s：自扫 %d 个（同格式 %d 个），直接喂文件库交出 %d 个，按索引喂同格式的库交出 %d 个", e.getKey(), idx.size(), same.size(),
                    decodeAll(from(d, 0)).size(), decodeAll(fed(d, same)).size());
        }
    }

    static void ioFailure(byte[] d) {
        title("读盘失败从哪里冒出来");
        int limit = audio(d).get(50).offset();
        InputStream in = new InputStream() {
            int at;
            public int read() throws IOException { if (at >= limit) throw new IOException("模拟读盘失败"); return d[at++] & 255; }
            public int read(byte[] b, int o, int n) throws IOException {
                if (at >= limit) throw new IOException("模拟读盘失败");
                n = Math.min(n, limit - at); System.arraycopy(d, at, b, o, n); at += n; return n;
            }
        };
        Lib lib = new Lib(in);
        int n = 0;
        try {
            while (lib.next() != null) n++;
            p("没有抛出，交出 %d 个", n);
        } catch (BitstreamException e) {
            p("交出 %d 个之后 readFrame() 抛 %s，errorCode=%d（STREAM_ERROR=%d），getCause()=%s，getException()=%s", n, e, e.getErrorCode(), Bitstream.STREAM_ERROR, e.getCause(), e.getException());
        }
    }

    // ---------------- 损坏

    static void corruption(String name, byte[] song, List<Out> clean) throws Exception {
        title("破坏一个 MP3 帧（每种 3000 次，从前 10 个 MP3 帧处起解，看到后 15 个）");
        p("流：%s", name);
        List<Mp3Frame> idx = audio(song);
        for (String kind : List.of("主数据全 0", "主数据全 FF", "主数据随机", "边信息随机", "边信息全 FF", "帧头以外全随机", "帧头清零")) {
            Random rnd = new Random(1);
            TreeMap<String, Integer> what = new TreeMap<>();
            TreeMap<Integer, Integer> recover = new TreeMap<>();
            TreeMap<Integer, Integer> missing = new TreeMap<>();
            int worst = 0, partialAfterThrow = 0;
            for (int t = 0; t < 3000; t++) {
                int n = 20 + rnd.nextInt(idx.size() - 60);
                Mp3Frame f = idx.get(n);
                int from = idx.get(n - 10).offset(), to = idx.get(n + 15).end();
                byte[] d = Arrays.copyOfRange(song, from, to);
                int at = f.offset() - from, body = f.length() - f.slots();
                byte[] r = new byte[f.length()];
                rnd.nextBytes(r);
                for (int i = 0; i < f.length(); i++) {
                    boolean head = i < 4, side = !head && i < body, main = i >= body;
                    switch (kind) {
                        case "主数据全 0" -> { if (main) d[at + i] = 0; }
                        case "主数据全 FF" -> { if (main) d[at + i] = -1; }
                        case "主数据随机" -> { if (main) d[at + i] = r[i]; }
                        case "边信息随机" -> { if (side) d[at + i] = r[i]; }
                        case "边信息全 FF" -> { if (side) d[at + i] = -1; }
                        case "帧头以外全随机" -> { if (!head) d[at + i] = r[i]; }
                        default -> { if (head) d[at + i] = 0; }
                    }
                }
                Lib lib = new Lib(new ByteArrayInputStream(d));
                int seen = 0, lastBad = n - 1;
                for (Out o; (o = lib.next()) != null; ) {
                    seen++;
                    int i = indexOf(idx, (int) o.start() + from);
                    if (i < 0) { what.merge("取到了索引之外的偏移", 1, Integer::sum); continue; }
                    if (i < n) continue;
                    boolean same = o.error() == null && Arrays.equals(o.pcm(), clean.get(i).pcm());
                    if (!same) lastBad = Math.max(lastBad, i);
                    if (o.error() != null) {
                        what.merge(where(i - n) + "抛 " + o.error().getClass().getSimpleName() + "@" + o.error().getStackTrace()[0].getMethodName() + "（" + o.error().getMessage() + "）", 1, Integer::sum);
                        if (lib.last != null && lib.last.getBufferLength() > 0) partialAfterThrow++;
                    } else if (o.pcm().length != clean.get(i).pcm().length) {
                        what.merge(where(i - n) + "返回 " + o.pcm().length + " 个 short", 1, Integer::sum);
                    } else if (!same) {
                        what.merge(where(i - n) + "返回满额但内容不同", 1, Integer::sum);
                        for (short s : o.pcm()) worst = Math.max(worst, Math.abs(s));
                    }
                }
                missing.merge(26 - seen, 1, Integer::sum);
                recover.merge(lastBad - n + 1, 1, Integer::sum);
            }
            p("%s\n   现象 %s\n   受影响的 MP3 帧数（含被破坏的）→ 次数 %s；库少交出的 MP3 帧 → 次数 %s；错帧峰值 %d；抛异常后缓冲里留有半截样本 %d 次", kind, what, recover, missing, worst, partialAfterThrow);
        }
    }

    static String where(int d) { return d == 0 ? "本帧" : "之后的帧"; }

    static int indexOf(List<Mp3Frame> idx, int offset) {
        int lo = 0, hi = idx.size() - 1;
        while (lo <= hi) {
            int m = lo + hi >>> 1, o = idx.get(m).offset();
            if (o == offset) return m;
            if (o < offset) lo = m + 1; else hi = m - 1;
        }
        return -1;
    }

    // ---------------- 跳转提前量

    /** 从 n-k 处用全新状态起解，返回第 n 个 MP3 帧的结果。 */
    static Out fresh(byte[] d, List<Mp3Frame> idx, int n, int k) throws BitstreamException {
        Lib lib = new Lib(from(d, idx.get(n - k).offset()));
        Out o = null;
        for (int i = 0; i <= k; i++) o = lib.next();
        if (o.start() + idx.get(n - k).offset() != idx.get(n).offset()) throw new IllegalStateException("没对上");
        return o;
    }

    static void leadIn(byte[] d, List<Out> seq, int step) throws Exception {
        List<Mp3Frame> idx = audio(d);
        if (seq.size() < idx.size()) p("   注意：顺序解码交出 %d 个，自扫 %d 个", seq.size(), idx.size());
        int last = Math.min(seq.size(), idx.size()) - 1;
        TreeMap<Integer, Integer> need = new TreeMap<>();
        TreeMap<Integer, int[]> perK = new TreeMap<>();
        int tested = 0, ruleMax = 0, ruleBad = 0, over = 0;
        for (int n = Math.min(100, last / 2); n <= last; n += step) {
            tested++;
            int k = 0;
            for (; k <= 100; k++) {
                Out o = fresh(d, idx, n, k);
                int[] s = perK.computeIfAbsent(k, x -> new int[4]);
                if (o.error() != null) { s[3]++; continue; }
                if (o.pcm().length == 0) { s[0]++; continue; }
                int w = 0;
                short[] ref = seq.get(n).pcm();
                for (int i = 0; i < ref.length; i++) w = Math.max(w, Math.abs(ref[i] - o.pcm()[i]));
                if (w == 0) break;
                s[1]++; s[2] = Math.max(s[2], w);
            }
            if (k > 100) over++;
            need.merge(k, 1, Integer::sum);
            // 按槽字节数推算的提前量：先退 1 个（LSF 退 2 个），再退到比特储备上限为止
            boolean m1 = idx.get(n).version() == 3;
            int rule = m1 ? 1 : 2, bytes = 0, cap = m1 ? 511 : 255;
            while (bytes < cap && rule < n) bytes += idx.get(n - ++rule).slots();
            ruleMax = Math.max(ruleMax, rule);
            if (!Arrays.equals(fresh(d, idx, n, rule).pcm(), seq.get(n).pcm())) ruleBad++;
        }
        StringBuilder b = new StringBuilder();
        int top = need.lastKey();
        perK.forEach((k, s) -> { if (k >= top - 3 && s[0] + s[1] + s[3] > 0) b.append(" k=%d:空%d/差%d(最大%d)/抛%d".formatted(k, s[0], s[1], s[2], s[3])); });
        p("   测了 %d 个位置；逐样本一致所需最小 k → 位置数 %s%s", tested, need, over > 0 ? "（>100 的 " + over + " 个）" : "");
        p("   最大 k 之前 3 档的不一致（空=0 个 short）：%s", b.length() == 0 ? " 无" : b);
        p("   按字节推算的提前量：最大 %d，仍不一致 %d 个", ruleMax, ruleBad);
    }

    static void seekReuse(byte[] d, List<Out> seq) throws Exception {
        title("复用同一个 Decoder 跳转：调与不调 seekNotify，及只跳过不解码");
        List<Mp3Frame> idx = audio(d);
        for (boolean notify : new boolean[]{true, false}) {
            Bitstream s = new Bitstream(new javazoom.jl.decoder.Source() {
                int at;
                public int read(byte[] b, int o, int n) { if (at >= d.length) return -1; n = Math.min(n, d.length - at); System.arraycopy(d, at, b, o, n); at += n; return n; }
                public boolean willReadBlock() { return false; }
                public boolean isSeekable() { return true; }
                public long length() { return d.length; }
                public long tell() { return at; }
                public long seek(long pos) { at = (int) Math.min(pos, d.length); return at; }
            });
            Decoder dec = new Decoder();
            Random rnd = new Random(2);
            int bad = 0, thrown = 0;
            for (int t = 0; t < 500; t++) {
                int n = 100 + rnd.nextInt(idx.size() - 200);
                s.seek(idx.get(n - 10).offset());
                if (notify) dec.seekNotify();
                short[] got = null;
                for (int i = 0; i <= 10; i++) {
                    Header h = s.readFrame();
                    try { SampleBuffer b = (SampleBuffer) dec.decodeFrame(h, s); got = Arrays.copyOf(b.getBuffer(), b.getBufferLength()); }
                    catch (RuntimeException e) { thrown++; got = null; }
                    s.closeFrame();
                }
                if (!Arrays.equals(got, seq.get(n).pcm())) bad++;
            }
            p("Bitstream.seek 到前 10 个处%s：500 次里目标不一致 %d 次，途中抛异常 %d 次", notify ? " + Decoder.seekNotify()" : "，不调 seekNotify", bad, thrown);
        }
        for (boolean notify : new boolean[]{true, false}) {
            Lib lib = new Lib(from(d, idx.get(1000).offset()));
            for (int i = 0; i < 20; i++) lib.next();
            for (int i = 0; i < 100; i++) { lib.stream.readFrame(); lib.stream.closeFrame(); }
            if (notify) lib.decoder.seekNotify();
            StringBuilder b = new StringBuilder();
            for (int i = 1120; i < 1130; i++) {
                Out o = lib.next();
                b.append(o.start() + idx.get(1000).offset() != idx.get(i).offset() ? "错位 " : o.error() != null ? "抛 " : o.pcm().length == 0 ? "空 " : Arrays.equals(o.pcm(), seq.get(i).pcm()) ? "一致 " : "不同 ");
            }
            p("readFrame + closeFrame 跳过 100 个%s，之后 10 个：%s", notify ? " + seekNotify" : "，不调 seekNotify", b);
        }
    }

    static void rewindAndFeed(byte[] d, List<Out> seq) throws Exception {
        title("回到开头、换 Bitstream、按索引喂");
        List<Mp3Frame> idx = audio(d);
        Path tmp = Files.createTempFile(Path.of("target/decoder-spike"), "seek", ".mp3");
        Files.write(tmp, d);
        for (long to : new long[]{0, idx.get(0).offset()}) {
            try (Bitstream s = new Bitstream(new javazoom.jl.decoder.FileSource(tmp))) {
                Decoder dec = new Decoder();
                for (int i = 0; i < 500; i++) { dec.decodeFrame(s.readFrame(), s); s.closeFrame(); }
                s.seek(to);
                dec.seekNotify();
                long start = -1;
                int equal = 0, count = 300;
                for (int i = 0; i < count; i++) {
                    Header h = s.readFrame();
                    if (i == 0) start = s.position() - h.framesize - 4;
                    SampleBuffer b = (SampleBuffer) dec.decodeFrame(h, s);
                    if (Arrays.equals(Arrays.copyOf(b.getBuffer(), b.getBufferLength()), seq.get(i).pcm())) equal++;
                    s.closeFrame();
                }
                p("解 500 个后 seek(%d) + seekNotify：下一个取到的 MP3 帧偏移 %d（元数据帧在 %d，首个音频在 %d），随后 %d 个里与首次顺序解码同序号一致的 %d 个", to, start, scan(d).get(0).offset(), idx.get(0).offset(), count, equal);
            }
        }
        Files.delete(tmp);

        Lib lib = new Lib(from(d, idx.get(1000).offset()));
        for (int i = 0; i < 20; i++) lib.next();
        Bitstream two = new Bitstream(from(d, idx.get(1020).offset()));
        String r;
        try {
            SampleBuffer b = (SampleBuffer) lib.decoder.decodeFrame(two.readFrame(), two);
            r = "返回 " + b.getBufferLength() + " 个 short，与顺序解码一致 " + Arrays.equals(Arrays.copyOf(b.getBuffer(), b.getBufferLength()), seq.get(1020).pcm());
        } catch (RuntimeException e) { r = "抛 " + e; }
        p("同一个 Decoder 解过 20 个后，下一个 MP3 帧改由另一个 Bitstream 提供：%s", r);

        List<Out> fed = decodeAll(fed(d, idx));
        boolean same = fed.size() == seq.size();
        for (int i = 0; same && i < fed.size(); i++) same = Arrays.equals(fed.get(i).pcm(), seq.get(i).pcm());
        p("只喂索引里的 MP3 帧（首尾相接的 InputStream）与直接喂整个文件，结果逐样本一致：%b", same);

        long t = System.nanoTime();
        for (int i = 0; i < 2000; i++) fresh(d, idx, 100 + i * 4, 10);
        p("一次跳转（新建 Bitstream + Decoder，解 11 个 MP3 帧）平均 %.2f 毫秒", (System.nanoTime() - t) / 2000 / 1e6);
    }

    public static void main(String[] a) throws Exception {
        if (a[0].equals("--one-frame")) {
            try {
                Out o = new Lib(from(Files.readAllBytes(Path.of(a[1])), 0)).next();
                p(o.error() == null ? "正常，" + o.pcm().length + " 个 short" : "decodeFrame 抛 " + o.error());
            } catch (Throwable e) {
                p("抛 " + e + "，cause=" + e.getCause());
            }
            return;
        }
        TreeSet<String> asked = new TreeSet<>();
        JavaLayerUtils.setHook(name -> { asked.add(name); return JavaLayerUtils.class.getResourceAsStream(name); });
        new Decoder();
        p("只 new Decoder() 时要过的资源：%s", asked);
        byte[] song = Files.readAllBytes(Path.of(a[0]));
        Path dir = Path.of(a[1]);
        List<Out> seq = full(song);
        reference(seq, dir.resolve("song.pcm"));
        interleave(dir);
        convenienceApi(song);
        silence();
        metaFrames(song);
        vbriOffset();
        badFrameRecipes();
        surroundings();
        ioFailure(song);
        corruption("真实曲目", song, seq);
        Path lsf = dir.resolve("m2-064-22k-st.mp3");
        if (Files.exists(lsf)) { byte[] d = Files.readAllBytes(lsf); corruption(lsf.getFileName().toString(), d, decodeAll(from(d, 0))); }
        title("跳转提前量：全新 Bitstream + Decoder 从目标前 k 个 MP3 帧处起解");
        p("真实曲目（逐个位置）");
        leadIn(song, seq, 1);
        if (Files.isDirectory(dir)) {
            List<Path> fs;
            try (var st = Files.list(dir)) { fs = st.filter(f -> f.getFileName().toString().matches("m\\d.*\\.mp3")).sorted().toList(); }
            for (Path f : fs) {
                byte[] d = Files.readAllBytes(f);
                Mp3Frame h = audio(d).get(0);
                p("%s（%d Hz，%d 声道，首帧槽 %d 字节，自扫 %d 个，元数据帧 %d 个）", f.getFileName(), h.rate(), h.channels(), h.slots(), audio(d).size(), scan(d).size() - audio(d).size());
                leadIn(d, decodeAll(from(d, 0)), 1);
            }
        }
        seekReuse(song, seq);
        rewindAndFeed(song, seq);
        title("解码期间向类路径要过的资源");
        p("%s（相对 javazoom.jl.decoder 包）", asked);
    }
}
