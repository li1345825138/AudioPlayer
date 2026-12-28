import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.SampleBuffer;

import java.io.ByteArrayInputStream;

/**
 * 打包产物的自检：只靠最终 jar 里的内容，就能用解码库解出一个 MP3 帧。
 * 由构建在打包之后运行，类路径上只有最终 jar 和测试 class，没有解码库自己的 jar。
 * 类名故意不以 Test 结尾：断言套件在打包之前运行，类路径上带着解码库，在那里跑证明不了什么。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public final class PackagedJarCheck {

    private PackagedJarCheck() {
    }

    public static void main(String[] args) throws Exception {
        Expect.section("静音 MP3 帧");

        Bitstream stream = new Bitstream(new ByteArrayInputStream(SilentMp3.mp3Frame(44100, 2, 128)));
        Header header = stream.readFrame();
        // 只创建解码器不够：查表资源到第一次解码时才从类路径读入
        SampleBuffer pcm = (SampleBuffer) new Decoder().decodeFrame(header, stream);

        Expect.equal(pcm.getSampleFrequency(), 44100, "采样率");
        Expect.equal(pcm.getChannelCount(), 2, "声道数");
        Expect.equal(pcm.getBufferLength(), 1152 * 2, "解出的样本数");
        int nonZero = 0;
        for (int i = 0; i < pcm.getBufferLength(); i++) {
            if (pcm.getBuffer()[i] != 0) nonZero++;
        }
        Expect.equal(nonZero, 0, "不为零的样本数");

        System.exit(Expect.report(PackagedJarCheck.class));
    }
}
