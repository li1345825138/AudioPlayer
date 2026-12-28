import javax.sound.sampled.AudioFormat;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;

/**
 * MP3 帧源的行为测试，全部经由 {@link FrameSource} 这道接缝。
 * 合成文件用 {@link SilentMp3} 拼；全程不碰音频线，WSL 无音频设备也能跑。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class Mp3FrameSourceTest {

    /** 44100Hz 128kbps 的 MP3 帧的字节数 */
    private static final int MP3_FRAME_BYTES = 417;

    private static final String SYSTEM_ERROR_REASON = "The file could not be read: the system reported an error";

    /**
     * @param args 不带参数时跑全部断言；带一个文件路径时只读那个文件，供 {@link #failuresLogged} 另起的 JVM 用
     */
    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            readForDiagnostics(new File(args[0]));
            return;
        }
        chosenByExtension();
        format();
        sequentialRead();
        channelOrderAndEndianness();
        chunkedRead();
        seekMatchesSequentialRead();
        seekAcrossMismatched();
        seekClamp();
        surroundingsIgnored();
        infoFrameInTheMiddle();
        badMp3Frames();
        damagedMainData();
        truncatedWhilePlaying();
        readAfterClose();
        readArgumentCheck();
        rejectedOnOpen();
        systemErrorOnOpen();
        failuresLogged();
        realTrack();

        System.exit(Expect.report(Mp3FrameSourceTest.class));
    }

    // ================= 用例 =================

    private static void chosenByExtension() throws IOException {
        Expect.section("按扩展名选中");
        for (String suffix : new String[]{".mp3", ".MP3", ".Mp3"}) {
            File file = writeTemp(suffix, SilentMp3.mp3Frames(4, 44100, 2, 128));
            try (FrameSource source = FrameSource.open(file)) {
                Expect.equal(source.frameCount(), 4 * 1152L, suffix + " 按 MP3 打开");
            } finally {
                cleanup(file);
            }
        }
    }

    private static void format() throws IOException {
        Expect.section("音频格式");
        expectFormat(44100, 2, 128, 4);
        expectFormat(48000, 1, 64, 2);
        expectFormat(22050, 2, 64, 4);
        expectFormat(11025, 1, 32, 2);
    }

    private static void expectFormat(int rate, int channels, int kbps, int frameSize) throws IOException {
        String what = rate + "Hz " + channels + " 声道：";
        File file = writeTemp(SilentMp3.mp3Frames(4, rate, channels, kbps));
        try (FrameSource source = FrameSource.open(file)) {
            AudioFormat format = source.format();
            Expect.equal(format.getEncoding(), AudioFormat.Encoding.PCM_SIGNED, what + "有符号");
            Expect.equal(format.getSampleSizeInBits(), 16, what + "16 位");
            Expect.isFalse(format.isBigEndian(), what + "小端");
            Expect.equal(format.getSampleRate(), (float) rate, what + "采样率");
            Expect.equal(format.getFrameRate(), (float) rate, what + "帧率");
            Expect.equal(format.getChannels(), channels, what + "声道数");
            Expect.equal(format.getFrameSize(), frameSize, what + "帧大小");
        } finally {
            cleanup(file);
        }
    }

    private static void sequentialRead() throws IOException {
        Expect.section("顺序读到末尾");
        expectSilence(44100, 2, 128, 10 * 1152 * 4);
        expectSilence(44100, 1, 128, 10 * 1152 * 2);
        expectSilence(22050, 2, 64, 10 * 576 * 4);
        expectSilence(11025, 1, 64, 10 * 576 * 2);
    }

    /** 10 个静音 MP3 帧，一次读完：字节数恰好，内容全零，随后是末尾 */
    private static void expectSilence(int rate, int channels, int kbps, int bytes) throws IOException {
        String what = rate + "Hz " + channels + " 声道：";
        File file = writeTemp(SilentMp3.mp3Frames(10, rate, channels, kbps));
        try (FrameSource source = FrameSource.open(file)) {
            Expect.equal(source.positionFrame(), 0L, what + "打开后在第 0 帧");
            byte[] buffer = new byte[bytes + 4000];
            Arrays.fill(buffer, (byte) 0x55);
            Expect.equal(source.read(buffer, 0, buffer.length), bytes, what + "一次读出全部");
            int nonZero = 0;
            for (int i = 0; i < bytes; i++) if (buffer[i] != 0) nonZero++;
            Expect.equal(nonZero, 0, what + "不为零的字节数");
            Expect.equal(source.positionFrame(), source.frameCount(), what + "读完后位置在末尾");
            Expect.equal(source.read(buffer, 0, buffer.length), -1, what + "末尾再读为 -1");
        } finally {
            cleanup(file);
        }
    }

    private static void channelOrderAndEndianness() throws IOException {
        Expect.section("声道顺序与字节序");
        // 只有左声道有声，而且很轻：字节序写反的话，读出来的绝对值会大上百倍
        byte[] mp3Frame = audible(44100, 2, 128, 0, 180, 0);
        short[] pcm = samples(readAll(mp3Frame, mp3Frame, mp3Frame, mp3Frame));
        int left = 0, right = 0;
        for (int i = 0; i < pcm.length; i += 2) {
            left = Math.max(left, Math.abs(pcm[i]));
            right = Math.max(right, Math.abs(pcm[i + 1]));
        }
        Expect.isTrue(left > 20 && left < 500, "左声道是很轻的声音，实际峰值 " + left);
        Expect.equal(right, 0, "右声道无声");
    }

    private static void chunkedRead() throws IOException {
        Expect.section("分块读取");
        byte[][] song = melody(20, 44100, 2, 128);
        byte[] whole = readAll(song);
        Expect.equal(whole.length, 20 * 1152 * 4, "一次读出的字节数");
        Expect.isTrue(distinctMp3Frames(whole, 1152 * 4) == 20, "各 MP3 帧的内容互不相同，错位能看出来");
        // 一帧、不足一个 MP3 帧、恰好一个、跨越边界、一次好几个
        for (int frames : new int[]{1, 100, 1152, 1153, 5000}) {
            Expect.isTrue(Arrays.equals(readInChunks(frames * 4, song), whole), "每次读 " + frames + " 帧，与一次读完一致");
        }
    }

    /** 每次至多读 chunk 字节，直到末尾；途中检查只交出整帧、读取位置跟着推进 */
    private static byte[] readInChunks(int chunk, byte[]... parts) throws IOException {
        File file = writeTemp(parts);
        try (FrameSource source = FrameSource.open(file)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            int frameSize = source.format().getFrameSize();
            // 前后各留一段，确认只写进了指定的范围
            byte[] buffer = new byte[chunk + 8];
            int wholeFrames = 0, inPlace = 0, reads = 0;
            for (int read; (read = source.read(buffer, 4, chunk)) != -1; reads++) {
                all.write(buffer, 4, read);
                if (read > 0 && read <= chunk && read % frameSize == 0) wholeFrames++;
                if (source.positionFrame() * frameSize == all.size()) inPlace++;
            }
            Expect.equal(wholeFrames, reads, "每次读 " + chunk + " 字节：都是整帧");
            Expect.equal(inPlace, reads, "每次读 " + chunk + " 字节：读取位置与读出的一致");
            Expect.isTrue(Arrays.equals(Arrays.copyOf(buffer, 4), new byte[4])
                    && Arrays.equals(Arrays.copyOfRange(buffer, chunk + 4, chunk + 8), new byte[4]), "没有写到范围之外");
            return all.toByteArray();
        } finally {
            cleanup(file);
        }
    }

    private static void seekMatchesSequentialRead() throws IOException {
        Expect.section("跳转后与顺序读一致");
        expectSeeksMatch(60, 44100, 2, 128);
        expectSeeksMatch(60, 44100, 2, 320);
        expectSeeksMatch(37, 48000, 1, 32);
        expectSeeksMatch(60, 22050, 2, 64);
        expectSeeksMatch(37, 11025, 1, 8);
        expectSeeksMatch(60, 44100, 2, 320, 32, 32, 40, 128, 32, 32, 32, 256);
        // 每个 MP3 帧只有 3 字节放主数据，比特储备横跨 85 个 MP3 帧
        expectSeeksMatch(400, 24000, 2, 8);
    }

    /** 坏的 MP3 帧里格式不一致的不会喂给解码库，跳转时往前退不能把它们算进去 */
    private static void seekAcrossMismatched() throws IOException {
        Expect.section("跨过格式不一致的 MP3 帧跳转");
        byte[] song = SilentMp3.concat(melody(40, 44100, 2, 128));
        int cut = 20 * MP3_FRAME_BYTES;
        File file = writeTemp(Arrays.copyOf(song, cut), SilentMp3.mp3Frames(6, 44100, 1, 128),
                Arrays.copyOfRange(song, cut, song.length));
        try (FrameSource source = FrameSource.open(file)) {
            byte[] whole = readToEnd(source);
            int length = 1152 * 4;
            Expect.equal(whole.length, 46 * length, "它们占着自己的位置");
            Expect.isTrue(isSilent(whole, 20 * length, 26 * length), "它们是静音");
            source.seekFrame(26 * 1152);
            Expect.isTrue(Arrays.equals(readToEnd(source), Arrays.copyOfRange(whole, 26 * length, whole.length)),
                    "跳到紧跟在后面的 MP3 帧，与顺序读一致");
        } finally {
            cleanup(file);
        }
    }

    /** 逐个 MP3 帧、来回跳着读，每次都与顺序读到同一处的内容逐字节比对 */
    private static void expectSeeksMatch(int count, int rate, int channels, int... kbps) throws IOException {
        String what = rate + "Hz " + channels + " 声道 " + Arrays.toString(kbps) + "kbps：";
        byte[][] song = melody(count, rate, channels, kbps);
        byte[] whole = readAll(song);
        int perMp3Frame = rate >= 32000 ? 1152 : 576;
        int frameSize = channels * 2;
        Expect.equal(distinctMp3Frames(whole, perMp3Frame * frameSize), count, what + "各 MP3 帧的内容互不相同");

        File file = writeTemp(song);
        try (FrameSource source = FrameSource.open(file)) {
            int seeks = 0, positions = 0, matches = 0;
            byte[] part = new byte[3 * perMp3Frame * frameSize];
            for (int i = 0; i < count; i++) {
                // 7 与 count 互质，每个 MP3 帧恰好到一次，有前有后；落点在 MP3 帧里的位置也各不相同
                int target = (i * 7 % count) * perMp3Frame + i * 131 % perMp3Frame;
                source.seekFrame(target);
                if (source.positionFrame() == target) positions++;
                int read = source.read(part, 0, part.length);
                int at = target * frameSize;
                if (Arrays.equals(part, 0, read, whole, at, at + read)) matches++;
                seeks++;
            }
            Expect.equal(positions, seeks, what + "跳转后的读取位置正是目标帧");
            Expect.equal(matches, seeks, what + "读出的内容与顺序读到同一处相同");

            source.seekFrame(0);
            Expect.isTrue(Arrays.equals(readToEnd(source), whole), what + "跳回第 0 帧重读整首，与初次读取一致");
        } finally {
            cleanup(file);
        }
    }

    private static void seekClamp() throws IOException {
        Expect.section("跳转越界");
        File file = writeTemp(melody(5, 44100, 2, 128));
        try (FrameSource source = FrameSource.open(file)) {
            byte[] first = new byte[4 * 100];
            source.read(first, 0, first.length);

            source.seekFrame(999_999);
            Expect.equal(source.positionFrame(), 5 * 1152L, "超出末尾钳到总帧数");
            Expect.equal(source.read(new byte[4], 0, 4), -1, "末尾读取为 -1");

            source.seekFrame(-5);
            Expect.equal(source.positionFrame(), 0L, "负数钳到 0");
            byte[] again = new byte[4 * 100];
            source.read(again, 0, again.length);
            Expect.isTrue(Arrays.equals(again, first), "钳到 0 之后从头读起");
        } finally {
            cleanup(file);
        }
    }

    private static void surroundingsIgnored() throws IOException {
        Expect.section("MP3 帧以外的内容不产生输出");
        byte[] song = SilentMp3.concat(melody(20, 44100, 2, 128));
        byte[] plain = readAll(song);
        Expect.equal(plain.length, 20 * 1152 * 4, "没有别的内容时的字节数");

        Expect.isTrue(Arrays.equals(readAll(SilentMp3.xingMp3Frame("Info", 44100, 2, 64), song), plain), "开头带 Info 标记的 MP3 帧");
        Expect.isTrue(Arrays.equals(readAll(SilentMp3.xingMp3Frame("Xing", 44100, 2, 128), song), plain), "开头带 Xing 标记的 MP3 帧");
        Expect.isTrue(Arrays.equals(readAll(SilentMp3.vbriMp3Frame(44100, 2, 128), song), plain), "开头带 VBRI 标记的 MP3 帧");
        Expect.isTrue(Arrays.equals(readAll(SilentMp3.id3v2(new byte[3000]), song, SilentMp3.id3v1()), plain), "首尾的 ID3 标签");

        byte[] junk = new byte[37];
        Arrays.fill(junk, (byte) 0x55);
        int cut = 8 * MP3_FRAME_BYTES;
        Expect.isTrue(Arrays.equals(readAll(Arrays.copyOf(song, cut), junk, Arrays.copyOfRange(song, cut, song.length)), plain),
                "夹在 MP3 帧之间的垃圾数据");

        // LAME 标签写着开头填充 576 帧、末尾填充 1000 帧：不解析，一帧都不裁
        byte[] lame = SilentMp3.xingMp3Frame("Info", 44100, 2, 128);
        System.arraycopy("LAME3.100".getBytes(StandardCharsets.US_ASCII), 0, lame, 36 + 120, 9);
        lame[36 + 141] = 576 >> 4;
        lame[36 + 142] = (byte) (576 << 4 | 1000 >> 8);
        lame[36 + 143] = (byte) 1000;
        Expect.isTrue(Arrays.equals(readAll(lame, song), plain), "带 Info 标记与 LAME 标签的 MP3 帧，首尾填充不裁剪");
    }

    /** 两个文件首尾相接而成的 MP3：第二个文件带 Info 标记的 MP3 帧留在曲目中间，算一个静音 MP3 帧 */
    private static void infoFrameInTheMiddle() throws IOException {
        Expect.section("曲目中间带 Info 标记的 MP3 帧");
        byte[] first = SilentMp3.concat(melody(20, 44100, 2, 128));
        byte[] second = SilentMp3.concat(melody(15, 44100, 2, 128));
        byte[] info = SilentMp3.xingMp3Frame("Info", 44100, 2, 128);
        File file = writeTemp(first, info, second);
        try (FrameSource source = FrameSource.open(file)) {
            byte[] whole = readToEnd(source);
            int length = 1152 * 4;
            Expect.equal(whole.length, 36 * length, "它占着自己的位置");
            byte[] alone = readAll(second);
            Expect.isTrue(Arrays.equals(whole, 22 * length, 36 * length, alone, length, 15 * length), "之后的内容没有错位");
            int matches = 0;
            for (int i = 0; i < 36; i++) {
                source.seekFrame(i * 1152L);
                byte[] rest = readToEnd(source);
                if (Arrays.equals(rest, 0, rest.length, whole, i * length, whole.length)) matches++;
            }
            Expect.equal(matches, 36, "跳到每个 MP3 帧，都与顺序读一致");
        } finally {
            cleanup(file);
        }
    }

    private static void badMp3Frames() throws IOException {
        Expect.section("坏的 MP3 帧");
        // 边信息声称的谱线数超出上限，解码库抛异常；做法出自工单 01 的实测
        expectSilenced("抛异常（MPEG-1）", 44100, 128, 10, mp3Frame -> {
            mp3Frame[8] = (byte) 0xFF;
            mp3Frame[9] = (byte) 0x80;
        });
        expectSilenced("抛异常（MPEG-2）", 22050, 64, 10, mp3Frame -> {
            mp3Frame[6] = 0x03;
            mp3Frame[7] = (byte) 0xFE;
        });
        // 声称的主数据起点太早，前面没有那么多数据，解码库一个样本也不给。开头与中间各放一次：
        // 中间那次缓冲里还留着上一个 MP3 帧的内容
        for (int bad : new int[]{0, 10}) {
            expectSilenced("数量不对（MPEG-1，第 " + bad + " 个）", 44100, 128, bad, mp3Frame -> {
                mp3Frame[4] = (byte) 0xFF;
                mp3Frame[5] = (byte) 0x80;
            });
            expectSilenced("数量不对（MPEG-2，第 " + bad + " 个）", 22050, 64, bad, mp3Frame -> mp3Frame[4] = (byte) 0xFF);
        }

        expectSilenced("声道数不一致", 10, SilentMp3.mp3Frame(44100, 1, 128));
        expectSilenced("采样率不一致", 10, SilentMp3.mp3Frame(48000, 2, 128));
    }

    private static void expectSilenced(String what, int rate, int kbps, int bad, Consumer<byte[]> damage) throws IOException {
        byte[][] song = independent(30, rate, kbps);
        byte[] damaged = song[bad].clone();
        damage.accept(damaged);
        expectSilenced(what, bad, damaged, song);
    }

    private static void expectSilenced(String what, int bad, byte[] replacement) throws IOException {
        expectSilenced(what, bad, replacement, independent(30, 44100, 128));
    }

    /** 把第 bad 个 MP3 帧换掉：它那一段变成等长的静音，总帧数不变，之后的声音照旧且不错位 */
    private static void expectSilenced(String what, int bad, byte[] replacement, byte[][] song) throws IOException {
        what += "：";
        byte[] clean = readAll(song);
        byte[][] damaged = song.clone();
        damaged[bad] = replacement;
        int length = clean.length / song.length;        // 一个 MP3 帧解出的字节数
        int from = bad * length;
        Expect.isFalse(isSilent(clean, from, from + length), what + "没坏的时候这一段有声");

        File file = writeTemp(damaged);
        try (FrameSource source = FrameSource.open(file)) {
            byte[] pcm = readToEnd(source);
            Expect.equal(source.positionFrame(), source.frameCount(), what + "读到了末尾");
            Expect.equal(pcm.length, clean.length, what + "读出的总字节数不变");
            Expect.isTrue(isSilent(pcm, from, from + length), what + "这一段是静音");
            Expect.isTrue(Arrays.equals(pcm, 0, from, clean, 0, from), what + "之前的内容不受影响");
            int after = from + 3 * length;
            Expect.isTrue(Arrays.equals(pcm, after, pcm.length, clean, after, clean.length), what + "隔两个 MP3 帧之后恢复原样");

            source.seekFrame(source.frameCount() * bad / song.length);
            byte[] again = new byte[length];
            source.read(again, 0, length);
            Expect.isTrue(isSilent(again, 0, length), what + "直接跳到这里也是静音");
            byte[] rest = readToEnd(source);
            Expect.isTrue(Arrays.equals(rest, 0, rest.length, pcm, from + length, pcm.length), what + "跳过来之后接着读，与顺序读一致");
        } finally {
            cleanup(file);
        }
    }

    private static void damagedMainData() throws IOException {
        Expect.section("主数据被破坏");
        for (int rate : new int[]{44100, 22050}) {
            byte[][] song = melody(30, rate, 2, 64);
            int body = 4 + (rate == 44100 ? 32 : 17);
            Random random = new Random(1);
            for (int i = 5; i < 25; i += 3) {
                for (int at = body; at < song[i].length; at++) song[i][at] = (byte) random.nextInt(256);
            }
            File file = writeTemp(song);
            try (FrameSource source = FrameSource.open(file)) {
                // 解码库认不出这种损坏，会解成一段杂音，所以这里只看数量
                Expect.equal((long) readToEnd(source).length, source.frameCount() * 4, rate + "Hz：读出的总帧数等于索引给出的");
                Expect.equal(source.frameCount(), 30L * (rate == 44100 ? 1152 : 576), rate + "Hz：总帧数");
            } finally {
                cleanup(file);
            }
        }
    }

    private static void truncatedWhilePlaying() throws IOException {
        Expect.section("播放中文件被截短");
        byte[][] song = melody(60, 44100, 2, 128);
        byte[] whole = readAll(song);
        // 打开之后截到不同的位置：一个字节都不剩、MP3 帧的交界处、MP3 帧的中间
        for (int left : new int[]{0, MP3_FRAME_BYTES, 40 * MP3_FRAME_BYTES, 40 * MP3_FRAME_BYTES + 100}) {
            String what = "剩 " + left + " 字节：";
            File file = writeTemp(song);
            try (FrameSource source = FrameSource.open(file)) {
                truncate(file, left);
                ByteArrayOutputStream heard = new ByteArrayOutputStream();
                String reason = readUntilFailure(source, heard);
                Expect.equal(reason, "The file could not be read to the end: it was cut short after it was opened", what + "读盘失败的原因");
                Expect.isTrue(heard.size() <= left / MP3_FRAME_BYTES * 1152 * 4, what + "没有拿静音充数，读出了 " + heard.size() + " 字节");
                Expect.isTrue(Arrays.equals(heard.toByteArray(), 0, heard.size(), whole, 0, heard.size()), what + "失败之前读出的内容是对的");
                Expect.equal(source.positionFrame() * 4, (long) heard.size(), what + "失败的那次读取没有推进位置");
                Expect.isTrue(readUntilFailure(source, heard) != null, what + "再读仍然失败");
                Files.write(file.toPath(), SilentMp3.concat(song));
                Expect.equal(readUntilFailure(source, heard), null, what + "数据回来之后能接着读到末尾");
                Expect.isTrue(Arrays.equals(heard.toByteArray(), whole), what + "接上的内容没有缺也没有重复");
                truncate(file, left);

                source.seekFrame(50 * 1152);
                Expect.isTrue(readUntilFailure(source, heard) != null, what + "跳到没有数据的地方，读取失败");
                if (left >= 40 * MP3_FRAME_BYTES) {
                    source.seekFrame(10 * 1152 + 7);
                    byte[] part = new byte[4000];
                    Expect.equal(source.read(part, 0, part.length), part.length, what + "跳回还有数据的地方，能继续读");
                    int at = (10 * 1152 + 7) * 4;
                    Expect.isTrue(Arrays.equals(part, 0, part.length, whole, at, at + part.length), what + "内容也对");
                }
            } finally {
                cleanup(file);
            }
        }
    }

    private static void truncate(File file, long length) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            raf.setLength(length);
        }
    }

    /** 小块小块地读，直到抛出 IOException，返回它的信息；先读到了末尾则返回 null */
    private static String readUntilFailure(FrameSource source, ByteArrayOutputStream heard) {
        byte[] buffer = new byte[4 * 500];
        try {
            for (int read; (read = source.read(buffer, 0, buffer.length)) != -1; ) heard.write(buffer, 0, read);
            return null;
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    private static void readAfterClose() throws IOException {
        Expect.section("关闭之后");
        File file = writeTemp(melody(20, 44100, 2, 128));
        try {
            FrameSource source = FrameSource.open(file);
            source.close();
            Expect.equal(source.format().getSampleRate(), 44100f, "格式仍可读");
            Expect.equal(source.frameCount(), 20 * 1152L, "总帧数仍可读");
            // 底层文件读不了，是一次真正的读盘失败，不是坏的 MP3 帧
            Expect.equal(readUntilFailure(source, new ByteArrayOutputStream()), SYSTEM_ERROR_REASON, "再读抛 IOException");
        } finally {
            cleanup(file);
        }
    }

    private static void readArgumentCheck() throws IOException {
        Expect.section("读取参数校验");
        File file = writeTemp(SilentMp3.mp3Frames(4, 44100, 2, 128));
        try (FrameSource source = FrameSource.open(file)) {
            for (int length : new int[]{0, 3, 6, -4}) {
                try {
                    source.read(new byte[16], 0, length);
                    Expect.isTrue(false, "长度 " + length + " 应被拒绝");
                } catch (IllegalArgumentException expected) {
                    Expect.equal(source.positionFrame(), 0L, "长度 " + length + " 被拒绝，位置不动");
                }
            }
        } finally {
            cleanup(file);
        }
    }

    private static void rejectedOnOpen() throws IOException {
        Expect.section("装载被拒绝");
        expectRejected("No MP3 audio found in this file", new byte[5000]);
        expectRejected("MPEG Layer II audio is not supported (only Layer III is)",
                SilentMp3.layer2Frame(), SilentMp3.layer2Frame(), SilentMp3.layer2Frame(), SilentMp3.layer2Frame());
    }

    /** 名字像曲目、其实是目录：系统不让打开，它给出的文字随系统语言变，不能给用户看 */
    private static void systemErrorOnOpen() throws IOException {
        Expect.section("装载时系统报告的读写错误");
        Path directory = Files.createTempDirectory("mp3source");
        try (FrameSource source = Mp3FrameSource.open(directory.toFile())) {
            Expect.isTrue(false, "目录应当打不开");
        } catch (IOException e) {
            Expect.equal(e.getMessage(), SYSTEM_ERROR_REASON, "原因是固定的一句");
        } finally {
            Files.delete(directory);
        }
    }

    private static void expectRejected(String reason, byte[]... parts) throws IOException {
        File file = writeTemp(parts);
        try (FrameSource source = FrameSource.open(file)) {
            Expect.isTrue(false, "应被拒绝：" + reason);
        } catch (IOException e) {
            Expect.equal(e.getMessage(), reason, "拒绝的原因");
        } finally {
            cleanup(file);
        }
    }

    // ================= 诊断日志 =================

    /** 诊断日志只能在启动时打开，还会写到工作目录，所以另起一个 JVM，在临时目录里跑 */
    private static void failuresLogged() throws Exception {
        Expect.section("诊断日志");
        byte[][] song = melody(30, 44100, 2, 128);
        song[12][8] = (byte) 0xFF;                      // 解码抛异常
        song[12][9] = (byte) 0x80;
        song[20] = SilentMp3.mp3Frame(44100, 1, 128);      // 声道数不一致
        File file = writeTemp(song);
        Path directory = Files.createTempDirectory("mp3source");
        try {
            StringBuilder classpath = new StringBuilder();
            for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
                classpath.append(new File(entry).getAbsolutePath()).append(File.pathSeparator);
            }
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Daudioplayer.diag=true", "-Dstderr.encoding=UTF-8", "-cp", classpath.toString(),
                    Mp3FrameSourceTest.class.getName(), file.getAbsolutePath())
                    .directory(directory.toFile()).redirectErrorStream(true).start();
            String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Expect.equal(process.waitFor(), 0, "子进程正常结束，输出：" + log);
            String[] lines = log.lines().filter(line -> line.contains("坏的 MP3 帧")).toArray(String[]::new);
            Expect.equal(lines.length, 2, "每个坏的 MP3 帧一行，预热途中解不出来的不算，输出：" + log);
            if (lines.length == 2) {
                Expect.isTrue(lines[0].contains("第 12 个 MP3 帧") && lines[0].contains("ArrayIndexOutOfBoundsException"),
                        "写明是第几个、抛了什么：" + lines[0]);
                Expect.isTrue(lines[1].contains("第 20 个 MP3 帧"), "格式不一致的也写：" + lines[1]);
            }
            // 给用户看的只有固定的一句，出了什么错要从日志里查。"Stream Closed" 是 JDK 读已关闭的文件时给出的
            Expect.isTrue(log.contains("Stream Closed"), "系统报告的读写错误留下原文，输出：" + log);
        } finally {
            cleanup(file);
            Files.deleteIfExists(directory.resolve("audioplayer-diag.log"));
            Files.deleteIfExists(directory);
        }
    }

    /** 子进程里跑的：从头读完；再跳到坏的 MP3 帧之后，这次的预热会经过那两个；最后关掉再读，造出一次系统报告的错误 */
    private static void readForDiagnostics(File file) throws IOException {
        try (FrameSource source = FrameSource.open(file)) {
            readToEnd(source);
            source.seekFrame(13 * 1152);
            source.read(new byte[4], 0, 4);
            source.seekFrame(25 * 1152);
            readToEnd(source);
            source.close();
            source.seekFrame(0);
            readUntilFailure(source, new ByteArrayOutputStream());
        }
    }

    // ================= 真实文件 =================

    /** songs/ 不入库，这首曲子只在有它的机器上才有；没有时明说跳过，免得以为真实解码验证过 */
    private static void realTrack() throws IOException {
        Expect.section("真实 MP3");
        File file = new File("songs", "月乃 - 穿花蛱蝶兰间舞.mp3");
        if (!file.isFile()) {
            System.out.println("Mp3FrameSourceTest: 真实 MP3 那一组已跳过，没有找到 " + file);
            return;
        }
        Mp3FrameIndex index = Mp3FrameIndex.scan(file);
        try (FrameSource source = FrameSource.open(file)) {
            byte[] whole = readToEnd(source);
            int frameSize = source.format().getFrameSize();
            Expect.equal((long) whole.length / frameSize, index.frameCount(), "读出的总帧数等于索引算出的");
            Expect.equal(source.positionFrame(), index.frameCount(), "读到了末尾");
            int peak = 0;
            double squares = 0;
            short[] samples = samples(whole);
            for (short sample : samples) {
                peak = Math.max(peak, Math.abs(sample));
                squares += (double) sample * sample;
            }
            long rms = Math.round(Math.sqrt(squares / samples.length));
            Expect.isTrue(rms > 1000, "不是静音，RMS 为 " + rms);

            // 均匀取 500 处，落点在 MP3 帧里的位置各不相同；逐字节相等，没有用容差
            int seeks = 500, matches = 0, audible = 0;
            byte[] part = new byte[3 * index.framesPerMp3Frame() * frameSize];
            for (int i = 1; i <= seeks; i++) {
                long target = index.frameCount() * i / (seeks + 1);
                source.seekFrame(target);
                int read = source.read(part, 0, part.length);
                int at = (int) target * frameSize;
                if (read > 0 && Arrays.equals(part, 0, read, whole, at, at + read)) matches++;
                if (!isSilent(part, 0, read)) audible++;
            }
            Expect.equal(matches, seeks, "跳到中间位置后读出的，与顺序解码到同一处逐字节一致");
            Expect.isTrue(audible > seeks * 9 / 10, "比对的位置有声，实际 " + audible + " 处");
            System.out.println("Mp3FrameSourceTest: 真实 MP3 " + source.format() + "，" + index.mp3FrameCount() + " 个 MP3 帧，"
                    + source.frameCount() + " 帧，" + source.durationMs() + " 毫秒，峰值 " + peak + "，RMS " + rms
                    + "，跳转 " + seeks + " 处一致 " + matches + " 处");
        }
    }

    // ================= 有声的 MP3 帧 =================

    /** 有声的 MP3 帧里，每个颗粒、每个声道的主数据位数 */
    private static final int MAIN_DATA_BITS = 5;

    /**
     * 一段各 MP3 帧内容互不相同的曲子：跳错位置、少解一个、左右对调都会让读出的 PCM 不同。
     * 主数据尽量往前放，用满比特储备，所以从中间起解时缺了前面的 MP3 帧就解不出来。
     * 单声道时每 37 个 MP3 帧重复一轮。
     * @param kbps 码率，给出几个就轮流用，即可变码率
     */
    private static byte[][] melody(int count, int rate, int channels, int... kbps) {
        boolean mpeg1 = rate >= 32000;
        int sideInfo = mpeg1 ? (channels == 1 ? 17 : 32) : (channels == 1 ? 9 : 17);
        int used = ((mpeg1 ? 2 : 1) * channels * MAIN_DATA_BITS + 7) / 8;     // 一个 MP3 帧的主数据实际占的字节数
        byte[][] mp3Frames = new byte[count][];
        int free = 0;       // 前面的 MP3 帧里还没人用的字节数
        for (int i = 0; i < count; i++) {
            int borrowed = Math.min(free, mpeg1 ? 511 : 255);
            mp3Frames[i] = audible(rate, channels, kbps[i % kbps.length], borrowed, 160 + i % 37, 163 + i % 31);
            free = borrowed + mp3Frames[i].length - 4 - sideInfo - used;
        }
        return mp3Frames;
    }

    /** 双声道的 {@link #melody}，但每个 MP3 帧都不借用比特储备：弄坏一个，只影响它自己和与它重叠相加的下一个 */
    private static byte[][] independent(int count, int rate, int kbps) {
        byte[][] mp3Frames = new byte[count][];
        for (int i = 0; i < count; i++) mp3Frames[i] = audible(rate, 2, kbps, 0, 180 + i % 17, 180 + i % 13);
        return mp3Frames;
    }

    /**
     * 一个有声的 MP3 帧：在静音 MP3 帧的边信息里让每个颗粒的频谱有一对不为零的谱线，音量由增益决定。
     * 这一对谱线都取 1，在 1 号哈夫曼表里的编码是 000 加两个为 0 的符号位，所以主数据仍然全零。
     * @param mainDataBegin 主数据从自己的主数据槽往前多少字节开始，即向比特储备借多少
     * @param left 左声道（或唯一的声道）的增益，0 表示无声；加 4 音量翻倍
     * @param right 右声道的增益，单声道时不用
     */
    private static byte[] audible(int rate, int channels, int kbps, int mainDataBegin, int left, int right) {
        boolean mpeg1 = rate >= 32000;
        byte[] mp3Frame = SilentMp3.mp3Frame(rate, channels, kbps);
        BitSet bits = new BitSet();     // 边信息
        int at = put(bits, 0, mainDataBegin, mpeg1 ? 9 : 8);
        at += mpeg1 ? (channels == 1 ? 5 : 3) + 4 * channels : (channels == 1 ? 1 : 2);
        for (int granule = 0; granule < (mpeg1 ? 2 : 1); granule++) {
            for (int channel = 0; channel < channels; channel++) {
                int gain = channel == 0 ? left : right;
                int start = at;
                if (gain > 0) {
                    at = put(bits, at, MAIN_DATA_BITS, 12);
                    at = put(bits, at, 1, 9);       // 用哈夫曼表编码的谱线有几对
                    at = put(bits, at, gain, 8);
                    at += (mpeg1 ? 4 : 9) + 1;      // 不传比例因子，长窗
                    put(bits, at, 1, 5);            // 1 号哈夫曼表
                }
                at = start + (mpeg1 ? 59 : 63);
            }
        }
        for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) mp3Frame[4 + i / 8] |= (byte) (0x80 >> i % 8);
        return mp3Frame;
    }

    private static int put(BitSet bits, int at, int value, int width) {
        for (int i = 0; i < width; i++) bits.set(at + i, (value >>> width - 1 - i & 1) != 0);
        return at + width;
    }

    // ================= PCM =================

    /** 打开由这些部分拼成的 MP3 文件，一次读完 */
    private static byte[] readAll(byte[]... parts) throws IOException {
        File file = writeTemp(parts);
        try (FrameSource source = FrameSource.open(file)) {
            return readToEnd(source);
        } finally {
            cleanup(file);
        }
    }

    /** 从当前位置读到末尾 */
    private static byte[] readToEnd(FrameSource source) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 20];
        for (int read; (read = source.read(buffer, 0, buffer.length)) != -1; ) all.write(buffer, 0, read);
        return all.toByteArray();
    }

    private static short[] samples(byte[] pcm) {
        short[] samples = new short[pcm.length / 2];
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
        return samples;
    }

    private static boolean isSilent(byte[] pcm, int from, int to) {
        for (int i = from; i < to; i++) if (pcm[i] != 0) return false;
        return true;
    }

    /** 把 PCM 按 MP3 帧切开，有多少段内容不同且不是静音 */
    private static int distinctMp3Frames(byte[] pcm, int mp3FrameBytes) {
        Set<ByteBuffer> seen = new HashSet<>();
        for (int at = 0; at < pcm.length; at += mp3FrameBytes) {
            byte[] part = Arrays.copyOfRange(pcm, at, at + mp3FrameBytes);
            if (!Arrays.equals(part, new byte[mp3FrameBytes])) seen.add(ByteBuffer.wrap(part));
        }
        return seen.size();
    }

    // ================= 文件辅助 =================

    private static File writeTemp(byte[]... parts) throws IOException {
        return writeTemp(".mp3", parts);
    }

    private static File writeTemp(String suffix, byte[]... parts) throws IOException {
        File file = File.createTempFile("mp3source", suffix);
        file.deleteOnExit();
        Files.write(file.toPath(), SilentMp3.concat(parts));
        return file;
    }

    private static void cleanup(File file) throws IOException {
        Files.deleteIfExists(file.toPath());
    }
}
