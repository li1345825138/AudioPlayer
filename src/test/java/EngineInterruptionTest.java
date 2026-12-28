import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 流式播放引擎被用户打断时的断言：反复暂停与继续不丢不重、进度不累积偏差；暂停、回零、跳转与关闭都让播放线程退出，
 * 也都不上报事件。跳转与回零之后写出的内容见 {@link StreamingEngineSeekTest}。
 * 装配见 {@link EngineRig}，真实设备上的表现仍靠 Windows 验收清单。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EngineInterruptionTest {

    /** 反复暂停的次数 */
    private static final int PAUSES = 24;

    public static void main(String[] args) throws Exception {
        // 都是音频线一秒缓冲的五倍长
        for (EngineRig.KnownTrack track : List.of(EngineRig.KnownTrack.wav(40_000), EngineRig.KnownTrack.mp3(200))) {
            EngineRig.run("反复暂停与继续", track, EngineInterruptionTest::pausesAndContinues);
            EngineRig.run("暂停落在写入之前", track, EngineInterruptionTest::pausesJustBeforeWriting);
        }
        for (EngineRig.KnownTrack track : List.of(EngineRig.KnownTrack.wav(12_000), EngineRig.KnownTrack.mp3(60))) {
            staysSilentWhenInterrupted(track);
        }

        System.exit(Expect.report(EngineInterruptionTest.class));
    }

    /** 前面的二十来次打断写到一半的内容，最后几次落在尾音里 */
    private static void pausesAndContinues(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        Expect.equal(rig.engine.progress(), new Progress(0, track.ms(track.frames())), "还没出声时的进度");

        List<Long> expected = new ArrayList<>();
        List<Long> whilePlaying = new ArrayList<>();
        List<Long> whilePaused = new ArrayList<>();
        int midWrite = 0;
        for (int i = 1; i <= PAUSES; i++) {
            long at = (long) i * track.frames() / (PAUSES + 1);
            rig.playTo(at);
            byte[] written = rig.line.written();
            byte[] soFar = track.between(0, at + track.frame(1000));
            if (!Arrays.equals(written, soFar)) {
                // 已经丢了或重了，再往后也对不上，不必把剩下的暂停做完
                EngineRig.expectSame(written, soFar, "第 " + i + " 次停住时写出的内容");
                return;
            }
            if (written.length < track.pcm().length) midWrite++;
            expected.add(track.ms(at));
            whilePlaying.add(rig.positionMs());
            rig.engine.pause();
            whilePaused.add(rig.positionMs());
            rig.expectPlayerExited("第 " + i + " 次暂停返回时");
        }
        Expect.isTrue(midWrite >= 12, "至少十二次暂停打断了写到一半的内容，实际 " + midWrite + " 次");
        Expect.equal(whilePlaying, expected, "每次停住时的进度");
        Expect.equal(whilePaused, expected, "每次暂停之后的进度");
        Expect.isTrue(rig.engine.isUsable(), "暂停之后引擎仍然可用");

        rig.play();
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), track.pcm(), "写出的内容不丢不重");
        Expect.equal(rig.positionMs(), track.ms(track.frames()), "播完时的进度是总时长");
        rig.closeAndExpect(1, 0);
    }

    /**
     * 播放循环刚确认过该出声、还没写进音频线，暂停就停了线。
     * 这时 write 收不下整块，甚至一个字节也不收，没写进去的仍要留到继续时补上。
     */
    private static void pausesJustBeforeWriting(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        long start = track.frame(300);
        long step = track.frame(20);
        rig.playTo(start);
        rig.engine.pause();
        for (int i = 1; i <= 3; i++) {
            CompletableFuture<Void> paused = new CompletableFuture<>();
            rig.beforeNextWrite(() -> pauseFromAnotherThread(rig.engine, paused));
            // 每次放行一小段，让缓冲腾出一点地方：停着也收数据的音频线只收得下一部分
            rig.line.holdAt(start + i * step);
            rig.play();
            paused.get(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
            rig.expectPlayerExited("暂停返回时");
            Expect.equal(rig.positionMs(), track.ms(start + i * step), "暂停之后的进度");
        }
        rig.play();
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), track.pcm(), "写出的内容不丢不重");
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

    /** 每一种打断，分别落在写到一半时与尾音里，都不上报任何事件 */
    private static void staysSilentWhenInterrupted(EngineRig.KnownTrack track) {
        Map<String, Consumer<StreamingEngine>> interruptions = new LinkedHashMap<>();
        interruptions.put("暂停", StreamingEngine::pause);
        interruptions.put("回零", StreamingEngine::rewind);
        interruptions.put("跳转", engine -> engine.seek(200));
        interruptions.put("关闭", StreamingEngine::close);

        Map<String, Long> moments = new LinkedHashMap<>();
        moments.put("写到一半", track.frame(100));
        moments.put("尾音里", track.frames() - 1L);

        interruptions.forEach((name, interrupt) -> moments.forEach((moment, at) -> {
            EngineRig.run(moment + name, track, rig -> {
                rig.playTo(at);
                Expect.equal(rig.line.written().length == track.pcm().length, moment.equals("尾音里"),
                        "只有落在尾音里时，整首已经写完");
                interrupt.accept(rig.engine);
                rig.closeAndExpect(0, 0);
            });
            EngineRig.run(moment + "暂停再" + name, track, rig -> {
                rig.playTo(at);
                rig.engine.pause();
                interrupt.accept(rig.engine);
                Expect.isFalse(rig.line.started(), "暂停中" + name + "不会又出声，音频线仍停着");
                rig.expectPlayerExited("暂停中" + name + "返回时");
                rig.closeAndExpect(0, 0);
            });
        }));
    }
}
