import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.DecoderException;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * MP3 帧源，{@link FrameSource} 的实现。只支持 Layer III。
 * 文件里有什么、在哪里由 {@link Mp3FrameIndex} 说了算，这里负责把那些 MP3 帧逐个解成 PCM：
 * 整首音频不进内存，手上只有最近解出的那一个 MP3 帧。
 *
 * 索引里的每个 MP3 帧都恰好产出 {@link Mp3FrameIndex#framesPerMp3Frame()} 帧，坏的 MP3 帧（解不出来的）
 * 用等长的静音顶替，所以读出的总帧数总与索引一致。只有主数据损坏的，解码库认不出来，会解成一段杂音。
 * 读盘失败不算坏的 MP3 帧，照常抛 IOException。
 *
 * 首尾的编码器填充不裁剪，不解析 LAME 标签。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public final class Mp3FrameSource implements FrameSource {

    /** 每个采样的字节数，解码库只交出 16 位的 */
    private static final int SAMPLE_BYTES = 2;

    private static final int HEADER_BYTES = 4;

    /** MP3 帧头之后可以有 2 字节 CRC。一律按有来算：跳转时最多多退几个 MP3 帧，省得为了知道有没有再去读 MP3 帧头 */
    private static final int CRC_BYTES = 2;

    /** pcm 里还没有内容 */
    private static final int NONE = -1;

    private final RandomAccessFile file;

    private final Mp3FrameIndex index;

    /** 当前读取位置，单位：帧 */
    private long position;

    /** 最近解出的那个 MP3 帧的 PCM，恰好一个 MP3 帧那么长 */
    private final byte[] pcm;

    /** pcm 里装的是第几个 MP3 帧，从 0 起 */
    private int loaded = NONE;

    /** 正在进行的顺序解码。null 表示下次读取要从 position 重新起解：刚打开、刚跳转过，或者上次读盘失败 */
    private Decoding decoding;

    private Mp3FrameSource(RandomAccessFile file, Mp3FrameIndex index) {
        this.file = file;
        this.index = index;
        this.pcm = new byte[index.framesPerMp3Frame() * index.format().getFrameSize()];
    }

    /**
     * 打开 MP3 文件并建立索引。只读 MP3 帧头、不解码，耗时与文件大小成正比，几 MB 的文件是毫秒级。
     * @param file MP3 文件
     * @return 帧源，读取位置在第 0 帧
     * @throws IOException 文件里没有 MP3 音频，或者是不受支持的格式
     */
    public static Mp3FrameSource open(File file) throws IOException {
        try {
            Mp3FrameIndex index = Mp3FrameIndex.scan(file);
            return new Mp3FrameSource(new RandomAccessFile(file, "r"), index);
        } catch (IOException e) {
            throw UnplayableTrackException.from(e);
        }
    }

    @Override
    public AudioFormat format() {
        return index.format();
    }

    @Override
    public long frameCount() {
        return index.frameCount();
    }

    @Override
    public long positionFrame() {
        return position;
    }

    /** {@inheritDoc} 只记下位置，到下次读取才起解，读盘失败也在那时才抛出。 */
    @Override
    public void seekFrame(long frame) {
        position = Math.clamp(frame, 0, frameCount());
        decoding = null;
        loaded = NONE;
    }

    /** {@inheritDoc} 读盘失败时读取位置不动，之后可以重试。 */
    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int frameSize = format().getFrameSize();
        if (length % frameSize != 0) {
            throw new IllegalArgumentException("读取长度必须是帧大小 " + frameSize + " 的整数倍");
        }
        if (length < frameSize) {
            throw new IllegalArgumentException("读取长度 " + length + " 容不下一帧 " + frameSize);
        }
        if (position >= frameCount()) return -1;

        int requested = (int) Math.min(length, (frameCount() - position) * frameSize);
        long at = position;
        int total = 0;
        while (total < requested) {
            load(index.mp3FrameAt(at));
            int from = (int) (at % index.framesPerMp3Frame()) * frameSize;
            int n = Math.min(pcm.length - from, requested - total);
            System.arraycopy(pcm, from, buffer, offset + total, n);
            total += n;
            at += n / frameSize;
        }
        position = at;
        return total;
    }

    @Override
    public void close() throws IOException {
        file.close();
    }

    /** 让 pcm 里装着指定的 MP3 帧，坏的换成等长的静音 */
    private void load(int mp3Frame) throws IOException {
        if (mp3Frame == loaded) return;
        loaded = NONE;
        try {
            if (decoding == null) {
                decoding = new Decoding(leadInStart(mp3Frame));
                // 预热：解出来的都丢掉。主数据不全的 MP3 帧这时解不出来是正常的，不算坏
                while (decoding.next < mp3Frame) decoding.decodeNext(pcm);
            }
            String problem = decoding.decodeNext(pcm);
            if (problem != null) {
                Arrays.fill(pcm, (byte) 0);
                Diag.log("坏的 MP3 帧，用静音顶替：第 " + mp3Frame + " 个 MP3 帧（文件偏移 " + index.offsetOf(mp3Frame) + "）" + problem);
            }
            loaded = mp3Frame;
        } catch (LinkageError e) {
            // 只会是 jar 不完整。当成坏的 MP3 帧的话整首都是静音，漏出去则播放线程无声无息地结束
            Diag.log("解码库加载不了", e);
            throw new UnplayableTrackException("The MP3 decoder could not be loaded");
        } finally {
            if (loaded == NONE) decoding = null;        // 断在半途，再读时要重新起解
        }
    }

    /**
     * 要让 target 解出来与从头顺序解到它时一样，得从哪个 MP3 帧起解。
     * Layer III 的 MP3 帧不独立：输出要与前一个的尾部重叠相加，主数据还可以放在前面的 MP3 帧里（比特储备）。
     * 前者固定退 1 个（MPEG-1）或 2 个（MPEG-2 / 2.5）；后者按字节数算，低码率时一个 MP3 帧只有几字节
     * 放主数据，要退几十个，所以不能取固定的个数。
     */
    private int leadInStart(int target) {
        boolean mpeg1 = index.framesPerMp3Frame() == 1152;
        boolean mono = format().getChannels() == 1;
        int sideInfo = mpeg1 ? (mono ? 17 : 32) : (mono ? 9 : 17);
        int overlapping = mpeg1 ? 1 : 2;
        int reservoir = mpeg1 ? 511 : 255;
        int start = target;
        while (start > 0 && (overlapping > 0 || reservoir > 0)) {
            start--;
            if (!index.matchesFormat(start)) continue;      // 不会喂给解码库
            if (overlapping > 0) overlapping--;
            else reservoir -= index.lengthOf(start) - HEADER_BYTES - CRC_BYTES - sideInfo;
        }
        return start;
    }

    /** 从某个 MP3 帧起、按顺序往后的一次连续解码。跳转之后要另起一个：解码库的两个对象都带着之前的状态 */
    private final class Decoding {

        private final Mp3FrameStream input;

        private final Bitstream stream;

        private final Decoder decoder = new Decoder();

        /** 接下来要解的是第几个 MP3 帧 */
        private int next;

        /** 接下来要解的 MP3 帧在 input 里的起点 */
        private long nextStart;

        /** 解码库已经读出、还没有解的 MP3 帧，没有时为 null */
        private Header pending;

        Decoding(int first) {
            next = first;
            input = new Mp3FrameStream(first);
            stream = new Bitstream(input);
        }

        /**
         * 解出下一个 MP3 帧，把 PCM 写进 out。
         * @param out 恰好容纳一个 MP3 帧的 PCM
         * @return 这个 MP3 帧坏在哪里，这时 out 的内容不能用；正常时为 null
         */
        String decodeNext(byte[] out) throws IOException {
            int mp3Frame = next++;
            if (!index.matchesFormat(mp3Frame)) return "采样率或声道数与曲目不一致";
            String problem = decodeAt(nextStart, out);
            nextStart += index.lengthOf(mp3Frame);
            // 读盘失败不算坏的 MP3 帧。解码库会把它包进自己的异常，创建时遇到的还会直接吞掉，所以以喂数据这一侧记下的为准
            if (problem != null && input.failure != null) throw input.failure;
            return problem;
        }

        /** 解 input 里从 start 开始的那个 MP3 帧 */
        private String decodeAt(long start, byte[] out) {
            try {
                if (pending == null) pending = stream.readFrame();
                // 解码库会跳过流开头带 Xing / Info 标记的 MP3 帧。曲目是几个文件拼起来的、又恰好从中间那个
                // 只装元数据的 MP3 帧起解时就会碰到；拿下一个来顶替的话，之后的内容会全部错位
                if (pending == null || startOf(pending) != start) return "解码库没有交出它";
            } catch (BitstreamException | RuntimeException e) {
                stream.closeFrame();
                return "读取抛出 " + e;
            }
            try {
                SampleBuffer samples = (SampleBuffer) decoder.decodeFrame(pending, stream);
                int expected = out.length / SAMPLE_BYTES;
                if (samples.getBufferLength() != expected) {
                    return "解出 " + samples.getBufferLength() + " 个样本，应为 " + expected + " 个";
                }
                ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples.getBuffer(), 0, expected);
                return null;
            } catch (DecoderException | RuntimeException e) {
                return "解码抛出 " + e;
            } finally {
                pending = null;
                stream.closeFrame();
            }
        }

        /** 刚读出的 MP3 帧在 input 里的起点。解码库只给出它的末尾，framesize 不含 MP3 帧头 */
        private long startOf(Header header) {
            return stream.position() - header.framesize - HEADER_BYTES;
        }
    }

    /**
     * 喂给解码库的字节流：只有索引里的 MP3 帧，首尾相接。
     * 不能把文件直接交给它：碰到标签、垃圾数据和格式不一致的 MP3 帧时，它会连前面那个好的一起丢掉，总帧数就对不上了。
     */
    private final class Mp3FrameStream extends InputStream {

        /** 正在交出的 MP3 帧，以及它已经交出的字节数 */
        private int mp3Frame;
        private int done;

        /** 遇到的读盘失败。记下来就不再往下读，免得解码库跳过一段继续解 */
        private IOException failure;

        Mp3FrameStream(int first) {
            mp3Frame = first;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (failure != null) throw failure;
            while (mp3Frame < index.mp3FrameCount() && !index.matchesFormat(mp3Frame)) mp3Frame++;
            if (mp3Frame == index.mp3FrameCount()) return -1;
            int read;
            try {
                file.seek(index.offsetOf(mp3Frame) + done);
                read = file.read(buffer, offset, Math.min(length, index.lengthOf(mp3Frame) - done));
                // 索引里明明还有，文件却没有数据了
                if (read < 0) throw UnplayableTrackException.cutShort();
            } catch (IOException e) {
                failure = UnplayableTrackException.from(e);
                throw failure;
            }
            done += read;
            if (done == index.lengthOf(mp3Frame)) {
                mp3Frame++;
                done = 0;
            }
            return read;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }
    }
}
