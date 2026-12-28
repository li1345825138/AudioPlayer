import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * Mp3FrameIndex 的行为测试。
 * 用内存字节拼出各种 MP3 文件，验证格式、总帧数、总时长与每个 MP3 帧的位置，
 * 以及不受支持的文件被拒绝时的原因。不解码，不碰音频线，WSL 无音频设备也能跑。
 *
 * 期望的位置与长度都写成按 MPEG 规定手算的字面量，不从拼字节的工具里取。
 *
 * @author li1345825138
 * @date 12/27/2026
 */
public class Mp3FrameIndexTest {

    public static void main(String[] args) throws Exception {
        constantBitrate();
        sampleRateFamilies();
        variableBitrate();
        locateFrame();
        leadingId3v2();
        trailingId3v1();
        resyncAfterBadHeader();
        fakeHeaders();
        formatChange();
        metadataFrames();
        truncated();
        rejectNotMp3();
        rejectUnsupportedLayers();
        rejectFreeFormat();

        System.exit(Expect.report(Mp3FrameIndexTest.class));
    }

    // ================= 用例 =================

    private static void constantBitrate() throws IOException {
        Expect.section("固定码率");
        // MPEG-1 48kHz / 128kbps：每个 MP3 帧 384 字节、1152 帧、24ms
        byte[] content = SilentMp3.mp3Frames(125, 48000, 2, 128);
        Mp3FrameIndex index = scan(content);
        Expect.equal(index.mp3FrameCount(), 125, "MPEG-1 的 MP3 帧数");
        Expect.equal(index.framesPerMp3Frame(), 1152, "MPEG-1 每个 MP3 帧的帧数");
        Expect.equal(index.frameCount(), 144_000L, "MPEG-1 总帧数 = 125 × 1152");
        Expect.equal(durationMs(content), 3000L, "MPEG-1 总时长");
        Expect.equal(index.offsetOf(0), 0L, "第一个 MP3 帧在文件开头");
        Expect.equal(index.offsetOf(124), 47_616L, "最后一个 MP3 帧的位置 = 124 × 384");
        Expect.equal(index.lengthOf(124), 384, "MP3 帧的长度");
    }

    private static void sampleRateFamilies() throws IOException {
        Expect.section("采样率族与声道");
        // 每行：采样率、声道数、码率、每个 MP3 帧的字节数与帧数、100 个 MP3 帧的毫秒数
        int[][] rows = {
                {44100, 2, 128, 417, 1152, 2612},   // MPEG-1
                {48000, 1, 64, 192, 1152, 2400},
                {32000, 2, 320, 1440, 1152, 3600},
                {22050, 1, 64, 208, 576, 2612},     // MPEG-2
                {24000, 2, 160, 480, 576, 2400},
                {16000, 1, 8, 36, 576, 3600},
                {11025, 1, 32, 208, 576, 5224},     // MPEG-2.5
                {12000, 2, 64, 384, 576, 4800},
                {8000, 1, 160, 1440, 576, 7200},
        };
        for (int[] row : rows) {
            String what = row[0] + "Hz / " + row[1] + " 声道 / " + row[2] + "kbps ";
            byte[] content = SilentMp3.mp3Frames(100, row[0], row[1], row[2]);
            Mp3FrameIndex index = scan(content);
            AudioFormat format = index.format();
            Expect.equal(format.getSampleRate(), (float) row[0], what + "采样率");
            Expect.equal(format.getFrameRate(), (float) row[0], what + "帧率");
            Expect.equal(format.getChannels(), row[1], what + "声道数");
            Expect.equal(format.getFrameSize(), row[1] * 2, what + "帧大小");
            Expect.equal(index.mp3FrameCount(), 100, what + "MP3 帧数");
            Expect.equal(index.lengthOf(99), row[3], what + "MP3 帧的长度");
            Expect.equal(index.offsetOf(99), 99L * row[3], what + "MP3 帧的位置");
            Expect.equal(index.frameCount(), 100L * row[4], what + "总帧数");
            Expect.equal(durationMs(content), (long) row[5], what + "总时长");
        }

        AudioFormat format = scan(SilentMp3.mp3Frames(3, 44100, 2, 128)).format();
        Expect.equal(format.getEncoding(), AudioFormat.Encoding.PCM_SIGNED, "输出为有符号 PCM");
        Expect.equal(format.getSampleSizeInBits(), 16, "输出为 16 位");
        Expect.isFalse(format.isBigEndian(), "输出为小端");
    }

    private static void variableBitrate() throws IOException {
        Expect.section("可变码率");
        // 44.1kHz 下四种 MP3 帧各长 104 / 417 / 418（带填充）/ 1044 字节，解出的帧数都是 1152
        byte[] group = SilentMp3.concat(
                SilentMp3.mp3Frame(44100, 2, 32),
                SilentMp3.mp3Frame(44100, 2, 128),
                SilentMp3.paddedMp3Frame(44100, 2, 128),
                SilentMp3.mp3Frame(44100, 2, 320));
        byte[] content = SilentMp3.concat(group, group, group);
        Mp3FrameIndex index = scan(content);

        Expect.equal(index.mp3FrameCount(), 12, "MP3 帧数");
        Expect.equal(index.frameCount(), 13_824L, "总帧数 = 12 × 1152，与码率无关");
        Expect.equal(durationMs(content), 313L, "总时长");
        long[] offsets = {0, 104, 521, 939, 1983, 2087, 2504, 2922, 3966, 4070, 4487, 4905};
        int[] lengths = {104, 417, 418, 1044};
        for (int i = 0; i < 12; i++) {
            Expect.equal(index.offsetOf(i), offsets[i], "第 " + i + " 个 MP3 帧的位置");
            Expect.equal(index.lengthOf(i), lengths[i % 4], "第 " + i + " 个 MP3 帧的长度");
        }
    }

    private static void locateFrame() throws IOException {
        Expect.section("帧落在哪个 MP3 帧里");
        Mp3FrameIndex index = scan(SilentMp3.concat(
                SilentMp3.mp3Frame(44100, 2, 32),
                SilentMp3.mp3Frame(44100, 2, 128),
                SilentMp3.mp3Frame(44100, 2, 320)));
        Expect.equal(index.mp3FrameAt(0), 0, "第 0 帧");
        Expect.equal(index.mp3FrameAt(1151), 0, "第一个 MP3 帧的最后一帧");
        Expect.equal(index.mp3FrameAt(1152), 1, "第二个 MP3 帧的第一帧");
        Expect.equal(index.mp3FrameAt(3455), 2, "全曲最后一帧");
        Expect.equal(index.offsetOf(index.mp3FrameAt(3000)), 521L, "由帧号查到文件位置");

        Mp3FrameIndex half = scan(SilentMp3.mp3Frames(3, 22050, 1, 64));
        Expect.equal(half.mp3FrameAt(575), 0, "MPEG-2：第一个 MP3 帧的最后一帧");
        Expect.equal(half.mp3FrameAt(576), 1, "MPEG-2：第二个 MP3 帧的第一帧");

        for (long outside : new long[]{-1, 3456}) {
            try {
                index.mp3FrameAt(outside);
                Expect.isTrue(false, "第 " + outside + " 帧不在曲目里，应被拒绝");
            } catch (IndexOutOfBoundsException expected) {
                Expect.isTrue(true, "曲目之外的帧号被拒绝");
            }
        }
    }

    private static void leadingId3v2() throws IOException {
        Expect.section("开头的 ID3v2");
        byte[] audio = SilentMp3.mp3Frames(10, 48000, 2, 128);
        // 标签体里放几个完整的 MP3 帧：标签必须按它声明的长度整个跳过，不能在里面找 MP3 帧头。
        // 1920 字节超过 127，长度字段得用到两个 7 位字节
        byte[] tag = SilentMp3.id3v2(SilentMp3.mp3Frames(5, 48000, 2, 128));
        Mp3FrameIndex index = scan(SilentMp3.concat(tag, audio));
        Expect.equal(index.mp3FrameCount(), 10, "标签里的内容不计入");
        Expect.equal(index.offsetOf(0), 1930L, "第一个 MP3 帧紧跟在标签之后");
        Expect.equal(index.frameCount(), 11_520L, "总帧数不受标签影响");

        // 标志位 0x10 表示标签体之后还有 10 字节的标签尾，内容是标签头的副本，不算在声明的长度里
        byte[] withFooter = SilentMp3.concat(tag, "3DI".getBytes(), Arrays.copyOfRange(tag, 3, 10));
        withFooter[5] = withFooter[1935] = 0x10;
        index = scan(SilentMp3.concat(withFooter, audio));
        Expect.equal(index.offsetOf(0), 1940L, "带标签尾的标签整个跳过");
        Expect.equal(index.mp3FrameCount(), 10, "带标签尾时 MP3 帧数不变");

        index = scan(SilentMp3.concat(tag, tag, audio));
        Expect.equal(index.offsetOf(0), 3860L, "连着两个标签都跳过");
    }

    private static void trailingId3v1() throws IOException {
        Expect.section("尾部的 ID3v1");
        byte[] content = SilentMp3.concat(SilentMp3.mp3Frames(10, 48000, 2, 128), SilentMp3.id3v1());
        Mp3FrameIndex index = scan(content);
        Expect.equal(index.mp3FrameCount(), 10, "标签不计入");
        Expect.equal(durationMs(content), 240L, "总时长不受标签影响");

        index = scan(SilentMp3.concat(SilentMp3.mp3Frame(48000, 2, 128), SilentMp3.id3v1()));
        Expect.equal(index.mp3FrameCount(), 1, "只有一个 MP3 帧加标签");

        // 不认识的尾部数据：靠"后面没有一致的 MP3 帧头"排除，不需要逐种标签去认
        byte[] other = SilentMp3.concat("APETAGEX".getBytes(), SilentMp3.layer1Frame(), new byte[3000]);
        index = scan(SilentMp3.concat(SilentMp3.mp3Frames(10, 48000, 2, 128), other));
        Expect.equal(index.mp3FrameCount(), 10, "其它尾部数据也不计入");
    }

    private static void resyncAfterBadHeader() throws IOException {
        Expect.section("重新同步");
        // 48kHz / 128kbps，每个 MP3 帧 384 字节
        byte[] damaged = SilentMp3.mp3Frames(10, 48000, 2, 128);
        Arrays.fill(damaged, 4 * 384, 4 * 384 + 4, (byte) 0);
        Mp3FrameIndex index = scan(damaged);
        Expect.equal(index.mp3FrameCount(), 9, "只丢掉 MP3 帧头坏了的那个 MP3 帧");
        Expect.equal(index.offsetOf(3), 1152L, "坏处之前的 MP3 帧位置不变");
        Expect.equal(index.offsetOf(4), 1920L, "坏处之后从下一个 MP3 帧接上");
        Expect.equal(index.offsetOf(8), 3456L, "直到最后一个 MP3 帧");

        byte[] five = SilentMp3.mp3Frames(5, 48000, 2, 128);
        index = scan(SilentMp3.concat(five, new byte[1000], five));
        Expect.equal(index.mp3FrameCount(), 10, "夹在中间的垃圾数据不影响前后的 MP3 帧");
        Expect.equal(index.offsetOf(5), 2920L, "垃圾数据之后的第一个 MP3 帧");

        index = scan(SilentMp3.concat(new byte[77], five));
        Expect.equal(index.offsetOf(0), 77L, "开头有垃圾数据时找到第一个 MP3 帧");

        // 坏处之后只剩最后一个 MP3 帧：后面没有 MP3 帧头可以印证，但它恰好在音频区末尾结束
        byte[] nearEnd = SilentMp3.mp3Frames(10, 48000, 2, 128);
        Arrays.fill(nearEnd, 8 * 384, 8 * 384 + 4, (byte) 0);
        Expect.equal(scan(nearEnd).mp3FrameCount(), 9, "坏处之后的最后一个 MP3 帧仍被收进索引");
        Expect.equal(scan(SilentMp3.concat(nearEnd, SilentMp3.id3v1())).mp3FrameCount(), 9,
                "后面还有 ID3v1 标签时也一样");

        byte[] zeroRate = SilentMp3.mp3Frames(10, 48000, 2, 128);
        zeroRate[4 * 384 + 2] &= 0x0F;
        Expect.equal(scan(zeroRate).mp3FrameCount(), 9, "中途码率字段变成 0 的 MP3 帧按非法的 MP3 帧头处理");
    }

    private static void fakeHeaders() throws IOException {
        Expect.section("假的 MP3 帧头");
        byte[] fake = Arrays.copyOf(SilentMp3.mp3Frame(48000, 2, 128), 4);

        byte[] inside = SilentMp3.mp3Frames(10, 48000, 2, 128);
        System.arraycopy(fake, 0, inside, 4 * 384 + 100, 4);
        Expect.equal(scan(inside).mp3FrameCount(), 10, "完好的 MP3 帧里，主数据中形似 MP3 帧头的字节不算数");

        // MP3 帧头坏了之后要在主数据里往后找，这时才真的会遇到假的 MP3 帧头：
        // 按它的长度推出的下一个位置上没有 MP3 帧头，所以不算数
        Arrays.fill(inside, 4 * 384, 4 * 384 + 4, (byte) 0);
        Mp3FrameIndex index = scan(inside);
        Expect.equal(index.mp3FrameCount(), 9, "重新同步时不认假的 MP3 帧头");
        Expect.equal(index.offsetOf(4), 1920L, "重新同步到真正的下一个 MP3 帧");

        // 下一个位置上也是 MP3 帧头，但采样率不同
        System.arraycopy(SilentMp3.mp3Frame(44100, 2, 128), 0, inside, 5 * 384 + 100, 4);
        index = scan(inside);
        Expect.equal(index.mp3FrameCount(), 9, "前后格式不一致的两个假的 MP3 帧头不算数");
        Expect.equal(index.offsetOf(4), 1920L, "仍同步到真正的下一个 MP3 帧");

        // 第一个 MP3 帧之前的假的 MP3 帧头既不能决定格式，也不能让文件被误拒
        byte[] audio = SilentMp3.mp3Frames(10, 22050, 1, 64);
        for (byte[] header : new byte[][]{fake, SilentMp3.layer1Frame(), SilentMp3.layer2Frame(),
                SilentMp3.freeFormatMp3Frame(4)}) {
            index = scan(SilentMp3.concat(Arrays.copyOf(header, 4), new byte[60], audio));
            Expect.equal(index.format().getSampleRate(), 22050f, "格式取自真正的第一个 MP3 帧");
            Expect.equal(index.offsetOf(0), 64L, "跳过开头的假的 MP3 帧头");
            Expect.equal(index.mp3FrameCount(), 10, "开头的假的 MP3 帧头不计入");
        }
    }

    private static void formatChange() throws IOException {
        Expect.section("中途格式变化");
        byte[] five = SilentMp3.mp3Frames(5, 44100, 2, 128);
        // 与第一个 MP3 帧格式不一致的也收进索引，由帧源当成坏的 MP3 帧处理，总帧数才不会前后错位
        Mp3FrameIndex index = scan(SilentMp3.concat(five, SilentMp3.mp3Frame(48000, 2, 128), five));
        Expect.equal(index.mp3FrameCount(), 11, "夹着一个采样率不同的 MP3 帧");
        Expect.equal(index.offsetOf(5), 2085L, "它的位置");
        Expect.equal(index.lengthOf(5), 384, "它的长度按自己的 MP3 帧头算");
        Expect.equal(index.offsetOf(6), 2469L, "它之后的 MP3 帧");
        for (int i = 0; i < 11; i++) {
            Expect.equal(index.matchesFormat(i), i != 5, "第 " + i + " 个 MP3 帧与曲目格式是否一致");
        }

        index = scan(SilentMp3.concat(five, SilentMp3.mp3Frames(5, 44100, 1, 128)));
        Expect.equal(index.mp3FrameCount(), 10, "后半段变成单声道");
        Expect.equal(index.format().getChannels(), 2, "声道数仍取自第一个 MP3 帧");
        Expect.isTrue(index.matchesFormat(4), "变之前与曲目格式一致");
        Expect.isFalse(index.matchesFormat(5), "声道数变了就不一致");
        Expect.equal(index.frameCount(), 11_520L, "总帧数仍是 MP3 帧数 × 1152");

        byte[] layer2 = SilentMp3.layer2Frame();
        index = scan(SilentMp3.concat(five, layer2, layer2, layer2, five));
        Expect.equal(index.mp3FrameCount(), 10, "中途出现的 Layer II 帧不是 MP3 帧，不计入");
        Expect.equal(index.offsetOf(5), 3336L, "Layer II 帧之后接上下一个 MP3 帧");
    }

    private static void metadataFrames() throws IOException {
        Expect.section("只装元数据的 MP3 帧");
        // 标记的位置随 MPEG 版本与声道数变，四种组合都要认得
        int[][] formats = {{48000, 2, 64, 192}, {48000, 1, 64, 192}, {24000, 2, 64, 192}, {24000, 1, 64, 192}};
        for (int[] f : formats) {
            String what = f[0] + "Hz / " + f[1] + " 声道：";
            byte[] audio = SilentMp3.mp3Frames(10, f[0], f[1], 128);
            byte[][] heads = {
                    SilentMp3.xingMp3Frame("Xing", f[0], f[1], f[2]),
                    SilentMp3.xingMp3Frame("Info", f[0], f[1], f[2]),
                    SilentMp3.vbriMp3Frame(f[0], f[1], f[2]),
            };
            String[] names = {"Xing", "Info", "VBRI"};
            for (int i = 0; i < heads.length; i++) {
                Mp3FrameIndex index = scan(SilentMp3.concat(heads[i], audio));
                Expect.equal(index.mp3FrameCount(), 10, what + names[i] + " 标记的 MP3 帧不计入索引");
                Expect.equal(index.offsetOf(0), (long) f[3], what + names[i] + " 之后才是第一个音频 MP3 帧");
                Expect.equal(index.frameCount(), 10L * (f[0] == 48000 ? 1152 : 576),
                        what + names[i] + " 标记的 MP3 帧不计入总帧数");
            }
        }

        byte[] info = SilentMp3.xingMp3Frame("Info", 48000, 2, 64);
        byte[] audio = SilentMp3.mp3Frames(10, 48000, 2, 128);
        Mp3FrameIndex index = scan(SilentMp3.concat(SilentMp3.id3v2(new byte[300]), info, audio, SilentMp3.id3v1()));
        Expect.equal(index.offsetOf(0), 502L, "ID3v2 标签之后带 Info 标记的 MP3 帧");
        Expect.equal(index.mp3FrameCount(), 10, "标签与只装元数据的 MP3 帧都不计入");

        index = scan(SilentMp3.concat(SilentMp3.xingMp3Frame("Info", 44100, 2, 64), audio));
        Expect.equal(index.format().getSampleRate(), 48000f, "格式取自音频 MP3 帧，不取自只装元数据的那个");
        Expect.equal(index.mp3FrameCount(), 10, "只装元数据的 MP3 帧格式与音频不同也不计入");

        Expect.equal(rejection(info), NO_MP3, "只有元数据没有音频");
        byte[] free = SilentMp3.freeFormatMp3Frame(700);
        Expect.equal(rejection(SilentMp3.concat(SilentMp3.xingMp3Frame("Info", 44100, 2, 64), free, free, free)),
                FREE_FORMAT, "只装元数据的 MP3 帧有码率、音频是自由格式");
    }

    private static void truncated() throws IOException {
        Expect.section("末尾被截断");
        byte[] audio = SilentMp3.mp3Frames(10, 48000, 2, 128);
        // 分别剩下：差 1 字节、一半、刚够一个 MP3 帧头、不够一个 MP3 帧头
        for (int left : new int[]{383, 192, 4, 3, 1}) {
            Mp3FrameIndex index = scan(Arrays.copyOf(audio, 9 * 384 + left));
            Expect.equal(index.mp3FrameCount(), 9, "最后一个 MP3 帧只剩 " + left + " 字节，不计入");
            Expect.equal(index.frameCount(), 10_368L, "剩 " + left + " 字节时的总帧数");
        }
        byte[] cut = SilentMp3.concat(Arrays.copyOf(audio, 9 * 384 + 300), SilentMp3.id3v1());
        Expect.equal(scan(cut).mp3FrameCount(), 9, "不能拿后面的 ID3v1 标签凑成完整的 MP3 帧");
        Expect.equal(rejection(Arrays.copyOf(audio, 200)), NO_MP3, "连一个完整的 MP3 帧都没有");
    }

    private static final String NO_MP3 = "No MP3 audio found in this file";
    private static final String LAYER_1 = "MPEG Layer I audio is not supported (only Layer III is)";
    private static final String LAYER_2 = "MPEG Layer II audio is not supported (only Layer III is)";
    private static final String FREE_FORMAT = "Free-format MP3 is not supported";

    private static void rejectNotMp3() {
        Expect.section("不是 MP3");
        Expect.equal(rejection(new byte[0]), NO_MP3, "空文件");
        Expect.equal(rejection(new byte[]{(byte) 0xFF, (byte) 0xFB}), NO_MP3, "不足一个 MP3 帧头");
        Expect.equal(rejection("this is not an mp3 file".getBytes()), NO_MP3, "文本文件");
        Expect.equal(rejection(new byte[100_000]), NO_MP3, "全零");
        byte[] ones = new byte[100_000];
        Arrays.fill(ones, (byte) 0xFF);
        Expect.equal(rejection(ones), NO_MP3, "全 0xFF：同步位都对，其余字段非法");
        Expect.equal(rejection(SilentMp3.id3v2(new byte[500])), NO_MP3, "只有标签没有音频");

        // 改了扩展名的 WAV：接近静音的 PCM 字节高度重复，-1 与 0 交替就是一串像 Layer I 的头部
        byte[] quiet = new byte[100_000];
        for (int i = 0; i < quiet.length; i += 4) quiet[i] = quiet[i + 1] = (byte) 0xFF;
        Expect.equal(rejection(quiet), NO_MP3, "接近静音的 PCM 数据");

        // 碰巧有两个假的头部彼此印证还不够：整个文件是什么格式由第一个同步点决定，要更多证据
        for (byte[] unit : new byte[][]{SilentMp3.layer1Frame(), SilentMp3.layer2Frame(),
                SilentMp3.mp3Frame(44100, 2, 128)}) {
            Expect.equal(rejection(SilentMp3.concat(new byte[500], unit, unit, new byte[5000])), NO_MP3,
                    "垃圾数据里孤立的两个头部");
        }
    }

    private static void rejectUnsupportedLayers() {
        Expect.section("Layer I / II");
        byte[] one = SilentMp3.layer1Frame();
        Expect.equal(rejection(SilentMp3.concat(one, one, one, one)), LAYER_1, "Layer I");
        byte[] two = SilentMp3.layer2Frame();
        Expect.equal(rejection(SilentMp3.concat(two, two, two, two)), LAYER_2, "Layer II");
        Expect.equal(rejection(SilentMp3.concat(SilentMp3.id3v2(new byte[300]), two, two, SilentMp3.id3v1())),
                LAYER_2, "带标签的 Layer II");
    }

    private static void rejectFreeFormat() {
        Expect.section("自由格式");
        byte[] free = SilentMp3.freeFormatMp3Frame(700);
        Expect.equal(rejection(SilentMp3.concat(free, free, free, free, free)), FREE_FORMAT, "自由格式码流");

        // 每个 MP3 帧的主数据里都藏一个假的 MP3 帧头，由它得出的长度 417 恰好等于间距，彼此能互相印证。
        // 只有在向后重新同步之前就认出自由格式，才不会把它们当成一首正常的 MP3
        byte[] trap = SilentMp3.freeFormatMp3Frame(417);
        System.arraycopy(SilentMp3.mp3Frame(44100, 2, 128), 0, trap, 50, 4);
        Expect.equal(rejection(SilentMp3.concat(trap, trap, trap, trap, trap)), FREE_FORMAT,
                "主数据里有假的 MP3 帧头的自由格式码流");

        // 填充位让 MP3 帧的长度差 1 字节，间距不是处处相等；假的 MP3 帧头同样彼此印证。
        // 填充的先后特意排成没有短周期，否则隔几个 MP3 帧看间距又是相等的
        byte[] padded = SilentMp3.freeFormatMp3Frame(418);
        padded[2] |= 0x02;
        System.arraycopy(SilentMp3.paddedMp3Frame(44100, 2, 128), 0, padded, 50, 4);
        byte[] uneven = SilentMp3.concat(trap, padded, padded, trap, padded, padded);
        byte[] even = SilentMp3.concat(trap, trap, trap, trap, trap, trap);
        Expect.equal(rejection(SilentMp3.concat(uneven, even, even)), FREE_FORMAT, "带填充位的自由格式码流");

        Expect.equal(rejection(SilentMp3.concat(SilentMp3.id3v2(new byte[300]), free, free, free)), FREE_FORMAT,
                "带标签的自由格式码流");
    }

    // ================= 文件辅助 =================

    private static Mp3FrameIndex scan(byte[] content) throws IOException {
        File file = writeTemp(content);
        try {
            return Mp3FrameIndex.scan(file);
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    /** 总时长毫秒。索引只给出总帧数，换算成时长由帧源统一来做 */
    private static long durationMs(byte[] content) throws IOException {
        File file = writeTemp(content);
        try (FrameSource source = FrameSource.open(file)) {
            return source.durationMs();
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    private static File writeTemp(byte[] content) throws IOException {
        File file = File.createTempFile("mp3test", ".mp3");
        file.deleteOnExit();
        Files.write(file.toPath(), content);
        return file;
    }

    /** 扫描被拒绝时写给用户看的原因；没有被拒绝时返回 null */
    private static String rejection(byte[] content) {
        try {
            scan(content);
            return null;
        } catch (UserFacingException e) {
            return e.getMessage();
        } catch (IOException e) {
            return "不是写给用户看的原因：" + e;
        }
    }
}
