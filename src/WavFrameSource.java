import javax.sound.sampled.AudioFormat;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * WAV 帧源。
 * 解析 WAV（RIFF）头并按"帧"为单位读取线性 PCM 数据：整首音频不进内存，
 * 读取是顺序推进的光标，seek 直接换算成文件字节偏移跳转。
 *
 * 刻意不依赖 AudioSystem：它的 getAudioInputStream 会把部分工作预做，
 * 且不同实现的 mark/reset 行为差异会拖累流式语义；头只有几十字节，自己读最可控。
 * 非 PCM（float、ADPCM 等）与坏文件在 open 时就被拒绝，交给上层走加载失败路径。
 *
 * 线程模型：自身不加锁。读取在播放线程、定位在命令线程，由引擎的锁保护。
 *
 * @author li1345825138
 * @date 10/12/2026
 */
public final class WavFrameSource implements Closeable {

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
    }

    public AudioFormat format() {
        return format;
    }

    /** data 块的总帧数 */
    public long frameCount() {
        return frames;
    }

    /** 当前读取位置（帧号，从 0 起） */
    public long positionFrame() {
        return position;
    }

    /** 总时长毫秒；帧率为 0（畸形文件）时返回 0 */
    public long durationMs() {
        return msForFrame(frames);
    }

    /** 帧号换算成毫秒；帧率为 0（畸形文件）时返回 0 */
    public long msForFrame(long frame) {
        float rate = format.getFrameRate();
        if (rate <= 0) return 0;
        return Math.round(frame * 1000.0 / rate);
    }

    /** 毫秒换算成帧号，越界钳制到 [0, frames] */
    public long frameForMs(long ms) {
        float rate = format.getFrameRate();
        if (ms <= 0 || rate <= 0) return 0;
        long frame = Math.round(ms * rate / 1000.0);
        if (frame > frames) frame = frames;
        return frame;
    }

    /**
     * 把读取位置挪到指定帧，越界钳制到 [0, frames]。
     * @param frame 目标帧号
     */
    public void seekFrame(long frame) throws IOException {
        if (frame < 0) frame = 0;
        if (frame > frames) frame = frames;
        this.position = frame;
        file.seek(dataOffset + frame * format.getFrameSize());
    }

    /**
     * 顺序读出至多 len 字节，len 必须是帧大小的整数倍且至少容纳一帧。
     * 到达 data 末尾返回 -1（不足一帧的尾部残余按 EOF 处理）。
     * @return 实际读到的字节数，EOF 时为 -1
     */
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
        while (total < requested) {
            int read = file.read(buffer, offset + total, requested - total);
            if (read < 0) {
                if (total == 0) return -1;
                throw new EOFException("data 区中途截断");
            }
            total += read;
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

    private static final int FORMAT_TAG_PCM = 1;
    private static final int FORMAT_TAG_EXTENSIBLE = 0xFFFE;

    private static WavHeader parseHeader(RandomAccessFile raf) throws IOException {
        if (raf.length() < 12) throw new IOException("文件太小，不是 WAV");
        byte[] four = new byte[4];
        raf.readFully(four);
        if (!"RIFF".equals(new String(four))) throw new IOException("缺少 RIFF 标记");
        raf.skipBytes(4);   // RIFF 总大小，WAV 不依赖它
        raf.readFully(four);
        if (!"WAVE".equals(new String(four))) throw new IOException("缺少 WAVE 标记");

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

        if (format == null) throw new IOException("缺少 fmt 块");
        if (dataOffset < 0) throw new IOException("缺少 data 块");

        int frameSize = format.getFrameSize();
        if (frameSize <= 0) throw new IOException("帧大小非法");
        long frames = dataLength / frameSize;
        return new WavHeader(format, dataOffset, frames);
    }

    private static AudioFormat readFormat(RandomAccessFile raf, long size) throws IOException {
        if (size < 16) throw new IOException("fmt 块太小");
        int tag = readU16(raf);
        int channels = readU16(raf);
        float rate = readU32(raf);
        raf.skipBytes(4);   // 平均字节率，可由其余字段推出
        int blockAlign = readU16(raf);
        int bits = readU16(raf);

        if (tag == FORMAT_TAG_EXTENSIBLE) {
            // 扩展区：cbSize(2) + validBits(2) + channelMask(4) + SubFormat GUID(16)，
            // GUID 前 2 字节小端是真正的格式标签
            if (size < 40) throw new IOException("EXTENSIBLE fmt 块太小");
            raf.skipBytes(8);
            int subTag = readU16(raf);
            if (subTag != FORMAT_TAG_PCM) {
                throw new IOException("不支持的格式：EXTENSIBLE 子格式 0x" + Integer.toHexString(subTag) + "（仅支持线性 PCM）");
            }
        } else if (tag != FORMAT_TAG_PCM) {
            throw new IOException("不支持的格式 0x" + Integer.toHexString(tag) + "（仅支持线性 PCM）");
        }
        if (channels <= 0 || rate <= 0) throw new IOException("声道数或采样率非法");

        AudioFormat.Encoding encoding = bits == 8
                ? AudioFormat.Encoding.PCM_UNSIGNED    // WAV 约定：8bit 无符号，16+ 位有符号
                : AudioFormat.Encoding.PCM_SIGNED;
        boolean bigEndian = false;                     // WAV 约定：小端
        return new AudioFormat(encoding, rate, bits, channels, blockAlign, rate, bigEndian);
    }

    private static int readU16(RandomAccessFile raf) throws IOException {
        int lo = raf.read();
        int hi = raf.read();
        if (hi < 0) throw new EOFException("头被截断");
        return (hi << 8) | lo;
    }

    private static long readU32(RandomAccessFile raf) throws IOException {
        long b0 = raf.read();
        long b1 = raf.read();
        long b2 = raf.read();
        long b3 = raf.read();
        if (b3 < 0) throw new EOFException("头被截断");
        return (b3 << 24) | (b2 << 16) | (b1 << 8) | b0;
    }
}
