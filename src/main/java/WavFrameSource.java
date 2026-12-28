import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * WAV 帧源，{@link FrameSource} 的实现。
 * 解析 WAV（RIFF）头并按"帧"为单位读取线性 PCM 数据：整首音频不进内存，
 * 读取是顺序推进的光标，seek 直接换算成文件字节偏移跳转。
 *
 * 刻意不依赖 AudioSystem：它的 getAudioInputStream 会把部分工作预做，
 * 且不同实现的 mark/reset 行为差异会拖累流式语义；头只有几十字节，自己读最可控。
 * 非 PCM（float、ADPCM 等）与坏文件在 open 时就被拒绝，交给上层按装载失败处理。
 *
 * @author li1345825138
 * @date 10/12/2026
 */
public final class WavFrameSource implements FrameSource {

    private final RandomAccessFile file;

    private final AudioFormat format;

    /** data 块在文件里的字节偏移 */
    private final long dataOffset;

    /** data 块的实际帧数（按文件长度钳制后的） */
    private final long frames;

    /** 当前读取位置，单位：帧（相对 data 块起点） */
    private long position;

    private WavFrameSource(RandomAccessFile file, AudioFormat format, long dataOffset, long frames) throws IOException {
        this.file = file;
        this.format = format;
        this.dataOffset = dataOffset;
        this.frames = frames;
        // 头解析把文件指针走到了末尾，读取要从 data 起点开始
        file.seek(dataOffset);
    }

    /**
     * 打开 WAV 文件并解析头。文件不是合法的线性 PCM WAV 时抛 IOException。
     * @param file WAV 文件
     * @return 帧源，读取位置在 data 起点
     */
    public static WavFrameSource open(File file) throws IOException {
        try {
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            try {
                WavHeader header = parseHeader(raf);
                return new WavFrameSource(raf, header.format, header.dataOffset, header.frames);
            } catch (IOException | RuntimeException e) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
                throw e;
            }
        } catch (IOException e) {
            throw UnplayableTrackException.from(e);
        }
    }

    @Override
    public AudioFormat format() {
        return format;
    }

    /** data 块的总帧数 */
    @Override
    public long frameCount() {
        return frames;
    }

    @Override
    public long positionFrame() {
        return position;
    }

    @Override
    public void seekFrame(long frame) throws IOException {
        if (frame < 0) frame = 0;
        if (frame > frames) frame = frames;
        this.position = frame;
        try {
            file.seek(dataOffset + frame * format.getFrameSize());
        } catch (IOException e) {
            throw UnplayableTrackException.from(e);
        }
    }

    /** {@inheritDoc} 不足一帧的尾部残余按末尾处理。 */
    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int frameSize = format.getFrameSize();
        if (length % frameSize != 0) {
            throw new IllegalArgumentException("读取长度必须是帧大小 " + frameSize + " 的整数倍");
        }
        if (length < frameSize) {
            throw new IllegalArgumentException("读取长度 " + length + " 容不下一帧 " + frameSize);
        }
        if (position >= frames) return -1;

        // 别越过 data 末尾：文件被外部截短或声明超长时，按实际帧数收口
        long remainFrames = frames - position;
        int maxFrames = (int) Math.min(remainFrames, length / frameSize);
        int requested = maxFrames * frameSize;

        int total = 0;
        try {
            while (total < requested) {
                int read = file.read(buffer, offset + total, requested - total);
                // 还没到总帧数，文件却没有数据了：打开之后被截短。返回 -1 会被当成正常播完
                if (read < 0) throw UnplayableTrackException.cutShort();
                total += read;
            }
        } catch (IOException e) {
            throw UnplayableTrackException.from(e);
        }
        position += total / frameSize;
        return total;
    }

    @Override
    public void close() throws IOException {
        file.close();
    }

    // ================= 头解析 =================

    private record WavHeader(AudioFormat format, long dataOffset, long frames) {
    }

    // 会用到不止一次的失败原因，给用户看的，用英文
    private static final String NOT_WAV = "This is not a WAV file";
    private static final String INVALID_FORMAT = "The WAV file is damaged: its audio format information is invalid";

    private static final int FORMAT_TAG_PCM = 1;
    private static final int FORMAT_TAG_EXTENSIBLE = 0xFFFE;

    private static WavHeader parseHeader(RandomAccessFile raf) throws IOException {
        if (raf.length() < 12) throw new UnplayableTrackException(NOT_WAV);
        byte[] four = new byte[4];
        raf.readFully(four);
        if (!"RIFF".equals(new String(four))) throw new UnplayableTrackException(NOT_WAV);
        raf.skipBytes(4);   // RIFF 总大小，WAV 不依赖它
        raf.readFully(four);
        if (!"WAVE".equals(new String(four))) throw new UnplayableTrackException(NOT_WAV);

        AudioFormat format = null;
        long dataOffset = -1;
        long dataLength = 0;

        // 逐块走到 fmt 与 data；RIFF 要求奇数长度的块补 1 字节 pad，pad 不计入 size
        while (raf.getFilePointer() + 8 <= raf.length()) {
            raf.readFully(four);
            String id = new String(four);
            long size = readU32(raf);
            long bodyStart = raf.getFilePointer();
            if (bodyStart + size > raf.length()) {
                size = raf.length() - bodyStart;    // 声明超长时按文件实际长度收口
            }

            if ("fmt ".equals(id)) {
                format = readFormat(raf, size);
            } else if ("data".equals(id) && format != null) {
                dataOffset = bodyStart;
                dataLength = size;
            }

            // 一次跳过整个块（含 pad），不读进内存
            long skip = size + (size % 2);
            raf.seek(bodyStart + skip);
        }

        if (format == null) throw new UnplayableTrackException("The WAV file is damaged: its audio format information is missing");
        if (dataOffset < 0) throw new UnplayableTrackException("The WAV file is damaged: it contains no audio data");

        int frameSize = format.getFrameSize();
        if (frameSize <= 0) throw new UnplayableTrackException(INVALID_FORMAT);
        long frames = dataLength / frameSize;
        return new WavHeader(format, dataOffset, frames);
    }

    private static AudioFormat readFormat(RandomAccessFile raf, long size) throws IOException {
        if (size < 16) throw new UnplayableTrackException(INVALID_FORMAT);
        int tag = readU16(raf);
        int channels = readU16(raf);
        float rate = readU32(raf);
        raf.skipBytes(4);   // 平均字节率，可由其余字段推出
        int blockAlign = readU16(raf);
        int bits = readU16(raf);

        if (tag == FORMAT_TAG_EXTENSIBLE) {
            // 扩展区：cbSize(2) + validBits(2) + channelMask(4) + SubFormat GUID(16)，
            // GUID 前 2 字节小端是真正的格式标签
            if (size < 40) throw new UnplayableTrackException(INVALID_FORMAT);
            raf.skipBytes(8);
            int subTag = readU16(raf);
            requirePcm(subTag);
        } else {
            requirePcm(tag);
        }
        if (channels <= 0 || rate <= 0) throw new UnplayableTrackException(INVALID_FORMAT);

        AudioFormat.Encoding encoding = bits == 8
                ? AudioFormat.Encoding.PCM_UNSIGNED    // WAV 约定：8bit 无符号，16+ 位有符号
                : AudioFormat.Encoding.PCM_SIGNED;
        boolean bigEndian = false;                     // WAV 约定：小端
        return new AudioFormat(encoding, rate, bits, channels, blockAlign, rate, bigEndian);
    }

    private static void requirePcm(int tag) throws IOException {
        if (tag != FORMAT_TAG_PCM) {
            throw new UnplayableTrackException("WAV format 0x" + Integer.toHexString(tag) + " is not supported (only linear PCM is)");
        }
    }

    private static int readU16(RandomAccessFile raf) throws IOException {
        int lo = raf.read();
        int hi = raf.read();
        if (hi < 0) throw UnplayableTrackException.cutShort();
        return (hi << 8) | lo;
    }

    private static long readU32(RandomAccessFile raf) throws IOException {
        long b0 = raf.read();
        long b1 = raf.read();
        long b2 = raf.read();
        long b3 = raf.read();
        if (b3 < 0) throw UnplayableTrackException.cutShort();
        return (b3 << 24) | (b2 << 16) | (b1 << 8) | b0;
    }
}
