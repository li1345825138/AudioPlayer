import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * WavFrameSource 的行为测试。
 * 用内存字节拼出各种 WAV 文件，验证头解析、按帧读取、seek 偏移与格式拒绝，
 * 全程不碰音频线，WSL 无音频设备也能跑。
 *
 * @author li1345825138
 * @date 10/12/2026
 */
public class WavFrameSourceTest {

    public static void main(String[] args) throws Exception {
        headerParsing();
        sequentialRead();
        chunkedRead();
        seekAndRead();
        seekClamp();
        frameForMs();
        rejectNonPcm();
        rejectMalformed();
        oddChunkPad();
        oversizedDataClamped();
        eightBitUnsigned();
        extensiblePcm();
        emptyData();
        readArgumentCheck();
        cutShortWhileOpen();
        systemReadError();

        System.exit(Expect.report(WavFrameSourceTest.class));
    }

    // ================= 用例 =================

    private static void headerParsing() throws IOException {
        Expect.section("头解析");
        // 8000Hz / 单声道 / 16bit / 8000 帧 = 恰好 1 秒
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            AudioFormat format = source.format();
            Expect.equal(format.getEncoding(), AudioFormat.Encoding.PCM_SIGNED, "16bit 为 PCM_SIGNED");
            Expect.equal(format.getSampleRate(), 8000f, "采样率");
            Expect.equal(format.getChannels(), 1, "声道数");
            Expect.equal(format.getSampleSizeInBits(), 16, "位深");
            Expect.equal(format.getFrameSize(), 2, "帧大小 = 声道 × 位宽/8");
            Expect.equal(source.frameCount(), 8000L, "帧总数");
            Expect.equal(source.durationMs(), 1000L, "总时长毫秒");
            Expect.equal(source.positionFrame(), 0L, "初始读取位置为 0");
        } finally {
            cleanup(wav);
        }
    }

    private static void sequentialRead() throws IOException {
        Expect.section("顺序读取");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            byte[] all = new byte[16000];
            int read = source.read(all, 0, all.length);
            Expect.equal(read, 16000, "一次读完所有数据");
            Expect.isTrue(patternMatches(all, 0), "读到的字节与 data 区模式一致");
            Expect.equal(source.read(all, 0, all.length), -1, "再次读取返回 EOF");
            Expect.equal(source.positionFrame(), 8000L, "读完后位置在末尾");
        } finally {
            cleanup(wav);
        }
    }

    private static void chunkedRead() throws IOException {
        Expect.section("分块读取");
        File wav = writeTemp(wavBytes(1, 8000, 2, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            byte[] chunk = new byte[100 * 4];
            long total = 0;
            int read;
            while ((read = source.read(chunk, 0, chunk.length)) != -1) {
                Expect.isTrue(read % 4 == 0, "每次读取都是整帧");
                total += read;
            }
            Expect.equal(total, 8000L * 4, "分块读出全部数据");
        } finally {
            cleanup(wav);
        }
    }

    private static void seekAndRead() throws IOException {
        Expect.section("seek 偏移");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            source.seekFrame(100);
            byte[] frame = new byte[2];
            Expect.equal(source.read(frame, 0, 2), 2, "seek 后能读出一帧");
            Expect.isTrue(patternMatches(frame, 200), "读到的是第 100 帧的字节");
            Expect.equal(source.positionFrame(), 101L, "读取位置推进一帧");

            // seek 之后接着顺序读，应从第 101 帧继续
            source.seekFrame(500);
            byte[] block = new byte[3 * 2];
            source.read(block, 0, block.length);
            Expect.isTrue(patternMatches(block, 1000), "seek 后顺序读从新位置继续");
        } finally {
            cleanup(wav);
        }
    }

    private static void seekClamp() throws IOException {
        Expect.section("seek 钳制");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            source.seekFrame(999_999);
            Expect.equal(source.positionFrame(), 8000L, "越界 seek 钳到末尾");
            byte[] frame = new byte[2];
            Expect.equal(source.read(frame, 0, 2), -1, "末尾读取为 EOF");

            source.seekFrame(-5);
            Expect.equal(source.positionFrame(), 0L, "负数 seek 钳到 0");
        } finally {
            cleanup(wav);
        }
    }

    private static void frameForMs() throws IOException {
        Expect.section("毫秒换算");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            Expect.equal(source.frameForMs(0), 0L, "0ms 为第 0 帧");
            Expect.equal(source.frameForMs(500), 4000L, "500ms 换算帧号");
            Expect.equal(source.frameForMs(-1), 0L, "负毫秒钳到 0");
            Expect.equal(source.frameForMs(100_000), 8000L, "超长毫秒钳到末帧");
        } finally {
            cleanup(wav);
        }
    }

    /** 拒绝的原因会原样显示在英文的提示对话框里 */
    private static void rejectNonPcm() throws IOException {
        Expect.section("非 PCM 拒绝");
        // tag=3 是 IEEE float，tag=2 是 ADPCM
        expectRejected(wavBytes(3, 8000, 1, 32, 800), "WAV format 0x3 is not supported (only linear PCM is)");
        expectRejected(wavBytes(2, 8000, 1, 16, 800), "WAV format 0x2 is not supported (only linear PCM is)");
        byte[] extensibleFloat = wavBytes(0xFFFE, 8000, 1, 16, 800);
        extensibleFloat[EXTENSIBLE_SUBFORMAT_AT] = 3;
        expectRejected(extensibleFloat, "WAV format 0x3 is not supported (only linear PCM is)");
    }

    private static void rejectMalformed() throws IOException {
        Expect.section("坏文件拒绝");
        expectRejected(new byte[]{0x52, 0x49, 0x46}, "This is not a WAV file");
        expectRejected("OggS  whatever".getBytes(), "This is not a WAV file");
        expectRejected(concat("RIFF".getBytes(), u32(4), "AVI ".getBytes()), "This is not a WAV file");

        expectRejected(riff(dataChunk(100, 2)), "The WAV file is damaged: its audio format information is missing");
        expectRejected(riff(fmtChunk(1, 8000, 1, 16)), "The WAV file is damaged: it contains no audio data");

        String invalid = "The WAV file is damaged: its audio format information is invalid";
        expectRejected(riff(chunk("fmt ", new byte[8]), dataChunk(100, 2)), invalid);
        expectRejected(riff(chunk("fmt ", concat(u16(0xFFFE), new byte[14])), dataChunk(100, 2)), invalid);
        expectRejected(riff(fmtChunk(1, 8000, 0, 16), dataChunk(100, 2)), invalid);
        expectRejected(riff(fmtChunk(1, 0, 1, 16), dataChunk(100, 2)), invalid);
        expectRejected(riff(fmtChunk(1, 8000, 1, 0), dataChunk(100, 2)), invalid);
    }

    private static void oddChunkPad() throws IOException {
        Expect.section("奇数块补齐");
        // LIST 块负载 5 字节（奇数），RIFF 要求补 1 字节 pad，pad 不算在 size 里
        byte[] list = chunk("LIST", new byte[]{'I', 'N', 'F', 'O', ' '});
        byte[] wav = riff(fmtChunk(1, 8000, 1, 16), list, dataChunk(8000, 2));
        File file = writeTemp(wav);
        try (WavFrameSource source = WavFrameSource.open(file)) {
            Expect.equal(source.frameCount(), 8000L, "跳过奇数块后正确找到 data");
        } finally {
            cleanup(file);
        }
    }

    private static void oversizedDataClamped() throws IOException {
        Expect.section("data 超长钳制");
        // data 块声明 99999 字节，但文件实际只有 1000 帧的数据
        byte[] fmt = fmtChunk(1, 8000, 1, 16);
        byte[] dataHead = concat("data".getBytes(), u32(99999));
        byte[] payload = patternBytes(1000 * 2);
        byte[] wav = concat(riff(fmt), dataHead, payload);
        File file = writeTemp(wav);
        try (WavFrameSource source = WavFrameSource.open(file)) {
            Expect.equal(source.frameCount(), 1000L, "data 大小按文件实际长度钳制");
        } finally {
            cleanup(file);
        }
    }

    private static void eightBitUnsigned() throws IOException {
        Expect.section("8bit 无符号");
        File wav = writeTemp(wavBytes(1, 8000, 1, 8, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            Expect.equal(source.format().getEncoding(), AudioFormat.Encoding.PCM_UNSIGNED, "8bit 为 PCM_UNSIGNED");
            Expect.equal(source.format().getFrameSize(), 1, "8bit 单声道帧大小为 1");
        } finally {
            cleanup(wav);
        }
    }

    private static void extensiblePcm() throws IOException {
        Expect.section("EXTENSIBLE 包装的 PCM");
        File wav = writeTemp(wavBytes(0xFFFE, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            Expect.equal(source.frameCount(), 8000L, "EXTENSIBLE + PCM 子格式被接受");
        } finally {
            cleanup(wav);
        }
    }

    private static void emptyData() throws IOException {
        Expect.section("空 data");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 0));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            Expect.equal(source.frameCount(), 0L, "0 帧");
            Expect.equal(source.durationMs(), 0L, "0 时长");
            byte[] frame = new byte[2];
            Expect.equal(source.read(frame, 0, 2), -1, "读取直接 EOF");
        } finally {
            cleanup(wav);
        }
    }

    private static void readArgumentCheck() throws IOException {
        Expect.section("读取参数校验");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            byte[] buf = new byte[16];
            try {
                source.read(buf, 0, 3);
                Expect.isTrue(false, "非整帧长度应被拒绝");
            } catch (IllegalArgumentException expected) {
                Expect.isTrue(true, "非整帧长度被拒绝");
            }
            try {
                source.read(buf, 0, 0);
                Expect.isTrue(false, "容不下一帧的读取应被拒绝");
            } catch (IllegalArgumentException expected) {
                Expect.isTrue(true, "容不下一帧的读取被拒绝");
            }
        } finally {
            cleanup(wav);
        }
    }

    /** 打开之后文件才被截短：没到总帧数却读不出数据是读盘失败，不能当成播完 */
    private static void cutShortWhileOpen() throws IOException {
        Expect.section("打开之后被截短");
        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try (WavFrameSource source = WavFrameSource.open(wav)) {
            byte[] block = new byte[1000 * 2];
            try (RandomAccessFile cut = new RandomAccessFile(wav, "rw")) {
                cut.setLength(cut.length() - 4000 * 2);     // 后一半没了，还剩前 4000 帧
            }

            source.seekFrame(3000);
            Expect.equal(source.read(block, 0, block.length), block.length, "截断点之前照常读出");
            expectReadFailure(source, block, "截断点恰好在这次读取的起点");
            source.seekFrame(6000);
            expectReadFailure(source, block, "截断点比读取位置更早");
            source.seekFrame(3500);
            expectReadFailure(source, block, "截断点落在这次读取的中间");

            source.seekFrame(8000);
            Expect.equal(source.read(block, 0, block.length), -1, "已在总帧数处仍是正常的末尾");
        } finally {
            cleanup(wav);
        }
    }

    private static void expectReadFailure(WavFrameSource source, byte[] block, String when) throws IOException {
        try {
            int read = source.read(block, 0, block.length);
            Expect.isTrue(false, when + "：应抛 UserFacingException，实际返回 " + read);
        } catch (UserFacingException e) {
            String reason = e.getMessage();
            Expect.isTrue(reason != null && !reason.isBlank() && reason.chars().allMatch(c -> c < 128),
                    when + "：原因会显示给用户，要用英文写，实际为 " + reason);
        }
    }

    /** 系统报告的错误原样抛出，不冒充帧源自己写给用户看的原因：给用户看什么由播放会话决定 */
    private static void systemReadError() throws IOException {
        Expect.section("系统报告的读写错误");

        // 名字像曲目、其实是目录：系统不让打开
        Path directory = Files.createTempDirectory("wavtest");
        Expect.equal(failureOf(() -> WavFrameSource.open(directory.toFile()).close()), FileNotFoundException.class, "打不开");
        Files.delete(directory);

        File wav = writeTemp(wavBytes(1, 8000, 1, 16, 8000));
        try {
            WavFrameSource source = WavFrameSource.open(wav);
            source.close();
            Expect.equal(failureOf(() -> source.read(new byte[16], 0, 16)), IOException.class, "播放中读不了");
            // 跳转只记位置。读不了要到下一次读取才抛出，那时在播放循环里，才会报给用户
            Expect.equal(failureOf(() -> source.seekFrame(100)), null, "跳转本身不抛");
            Expect.equal(source.positionFrame(), 100L, "跳转记下了位置");
            Expect.equal(failureOf(() -> source.read(new byte[16], 0, 16)), IOException.class, "跳转之后的下一次读取抛出");
        } finally {
            cleanup(wav);
        }
    }

    private interface FileAction {
        void run() throws IOException;
    }

    /** 这个动作抛出的 IOException 是哪一种，没抛时为 null */
    private static Class<?> failureOf(FileAction action) {
        try {
            action.run();
            return null;
        } catch (IOException e) {
            return e.getClass();
        }
    }

    // ================= WAV 字节构造 =================

    /** EXTENSIBLE 的子格式在文件里的位置：RIFF 头 12 字节，块头 8 字节，fmt 块体的第 24 字节 */
    private static final int EXTENSIBLE_SUBFORMAT_AT = 12 + 8 + 24;

    /** data 区字节模式：第 i 个字节 = (i*7+13) & 0xFF，seek 断言靠它验证偏移 */
    private static boolean patternMatches(byte[] actual, int dataOffset) {
        for (int i = 0; i < actual.length; i++) {
            int expect = ((dataOffset + i) * 7 + 13) & 0xFF;
            if ((actual[i] & 0xFF) != expect) return false;
        }
        return true;
    }

    private static byte[] patternBytes(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) data[i] = (byte) ((i * 7 + 13) & 0xFF);
        return data;
    }

    /** 拼一个完整 WAV：RIFF + fmt(+22B 扩展如果 tag=0xFFFE) + data */
    private static byte[] wavBytes(int tag, int rate, int channels, int bits, int frames) {
        int blockAlign = channels * bits / 8;
        if (tag != 0xFFFE) return riff(fmtChunk(tag, rate, channels, bits), dataChunk(frames, blockAlign));
        byte[] fmtBody = concat(u16(0xFFFE), u16(channels), u32(rate), u32(rate * blockAlign),
                u16(blockAlign), u16(bits), u16(22), u16(bits), u32(0),
                // SubFormat GUID：前 2 字节小端 = 1 表示 PCM，其余为固定 GUID 字节
                new byte[]{1, 0, 0, 0, 0, 0, 16, 0, (byte) 0x80, 0, 0, (byte) 0xAA, 0, 0x38, (byte) 0x9B, 0x71});
        return riff(chunk("fmt ", fmtBody), dataChunk(frames, blockAlign));
    }

    private static byte[] riff(byte[]... chunks) {
        int total = 4;
        for (byte[] c : chunks) total += c.length;
        byte[] out = concat("RIFF".getBytes(), u32(total), "WAVE".getBytes());
        for (byte[] c : chunks) out = concat(out, c);
        return out;
    }

    private static byte[] chunk(String id, byte[] payload) {
        byte[] out = concat(id.getBytes(), u32(payload.length), payload);
        // RIFF：奇数长度的负载后面补 1 字节 pad，pad 不计入 size
        if (payload.length % 2 == 1) out = concat(out, new byte[1]);
        return out;
    }

    private static byte[] fmtChunk(int tag, int rate, int channels, int bits) {
        int blockAlign = channels * bits / 8;
        return chunk("fmt ", concat(u16(tag), u16(channels), u32(rate), u32(rate * blockAlign),
                u16(blockAlign), u16(bits)));
    }

    private static byte[] dataChunk(int frames, int blockAlign) {
        return chunk("data", patternBytes(frames * blockAlign));
    }

    private static byte[] u16(int v) {
        return new byte[]{(byte) v, (byte) (v >>> 8)};
    }

    private static byte[] u32(int v) {
        return new byte[]{(byte) v, (byte) (v >>> 8), (byte) (v >>> 16), (byte) (v >>> 24)};
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    // ================= 文件辅助 =================

    private static File writeTemp(byte[] content) throws IOException {
        File file = File.createTempFile("wavtest", ".wav");
        file.deleteOnExit();
        Files.write(file.toPath(), content);
        return file;
    }

    private static void expectRejected(byte[] content, String reason) throws IOException {
        File file = writeTemp(content);
        try (WavFrameSource source = WavFrameSource.open(file)) {
            Expect.isTrue(false, "应被拒绝：" + reason);
        } catch (UserFacingException e) {
            Expect.equal(e.getMessage(), reason, "拒绝的原因");
        } finally {
            cleanup(file);
        }
    }

    private static void cleanup(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException ignored) {
        }
    }
}
