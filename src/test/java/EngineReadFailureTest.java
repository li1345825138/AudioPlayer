import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.List;

/**
 * 播放途中帧源读盘失败时流式播放引擎的断言，以及失败或关闭之后再出声会怎样。
 * 装配见 {@link EngineRig}。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EngineReadFailureTest {

    public static void main(String[] args) throws Exception {
        for (EngineRig.Sample sample : List.of(EngineRig.Sample.wav(20_000), EngineRig.Sample.mp3(100))) {
            EngineRig.run("播放中截短", sample, rig -> cutShort(rig, false, false));
            EngineRig.run("暂停中截短", sample, rig -> cutShort(rig, true, false));
            EngineRig.run("开着 Repeat 截短", sample, rig -> cutShort(rig, false, true));
            EngineRig.run("系统报告的读盘失败", sample, EngineReadFailureTest::reportsSystemError);
            EngineRig.run("关闭之后再出声", sample, EngineReadFailureTest::cannotPlayAfterClose);
        }

        System.exit(Expect.report(EngineReadFailureTest.class));
    }

    /** 真的把曲目文件截短到一半，跑完再还原，给下一遍用 */
    private static void cutShort(EngineRig rig, boolean paused, boolean repeat) throws Exception {
        byte[] whole = Files.readAllBytes(rig.sample.file().toPath());
        try {
            rig.engine.setRepeat(repeat);
            rig.playTo(rig.sample.frame(500));
            if (paused) rig.engine.pause();
            try (RandomAccessFile file = new RandomAccessFile(rig.sample.file(), "rw")) {
                file.setLength(whole.length / 2);
            }
            if (paused) rig.play();
            expectFailure(rig);
            Expect.equal(rig.events.failures().getFirst().getClass(), UserFacingException.class, "原因是写给用户看的");
            rig.closeAndExpect(0, 1);
        } finally {
            Files.write(rig.sample.file().toPath(), whole);
        }
    }

    private static void reportsSystemError(EngineRig rig) throws Exception {
        IOException broken = new IOException("设备 I/O 错误");
        rig.playTo(rig.sample.frame(500));
        rig.failReads(broken);
        expectFailure(rig);
        Expect.isTrue(rig.events.failures().getFirst() == broken, "原因照原样交出");
        rig.closeAndExpect(0, 1);
    }

    /** 放行，等引擎上报：失败恰好一次，失败之前读出的都写完了，引擎不能再用 */
    private static void expectFailure(EngineRig rig) throws Exception {
        // 不撤掉定住的位置：万一没有认出失败又开着 Repeat，引擎会停在这里，不会一直写下去
        rig.line.holdAt(3L * rig.sample.frames());
        rig.awaitEvent();
        Expect.equal(rig.events.failures().size(), 1, "上报播到中途失败");
        Expect.equal(rig.events.finishedCount(), 0, "不上报自己播完");
        // 失败的是第三次读取，前两次各读满一个缓冲
        EngineRig.expectSame(rig.line.written(), rig.sample.between(0, 2 * rig.sample.frame(1000)),
                "失败之前读出的内容都写进了音频线");
        Expect.isFalse(rig.engine.isUsable(), "失败之后引擎不能再用");
        expectUnavailable(rig);
    }

    private static void cannotPlayAfterClose(EngineRig rig) throws Exception {
        rig.playTo(rig.sample.frame(500));
        rig.engine.close();
        Expect.isFalse(rig.engine.isUsable(), "关闭之后引擎不能再用");
        int written = rig.line.written().length;
        expectUnavailable(rig);
        Expect.equal(rig.line.written().length, written, "关闭之后没有再写音频线");
        rig.closeAndExpect(0, 0);
    }

    /** 再出声要抛出写给用户看的原因，不能悄悄返回 */
    private static void expectUnavailable(EngineRig rig) {
        Exception thrown = null;
        try {
            rig.play();
        } catch (IOException | RuntimeException e) {
            thrown = e;
        }
        Expect.equal(thrown == null ? null : thrown.getClass(), UserFacingException.class, "再出声抛出写给用户看的异常");
        Expect.equal(thrown == null ? null : thrown.getMessage(), "The audio output is no longer available", "异常里的原因");
    }
}
