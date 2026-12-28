import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 引擎断言用的合成曲目：写成临时文件，进程退出时删除。
 * 两种格式的内容处处不同，丢一段、重一段或错位都会让比对不相等。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class SampleTrack {

    private SampleTrack() {
    }

    /** 8000Hz、16 位、双声道的 WAV。每一帧的 4 个字节就是它自己的帧号（小端），对不上时能直接看出是哪一帧 */
    static File wav(int frames) throws IOException {
        int rate = 8000, frameSize = 4;
        ByteBuffer wav = ByteBuffer.allocate(44 + frames * frameSize).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(ascii("RIFF")).putInt(wav.capacity() - 8).put(ascii("WAVE"));
        wav.put(ascii("fmt ")).putInt(16).putShort((short) 1).putShort((short) 2)
                .putInt(rate).putInt(rate * frameSize).putShort((short) frameSize).putShort((short) 16);
        wav.put(ascii("data")).putInt(frames * frameSize);
        for (int frame = 0; frame < frames; frame++) wav.putInt(frame);
        return write(".wav", wav.array());
    }

    /** 44100Hz 双声道 128kbps 的有声 MP3，每个 MP3 帧解出 1152 帧。左右声道的音量按不同的周期变，各 MP3 帧互不相同 */
    static File mp3(int mp3Frames) throws IOException {
        byte[][] parts = new byte[mp3Frames][];
        for (int i = 0; i < mp3Frames; i++) parts[i] = audibleMp3Frame(160 + i % 37, 163 + i % 31);
        return write(".mp3", SilentMp3.concat(parts));
    }

    /** 不经过引擎，直接从帧源把整首顺序读出来 */
    static byte[] pcm(File track) throws IOException {
        try (FrameSource source = FrameSource.open(track)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buffer = new byte[source.format().getFrameSize() * 1000];
            for (int read; (read = source.read(buffer, 0, buffer.length)) != -1; ) all.write(buffer, 0, read);
            return all.toByteArray();
        }
    }

    /**
     * 与 Mp3FrameSourceTest 里造有声 MP3 帧的办法相同，只留这一种格式，也不借用比特储备：
     * 在静音 MP3 帧的边信息里给每个颗粒一对不为零的谱线，音量由增益决定，主数据仍然全零。
     */
    private static byte[] audibleMp3Frame(int left, int right) {
        byte[] mp3Frame = SilentMp3.mp3Frame(44100, 2, 128);
        // MP3 帧头 32 位、边信息的公共部分 20 位，之后两个颗粒的左右声道依次各占 59 位
        for (int i = 0; i < 4; i++) {
            int at = 32 + 20 + i * 59;
            put(mp3Frame, at, 12, 5);                               // 主数据的位数
            put(mp3Frame, at + 12, 9, 1);                           // 用哈夫曼表编码的谱线有几对
            put(mp3Frame, at + 21, 8, i % 2 == 0 ? left : right);   // 增益
            put(mp3Frame, at + 34, 5, 1);                           // 1 号哈夫曼表
        }
        return mp3Frame;
    }

    private static void put(byte[] bytes, int at, int width, int value) {
        for (int i = 0; i < width; i++) {
            if ((value >>> width - 1 - i & 1) != 0) bytes[(at + i) / 8] |= (byte) (0x80 >> (at + i) % 8);
        }
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static File write(String suffix, byte[] content) throws IOException {
        File file = File.createTempFile("sampletrack", suffix);
        file.deleteOnExit();
        Files.write(file.toPath(), content);
        return file;
    }
}
