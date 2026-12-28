import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;

/**
 * MP3 帧索引：一个 MP3 文件里有什么、在哪里。
 * 把整个文件的 MP3 帧头扫一遍，不解码，得出音频格式、总帧数，
 * 以及每个 MP3 帧的位置与长度。总帧数由 MP3 帧数得出而不是由码率估算，所以可变码率的时长同样准确。
 *
 * 「帧」指 PCM 采样帧，MP3 的压缩单位一律写作「MP3 帧」。
 *
 * 线程模型：扫描完即不可变，可以被任意线程读。文件在 scan 返回前已经关闭。
 *
 * @author li1345825138
 * @date 12/27/2026
 */
public final class Mp3FrameIndex {

    /** MP3 帧头的字节数 */
    static final int HEADER_BYTES = 4;

    /** MP3 帧头之后可以有的 CRC 的字节数 */
    private static final int CRC_BYTES = 2;

    /** 第一个音频 MP3 帧的 MP3 帧头，曲目的格式以它为准 */
    private final Header first;

    private final AudioFormat format;

    /** 每个 MP3 帧的文件偏移 */
    private final long[] offsets;

    /** 每个 MP3 帧的字节数。Layer III 最长 1441 字节，short 放得下 */
    private final short[] lengths;

    /** 采样率或声道数与第一个音频 MP3 帧不一致的那些 MP3 帧的序号 */
    private final BitSet mismatched;

    private Mp3FrameIndex(Header first, long[] offsets, short[] lengths, BitSet mismatched) {
        this.first = first;
        // 解码库交出的是 16 位有符号小端 PCM，采样率与声道数随文件
        this.format = new AudioFormat(first.sampleRate, 16, first.channels, true, false);
        this.offsets = offsets;
        this.lengths = lengths;
        this.mismatched = mismatched;
    }

    /**
     * 扫描 MP3 文件，建立索引。
     * @param file MP3 文件
     * @return 至少含一个 MP3 帧的索引
     * @throws UnplayableTrackException 文件里没有 MP3 音频，或者是不受支持的格式
     * @throws IOException 读文件时系统报告的错误，原样抛出，由 {@link Mp3FrameSource#open} 换成给用户看的原因
     */
    public static Mp3FrameIndex scan(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            return new Scanner(raf).scan();
        }
    }

    /** 解码后的 PCM 格式：16 位有符号小端，声道交错，采样率与声道数取自第一个音频 MP3 帧 */
    public AudioFormat format() {
        return format;
    }

    /** 总帧数，恒等于 MP3 帧数 × 每个 MP3 帧的帧数 */
    public long frameCount() {
        return (long) offsets.length * framesPerMp3Frame();
    }

    /** 索引里的 MP3 帧数 */
    public int mp3FrameCount() {
        return offsets.length;
    }

    /** 每个 MP3 帧解出的帧数：MPEG-1 为 1152，MPEG-2 / 2.5 为 576 */
    public int framesPerMp3Frame() {
        return first.frames();
    }

    /**
     * 某个 MP3 帧在文件里的字节偏移，指向它的 MP3 帧头。
     * @param mp3Frame MP3 帧的序号，从 0 起
     */
    public long offsetOf(int mp3Frame) {
        return offsets[mp3Frame];
    }

    /**
     * 某个 MP3 帧的字节数，含 MP3 帧头。
     * @param mp3Frame MP3 帧的序号，从 0 起
     */
    public int lengthOf(int mp3Frame) {
        return lengths[mp3Frame];
    }

    /**
     * 某个 MP3 帧的采样率与声道数是否与 {@link #format()} 一致。
     * 不一致的仍占着索引里的位置、计入总帧数，但解出来的 PCM 不能用，要当成坏的 MP3 帧处理。
     * @param mp3Frame MP3 帧的序号，从 0 起
     */
    public boolean matchesFormat(int mp3Frame) {
        return !mismatched.get(Objects.checkIndex(mp3Frame, offsets.length));
    }

    /**
     * 某一帧落在哪个 MP3 帧里。它在那个 MP3 帧解出的 PCM 里排第 {@code frame % framesPerMp3Frame()}。
     * @param frame 帧号，必须在 [0, frameCount()) 之内；读到末尾时的位置 frameCount() 不落在任何 MP3 帧里
     * @return MP3 帧的序号，从 0 起
     */
    public int mp3FrameAt(long frame) {
        return (int) (Objects.checkIndex(frame, frameCount()) / framesPerMp3Frame());
    }

    /**
     * 要让某个 MP3 帧解出来与从头顺序解到它时一样，得从哪个 MP3 帧起解。
     * Layer III 的 MP3 帧不独立：输出要与前一个的尾部重叠相加，主数据还可以放在前面的 MP3 帧里（比特储备）。
     * 前者固定退 1 个（MPEG-1）或 2 个（MPEG-2 / 2.5）；后者按字节数算，低码率时一个 MP3 帧只有几字节
     * 放主数据，要退几十个，所以不能取固定的个数。
     * @param mp3Frame 想要解出来的 MP3 帧的序号，从 0 起
     */
    public int leadInStart(int mp3Frame) {
        // CRC 一律按有来算：最多多退几个 MP3 帧，省得为了知道有没有再去读 MP3 帧头
        int overhead = HEADER_BYTES + CRC_BYTES + first.sideInfoLength();
        int overlapping = first.mpeg1 ? 1 : 2;
        int reservoir = first.mpeg1 ? 511 : 255;
        int start = mp3Frame;
        while (start > 0 && (overlapping > 0 || reservoir > 0)) {
            start--;
            if (!matchesFormat(start)) continue;      // 不会喂给解码库
            if (overlapping > 0) overlapping--;
            else reservoir -= lengthOf(start) - overhead;
        }
        return start;
    }

    // ================= 扫描 =================

    private static final class Scanner {

        /** 一次读进来的字节数。MP3 帧只有几百字节，逐个跳着读还不如顺序读大块 */
        private static final int WINDOW_BYTES = 64 * 1024;

        /**
         * 第一个同步点之后还要有几个格式一致的 MP3 帧头才算数。它决定整个文件的格式与去留，所以比之后的
         * 重新同步要得多：实测 WAV 的 PCM 数据里，碰巧对上一个的每首有零到两处，对上两个的没有。
         */
        private static final int FIRST_SYNC_HEADERS = 3;

        /** 编码器给自由格式的最高码率 */
        private static final int MAX_FREE_FORMAT_KBPS = 640;

        private static final int ID3 = 'I' << 16 | 'D' << 8 | '3';
        private static final int ID3V2_HEADER_BYTES = 10;

        private static final int XING = 'X' << 24 | 'i' << 16 | 'n' << 8 | 'g';
        private static final int INFO = 'I' << 24 | 'n' << 16 | 'f' << 8 | 'o';
        private static final int VBRI = 'V' << 24 | 'B' << 16 | 'R' << 8 | 'I';

        private static final int TAG = 'T' << 16 | 'A' << 8 | 'G';
        private static final int ID3V1_BYTES = 128;

        private final RandomAccessFile file;

        /** 音频区的末尾：文件末尾，有 ID3v1 标签时在标签之前 */
        private final long end;

        private final byte[] window = new byte[WINDOW_BYTES];
        private long windowStart;
        private int windowLength;

        private long[] offsets = new long[1024];
        private short[] lengths = new short[1024];
        private final BitSet mismatched = new BitSet();
        private int count;

        Scanner(RandomAccessFile file) throws IOException {
            this.file = file;
            long length = file.length();
            boolean id3v1 = length >= ID3V1_BYTES && intAt(length - ID3V1_BYTES) >>> 8 == TAG;
            this.end = id3v1 ? length - ID3V1_BYTES : length;
        }

        Mp3FrameIndex scan() throws IOException {
            long position = skipId3v2();
            Header first = null;
            Header previous = null;     // 恰好在 position 处结束的那个 MP3 帧；正在重新同步时为 null
            while (position + HEADER_BYTES <= end) {
                Header header = Header.parse(intAt(position));
                if (!isReal(position, header, first, previous)) {
                    position++;
                    previous = null;
                    continue;
                }
                if (first == null) rejectUnsupported(header);
                // 只有开头那个只装元数据的 MP3 帧不算音频；曲目中间不会有，不必逐个去查
                if (first != null || !isMetadataOnly(position, header)) {
                    if (first == null) first = header;
                    if (!header.sameFormat(first)) mismatched.set(count);
                    add(position, header.length());
                }
                position += header.length();
                previous = header;
            }
            if (first == null) throw new UnplayableTrackException("No MP3 audio found in this file");
            return new Mp3FrameIndex(first, Arrays.copyOf(offsets, count), Arrays.copyOf(lengths, count), mismatched);
        }

        /**
         * position 处的 MP3 帧头是真的，还是主数据或垃圾数据里碰巧长得像。
         * 接在上一个 MP3 帧之后且格式相同就算数；否则它是一个新的同步点，
         * 按它的长度推出的下一个位置上还得有格式一致的 MP3 帧头来印证。
         * @param header position 处的 MP3 帧头，那里的 4 个字节不合法时为 null
         * @param first 第一个音频 MP3 帧，还没找到时为 null
         * @param previous 恰好在 position 处结束的那个 MP3 帧，没有时为 null
         */
        private boolean isReal(long position, Header header, Header first, Header previous) throws IOException {
            if (header == null) return false;
            // 已经有音频之后，不受支持的与非法的 MP3 帧头一样跳过；在那之前要认出来，好说明拒绝的原因
            if (first != null && !header.supported()) return false;
            if (header.freeFormat()) return isFreeFormatStream(position, header);

            long next = position + header.length();
            if (next > end) return false;       // 被截断，不是完整的 MP3 帧
            if (header.sameFormat(previous)) return true;
            if (first == null) return isConfirmed(position, header, header.length(), FIRST_SYNC_HEADERS);
            if (isConfirmed(position, header, header.length(), 1)) return true;
            // 格式不同的 MP3 帧可以只有一个，夹在同一首曲目中间：这时后面的与前一个一致
            return previous != null && previous.sameFormat(Header.parse(intAt(next)));
        }

        /**
         * position 处是不是一段自由格式码流的开头。
         * 自由格式的 MP3 帧有多长不写在 MP3 帧头里，只能由间距得出，所以把可能的长度逐个试过去。
         * 这一步必须在向后重新同步之前做，否则会在它的主数据里找出一堆假的 MP3 帧。
         */
        private boolean isFreeFormatStream(long position, Header header) throws IOException {
            int shortest = HEADER_BYTES + header.sideInfoLength();
            int longest = header.bytesAt(MAX_FREE_FORMAT_KBPS) + 1;
            for (int length = shortest; length <= longest && position + length + HEADER_BYTES <= end; length++) {
                if (isConfirmed(position, header, length, FIRST_SYNC_HEADERS)) return true;
            }
            return false;
        }

        /**
         * 从 position 处的 MP3 帧头按长度往后走，接下来 needed 个位置上是不是都有格式一致的 MP3 帧头。
         * 提前走到音频区末尾也算，否则短文件和最后一个 MP3 帧永远得不到印证。
         * @param length position 处这个 MP3 帧的字节数
         */
        private boolean isConfirmed(long position, Header header, int length, int needed) throws IOException {
            for (int i = 0; i < needed; i++) {
                position += length;
                if (position + HEADER_BYTES > end) return true;
                Header next = Header.parse(intAt(position));
                if (next == null || !next.sameFormat(header) || next.freeFormat() != header.freeFormat()) return false;
                // 自由格式的各个 MP3 帧等长，只有填充位会让长度差 1 字节
                length = next.freeFormat() ? length - header.padding() + next.padding() : next.length();
                header = next;
            }
            return true;
        }

        /**
         * 是不是只装元数据的 MP3 帧：Xing / Info 的标记紧跟在边信息之后，VBRI 的固定在 MP3 帧头之后 32 字节处。
         * 它本身是合法的静音 MP3 帧，算进去会让曲目开头多出一段静音、总时长偏长。
         */
        private boolean isMetadataOnly(long position, Header header) throws IOException {
            int xing = HEADER_BYTES + header.sideInfoLength();
            int vbri = HEADER_BYTES + 32;
            if (header.length() >= xing + 4) {
                int marker = intAt(position + xing);
                if (marker == XING || marker == INFO) return true;
            }
            return header.length() >= vbri + 4 && intAt(position + vbri) == VBRI;
        }

        /** 原因会原样显示在英文的提示对话框里 */
        private static void rejectUnsupported(Header header) throws IOException {
            if (header.layer != 3) {
                throw new UnplayableTrackException("MPEG Layer " + (header.layer == 1 ? "I" : "II")
                        + " audio is not supported (only Layer III is)");
            }
            if (header.freeFormat()) throw new UnplayableTrackException("Free-format MP3 is not supported");
        }

        /** 开头的 ID3v2 标签之后的位置，没有标签时为 0。可以连着有几个。标签里可以有封面图，不能在里面找 MP3 帧头 */
        private long skipId3v2() throws IOException {
            long position = 0;
            while (position + ID3V2_HEADER_BYTES <= end && intAt(position) >>> 8 == ID3) {
                // 长度字段每字节只用低 7 位，不含标签头。标签尾也不在内，但那 10 字节里不会有 0xFF，
                // 找第一个 MP3 帧头时自然就跨过去了
                int size = intAt(position + 6);
                int body = (size >>> 24 & 0x7F) << 21 | (size >>> 16 & 0x7F) << 14
                        | (size >>> 8 & 0x7F) << 7 | size & 0x7F;
                position += ID3V2_HEADER_BYTES + body;
            }
            return position;
        }

        private void add(long offset, int length) {
            if (count == offsets.length) {
                offsets = Arrays.copyOf(offsets, count * 2);
                lengths = Arrays.copyOf(lengths, count * 2);
            }
            offsets[count] = offset;
            lengths[count] = (short) length;
            count++;
        }

        /** 文件里 position 处的 4 个字节（大端）。调用方保证这 4 个字节在文件之内 */
        private int intAt(long position) throws IOException {
            if (position < windowStart || position + 4 > windowStart + windowLength) {
                windowStart = position;
                windowLength = (int) Math.min(WINDOW_BYTES, file.length() - position);
                file.seek(position);
                file.readFully(window, 0, windowLength);
            }
            int i = (int) (position - windowStart);
            return (window[i] & 0xFF) << 24 | (window[i + 1] & 0xFF) << 16
                    | (window[i + 2] & 0xFF) << 8 | (window[i + 3] & 0xFF);
        }
    }

    // ================= MP3 帧头 =================

    /**
     * 一个 MP3 帧头里与索引有关的字段。Layer I / II 的也认得出来，好给出准确的拒绝原因。
     * @param kbps 码率，0 表示自由格式
     */
    private record Header(boolean mpeg1, int layer, int sampleRate, int channels, int kbps, boolean padded) {

        /** 码率表（kbps），第一维是 Layer，第二维是 MP3 帧头里的码率字段；字段为 15 非法，不在表里 */
        private static final int[][] KBPS_MPEG1 = {
                {0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448},
                {0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384},
                {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},
        };
        private static final int[][] KBPS_MPEG2 = {
                {0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256},
                {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160},
                {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160},
        };

        /** MPEG-1 的采样率；MPEG-2 是它的一半，MPEG-2.5 是四分之一 */
        private static final int[] SAMPLE_RATES = {44100, 48000, 32000};

        /** 按 MP3 帧头解释 4 个字节，任何一个字段取了非法值就返回 null */
        static Header parse(int bits) {
            if (bits >>> 21 != 0x7FF) return null;      // 11 位同步位
            int version = bits >>> 19 & 3;              // 0 = MPEG-2.5，1 = 保留，2 = MPEG-2，3 = MPEG-1
            int layer = 4 - (bits >>> 17 & 3);          // 4 = 保留
            int kbpsIndex = bits >>> 12 & 15;
            int rateIndex = bits >>> 10 & 3;
            if (version == 1 || layer == 4 || kbpsIndex == 15 || rateIndex == 3) return null;
            if (kbpsIndex == 0 && layer != 3) return null;      // 只需要认出 MP3 的自由格式

            boolean mpeg1 = version == 3;
            return new Header(mpeg1, layer,
                    SAMPLE_RATES[rateIndex] >> (mpeg1 ? 0 : version == 2 ? 1 : 2),
                    (bits >>> 6 & 3) == 3 ? 1 : 2,
                    (mpeg1 ? KBPS_MPEG1 : KBPS_MPEG2)[layer - 1][kbpsIndex],
                    (bits & 0x200) != 0);
        }

        boolean freeFormat() {
            return kbps == 0;
        }

        boolean supported() {
            return layer == 3 && !freeFormat();
        }

        /** 解出的帧数 */
        int frames() {
            if (layer == 1) return 384;
            return layer == 3 && !mpeg1 ? 576 : 1152;
        }

        /** MPEG 版本、Layer、采样率、声道数都相同。码率与填充位在同一个码流里本来就会变 */
        boolean sameFormat(Header other) {
            return other != null && mpeg1 == other.mpeg1 && layer == other.layer
                    && sampleRate == other.sampleRate && channels == other.channels;
        }

        /** Layer III 边信息的字节数 */
        int sideInfoLength() {
            if (mpeg1) return channels == 1 ? 17 : 32;
            return channels == 1 ? 9 : 17;
        }

        /** 填充位占的字节数 */
        int padding() {
            if (!padded) return 0;
            return layer == 1 ? 4 : 1;
        }

        /** 字节数，含 MP3 帧头。自由格式的长度不写在 MP3 帧头里，不能用它 */
        int length() {
            return bytesAt(kbps) + padding();
        }

        /** 某个码率下不含填充的字节数：frames() 帧的时长按码率折成字节，向下取整，Layer I 取整到 4 字节 */
        int bytesAt(int kbps) {
            int bytes = frames() / 8 * kbps * 1000 / sampleRate;
            return layer == 1 ? bytes & ~3 : bytes;
        }
    }
}
