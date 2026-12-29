import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;

/**
 * 帧源接口自身的行为测试：按扩展名选择帧源，以及各帧源共用的帧与毫秒换算。
 * 不碰音频线，WSL 无音频设备也能跑。
 *
 * @author li1345825138
 * @date 12/27/2026
 */
public class FrameSourceTest {

    public static void main(String[] args) throws Exception {
        rejectUnregisteredExtension();
        openWavByExtension();
        sharedConversion();

        System.exit(Expect.report(FrameSourceTest.class));
    }

    private static void rejectUnregisteredExtension() throws IOException {
        Expect.section("未登记的扩展名");
        // 内容都是合法的 WAV：被拒只能是因为扩展名，不是因为内容
        expectRejected("song.flac");
        expectRejected("song.wav.flac");
        expectRejected("song");
        expectRejected("wav");
    }

    private static void expectRejected(String fileName) throws IOException {
        File file = writeWav(fileName);
        try (FrameSource source = FrameSource.open(file)) {
            Expect.isTrue(false, fileName + " 应被拒绝");
        } catch (UserFacingException e) {
            Expect.equal(e.getMessage(), "Unsupported audio file type: " + fileName, fileName + " 的拒绝原因");
        } finally {
            TempFiles.delete(file);
        }
    }

    private static void openWavByExtension() throws IOException {
        Expect.section("WAV 扩展名");
        expectOpens("song.wav");
        expectOpens("song.WAV");
        expectOpens("song.Wav");
        expectOpens("song.flac.wav");
    }

    private static void expectOpens(String fileName) throws IOException {
        File file = writeWav(fileName);
        try (FrameSource source = FrameSource.open(file)) {
            Expect.equal(source.frameCount(), 100L, fileName + " 的总帧数");
        } catch (IOException e) {
            Expect.equal(e.getMessage(), null, fileName + " 应能打开");
        } finally {
            TempFiles.delete(file);
        }
    }

    private static void sharedConversion() {
        Expect.section("帧与毫秒换算");
        // 115200 帧 / 44100Hz = 2612.24 毫秒：除不尽，能看出取整方向
        FrameSource source = new FixedLength(44100f, 115200);
        Expect.equal(source.durationMs(), 2612L, "总时长由格式与总帧数得出");
        Expect.equal(source.msForFrame(44100), 1000L, "帧号换算成毫秒");
        Expect.equal(source.frameForMs(1000), 44100L, "毫秒换算成帧号");
        Expect.equal(source.frameForMs(3000), 115200L, "超出总时长钳到末尾");
        Expect.equal(source.frameForMs(-1), 0L, "负毫秒钳到 0");

        FrameSource noRate = new FixedLength(AudioSystem.NOT_SPECIFIED, 100);
        Expect.equal(noRate.durationMs(), 0L, "帧率未知时总时长为 0");
        Expect.equal(noRate.frameForMs(1000), 0L, "帧率未知时换算成第 0 帧");
    }

    /** 只有格式与总帧数的帧源，读不出内容 */
    private record FixedLength(float rate, long frameCount) implements FrameSource {

        @Override
        public AudioFormat format() {
            return new AudioFormat(rate, 16, 2, true, false);
        }

        @Override
        public long positionFrame() {
            return 0;
        }

        @Override
        public void seekFrame(long frame) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
        }
    }

    /** 一个 100 帧的 WAV，文件名由用例指定。内容由 JDK 生成，不用自己拼的 */
    private static File writeWav(String fileName) throws IOException {
        AudioFormat format = new AudioFormat(8000f, 16, 1, true, false);
        ByteArrayOutputStream wav = new ByteArrayOutputStream();
        try (AudioInputStream silence = new AudioInputStream(new ByteArrayInputStream(new byte[200]), format, 100)) {
            AudioSystem.write(silence, AudioFileFormat.Type.WAVE, wav);
        }
        return TempFiles.writeNamed(fileName, wav.toByteArray());
    }
}
