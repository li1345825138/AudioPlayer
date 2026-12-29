import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 流式播放引擎把一首曲目播到末尾的那一刻：尾音没放完就停了的算播到中途失败，不算自己播完；播完时进度停在总时长。
 * 尾音是指曲目已经全部写进音频线、还没有放出来的那一段，至多约一秒。
 * 这一次出声以来一帧也没放出来的除外：多半是设备还没开始出声，照样算自己播完，引擎不能因此报废。
 *
 * 暂停、回零、跳转与关闭同样会让等尾音提前返回，那是打断，不是失败。两者撞在一起的时机由 {@link FakeLine#afterDrain} 排定。
 * 在尾音里被打断的一般情形见 {@link EngineInterruptionTest}，写到一半时失效见 {@link PlaybackLoopFailureTest}。
 *
 * 装配见 {@link EngineRig}。设备在尾音里失效是用 {@link FakeLine#giveUpDraining} 编排的，没有在真实设备上对照过。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EndOfTrackTest {

    /** 输出设备失效时给用户看的原因 */
    private static final String DEVICE_LOST = "The audio output device stopped working";

    /** 停在尾音里时，还差这么多毫秒没有放出来 */
    private static final long LEFT_MS = 500;

    /** 跳转的目标位置（毫秒）。到末尾还有两秒多，比音频线的缓冲长 */
    private static final long SEEK_MS = 200;

    public static void main(String[] args) throws Exception {
        for (EngineRig.KnownTrack track : List.of(EngineRig.KnownTrack.wav(20_000), EngineRig.KnownTrack.mp3(100))) {
            EngineRig.run("尾音放到一半就停了", track, rig -> tailCutShort(rig, rig.track.frame(LEFT_MS)));
            EngineRig.run("尾音只差一帧就停了", track, rig -> tailCutShort(rig, 1));
            EngineRig.run("尾音里才打开 Repeat，随后停了", track, EndOfTrackTest::tailCutShortWithRepeatOn);
            EngineRig.run("Repeat 过两轮，最后一轮的尾音停了", track, EndOfTrackTest::tailCutShortAfterRounds);
            EngineRig.run("跳转、回零、暂停过，尾音停了", track, EndOfTrackTest::tailCutShortAfterMoving);
            EngineRig.run("暂停抢在失效之前，继续之后又停了", track, EndOfTrackTest::failureOutlastsPause);
            for (long rendered : new long[]{0, 1}) {
                String when = rendered == 0 ? "，一帧也没放出来" : "，只放出一帧就停了";
                EngineRig.run("跳到最后半秒" + when, track, rig -> stallsAfterSeek(rig, rendered));
                EngineRig.run("尾音里暂停再继续" + when, track, rig -> stallsAfterResume(rig, rendered));
            }
            EngineRig.run("一帧也没放出来就报了播完，暂停再继续", track, EndOfTrackTest::pausesAfterStalling);

            for (Operation operation : Operation.values()) {
                EngineRig.run("尾音停了的同时" + operation, track, rig -> operationMeetsDrain(rig, operation, false));
                EngineRig.run("尾音放完的同时" + operation, track, rig -> operationMeetsDrain(rig, operation, true));
            }
            EngineRig.run("等不及播放线程退出，暂停又继续", track, rig -> drainOutstays(rig, 0, () -> {
                rig.engine.pause();
                rig.play();
            }));
            EngineRig.run("等不及播放线程退出，回零再播", track, rig -> drainOutstays(rig, 0, () -> {
                rig.engine.rewind();
                rig.play();
            }));
            EngineRig.run("等不及播放线程退出，跳转", track,
                    rig -> drainOutstays(rig, rig.track.frame(SEEK_MS), () -> rig.engine.seek(SEEK_MS)));
            EngineRig.run("尾音里反复暂停", track, EndOfTrackTest::pausesInTail);

            EngineRig.run("播完时的进度", track, EndOfTrackTest::readsTotalWhenFinished);
            EngineRig.run("Repeat 之后播完时的进度", track, EndOfTrackTest::readsTotalAfterRepeating);
            EngineRig.run("Repeat 途中的进度", track, EndOfTrackTest::readsEachRoundFromZero);
        }
        // 比缓冲还短：Repeat 一开，一个缓冲里装得下很多遍
        for (EngineRig.KnownTrack track : List.of(EngineRig.KnownTrack.wav(300), EngineRig.KnownTrack.mp3(1))) {
            for (long rendered : new long[]{0, 1}) {
                String when = rendered == 0 ? "，一帧也没放出来" : "，只放出一帧就停了";
                EngineRig.run("短曲目从头播" + when, track, rig -> stallsFromTheStart(rig, rendered));
                EngineRig.run("短曲目回零再播" + when, track, rig -> stallsAfterRewind(rig, rendered));
            }
            EngineRig.run("短曲目恰好停在两轮的边界上", track, EndOfTrackTest::shortTrackCutAtRoundBoundary);
        }
        // MP3 没有零长度的曲目：一个 MP3 帧也没有的文件装载不了
        EngineRig.run("零长度曲目", EngineRig.KnownTrack.wav(0), EndOfTrackTest::finishesEmptyTrack);

        System.exit(Expect.report(EndOfTrackTest.class));
    }

    // ================= 尾音没放完，没有人打断：恰好上报一次失败 =================

    /** @param left 还差多少帧没有放出来 */
    private static void tailCutShort(EngineRig rig, long left) throws Exception {
        playToTail(rig, left);
        expectCutShort(rig);
    }

    /** 开着 Repeat 时到末尾会接着下一轮，不等尾音；只有尾音里才打开它，才会一边开着 Repeat 一边等 */
    private static void tailCutShortWithRepeatOn(EngineRig rig) throws Exception {
        playToTail(rig, rig.track.frame(LEFT_MS));
        rig.engine.setRepeat(true);
        expectCutShort(rig);
    }

    private static void tailCutShortAfterRounds(EngineRig rig) throws Exception {
        long total = rig.track.frames();
        rig.engine.setRepeat(true);
        rig.playTo(total + rig.track.frame(1200));      // 第二轮已经放完一秒多，第三轮还没有写
        rig.engine.setRepeat(false);
        rig.advanceTo(2 * total - rig.track.frame(LEFT_MS));
        EngineRig.expectSame(rig.line.written(), rig.track.rounds(2), "两轮都已经写完，只差尾音");
        expectCutShort(rig);
    }

    /** 音频线的位置早已不等于曲目里的位置，尾音也暂停过 */
    private static void tailCutShortAfterMoving(EngineRig rig) throws Exception {
        rig.playTo(rig.track.frame(300));
        rig.engine.rewind();
        rig.playTo(rig.line.getLongFramePosition() + rig.track.frame(300));
        rig.engine.seek(1000);
        Expect.isTrue(rig.line.awaitBlocked(), "跳转之后接着出声");
        long end = rig.line.getLongFramePosition() + rig.track.frames() - rig.track.frame(1000);
        rig.advanceTo(end - rig.track.frame(700));
        rig.engine.pause();
        rig.playTo(end - rig.track.frame(LEFT_MS));
        expectCutShort(rig);
    }

    /** 用户的操作抢先了，但设备真的坏了：继续之后还会再碰到，那时才上报 */
    private static void failureOutlastsPause(EngineRig rig) throws Exception {
        playToTail(rig, rig.track.frame(LEFT_MS));
        meetDrain(rig, Operation.PAUSE, rig.line::giveUpDraining);
        expectSilent(rig, "暂停之后");
        rig.playTo(rig.line.getLongFramePosition() + rig.track.frame(100));
        expectCutShort(rig);
    }

    /** 位置除以总帧数恰好没有余数，光看本轮内的位置会以为播到了末尾 */
    private static void shortTrackCutAtRoundBoundary(EngineRig rig) throws Exception {
        rig.engine.setRepeat(true);
        rig.playTo(0);
        rig.engine.setRepeat(false);
        rig.advanceTo(3L * rig.track.frames());
        int rounds = rig.line.getBufferSize() / rig.track.pcm().length + 1;
        EngineRig.expectSame(rig.line.written(), rig.track.rounds(rounds), "该写的都已经写完，只差尾音");
        expectCutShort(rig);
    }

    /** 正停在尾音里：从现在起设备失效，等尾音的那一步照常返回 */
    private static void expectCutShort(EngineRig rig) throws Exception {
        rig.line.giveUpDraining();
        rig.awaitEvent();
        Expect.isFalse(rig.engine.isUsable(), "上报之后引擎不再可用");
        try {
            rig.play();
            Expect.isTrue(false, "上报之后再出声要抛异常");
        } catch (UserFacingException e) {
            Expect.equal(e.getMessage(), "The audio output is no longer available", "上报之后再出声的原因");
        }
        rig.closeAndExpect(0, 1);
        Expect.equal(rig.events.failures().stream().map(Throwable::getMessage).toList(), List.of(DEVICE_LOST),
                "播到中途失败的原因");
        Expect.isTrue(rig.events.failures().stream().allMatch(UserFacingException.class::isInstance), "原因是写给用户看的");
    }

    // ================= 剩下的一次就写完了，等尾音返回时几乎没有放出来 =================
    // 这一次出声以来一帧也没放出来，多半是设备还没开始出声（JDK 的 drain 见位置半秒不动就返回），不当成失效；放出过再停的才是。
    // 起点按这一次出声算：之前放出过多少都不作数。

    private static void stallsFromTheStart(EngineRig rig, long rendered) throws Exception {
        rig.playTo(rendered);
        expectStalled(rig, rendered);
    }

    private static void stallsAfterRewind(EngineRig rig, long rendered) throws Exception {
        rig.playTo(rig.track.frames() / 2);
        rig.engine.rewind();
        rig.playTo(rig.line.getLongFramePosition() + rendered);
        expectStalled(rig, rendered);
    }

    /** 播放中跳转，中间没有再调用出声 */
    private static void stallsAfterSeek(EngineRig rig, long rendered) throws Exception {
        rig.playTo(rig.track.frame(300));
        rig.engine.seek(rig.track.ms(rig.track.frames()) - LEFT_MS);
        rig.advanceTo(rig.line.getLongFramePosition() + rendered);
        expectStalled(rig, rendered);
    }

    private static void stallsAfterResume(EngineRig rig, long rendered) throws Exception {
        playToTail(rig, rig.track.frame(LEFT_MS));
        rig.engine.pause();
        rig.playTo(rig.line.getLongFramePosition() + rendered);
        expectStalled(rig, rendered);
    }

    /** 播放会话不理暂停期间报到的播完，继续时靠引擎再报一次。没放出来的尾音还在，读数要回到真正的位置 */
    private static void pausesAfterStalling(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        playToTail(rig, track.frame(LEFT_MS));
        rig.engine.pause();
        rig.play();
        Expect.isTrue(rig.line.awaitBlocked(), "继续之后接着等尾音");
        rig.line.giveUpDraining();
        rig.awaitEvent();
        rig.engine.pause();
        rig.playTo(track.frames() - track.frame(200));
        Expect.equal(rig.positionMs(), track.ms(track.frames() - track.frame(200)), "继续之后的进度");
        rig.playOut();
        Expect.equal(rig.positionMs(), track.ms(track.frames()), "尾音放完之后的进度");
        EngineRig.expectSame(rig.line.written(), track.pcm(), "写出的内容不丢不重");
        rig.closeAndExpect(2, 0);
    }

    /** 正停在尾音里，这一次出声以来放出了这么多帧 */
    private static void expectStalled(EngineRig rig, long rendered) throws Exception {
        if (rendered > 0) {
            expectCutShort(rig);
            return;
        }
        long totalMs = rig.track.ms(rig.track.frames());
        rig.line.giveUpDraining();
        rig.awaitEvent();
        Expect.isTrue(rig.engine.isUsable(), "上报之后引擎仍然可用");
        Expect.isTrue(rig.line.isOpen(), "音频线没有关");
        Expect.equal(rig.positionMs(), totalMs, "上报之后的进度");
        rig.line.release();     // 设备这才开始出声
        Expect.equal(rig.positionMs(), totalMs, "剩下的放出来之后，进度仍停在总时长");

        rig.engine.rewind();
        Expect.equal(rig.positionMs(), 0L, "回零之后的进度");
        rig.play();
        rig.awaitEvent();
        EngineRig.expectSame(rig.line.writtenSinceFlush(), rig.track.pcm(), "回零之后照常从头播完");
        rig.closeAndExpect(2, 0);
    }

    // ================= 有人打断：不上报 =================

    /** 让引擎停下的四种操作 */
    private enum Operation {
        PAUSE("暂停", StreamingEngine::pause),
        STOP("停止", StreamingEngine::rewind),
        SEEK("跳转", engine -> engine.seek(SEEK_MS)),
        CLOSE("关闭", StreamingEngine::close);

        /** 失败信息里怎么称呼它 */
        private final String label;

        private final Consumer<StreamingEngine> action;

        Operation(String label, Consumer<StreamingEngine> action) {
            this.label = label;
            this.action = action;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * 等尾音刚返回，引擎还没来得及判断，用户的操作抢先了一步。
     * @param tailDone 尾音是恰好放完了，还是没放完就停了
     */
    private static void operationMeetsDrain(EngineRig rig, Operation operation, boolean tailDone) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        long left = track.frame(LEFT_MS);
        playToTail(rig, left);
        meetDrain(rig, operation, tailDone ? rig.line::release : rig.line::giveUpDraining);
        if (operation == Operation.CLOSE) {
            rig.closeAndExpect(0, 0);
            return;
        }
        long from = switch (operation) {
            case PAUSE -> track.frames() - (tailDone ? 0 : left);
            case SEEK -> track.frame(SEEK_MS);
            default -> 0;
        };
        if (operation != Operation.SEEK) {      // 跳转自己会接着出声
            expectSilent(rig, operation + "之后");
            Expect.equal(rig.positionMs(), track.ms(from), operation + "之后的进度");
            rig.play();
        }
        // 继续、重播或跳转之后照常播完，只上报一次
        rig.playOut();
        if (operation == Operation.PAUSE) {
            EngineRig.expectSame(rig.line.written(), track.pcm(), "写出的内容不丢不重");
        } else {
            EngineRig.expectSame(rig.line.writtenSinceFlush(), track.from(from), operation + "之后写出的内容");
        }
        rig.closeAndExpect(1, 0);
    }

    /** 引擎正在等尾音。让它等到结果，在它作出判断之前先做完这个操作 */
    private static void meetDrain(EngineRig rig, Operation operation, Runnable endDraining) throws Exception {
        CountDownLatch returned = new CountDownLatch(1);
        rig.line.afterDrain(() -> {
            rig.line.afterDrain(() -> { });     // 只管这一次
            returned.countDown();
            // 引擎先记下"要停"再停线，所以看到停线时，它一定已经被要求停下
            if (!Await.until(() -> !rig.line.started())) throw new IllegalStateException("没有等到停线");
        });
        endDraining.run();
        Expect.isTrue(returned.await(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS), "等尾音返回了");
        operation.action.accept(rig.engine);
        if (operation != Operation.SEEK) rig.expectPlayerExited(operation + "返回时");      // 跳转会另起一根接着出声
    }

    @FunctionalInterface
    private interface Commands {
        void run() throws IOException;
    }

    /** 有一次没能接着出声。每次都要等满上限才知道，剩下的同类场景全跑下来要好几分钟，不再跑 */
    private static boolean wentSilent;

    /**
     * 停线叫不醒等尾音的那一步，打断它的人等满上限先走了，又接着出声，它这才返回。
     * 引擎此时已经不是"被要求停下"的状态，但这一次确实是被打断的：不是失败，尾音也还没有放完，不能算自己播完。
     * 命令直接在播放线程上执行：引擎不会让这根线程等它自己，效果与等满上限相同，不必真的等。
     * @param from 之后从哪一帧起写；0 表示从头，或者没有丢掉过内容
     */
    private static void drainOutstays(EngineRig rig, long from, Commands commands) throws Exception {
        if (wentSilent) return;
        playToTail(rig, rig.track.frame(LEFT_MS));
        rig.line.afterDrain(() -> {
            rig.line.afterDrain(() -> { });
            try {
                commands.run();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        rig.line.giveUpDraining();
        wentSilent = !rig.line.awaitBlocked();
        expectSilent(rig, "还没有播完，");
        Expect.isFalse(wentSilent, "接着出声，又停在定住的那一帧");
        if (wentSilent) return;
        rig.playOut();
        EngineRig.expectSame(rig.line.writtenSinceFlush(), rig.track.from(from), "写出的内容不丢不重");
        rig.closeAndExpect(1, 0);
    }

    private static void pausesInTail(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        List<Long> expected = new ArrayList<>();
        List<Long> readings = new ArrayList<>();
        for (long left = 900; left > 0; left -= 300) {
            long at = track.frames() - track.frame(left);
            rig.playTo(at);
            rig.engine.pause();
            rig.expectPlayerExited("暂停返回时");
            expected.add(track.ms(at));
            readings.add(rig.positionMs());
        }
        Expect.equal(readings, expected, "每次暂停之后的进度");
        expectSilent(rig, "反复暂停之后");
        rig.play();
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), track.pcm(), "写出的内容不丢不重");
        rig.closeAndExpect(1, 0);
    }

    // ================= 播完时的进度 =================

    private static void readsTotalWhenFinished(EngineRig rig) throws Exception {
        expectFinishesAtTotal(rig, "从头播完");
        rig.engine.rewind();
        Expect.equal(rig.positionMs(), 0L, "回零之后的进度");
        expectFinishesAtTotal(rig, "回零之后再播完");
        rig.engine.seek(700);
        Expect.equal(rig.positionMs(), 700L, "播完之后跳转的进度");
        expectFinishesAtTotal(rig, "跳转之后播完");
        rig.closeAndExpect(3, 0);
    }

    private static void readsTotalAfterRepeating(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        rig.engine.setRepeat(true);
        rig.playTo(2L * track.frames() + track.frame(200));
        rig.engine.setRepeat(false);
        rig.engine.pause();
        expectFinishesAtTotal(rig, "三轮之后播完");
        rig.engine.rewind();
        Expect.equal(rig.positionMs(), 0L, "回零之后的进度");

        // 播完的那一次对齐不能带进下一次播放
        long start = rig.line.getLongFramePosition();
        rig.engine.setRepeat(true);
        rig.playTo(start + track.frame(400));
        Expect.equal(rig.positionMs(), 400L, "再播一遍，第一轮的进度");
        rig.advanceTo(start + track.frames() + track.frame(600));
        Expect.equal(rig.positionMs(), 600L, "再播一遍，第二轮的进度");
        rig.engine.seek(SEEK_MS);
        Expect.equal(rig.positionMs(), SEEK_MS, "第二轮里跳转之后的进度");
        rig.engine.setRepeat(false);
        rig.engine.pause();
        expectFinishesAtTotal(rig, "跳转之后播完");
        rig.closeAndExpect(2, 0);
    }

    /** 每一轮都从 0 走到总时长附近，再回到 0 */
    private static void readsEachRoundFromZero(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        long total = track.frames();
        long end = track.ms(total);
        rig.engine.setRepeat(true);
        rig.playTo(0);
        List<Long> readings = new ArrayList<>();
        for (int round = 0; round < 3; round++) {
            for (long at : new long[]{track.frame(100), total / 2, total - 1}) {
                rig.advanceTo(round * total + at);
                readings.add(rig.positionMs());
            }
        }
        List<Long> eachRound = List.of(100L, track.ms(total / 2), track.ms(total - 1));
        Expect.equal(readings, List.of(eachRound, eachRound, eachRound).stream().flatMap(List::stream).toList(), "三轮的进度");
        Expect.isTrue(end - track.ms(total - 1) <= 1, "一轮的最后一帧已经在总时长附近");
        Expect.equal(rig.events.finishedCount(), 0, "循环期间不上报自己播完");
    }

    /** 从现在的位置播到末尾。上报时、上报之后读到的都是总时长 */
    private static void expectFinishesAtTotal(EngineRig rig, String when) throws Exception {
        long totalMs = rig.track.ms(rig.track.frames());
        Progress total = new Progress(totalMs, totalMs);
        Progress[] whenReported = new Progress[1];
        rig.line.release();
        rig.engine.play(new AudioEngine.Listener() {
            @Override
            public void finished() {
                whenReported[0] = rig.engine.progress();
                rig.events.finished();
            }

            @Override
            public void failed(Throwable cause) {
                rig.events.failed(cause);
            }
        });
        rig.awaitEvent();
        Expect.equal(whenReported[0], total, when + "，上报自己播完时的进度");
        Expect.equal(rig.engine.progress(), total, when + "，上报之后的进度");
    }

    /** 没有内容，也就没有尾音可等 */
    private static void finishesEmptyTrack(EngineRig rig) throws Exception {
        rig.play();
        rig.awaitEvent();
        Expect.equal(rig.engine.progress(), new Progress(0, 0), "播完时的进度");
        rig.closeAndExpect(1, 0);
    }

    // ================= 小工具 =================

    /** 从头播，停在还差这么多帧就放完的地方：整首已经写完，引擎正在等尾音 */
    private static void playToTail(EngineRig rig, long left) throws Exception {
        rig.playTo(rig.track.frames() - left);
        EngineRig.expectSame(rig.line.written(), rig.track.pcm(), "整首已经写完，只差尾音");
    }

    private static void expectSilent(EngineRig rig, String when) {
        Expect.equal(rig.events.finishedCount() + rig.events.failures().size(), 0, when + "没有上报任何事件");
    }
}
