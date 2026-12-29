import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

/**
 * 引擎命令执行时出了意外：播放会话向引擎下达的命令都排在同一条队列上，任何一条抛出异常，都在那里接住。
 *
 * 出声期间的命令按播放失败处理；停止与关闭时的只写诊断日志；被取代的那一次播放的不提示。
 * 命令由 {@link FakeEngine#during} 编排成抛异常；要让它"被取代"，就先卡在引擎里，等取代它的动作做完再抛。
 * 队列是单线程按序执行的，所以排在后面的命令执行到了，前面那条的收尾一定已经做完，不必另外等。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class CommandFailureTest {

    private static final String FAIL_FOR_LOG = "fail-for-log";

    private static final String READ_FAILED = "The file could not be read: the system reported an error";

    private static final String UNEXPECTED = "The player ran into an unexpected error";

    /** @param args 不带参数时跑全部断言；带 {@link #FAIL_FOR_LOG} 时只制造几次失败，供 {@link #originalsAreLogged} 另起的 JVM 用 */
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals(FAIL_FOR_LOG)) {
            failForLog();
            System.exit(0);
        }
        for (Command command : Command.values()) {
            failureEndsThePlayback(command);
            reasonFollowsTheRules(command);
            laterCommandsStillRun(command);
        }
        seekFailureWhilePausedIsReported();
        commandsBehindTheFailureAreNotReportedAgain();

        stopFailureIsSilent();
        stopFailureWhilePausedIsSilent();
        stopFailureDoesNotTouchTheReplay();
        closeFailureOnSwitchIsSilent();
        closeFailureOnForgetIsSilent();
        closeFailureAfterPlaybackFailureIsSilent();
        closeFailureOfSupersededLoadIsSilent();

        failureAfterSwitchIsSilent();
        failureAfterStopIsSilent();
        failureAfterReplayIsSilent();
        failureAfterResumeIsSilent();

        originalsAreLogged();
        System.exit(Expect.report(CommandFailureTest.class));
    }

    // ================= 出声期间的命令：按播放失败处理 =================

    /** 出声期间会向引擎下达的命令 */
    private enum Command {
        SEEK("跳转", "seek", session -> session.seek(30_000)),
        PAUSE("暂停", "pause", PlaybackSession::pause),
        RESUME("暂停后继续", "play", session -> session.play("a.wav")),
        REPEAT_ON("打开 Repeat", "repeat=true", session -> session.setRepeat(true)),
        REPEAT_OFF("取消 Repeat", "repeat=false", session -> session.setRepeat(false));

        /** 失败信息里怎么称呼它 */
        private final String label;

        /** 引擎替身的流水里怎么记它 */
        private final String call;

        private final Consumer<PlaybackSession> action;

        Command(String label, String call, Consumer<PlaybackSession> action) {
            this.label = label;
            this.call = call;
            this.action = action;
        }

        /** 播到中途下达这条命令，引擎执行它时抛出这个异常 */
        void failOn(Scene scene, Throwable cause) {
            if (this == RESUME) {
                scene.session.pause();
                Expect.isTrue(Await.until(() -> scene.engine.count("pause") == 1), "先暂停");
            }
            scene.engine.during(call, () -> FakeEngine.<RuntimeException>throwAny(cause));
            action.accept(scene.session);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private static void failureEndsThePlayback(Command command) {
        Expect.section(command + "时抛出异常");
        Scene scene = Scene.midway();
        scene.session.setRepeat(true);
        Expect.isTrue(Await.until(() -> scene.engine.count("repeat=true") == 1), "开着 Repeat");
        command.failOn(scene, new IllegalStateException("线启动不了"));
        scene.expectOneFailure(UNEXPECTED);
        Expect.isFalse(scene.session.repeat(), "Repeat 随之取消");
        Expect.equal(scene.notices.lastProgress(), new Progress(0, 90_000), "进度归零，总时长还在");
    }

    /** 与装载、出声、播到中途同一条规则，见 {@link PlaybackFailureReasonTest} */
    private static void reasonFollowsTheRules(Command command) {
        Expect.section(command + "失败的原因");
        expectReason(command, new UserFacingException("The audio output device stopped working"),
                "The audio output device stopped working");
        expectReason(command, new IOException("设备未就绪"), READ_FAILED);
        expectReason(command, new NoClassDefFoundError("javazoom/jl/decoder/Decoder"), UNEXPECTED);
    }

    private static void expectReason(Command command, Throwable cause, String reason) {
        Scene scene = new Scene();
        command.failOn(scene, cause);
        scene.expectOneFailure(reason);
    }

    /** 队列是单线程的，一条命令抛了异常不能把它带走 */
    private static void laterCommandsStillRun(Command command) {
        Expect.section(command + "抛出异常之后的命令");
        Scene scene = new Scene();
        command.failOn(scene, new IllegalStateException("线启动不了"));
        scene.expectOneFailure(UNEXPECTED);

        FakeEngine again = scene.expectReloads("a.wav");
        scene.session.stop();
        Expect.isTrue(Await.until(() -> again.count("rewind") == 1), "停止照常执行");
        scene.session.play("a.wav");
        Expect.isTrue(Await.until(() -> again.count("play") == 2), "停止后重播照常执行");
        Expect.equal(scene.engines.count(), 2, "重播用的是手上那一条");
        scene.expectReloads("b.wav");
        Expect.isTrue(Await.until(() -> again.count("close") == 1), "切歌照常关掉前一条");
        Expect.equal(scene.notices.failures().size(), 1, "没有新的提示");
    }

    /** 暂停不换代，这一首仍是用户想播的 */
    private static void seekFailureWhilePausedIsReported() {
        Expect.section("暂停中跳转时抛出异常");
        Scene scene = new Scene();
        scene.session.pause();
        Expect.isTrue(Await.until(() -> scene.engine.count("pause") == 1), "先暂停");
        Command.SEEK.failOn(scene, new IllegalStateException("线启动不了"));
        scene.expectOneFailure(UNEXPECTED);
    }

    /** 出意外时后面已经排了命令：照常按序执行，在坏掉的引擎上再抛异常也不重复提示，关闭排在最后 */
    private static void commandsBehindTheFailureAreNotReportedAgain() {
        Expect.section("出意外时后面还排着命令");
        Scene scene = new Scene();
        Runnable release = scene.seekStuckThenFails();
        scene.engine.during("repeat=true", () -> {
            throw new IllegalStateException("也坏了");
        });
        scene.engine.during("pause", () -> {
            throw new IllegalStateException("也坏了");
        });
        scene.session.setRepeat(true);
        scene.session.pause();
        release.run();
        Expect.isTrue(Await.until(() -> scene.engine.count("close") == 1), "引擎被关掉");
        Expect.equal(scene.engine.calls(), List.of("play", "seek", "repeat=true", "repeat=false", "pause", "close"), "按下达的顺序执行");
        scene.expectOneFailure(UNEXPECTED);
    }

    // ================= 停止与关闭：不提示 =================

    private static void stopFailureIsSilent() {
        Expect.section("停止时抛出异常");
        Scene scene = Scene.midway();
        scene.stopFails();
        scene.expectReloads("b.wav");
        scene.expectNoFailure();

        Expect.section("停止时抛出异常，再播同一首");
        Scene same = Scene.midway();
        same.stopFails();
        same.expectReloads("a.wav");
        same.expectNoFailure();
    }

    private static void stopFailureWhilePausedIsSilent() {
        Expect.section("暂停中停止时抛出异常");
        Scene scene = Scene.midway();
        scene.session.pause();
        scene.stopFails();
        scene.expectReloads("a.wav");
        scene.expectNoFailure();
    }

    /** 停止还没执行完就重播了同一首：这条引擎已经归后一次播放，能不能用由那一次自己的回零与出声说了算 */
    private static void stopFailureDoesNotTouchTheReplay() {
        Expect.section("停止时抛出异常，之前已经按了重播");
        Scene scene = new Scene();
        Runnable release = scene.stuckThenFails("rewind", scene.session::stop);
        scene.session.play("a.wav");
        release.run();
        Expect.isTrue(Await.until(() -> scene.engine.count("play") == 2), "重播照常出声");
        scene.expectStillPlaying(scene.engine);
        Expect.equal(scene.notices.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
    }

    private static void closeFailureOnSwitchIsSilent() {
        Expect.section("切歌时关闭抛出异常");
        Scene scene = new Scene();
        scene.closeFails(scene.engine);
        FakeEngine next = scene.expectReloads("b.wav");
        Expect.equal(scene.engine.count("close"), 1, "关过前一条");
        scene.expectStillPlaying(next);
        Expect.equal(scene.notices.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
    }

    private static void closeFailureOnForgetIsSilent() {
        Expect.section("放掉手上那一首时关闭抛出异常");
        Scene scene = new Scene();
        scene.closeFails(scene.engine);
        scene.session.forget();
        Expect.isTrue(Await.until(() -> scene.engine.count("close") == 1), "关过这一条");
        Expect.equal(scene.session.state(), PlaybackState.Stopped, "状态是停止");
        scene.expectReloads("a.wav");
        scene.expectNoFailure();
    }

    private static void closeFailureAfterPlaybackFailureIsSilent() {
        Expect.section("播放失败之后，关闭又抛出异常");
        Scene scene = new Scene();
        scene.closeFails(scene.engine);
        Command.SEEK.failOn(scene, new IllegalStateException("线启动不了"));
        scene.expectOneFailure(UNEXPECTED);
        scene.expectReloads("a.wav");
        Expect.equal(scene.notices.failures().size(), 1, "仍然只提示一次");
    }

    private static void closeFailureOfSupersededLoadIsSilent() {
        Expect.section("被取代的装载，关闭时抛出异常");
        Scene scene = new Scene();
        CountDownLatch gate = new CountDownLatch(1);
        scene.engines.gate = gate;
        scene.session.play("b.wav");
        Expect.isTrue(Await.until(() -> scene.engines.count() == 2), "装载卡住");
        scene.closeFails(scene.engines.at(1));
        scene.engines.gate = null;
        scene.session.play("c.wav");
        gate.countDown();
        Expect.isTrue(Await.until(() -> scene.engines.count() == 3 && scene.engines.at(2).count("play") == 1), "取而代之的那一首出声");
        Expect.isTrue(Await.until(() -> scene.engines.at(1).count("close") == 1), "被取代的那一条关过");
        scene.expectStillPlaying(scene.engines.at(2));
    }

    // ================= 被取代的那一次播放：不提示 =================

    private static void failureAfterSwitchIsSilent() {
        Expect.section("跳转还没执行完就切歌，之后才抛出异常");
        Scene scene = new Scene();
        Runnable release = scene.seekStuckThenFails();
        scene.session.play("b.wav");
        release.run();
        Expect.isTrue(Await.until(() -> scene.engines.count() == 2 && scene.engines.at(1).count("play") == 1), "新的一首照常出声");
        scene.expectStillPlaying(scene.engines.at(1));
        Expect.equal(scene.notices.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
        Expect.equal(scene.engine.count("close"), 1, "旧的那一条照常关掉");
    }

    private static void failureAfterStopIsSilent() {
        Expect.section("跳转还没执行完就停止，之后才抛出异常");
        Scene scene = new Scene();
        Runnable release = scene.seekStuckThenFails();
        scene.session.stop();
        release.run();
        Expect.isTrue(Await.until(() -> scene.engine.count("rewind") == 1), "停止照常执行");
        Expect.equal(scene.session.state(), PlaybackState.Stopped, "状态是停止");
        Expect.equal(scene.notices.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
        scene.expectNoFailure();
        scene.session.play("a.wav");
        Expect.isTrue(Await.until(() -> scene.notices.lastState() == PlaybackState.Playing), "之后照常播放");
        scene.expectNoFailure();
    }

    private static void failureAfterReplayIsSilent() {
        Expect.section("跳转还没执行完就停止并重播同一首，之后才抛出异常");
        Scene scene = new Scene();
        Runnable release = scene.seekStuckThenFails();
        scene.session.stop();
        scene.session.play("a.wav");
        release.run();
        Expect.isTrue(Await.until(() -> scene.engine.count("play") == 2), "后一遍照常出声");
        scene.expectStillPlaying(scene.engine);
        Expect.equal(scene.notices.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
    }

    private static void failureAfterResumeIsSilent() {
        Expect.section("跳转还没执行完就暂停再继续，之后才抛出异常");
        Scene scene = new Scene();
        Runnable release = scene.seekStuckThenFails();
        scene.session.pause();
        scene.session.play("a.wav");
        release.run();
        Expect.isTrue(Await.until(() -> scene.engine.count("play") == 2), "继续照常出声");
        scene.expectStillPlaying(scene.engine);
        Expect.equal(scene.notices.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
    }

    // ================= 诊断日志 =================

    /** 提示里只剩固定的句子，停止与关闭时的连提示都没有，到底为什么失败要能从日志里查 */
    private static void originalsAreLogged() throws Exception {
        Expect.section("诊断日志");
        String log = DiagnosticJvm.run(CommandFailureTest.class, FAIL_FOR_LOG);
        for (Command command : Command.values()) {
            Expect.isTrue(log.contains(logged(causeOf(command.label))), command + "：留下类型与原文，输出：" + log);
        }
        Expect.isTrue(log.contains(logged(causeOf("停止"))), "停止：留下类型与原文，输出：" + log);
        Expect.isTrue(log.contains(logged(causeOf("关闭"))), "关闭：留下类型与原文，输出：" + log);
        Expect.isFalse(log.contains("Exception in thread"), "没有异常漏出命令队列，输出：" + log);
    }

    private static void failForLog() {
        for (Command command : Command.values()) {
            Scene scene = new Scene();
            command.failOn(scene, causeOf(command.label));
            scene.expectOneFailure(UNEXPECTED);
        }
        Scene stopped = new Scene();
        stopped.engine.during("rewind", () -> {
            throw causeOf("停止");
        });
        stopped.session.stop();
        stopped.expectReloads("b.wav");

        Scene closed = new Scene();
        closed.engine.during("close", () -> {
            throw causeOf("关闭");
        });
        closed.expectReloads("b.wav");
    }

    /** 信息里带上是哪条命令，好在日志里分清 */
    private static IllegalStateException causeOf(String what) {
        return new IllegalStateException(what + "时内部状态不对");
    }

    /** {@link Diag} 记异常的写法。没有人接住的异常，虚拟机也会打印类型与原文，要与那种分开 */
    private static String logged(Throwable cause) {
        return " -> " + cause;
    }

    // ================= 小工具 =================

    /** 正播着一首曲目，总长 90 秒 */
    private static final class Scene {

        final FakeEngine.Factory engines = new FakeEngine.Factory();

        final RecordedNotices notices = new RecordedNotices();

        final PlaybackSession session;

        /** 播着它的那条引擎 */
        final FakeEngine engine;

        Scene() {
            engines.durationNext = 90_000;
            session = engines.startPlaying("a.wav", notices);
            engine = engines.at(0);
        }

        /** 播到第 30 秒，断言"进度归零"的场景用。要等下一次进度刷新，别的场景不必等 */
        static Scene midway() {
            Scene scene = new Scene();
            scene.engine.setProgress(30_000, 90_000);
            Expect.isTrue(Await.until(() -> new Progress(30_000, 90_000).equals(scene.notices.lastProgress())), "播到中途");
            return scene;
        }

        /** 做这个动作，让引擎卡在随之而来的命令里。返回的那一段放行它，它随即抛出异常，只抛这一次 */
        Runnable stuckThenFails(String call, Runnable action) {
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch released = new CountDownLatch(1);
            engine.during(call, () -> {
                engine.during(call, () -> { });
                entered.countDown();
                try {
                    released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("线启动不了");
            });
            action.run();
            Expect.isTrue(Await.until(() -> entered.getCount() == 0), "引擎正卡在这条命令里");
            return released::countDown;
        }

        Runnable seekStuckThenFails() {
            return stuckThenFails("seek", () -> session.seek(60_000));
        }

        void closeFails(FakeEngine closing) {
            closing.during("close", () -> {
                throw new IllegalStateException("线关不掉");
            });
        }

        /** 按停止，引擎回零时抛出异常：状态照常是停止，这条引擎被丢弃 */
        void stopFails() {
            engine.during("rewind", () -> {
                throw new IllegalStateException("线停不住");
            });
            session.stop();
            Expect.isTrue(Await.until(() -> engine.count("close") == 1), "这条引擎被关掉");
            Expect.equal(session.state(), PlaybackState.Stopped, "状态是停止");
            Expect.equal(notices.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
            Expect.equal(notices.lastProgress(), new Progress(0, 90_000), "进度归零");
            expectNoFailure();
        }

        /** 播这一首：重新装载并出声。返回新的那条引擎 */
        FakeEngine expectReloads(String trackPath) {
            int before = engines.count();
            session.play(trackPath);
            boolean sounding = Await.until(() -> engines.count() == before + 1 && engines.at(before).count("play") == 1);
            Expect.isTrue(sounding, "再播 " + trackPath + " 会重新装载并出声");
            Expect.equal(session.state(), PlaybackState.Playing, "播 " + trackPath + " 时状态是播放中");
            // 没有重新装载时，后面的断言仍要有一条引擎可看
            return sounding ? engines.at(before) : engine;
        }

        /** 恰好提示一次，排在回到停止、进度归零之后，这条引擎被关掉 */
        void expectOneFailure(String reason) {
            // 关闭排在出意外的那条命令之后，看到它，那条命令的收尾就已经全部做完
            Expect.isTrue(Await.until(() -> engine.count("close") == 1), "这条引擎被关掉");
            Expect.equal(notices.failuresInContext(),
                    List.of(new RecordedNotices.Failure("a.wav", reason, PlaybackState.Stopped, 0)), "恰好提示一次，在回到停止、进度归零之后");
            Expect.equal(session.state(), PlaybackState.Stopped, "回到停止");
            Expect.equal(notices.count(PlaybackState.Stopped), 1, "停止只报一次");
        }

        void expectNoFailure() {
            Expect.equal(notices.failures(), List.of(), "没有播放失败提示");
        }

        /** 当前这一次播放没有受影响 */
        void expectStillPlaying(FakeEngine current) {
            Expect.equal(session.state(), PlaybackState.Playing, "仍在播放");
            Expect.equal(current.lastCall(), "play", "引擎没有被关掉，仍在出声");
            expectNoFailure();
        }
    }
}
