import java.util.Arrays;

/**
 * 测试里手工拼 MP3 字节的工具。
 * 拼出来的静音 MP3 帧是合法的 Layer III 码流：帧头之后边信息与主数据全零，
 * 不借用比特储备，每个颗粒的频谱数据长度为 0，真正的解码器会把它解成数量正确的全零帧。
 *
 * 方法各自返回一段字节，用 {@link #concat} 按文件里的先后拼起来就是一个 MP3 文件。
 *
 * @author li1345825138
 * @date 12/27/2026
 */
public final class SilentMp3 {

    /** Layer III 的码率表（kbps），下标是帧头里的码率字段；第 0 项是自由格式 */
    private static final int[] MPEG1_KBPS = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG2_KBPS = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};

    private SilentMp3() {
    }

    /**
     * 一个静音 MP3 帧。MPEG 版本由采样率决定：32000 起是 MPEG-1，16000 起是 MPEG-2，更低是 MPEG-2.5。
     * @param rate 采样率
     * @param channels 声道数，1 或 2
     * @param kbps 码率，必须是该 MPEG 版本的 Layer III 码率表里有的值
     */
    public static byte[] frame(int rate, int channels, int kbps) {
        boolean mpeg1 = rate >= 32000;
        int length = (mpeg1 ? 144 : 72) * kbps * 1000 / rate;
        byte[] frame = new byte[length];
        frame[0] = (byte) 0xFF;
        // 同步位的后 3 位、版本 2 位、Layer III、不带 CRC
        frame[1] = (byte) (mpeg1 ? 0xFB : rate >= 16000 ? 0xF3 : 0xE3);
        frame[2] = (byte) (bitrateIndex(mpeg1 ? MPEG1_KBPS : MPEG2_KBPS, kbps) << 4 | rateIndex(rate) << 2);
        frame[3] = (byte) (channels == 1 ? 0xC0 : 0x00);
        return frame;
    }

    /** 置了填充位的静音 MP3 帧，比 {@link #frame} 长 1 字节。44100Hz 系的固定码率文件里两种交替出现 */
    public static byte[] paddedFrame(int rate, int channels, int kbps) {
        byte[] frame = frame(rate, channels, kbps);
        frame[2] |= 0x02;
        return Arrays.copyOf(frame, frame.length + 1);
    }

    /** 连续 count 个相同的静音 MP3 帧 */
    public static byte[] frames(int count, int rate, int channels, int kbps) {
        byte[][] parts = new byte[count][];
        Arrays.fill(parts, frame(rate, channels, kbps));
        return concat(parts);
    }

    /**
     * 只装元数据的 Xing / Info 头帧：一个静音 MP3 帧，边信息之后写上标记。
     * 标记后面的标志位为 0，表示没有附带任何字段。
     * @param marker "Xing"（可变码率）或 "Info"（固定码率）
     */
    public static byte[] xingFrame(String marker, int rate, int channels, int kbps) {
        int sideInfo = rate >= 32000 ? (channels == 1 ? 17 : 32) : (channels == 1 ? 9 : 17);
        return withMarker(marker, frame(rate, channels, kbps), 4 + sideInfo);
    }

    /** 只装元数据的 VBRI 头帧：标记固定在帧头之后 32 字节处，与 MPEG 版本、声道数无关 */
    public static byte[] vbriFrame(int rate, int channels, int kbps) {
        return withMarker("VBRI", frame(rate, channels, kbps), 4 + 32);
    }

    private static byte[] withMarker(String marker, byte[] frame, int offset) {
        for (int i = 0; i < 4; i++) frame[offset + i] = (byte) marker.charAt(i);
        return frame;
    }

    /** 44100Hz 双声道 128kbps 的 Layer I 帧，136 字节。只有帧头是真的，用来验证它被拒绝 */
    public static byte[] layer1Frame() {
        return unsupported(136, 0xFF, 0x40);
    }

    /** 44100Hz 双声道 128kbps 的 Layer II 帧，417 字节。只有帧头是真的，用来验证它被拒绝 */
    public static byte[] layer2Frame() {
        return unsupported(417, 0xFD, 0x80);
    }

    /**
     * 44100Hz 双声道的自由格式 Layer III 帧：码率字段为 0，长度不写在帧头里，只能由相邻帧头的间距得出。
     * @param length 字节数，同一个码流里各帧相同
     */
    public static byte[] freeFormatFrame(int length) {
        return unsupported(length, 0xFB, 0x00);
    }

    private static byte[] unsupported(int length, int second, int third) {
        byte[] frame = new byte[length];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) second;
        frame[2] = (byte) third;
        return frame;
    }

    /**
     * ID3v2.4 标签：10 字节标签头加标签体。
     * @param body 标签体，原样放入；长度按 ID3v2 的规定每字节只用低 7 位来写
     */
    public static byte[] id3v2(byte[] body) {
        int n = body.length;
        byte[] head = {'I', 'D', '3', 4, 0, 0,
                (byte) (n >>> 21 & 0x7F), (byte) (n >>> 14 & 0x7F), (byte) (n >>> 7 & 0x7F), (byte) (n & 0x7F)};
        return concat(head, body);
    }

    /** ID3v1 标签：文件最后 128 字节，以 "TAG" 开头 */
    public static byte[] id3v1() {
        byte[] tag = new byte[128];
        tag[0] = 'T';
        tag[1] = 'A';
        tag[2] = 'G';
        return tag;
    }

    public static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) total += part.length;
        byte[] out = new byte[total];
        int position = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, position, part.length);
            position += part.length;
        }
        return out;
    }

    private static int bitrateIndex(int[] table, int kbps) {
        for (int i = 1; i < table.length; i++) {
            if (table[i] == kbps) return i;
        }
        throw new IllegalArgumentException("这个 MPEG 版本的 Layer III 没有码率 " + kbps + " kbps");
    }

    private static int rateIndex(int rate) {
        return switch (rate) {
            case 44100, 22050, 11025 -> 0;
            case 48000, 24000, 12000 -> 1;
            case 32000, 16000, 8000 -> 2;
            default -> throw new IllegalArgumentException("MP3 没有采样率 " + rate);
        };
    }
}
