import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 迟到的引擎事件：引擎在自己的线程上报事，用户可能抢先一步按了停止又按了播放。
 * 同一首曲目的前后两遍用的是同一条引擎，会话得分得清事件说的是哪一遍。
 *
 * "迟到"用 {@link FakeEngine#listenerOf} 编排：等后一遍已经出声，才拿前一遍的监听者报事。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class LateEngineEventTest {

    /** 等异步动作落地用的上限，只是防挂死 */
    private static final long WAIT_MS = 3000;

    public static void main(String[] args) {
        earlierRunFinishingLateIsIgnored();
        earlierRunFailingLateIsIgnored();
        failureInFlightDoesNotTouchTheReloadedTrack();
        finishingWhilePausedStaysPaused();
        eventsFromBeforeThePauseAreIgnoredAfterResuming();

        System.exit(Expect.report(LateEngineEventTest.class));
    }

    /** 曲目刚好播完的瞬间，用户接连按了停止和播放 */
    private static void earlierRunFinishingLateIsIgnored() {
        Expect.section("同一首曲目的前一遍，停止并重播之后才报到的播完");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);
        FakeEngine engine = stopAndReplay(session, engines, recorder);

        engine.listenerOf(0).finished();
        Expect.equal(engine.lastCall(), "play", "引擎仍在出声");
        Expect.equal(session.state(), PlaybackState.Playing, "会话也仍是播放中，与引擎一致");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
        Expect.equal(recorder.lastProgress(), new Progress(30_000, 90_000), "进度不被归零");

        engine.listenerOf(1).finished();
        Expect.equal(session.state(), PlaybackState.Stopped, "新的一遍自己播完，仍然回到停止");
        Expect.equal(recorder.lastProgress(), new Progress(0, 90_000), "这时进度才归零");
        Expect.equal(recorder.failures(), List.of(), "没有播放失败提示");
    }

    private static void earlierRunFailingLateIsIgnored() {
        Expect.section("同一首曲目的前一遍，停止并重播之后才报到的中途失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);
        FakeEngine engine = stopAndReplay(session, engines, recorder);

        engine.listenerOf(0).failed(new UserFacingException("The disk could not be read"));
        Expect.equal(session.state(), PlaybackState.Playing, "新的一遍仍在播放");
        Expect.equal(recorder.failures(), List.of(), "没有播放失败提示");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
        Expect.equal(recorder.lastProgress(), new Progress(30_000, 90_000), "进度不被归零");
        Expect.equal(engine.lastCall(), "play", "引擎没有被关掉，仍在出声");

        engine.listenerOf(1).failed(new UserFacingException("The disk could not be read"));
        Expect.equal(session.state(), PlaybackState.Stopped, "新的一遍自己失败，仍然回到停止");
        Expect.equal(recorder.failures(), List.of("a.wav: The disk could not be read"), "提示恰好一次");
        Expect.equal(recorder.lastProgress(), new Progress(0, 90_000), "进度归零");
    }

    /** 前一遍已经失败、还没报到。这时引擎已经不可用，重播会重新装载，迟到的失败碰不到新的这一条 */
    private static void failureInFlightDoesNotTouchTheReloadedTrack() {
        Expect.section("前一遍失败之后、报到之前就停止并重播");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        engines.at(0).setUsable(false);
        session.stop();
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2 && engines.at(1).count("play") == 1), "重新装载并出声");

        engines.at(0).listenerOf(0).failed(new UserFacingException("The disk could not be read"));
        Expect.equal(session.state(), PlaybackState.Playing, "新的一遍仍在播放");
        Expect.equal(recorder.failures(), List.of(), "没有播放失败提示");
        Expect.equal(engines.at(1).lastCall(), "play", "新装载的引擎没有被关掉");
    }

    /** 暂停不换代，只靠代际分不出来，还要看状态 */
    private static void finishingWhilePausedStaysPaused() {
        Expect.section("暂停期间报到的播完");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);
        FakeEngine engine = playToTheMiddle(session, engines, recorder);
        session.pause();
        Expect.isTrue(waitUntil(() -> engine.count("pause") == 1), "用户暂停");

        engine.listenerOf(0).finished();
        Expect.equal(session.state(), PlaybackState.Paused, "仍是暂停");
        Expect.equal(recorder.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
        Expect.equal(recorder.lastProgress(), new Progress(30_000, 90_000), "进度不被归零");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engine.count("play") == 2), "仍然可以继续播放");
        Expect.equal(engine.count("rewind"), 0, "从暂停的地方继续，不从头开始");
        engine.listenerOf(1).finished();
        Expect.equal(session.state(), PlaybackState.Stopped, "继续之后播完，回到停止");
    }

    /** 继续播放也是一次新的出声：暂停之前那一次迟到的事件，不算到继续之后的头上 */
    private static void eventsFromBeforeThePauseAreIgnoredAfterResuming() {
        Expect.section("暂停之前的事件，继续播放之后才报到");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);
        FakeEngine engine = playToTheMiddle(session, engines, recorder);
        session.pause();
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engine.count("play") == 2), "暂停后继续");

        engine.listenerOf(0).finished();
        engine.listenerOf(0).failed(new UserFacingException("The disk could not be read"));
        Expect.equal(session.state(), PlaybackState.Playing, "仍在播放");
        Expect.equal(recorder.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
        Expect.equal(recorder.failures(), List.of(), "没有播放失败提示");
        Expect.equal(engine.lastCall(), "play", "引擎没有被关掉，仍在出声");
    }

    // ================= 小工具 =================

    /** 播起一首曲目，播到第 30 秒，总长 90 秒 */
    private static FakeEngine playToTheMiddle(PlaybackSession session, FakeEngine.Factory engines, Recorder recorder) {
        engines.durationNext = 90_000;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        reachTheMiddle(engines.at(0), recorder);
        return engines.at(0);
    }

    /** 播起一首曲目，停止，再播同一首，直到后一遍已经在同一条引擎上播到第 30 秒 */
    private static FakeEngine stopAndReplay(PlaybackSession session, FakeEngine.Factory engines, Recorder recorder) {
        FakeEngine engine = playToTheMiddle(session, engines, recorder);
        session.stop();
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engine.count("play") == 2), "停止后重播");
        Expect.equal(engines.count(), 1, "前后两遍用的是同一条引擎");
        reachTheMiddle(engine, recorder);
        return engine;
    }

    private static void reachTheMiddle(FakeEngine engine, Recorder recorder) {
        engine.setProgress(30_000, 90_000);
        Expect.isTrue(waitUntil(() -> new Progress(30_000, 90_000).equals(recorder.lastProgress())), "播到中途");
    }

    /** 记下会话报出来的通知 */
    private static final class Recorder implements PlaybackSession.Observer {

        private final List<PlaybackState> states = Collections.synchronizedList(new ArrayList<>());

        private final List<String> failures = Collections.synchronizedList(new ArrayList<>());

        private volatile Progress lastProgress;

        @Override
        public void stateChanged(PlaybackState state) {
            states.add(state);
        }

        @Override
        public void progressChanged(Progress progress) {
            lastProgress = progress;
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            failures.add(trackPath + ": " + reason);
        }

        int count(PlaybackState state) {
            synchronized (states) {
                return Collections.frequency(states, state);
            }
        }

        List<String> failures() {
            synchronized (failures) {
                return List.copyOf(failures);
            }
        }

        Progress lastProgress() {
            return lastProgress;
        }
    }

    /** 会话的动作是异步的，断言前先等它落地 */
    private static boolean waitUntil(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }
}
