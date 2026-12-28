import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

/**
 * 被取代的启动不再装载：排到装载之前就已被停止或切歌取代的那一次，不向引擎工厂请求装载。
 *
 * 命令线程只有一根，所以让第一首卡在装载闸门上，后面的启动就都排着队、还没开始装载。
 * 第一首自己也被取代，放行后它的 close 排在那些启动之后——等到它被关掉，排队的那些就都处理完了，
 * 不必靠睡一会儿来猜。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class SupersededLoadTest {

    /** 等异步动作落地用的上限，只是防挂死 */
    private static final long WAIT_MS = 3000;

    public static void main(String[] args) {
        stoppedBeforeLoadingIsNeverLoaded();
        onlyTheLastOfSeveralSwitchesIsLoaded();
        skippedUnopenableTrackIsNotAFailure();
        stoppedAfterLoadingStartedIsClosedQuietly();
        pausedBeforeLoadingIsStillLoaded();

        System.exit(Expect.report(SupersededLoadTest.class));
    }

    private static void stoppedBeforeLoadingIsNeverLoaded() {
        Expect.section("排到装载之前已被停止");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = new PlaybackSession(engines, new Recorder());

        CountDownLatch gate = blockOnFirstLoad(session, engines);
        session.play("a.wav");
        session.stop();
        gate.countDown();

        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "排队的启动都已处理完");
        Expect.equal(List.copyOf(engines.requested), List.of("first.wav"), "已被停止的那一首不请求装载");
        Expect.equal(session.state(), PlaybackState.Stopped, "仍是停止");
    }

    private static void onlyTheLastOfSeveralSwitchesIsLoaded() {
        Expect.section("连续切歌，每次都在前一次装载开始之前");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        CountDownLatch gate = blockOnFirstLoad(session, engines);
        session.play("a.wav");
        session.play("b.mp3");
        session.play("c.wav");
        session.play("d.mp3");
        gate.countDown();

        Expect.isTrue(waitUntil(() -> engines.count() > 1 && last(engines).count("play") == 1), "最后选中的那一首出声");
        Expect.equal(List.copyOf(engines.requested), List.of("first.wav", "d.mp3"), "中间被跳过的几首都不请求装载");
        // 第一首的装载在切歌之前就已经开始，不中断它，装载完成后才关掉
        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "已经开始装载的那一首装载完成后被关掉");
        Expect.equal(engines.at(0).count("play"), 0, "它从不出声");
        Expect.equal(last(engines).count("close"), 0, "最后选中的那一首留在手上");
        Expect.equal(session.state(), PlaybackState.Playing, "仍在播放");
        Expect.equal(recorder.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
        Expect.equal(recorder.failures(), List.of(), "没有任何播放失败提示");
    }

    private static void skippedUnopenableTrackIsNotAFailure() {
        Expect.section("被跳过的曲目是打不开的文件");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        // 替身工厂的装载失败只能按先后编排，这里要的是"凡是装载这个文件就失败"
        AudioEngineFactory brokenFile = (trackPath, listener) -> {
            if (trackPath.equals("broken.mp3")) engines.loadFailureNext = "Unsupported format";
            return engines.create(trackPath, listener);
        };
        PlaybackSession session = new PlaybackSession(brokenFile, recorder);

        CountDownLatch gate = blockOnFirstLoad(session, engines);
        session.play("broken.mp3");
        session.play("b.wav");
        gate.countDown();

        Expect.isTrue(waitUntil(() -> engines.count() == 2 && engines.at(1).count("play") == 1), "切到的那一首正常出声");
        Expect.equal(List.copyOf(engines.requested), List.of("first.wav", "b.wav"), "打不开的那一首根本没有去装载");
        Expect.equal(recorder.failures(), List.of(), "被跳过的曲目不产生播放失败提示");
        Expect.equal(session.state(), PlaybackState.Playing, "仍在播放");
    }

    /** 装载不能中途取消，所以只看"装载之前"不够：装载期间被取代的那一条，仍要在装载完成后关掉 */
    private static void stoppedAfterLoadingStartedIsClosedQuietly() {
        Expect.section("已经开始装载之后才停止");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        CountDownLatch gate = blockOnFirstLoad(session, engines);
        session.stop();
        gate.countDown();

        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "装载完成后被关掉");
        Expect.equal(engines.at(0).count("play"), 0, "不出声");
        Expect.equal(recorder.failures(), List.of(), "不提示");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
    }

    /** 暂停不是取代：这一首仍要装载好留在手上，只是不出声 */
    private static void pausedBeforeLoadingIsStillLoaded() {
        Expect.section("排到装载之前只是暂停");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = new PlaybackSession(engines, new Recorder());

        CountDownLatch gate = blockOnFirstLoad(session, engines);
        session.play("a.wav");
        session.pause();
        gate.countDown();

        // 第一首的 close 排在这一首的装载之后，等到它就说明这一首已经装载完
        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "排队的启动都已处理完");
        Expect.equal(List.copyOf(engines.requested), List.of("first.wav", "a.wav"), "没有被取代，照常装载");
        Expect.equal(last(engines).count("play"), 0, "暂停中不出声");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> last(engines).count("play") == 1), "再按播放就出声");
        Expect.equal(engines.count(), 2, "已经在手上，不重新装载");
    }

    // ================= 小工具 =================

    /** 播第一首并让它卡在装载上，占住命令线程。之后的启动都只能排队，直到返回的闸门放行 */
    private static CountDownLatch blockOnFirstLoad(PlaybackSession session, FakeEngine.Factory engines) {
        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        session.play("first.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1), "第一首已经开始装载");
        engines.gate = null;
        return gate;
    }

    /** 最近装载出来的那一条引擎 */
    private static FakeEngine last(FakeEngine.Factory engines) {
        return engines.at(engines.count() - 1);
    }

    /** 记下会话报出来的状态与播放失败 */
    private static final class Recorder implements PlaybackSession.Observer {

        private final List<PlaybackState> states = Collections.synchronizedList(new ArrayList<>());

        private final List<String> failures = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void stateChanged(PlaybackState state) {
            states.add(state);
        }

        @Override
        public void progressChanged(Progress progress) {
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
