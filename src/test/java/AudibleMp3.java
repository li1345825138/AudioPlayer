import java.util.BitSet;

/**
 * 断言用的有声 MP3 帧，由 {@link SilentMp3} 拼出的静音 MP3 帧改成。
 * 在边信息里让每个颗粒的频谱有一对不为零的谱线，音量由增益决定。
 * 这一对谱线都取 1，在 1 号哈夫曼表里的编码是 000 加两个为 0 的符号位，所以主数据仍然全零。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class AudibleMp3 {

    /** 每个颗粒、每个声道的主数据位数 */
    static final int MAIN_DATA_BITS = 5;

    private AudibleMp3() {
    }

    /**
     * 一个有声的 MP3 帧。采样率、声道数与码率见 {@link SilentMp3#mp3Frame}。
     * @param mainDataBegin 主数据从自己的主数据槽往前多少字节开始，即向比特储备借多少
     * @param left 左声道（或唯一的声道）的增益，0 表示无声；加 4 音量翻倍
     * @param right 右声道的增益，单声道时不用
     */
    static byte[] mp3Frame(int rate, int channels, int kbps, int mainDataBegin, int left, int right) {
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
}
