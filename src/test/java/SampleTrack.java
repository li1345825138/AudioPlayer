import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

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
        return TempFiles.write(".wav", wav.array());
    }

    /** 44100Hz 双声道 128kbps 的有声 MP3，每个 MP3 帧解出 1152 帧。左右声道的音量按不同的周期变，各 MP3 帧互不相同 */
    static File mp3(int mp3Frames) throws IOException {
        byte[][] parts = new byte[mp3Frames][];
        for (int i = 0; i < mp3Frames; i++) parts[i] = AudibleMp3.mp3Frame(44100, 2, 128, 0, 160 + i % 37, 163 + i % 31);
        return TempFiles.write(".mp3", parts);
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

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
