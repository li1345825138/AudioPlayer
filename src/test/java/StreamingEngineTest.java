import java.util.Arrays;

/**
 * 流式播放引擎的断言：引擎与帧源都是真的，只有输出音频线换成 {@link FakeLine}，没有音频设备也能跑。
 * 断言的是写进音频线的内容与上报的事件，真实设备上的表现仍靠 Windows 验收清单。装配见 {@link EngineRig}。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class StreamingEngineTest {

    public static void main(String[] args) throws Exception {
        // 都比音频线一秒的缓冲长几倍，中间必然要写满几次
        playsToTheEnd(EngineRig.KnownTrack.wav(20_000));
        playsToTheEnd(EngineRig.KnownTrack.mp3(100));

        System.exit(Expect.report(StreamingEngineTest.class));
    }

    private static void playsToTheEnd(EngineRig.KnownTrack track) throws Exception {
        Expect.section("从头播完 " + track.name());
        byte[] expected = track.pcm();
        EngineRig rig = new EngineRig(track, FakeLine.Unspecified.JDK);
        try (rig) {
            Expect.isTrue(rig.playsTo(0), "音频线写满后，引擎停下来等");
            Expect.equal(rig.line.written().length, rig.line.getBufferSize(), "等的时候恰好写满一个缓冲");

            // 只剩最后一帧没有渲染：该写的都写完了，还差尾音
            rig.line.holdAt(track.frames() - 1);
            Expect.isTrue(rig.line.awaitBlocked(), "写完之后等尾音播完");
            Expect.equal(rig.events.finishedCount(), 0, "尾音没播完，不报自己播完");

            rig.line.release();
            Expect.isTrue(rig.events.awaitNext(), "播完之后上报事件");
        }
        byte[] written = rig.line.written();
        Expect.isTrue(Arrays.equals(written, expected), "写进音频线的内容与帧源顺序读出的逐字节一致，应有 "
                + expected.length + " 字节，实际 " + written.length + " 字节");
        Expect.equal(rig.events.finishedCount(), 1, "自己播完恰好上报一次");
        Expect.equal(rig.events.failures().size(), 0, "没有上报播到中途失败");
    }
}
