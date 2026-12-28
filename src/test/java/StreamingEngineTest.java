import java.io.File;
import java.util.Arrays;

/**
 * 流式播放引擎的断言：引擎与帧源都是真的，只有输出音频线换成 {@link FakeLine}，没有音频设备也能跑。
 * 断言的是写进音频线的内容与上报的事件，真实设备上的表现仍靠 Windows 验收清单。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class StreamingEngineTest {

    public static void main(String[] args) throws Exception {
        // 都比音频线一秒的缓冲长几倍，中间必然要写满几次
        playsToTheEnd("WAV", SampleTrack.wav(20_000));
        playsToTheEnd("MP3", SampleTrack.mp3(100));

        System.exit(Expect.report(StreamingEngineTest.class));
    }

    private static void playsToTheEnd(String format, File track) throws Exception {
        Expect.section("从头播完 " + format);
        byte[] expected = SampleTrack.pcm(track);
        FakeLine line = new FakeLine();
        RecordedEvents events = new RecordedEvents();
        FrameSource source = FrameSource.open(track);
        StreamingEngine engine = StreamingEngine.openOn(source, line, events);
        try {
            line.holdAt(0);
            engine.play();
            Expect.isTrue(line.awaitBlocked(), "音频线写满后，引擎停下来等");
            Expect.equal(line.written().length, line.getBufferSize(), "等的时候恰好写满一个缓冲");

            // 只剩最后一帧没有渲染：该写的都写完了，还差尾音
            line.holdAt(source.frameCount() - 1);
            Expect.isTrue(line.awaitBlocked(), "写完之后等尾音播完");
            Expect.equal(events.finishedCount(), 0, "尾音没播完，不报自己播完");

            line.release();
            Expect.isTrue(events.awaitNext(), "播完之后上报事件");
        } finally {
            engine.close();
        }
        Expect.isTrue(Arrays.equals(line.written(), expected), "写进音频线的内容与帧源顺序读出的逐字节一致，应有 "
                + expected.length + " 字节，实际 " + line.written().length + " 字节");
        Expect.equal(events.finishedCount(), 1, "自己播完恰好上报一次");
        Expect.equal(events.failures().size(), 0, "没有上报播到中途失败");
    }
}
