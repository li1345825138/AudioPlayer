import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 流式播放引擎被用户打断时的断言：暂停与继续、跳转、回零、关闭。
 * 断言写进音频线的内容、进度读数与上报的事件。装配见 {@link EngineRig}，真实设备上的表现仍靠 Windows 验收清单。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EngineInterruptionTest {

    /** 反复暂停的次数 */
    private static final int PAUSES = 24;

    public static void main(String[] args) throws Exception {
        // 都是音频线一秒缓冲的五倍长
        for (EngineRig.Sample sample : List.of(EngineRig.Sample.wav(40_000), EngineRig.Sample.mp3(200))) {
            EngineRig.run("反复暂停与继续", sample, EngineInterruptionTest::pausesAndContinues);
            EngineRig.run("暂停落在写入之前", sample, EngineInterruptionTest::pausesJustBeforeWriting);
            EngineRig.run("暂停中跳转", sample, rig -> seeks(rig, true));
            EngineRig.run("播放中跳转", sample, rig -> seeks(rig, false));
            EngineRig.run("暂停后回零再播", sample, rig -> rewinds(rig, true));
            EngineRig.run("播放中回零再播", sample, rig -> rewinds(rig, false));
        }
        for (EngineRig.Sample sample : List.of(EngineRig.Sample.wav(12_000), EngineRig.Sample.mp3(60))) {
            staysSilentWhenInterrupted(sample);
        }

        System.exit(Expect.report(EngineInterruptionTest.class));
    }

    /** 前面的二十来次打断写到一半的内容，最后几次落在尾音里 */
    private static void pausesAndContinues(EngineRig rig) throws Exception {
        EngineRig.Sample sample = rig.sample;
        Expect.equal(rig.engine.progress(), new Progress(0, sample.ms(sample.frames())), "还没出声时的进度");

        List<Long> expected = new ArrayList<>();
        List<Long> whilePlaying = new ArrayList<>();
        List<Long> whilePaused = new ArrayList<>();
        int midWrite = 0;
        for (int i = 1; i <= PAUSES; i++) {
            long at = (long) i * sample.frames() / (PAUSES + 1);
            rig.playTo(at);
            byte[] written = rig.line.written();
            byte[] soFar = sample.between(0, at + sample.frame(1000));
            if (!Arrays.equals(written, soFar)) {
                // 已经丢了或重了，再往后也对不上，不必把剩下的暂停做完
                EngineRig.expectSame(written, soFar, "第 " + i + " 次停住时写出的内容");
                return;
            }
            if (written.length < sample.pcm().length) midWrite++;
            expected.add(sample.ms(at));
            whilePlaying.add(rig.positionMs());
            rig.engine.pause();
            whilePaused.add(rig.positionMs());
            if (!rig.playerExited()) throw new IllegalStateException("第 " + i + " 次暂停返回时播放线程还没有退出");
        }
        Expect.isTrue(midWrite >= 12, "至少十二次暂停打断了写到一半的内容，实际 " + midWrite + " 次");
        Expect.equal(whilePlaying, expected, "每次停住时的进度");
        Expect.equal(whilePaused, expected, "每次暂停之后的进度");
        Expect.isTrue(rig.engine.isUsable(), "暂停之后引擎仍然可用");

        rig.play();
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), sample.pcm(), "写出的内容不丢不重");
        Expect.equal(rig.positionMs(), sample.ms(sample.frames()), "播完时的进度是总时长");
        rig.closeAndExpect(1, 0);
    }

    /**
     * 播放循环刚确认过该出声、还没写进音频线，暂停就停了线。
     * 这时 write 收不下整块，甚至一个字节也不收，没写进去的仍要留到继续时补上。
     */
    private static void pausesJustBeforeWriting(EngineRig rig) throws Exception {
        EngineRig.Sample sample = rig.sample;
        long start = sample.frame(300);
        long step = sample.frame(20);
        rig.playTo(start);
        rig.engine.pause();
        for (int i = 1; i <= 3; i++) {
            CompletableFuture<Void> paused = new CompletableFuture<>();
            rig.beforeNextWrite(() -> pauseFromAnotherThread(rig.engine, paused));
            // 每次放行一小段，让缓冲腾出一点地方：停着也收数据的音频线只收得下一部分
            rig.line.holdAt(start + i * step);
            rig.play();
            paused.get(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
            Expect.isTrue(rig.playerExited(), "暂停返回时播放线程已经退出");
            Expect.equal(rig.positionMs(), sample.ms(start + i * step), "暂停之后的进度");
        }
        rig.play();
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), sample.pcm(), "写出的内容不丢不重");
        rig.closeAndExpect(1, 0);
    }

    /** 在播放线程上执行：另起线程去暂停，等它停好了线、开始等播放线程退出才返回 */
    private static void pauseFromAnotherThread(StreamingEngine engine, CompletableFuture<Void> paused) {
        Thread pausing = Thread.ofPlatform().start(() -> {
            engine.pause();
            paused.complete(null);
        });
        // 停线之后才会等播放线程退出，而这一步之前没有别的限时等待
        while (pausing.isAlive() && pausing.getState() != Thread.State.TIMED_WAITING) Thread.onSpinWait();
    }

    /** 往后跳、往回跳、再往后跳，最后播到末尾 */
    private static void seeks(EngineRig rig, boolean paused) throws Exception {
        EngineRig.Sample sample = rig.sample;
        long buffered = sample.frame(1000);
        long step = sample.frame(300);
        rig.playTo(sample.frame(700));
        long target = 0;
        for (long targetMs : new long[]{3200, 400, 1900}) {
            if (paused) rig.engine.pause();
            rig.engine.seek(targetMs);
            target = sample.frame(targetMs);
            Expect.equal(rig.positionMs(), targetMs, "跳转之后的进度");
            long from = rig.line.getLongFramePosition();
            if (paused) {
                Expect.isTrue(rig.playerExited(), "暂停中跳转之后仍然没有播放线程");
                Expect.equal(rig.line.writtenSinceFlush().length, 0, "暂停中跳转不出声");
                rig.play();
            }
            rig.advanceTo(from + step);
            Expect.equal(rig.positionMs(), sample.ms(target + step), "跳转之后再播一段的进度");
            // 恰好领先一个缓冲：音频线里旧位置的内容若还在，就写不进这么多
            EngineRig.expectSame(rig.line.writtenSinceFlush(), sample.between(target, target + step + buffered),
                    "跳到 " + targetMs + " 毫秒之后写出的内容");
        }
        rig.playOut();
        EngineRig.expectSame(rig.line.writtenSinceFlush(), sample.from(target), "从最后一次的目标位置写到末尾");
        rig.closeAndExpect(1, 0);
    }

    /** 播到一半回零，再完整播两遍，两遍之间也回零 */
    private static void rewinds(EngineRig rig, boolean paused) throws Exception {
        EngineRig.Sample sample = rig.sample;
        long step = sample.frame(300);
        rig.playTo(sample.frame(700));
        if (paused) rig.engine.pause();
        for (int pass = 1; pass <= 2; pass++) {
            rig.engine.rewind();
            Expect.isTrue(rig.playerExited(), "回零返回时播放线程已经退出");
            Expect.equal(rig.positionMs(), 0L, "回零之后的进度");
            Expect.equal(rig.line.writtenSinceFlush().length, 0, "回零之后不出声");

            rig.playTo(rig.line.getLongFramePosition() + step);
            Expect.equal(rig.positionMs(), sample.ms(step), "第 " + pass + " 遍再播一段的进度");
            EngineRig.expectSame(rig.line.writtenSinceFlush(), sample.between(0, step + sample.frame(1000)),
                    "第 " + pass + " 遍从第 0 帧开始");
            rig.playOut();
            EngineRig.expectSame(rig.line.writtenSinceFlush(), sample.pcm(), "第 " + pass + " 遍与帧源一致");
        }
        rig.closeAndExpect(2, 0);
    }

    /** 每一种打断，分别落在写到一半时与尾音里，都不上报任何事件 */
    private static void staysSilentWhenInterrupted(EngineRig.Sample sample) {
        Map<String, Consumer<StreamingEngine>> interruptions = new LinkedHashMap<>();
        interruptions.put("暂停", StreamingEngine::pause);
        interruptions.put("回零", StreamingEngine::rewind);
        interruptions.put("跳转", engine -> engine.seek(200));
        interruptions.put("关闭", StreamingEngine::close);

        Map<String, Long> moments = new LinkedHashMap<>();
        moments.put("写到一半", sample.frame(100));
        moments.put("尾音里", sample.frames() - 1L);

        interruptions.forEach((name, interrupt) -> moments.forEach((moment, at) -> {
            EngineRig.run(moment + name, sample, rig -> {
                rig.playTo(at);
                Expect.equal(rig.line.written().length == sample.pcm().length, moment.equals("尾音里"),
                        "只有落在尾音里时，整首已经写完");
                interrupt.accept(rig.engine);
                rig.closeAndExpect(0, 0);
            });
            EngineRig.run(moment + "暂停再" + name, sample, rig -> {
                rig.playTo(at);
                rig.engine.pause();
                interrupt.accept(rig.engine);
                rig.closeAndExpect(0, 0);
            });
        }));
    }
}
