import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

/**
 * 播放会话的行为测试。
 *
 * 接缝那头的流式引擎换成了内存替身，所以这里能断言的是**时序**——
 * 而历次真缺陷恰恰都出在时序上：装载是异步的、装载途中会被取代、同一个引擎会被反复复用、
 * 引擎会自己停下来、出声本身会失败。本机没有音频设备，这些规则原本一条都测不了。
 *
 * 只断言会话对外可见的结果：状态、通知、以及替身收到的调用流水。
 * 不碰 Swing，不碰真实音频设备。
 *
 * 写每条断言前先问一句「删掉被测的那行代码，它会不会红」——只回读刚设过的状态属于重言，
 * 真正有承重的是那些等替身调用流水落地的断言。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
public class PlaybackSessionTest {

    /** 等异步动作落地用的上限。这些动作在内存替身上都是毫秒级的，3 秒只是防挂死 */
    private static final long WAIT_MS = 3000;

    private static final long SETTLE_MS = 500;

    public static void main(String[] args) {
        sameTrackIsNotReloaded();
        switchingTrackReleasesTheOldOne();
        supersededLoadClosesItsOwnEngine();
        stopDuringLoadForgetsTheOldDuration();
        loadFailureEndsCleanly();
        stoppedLoadFailsSilently();
        switchedAwayLoadFailsSilently();
        unusableEngineEndsCleanly();
        playbackFailureEndsCleanly();
        resumeFailureIsReported();
        midplayFailureEndsCleanly();
        midplayFailureWhilePausedIsReported();
        midplayFailureAfterStopIsSilent();
        midplayFailureOfTheOldTrackIsSilent();
        endingNormallyIsNotAFailure();
        pauseDuringLoadDoesNotStartPlaying();
        engineFinishingEndsTheSession();
        engineFinishingEndsTheSessionEvenWithRepeat();
        oldTrackFinishingDuringLoadIsIgnored();
        oldTrackFinishingAfterSwitchIsIgnored();
        stopKeepsTheEngine();
        resumeDoesNotRewind();
        togglePlayPause();
        repeatClearedWhenPaused();
        pauseDoesNothingWhenStopped();
        forgetReleasesTheLoadedTrack();

        System.exit(Expect.report(PlaybackSessionTest.class));
    }

    private static PlaybackSession newSession(FakeEngine.Factory engines) {
        return new PlaybackSession(engines, new Recorder());
    }

    private static void sameTrackIsNotReloaded() {
        Expect.section("同一首不重新装载");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1),
                "首次播放要装载并出声");
        Expect.equal(session.state(), PlaybackState.Playing, "起播即视为播放中");

        session.stop();
        Expect.isTrue(waitUntil(() -> engines.at(0).count("rewind") == 1), "停止只回零，不关音频线");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("play") == 2), "再次播放要出声");
        Expect.equal(engines.count(), 1, "同一首停止后再播不重新装载");
        Expect.equal(session.state(), PlaybackState.Playing, "复用时状态为播放中");
    }

    private static void switchingTrackReleasesTheOldOne() {
        Expect.section("换曲目释放旧的那一首");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        session.play("b.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2), "换了曲目要重新装载");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "旧的那一首要释放");
        Expect.equal(engines.at(1).count("close"), 0, "新装载的那一首不能被误关");
        Expect.equal(session.state(), PlaybackState.Playing, "换曲目后仍在播放");
    }

    private static void supersededLoadClosesItsOwnEngine() {
        Expect.section("被取代的装载");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        session.play("a.wav");                       // 装载卡住
        Expect.isTrue(waitUntil(() -> engines.count() == 1), "第一次装载已经开始");

        engines.gate = null;
        session.play("b.wav");                       // 期间被取代
        gate.countDown();                            // 放行第一次装载
        Expect.isTrue(waitUntil(() -> engines.count() == 2), "取而代之的那一首开始装载");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "被取代的装载关掉自己刚开的那一条");
        Expect.equal(engines.at(0).count("play"), 0, "被取代的那一条从不出声");
        Expect.isTrue(waitUntil(() -> engines.at(1).count("play") == 1), "取而代之的那一条正常出声");
    }

    private static void stopDuringLoadForgetsTheOldDuration() {
        Expect.section("切歌后装载途中停止");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.durationNext = 90_000;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> new Progress(0, 90_000).equals(recorder.lastProgress())), "先播起来并报出总时长");

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        session.play("b.wav");                       // 装载卡住，总时长还不知道
        Expect.isTrue(waitUntil(() -> engines.count() == 2), "新曲目开始装载");
        session.stop();
        Expect.equal(recorder.lastProgress(), new Progress(0, 0), "不能把上一首的总时长报给新曲目");
        gate.countDown();
    }

    private static void loadFailureEndsCleanly() {
        Expect.section("装载失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.loadFailureNext = "Unsupported format";
        session.play("a.wav");
        Expect.isTrue(recorder.sawState(PlaybackState.Playing), "起播先乐观地显示播放中");
        Expect.isTrue(waitUntil(() -> session.state() == PlaybackState.Stopped), "装载失败要收尾为停止");
        Expect.equal(engines.count(), 0, "失败时没有引擎留在手上");
        expectOneFailure(recorder, "a.wav", "Unsupported format");

        int before = recorder.progressCount();
        sleep(SETTLE_MS);
        Expect.equal(recorder.progressCount(), before, "失败后不再有进度回调，没有空转的循环");
    }

    private static void stoppedLoadFailsSilently() {
        Expect.section("装载途中停止，随后装载失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        engines.loadFailureNext = "Unsupported format";
        session.play("a.wav");                       // 装载卡住
        Expect.isTrue(waitUntil(() -> engines.requested.size() == 1), "装载已经开始");

        session.stop();
        gate.countDown();                            // 放行，装载这时才失败
        sleep(SETTLE_MS);
        Expect.equal(recorder.failures(), List.of(), "用户已经停止，这次失败不该打扰他");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
    }

    private static void switchedAwayLoadFailsSilently() {
        Expect.section("装载途中切歌，随后装载失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        engines.loadFailureNext = "Unsupported format";
        session.play("a.wav");                       // 装载卡住
        Expect.isTrue(waitUntil(() -> engines.requested.size() == 1), "装载已经开始");

        engines.gate = null;
        session.play("b.wav");                       // 期间被取代
        gate.countDown();                            // 放行，第一次装载这时才失败
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1),
                "取而代之的那一首正常出声");
        sleep(SETTLE_MS);
        Expect.equal(recorder.failures(), List.of(), "被取代的那一首失败了不通知");
        Expect.equal(session.state(), PlaybackState.Playing, "也不能把正在播的这一首打回停止");
    }

    private static void unusableEngineEndsCleanly() {
        Expect.section("装载出来但不可用");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.unusableNext = true;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> session.state() == PlaybackState.Stopped), "不可用的引擎要收尾为停止");
        expectOneFailure(recorder, "a.wav", "The audio output is not available");
        Expect.equal(engines.at(0).count("play"), 0, "不可用的引擎不去出声");
        Expect.equal(engines.at(0).count("close"), 1, "不可用的引擎当场关掉，不留在手上");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2 && engines.at(1).count("play") == 1),
                "不可用的那一条不会被复用");
        Expect.equal(engines.at(0).count("close"), 1, "再播时不会重复关它");
    }

    private static void playbackFailureEndsCleanly() {
        Expect.section("出声失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.playFailureNext = "Line refused to start";
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> session.state() == PlaybackState.Stopped), "出声失败要收尾为停止");
        expectOneFailure(recorder, "a.wav", "Line refused to start");
        Expect.equal(recorder.lastProgress(), new Progress(0, 0), "收尾时位置归零");
        Expect.equal(engines.at(0).count("close"), 1, "坏掉的引擎当场关掉，不留在手上");

        int before = recorder.progressCount();
        sleep(SETTLE_MS);
        Expect.equal(recorder.progressCount(), before, "失败后没有空转的进度回调");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2 && engines.at(1).count("play") == 1),
                "坏掉的引擎不会被复用");
        Expect.equal(engines.at(0).count("close"), 1, "再播时不会重复关它");
    }

    private static void resumeFailureIsReported() {
        Expect.section("续播时出声失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.durationNext = 90_000;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        engines.at(0).setProgress(30_000, 90_000);
        session.pause();
        engines.at(0).setPlayFailure("Line refused to start");

        session.play("a.wav");
        expectOneFailure(recorder, "a.wav", "Line refused to start");
        Expect.equal(recorder.lastProgress(), new Progress(0, 90_000), "进度归零，与停止一致");
        Expect.equal(engines.at(0).count("close"), 1, "坏掉的引擎当场关掉");
    }

    private static void midplayFailureEndsCleanly() {
        Expect.section("播到中途出错停下");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.durationNext = 90_000;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        engines.at(0).setProgress(30_000, 90_000);
        Expect.isTrue(waitUntil(() -> new Progress(30_000, 90_000).equals(recorder.lastProgress())), "已经播到中途");

        engines.at(0).breakDown("The disk could not be read");
        expectOneFailure(recorder, "a.wav", "The disk could not be read");
        Expect.equal(session.state(), PlaybackState.Stopped, "回到停止");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止也只报一次");
        Expect.equal(recorder.lastProgress(), new Progress(0, 90_000), "进度归零，与停止一致");
        Expect.equal(engines.at(0).count("close"), 1, "坏掉的引擎当场关掉，不留在手上");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2 && engines.at(1).count("play") == 1),
                "再播时重新装载，不复用坏掉的那一条");
    }

    /** 出错与暂停撞在一起：暂停不取代这一首，瞒着不报的话界面会停在一条已经坏掉的引擎上 */
    private static void midplayFailureWhilePausedIsReported() {
        Expect.section("刚暂停就报到的出错停下");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        session.pause();
        Expect.isTrue(waitUntil(() -> engines.at(0).count("pause") == 1), "用户暂停");
        Expect.equal(recorder.failures(), List.of(), "暂停本身不是播放失败");

        engines.at(0).breakDown("The disk could not be read");
        expectOneFailure(recorder, "a.wav", "The disk could not be read");
    }

    /** 引擎在自己的线程上报出错，用户可能刚好抢先一步按了停止 */
    private static void midplayFailureAfterStopIsSilent() {
        Expect.section("停止之后才报到的出错停下");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        session.stop();
        Expect.isTrue(waitUntil(() -> engines.at(0).count("rewind") == 1), "用户停止");

        engines.at(0).breakDown("The disk could not be read");
        sleep(SETTLE_MS);
        Expect.equal(recorder.failures(), List.of(), "用户已经停止，不算播放失败");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");
    }

    /** 同上，抢先一步的是切歌 */
    private static void midplayFailureOfTheOldTrackIsSilent() {
        Expect.section("切歌之后才报到的出错停下");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        session.play("b.wav");                       // 切歌，新的一首卡在装载上
        Expect.isTrue(waitUntil(() -> engines.count() == 2), "新曲目开始装载");
        engines.at(0).breakDown("The disk could not be read");
        gate.countDown();
        Expect.isTrue(waitUntil(() -> engines.at(1).count("play") == 1), "新曲目照常装载完并出声");

        engines.at(0).breakDown("The disk could not be read");
        sleep(SETTLE_MS);
        Expect.equal(recorder.failures(), List.of(), "旧曲目的失败不通知");
        Expect.equal(session.state(), PlaybackState.Playing, "也不能把正在播的这一首打回停止");
        Expect.equal(engines.at(1).count("close"), 0, "更不能关掉正在播的这一条引擎");
    }

    private static void endingNormallyIsNotAFailure() {
        Expect.section("用户操作与正常播完都不是播放失败");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        session.pause();
        Expect.isTrue(waitUntil(() -> engines.at(0).count("pause") == 1), "用户暂停");
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("play") == 2), "续播");
        session.stop();
        Expect.isTrue(waitUntil(() -> engines.at(0).count("rewind") == 1), "用户停止");
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("play") == 3), "再播");
        engines.at(0).finish();                      // 引擎报告：播完了
        Expect.isTrue(waitUntil(() -> session.state() == PlaybackState.Stopped), "曲目播完");

        sleep(SETTLE_MS);
        Expect.equal(recorder.failures(), List.of(), "一次播放失败都不该报");
    }

    private static void pauseDuringLoadDoesNotStartPlaying() {
        Expect.section("装载途中按暂停");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1), "装载开始");

        session.pause();
        Expect.equal(session.state(), PlaybackState.Paused, "装载途中按暂停，状态立刻变成暂停");

        engines.gate = null;
        gate.countDown();
        sleep(SETTLE_MS);
        Expect.equal(engines.at(0).count("play"), 0, "装载完成时已不是播放中，不许出声");
        Expect.equal(session.state(), PlaybackState.Paused, "状态仍是暂停");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("play") == 1), "再按播放才出声");
        Expect.equal(engines.count(), 1, "这一首已经装在手上，不必重新读盘");
    }

    private static void engineFinishingEndsTheSession() {
        Expect.section("曲目播完");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        engines.durationNext = 6_000;
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        engines.at(0).finish();                      // 引擎报告：播完了

        Expect.isTrue(waitUntil(() -> session.state() == PlaybackState.Stopped), "播完回到停止");
        Expect.equal(recorder.lastProgress(), new Progress(0, 6_000), "播完后位置归零，总长留着");
        Expect.equal(engines.at(0).count("close"), 0, "播完不关音频线，留着复用");
        Expect.equal(recorder.failures(), List.of(), "自己播完不是播放失败");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("play") == 2), "播完再播不必重新读盘");
        Expect.equal(engines.count(), 1, "播完再播不重新装载");
    }

    /** 总帧数为 0 的曲目没有内容可循环，引擎开着 Repeat 也会报播完。会话不能以为"在循环就不会播完" */
    private static void engineFinishingEndsTheSessionEvenWithRepeat() {
        Expect.section("开着 Repeat 时引擎报播完");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("empty.wav");
        session.setRepeat(true);
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1
                && engines.at(0).count("repeat=true") > 0), "播起来，Repeat 已传到引擎上");
        engines.at(0).finish();

        Expect.equal(session.state(), PlaybackState.Stopped, "回到停止");
        Expect.isFalse(session.repeat(), "Repeat 随之取消");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报一次");
        Expect.equal(recorder.failures(), List.of(), "没有内容不算播放失败");
    }

    /** 引擎在自己的线程上报播完，用户可能刚好抢先一步切了歌。这里新的一首还在装载 */
    private static void oldTrackFinishingDuringLoadIsIgnored() {
        Expect.section("切歌之后、新曲目装载途中才报到的播完");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        CountDownLatch gate = new CountDownLatch(1);
        engines.gate = gate;
        session.play("b.wav");                       // 切歌，新的一首卡在装载上
        Expect.isTrue(waitUntil(() -> engines.count() == 2), "新曲目开始装载");
        engines.at(0).finish();
        Expect.equal(session.state(), PlaybackState.Playing, "旧曲目播完不能把新曲目打回停止");

        gate.countDown();
        Expect.isTrue(waitUntil(() -> engines.at(1).count("play") == 1), "新曲目照常装载完并出声");
        Expect.equal(engines.at(1).count("close"), 0, "新曲目的引擎不能被当成已取代的关掉");
        Expect.equal(recorder.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
    }

    /** 同上，新的一首已经在播 */
    private static void oldTrackFinishingAfterSwitchIsIgnored() {
        Expect.section("切歌之后、新曲目已经在播才报到的播完");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");
        session.play("b.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2 && engines.at(1).count("play") == 1), "切歌后新曲目出声");
        engines.at(1).setProgress(30_000, 90_000);
        Expect.isTrue(waitUntil(() -> new Progress(30_000, 90_000).equals(recorder.lastProgress())), "新曲目播到中途");

        engines.at(0).finish();
        sleep(SETTLE_MS);
        Expect.equal(session.state(), PlaybackState.Playing, "旧曲目播完不能把新曲目打回停止");
        Expect.equal(recorder.count(PlaybackState.Stopped), 0, "界面从没收到过停止");
        Expect.equal(recorder.lastProgress(), new Progress(30_000, 90_000), "新曲目的进度不被归零");

        engines.at(1).finish();
        Expect.isTrue(waitUntil(() -> session.state() == PlaybackState.Stopped), "新曲目自己播完仍然回到停止");
        Expect.equal(recorder.lastProgress(), new Progress(0, 90_000), "这时进度才归零");
    }

    private static void stopKeepsTheEngine() {
        Expect.section("停止");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        Recorder recorder = new Recorder();
        PlaybackSession session = new PlaybackSession(engines, recorder);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        session.stop();
        Expect.equal(session.state(), PlaybackState.Stopped, "停止后状态为 Stopped");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("rewind") == 1), "停止要回零");
        Expect.equal(engines.at(0).count("close"), 0, "停止不关音频线");

        int before = recorder.progressCount();
        sleep(SETTLE_MS);
        Expect.equal(recorder.progressCount(), before, "停止后进度轮询自行退出");
    }

    private static void resumeDoesNotRewind() {
        Expect.section("暂停后续播");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        session.pause();
        Expect.equal(session.state(), PlaybackState.Paused, "暂停后状态为 Paused");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("pause") == 1), "暂停要落到引擎上");

        int rewinds = engines.at(0).count("rewind");
        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("play") == 2), "续播要出声");
        Expect.equal(engines.at(0).count("rewind"), rewinds, "从暂停续播不许回零（停止≠暂停）");
        Expect.equal(engines.count(), 1, "续播不重新装载");
    }

    private static void togglePlayPause() {
        Expect.section("播放/暂停切换");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.togglePlayPause("a.wav");
        Expect.equal(session.state(), PlaybackState.Playing, "停止态切换 → 播放");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "确实出声了");

        session.togglePlayPause("a.wav");
        Expect.equal(session.state(), PlaybackState.Paused, "播放态切换 → 暂停");

        session.togglePlayPause("a.wav");
        Expect.equal(session.state(), PlaybackState.Playing, "暂停态切换 → 播放");
    }

    private static void repeatClearedWhenPaused() {
        Expect.section("Repeat 只在播放中有效");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        session.setRepeat(true);
        Expect.isTrue(session.repeat(), "播放中可以开 Repeat");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("repeat=true") == 1), "要传到引擎上");

        session.pause();
        Expect.isFalse(session.repeat(), "暂停自动取消 Repeat");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("repeat=false") == 1), "引擎侧也要取消");
    }

    private static void forgetReleasesTheLoadedTrack() {
        Expect.section("放掉手上那一首");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 1 && engines.at(0).count("play") == 1), "先播起来");

        // 曲库变了：同一个路径上的文件可能已经被换掉，缓存里的音频不再作数
        session.forget();
        Expect.equal(session.state(), PlaybackState.Stopped, "放掉后回到停止");
        Expect.isTrue(waitUntil(() -> engines.at(0).count("close") == 1), "放掉要关掉音频线");

        session.play("a.wav");
        Expect.isTrue(waitUntil(() -> engines.count() == 2), "放掉之后再播要重新读盘");
    }

    private static void pauseDoesNothingWhenStopped() {
        Expect.section("停止态按暂停无效果");
        FakeEngine.Factory engines = new FakeEngine.Factory();
        PlaybackSession session = newSession(engines);

        session.pause();
        Expect.equal(session.state(), PlaybackState.Stopped, "停止态按暂停仍然是停止");
        Expect.equal(engines.count(), 0, "停止态按暂停不该去碰引擎");
    }

    // ================= 小工具 =================

    /** 恰好报了一次播放失败，带着这首曲目与这个原因，并且报的时候界面已经收到"停止、进度归零" */
    private static void expectOneFailure(Recorder recorder, String trackPath, String reason) {
        Expect.isTrue(waitUntil(() -> !recorder.failures.isEmpty()), "要报播放失败");
        sleep(SETTLE_MS);
        Expect.equal(recorder.failures(), List.of(new Failure(trackPath, reason, PlaybackState.Stopped, 0)),
                "恰好报一次，带曲目与原因，且排在停止与进度归零之后");
        Expect.equal(recorder.lastState(), PlaybackState.Stopped, "播放失败后停在停止");
    }

    /** 一次播放失败通知，连同它到达时界面最后收到的状态与播放位置 */
    private record Failure(String trackPath, String reason, PlaybackState stateSeen, long positionSeen) {
    }

    /** 记下会话报出来的通知 */
    private static final class Recorder implements PlaybackSession.Observer {

        private final List<PlaybackState> states = Collections.synchronizedList(new ArrayList<>());

        private final List<Progress> progresses = Collections.synchronizedList(new ArrayList<>());

        private final List<Failure> failures = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void stateChanged(PlaybackState state) {
            states.add(state);
        }

        @Override
        public void progressChanged(Progress progress) {
            progresses.add(progress);
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            Progress seen = lastProgress();
            failures.add(new Failure(trackPath, reason, lastState(), seen == null ? -1 : seen.positionMs()));
        }

        List<Failure> failures() {
            synchronized (failures) {
                return List.copyOf(failures);
            }
        }

        PlaybackState lastState() {
            synchronized (states) {
                return states.isEmpty() ? null : states.get(states.size() - 1);
            }
        }

        boolean sawState(PlaybackState state) {
            synchronized (states) {
                return states.contains(state);
            }
        }

        int count(PlaybackState state) {
            synchronized (states) {
                return Collections.frequency(states, state);
            }
        }

        int progressCount() {
            return progresses.size();
        }

        Progress lastProgress() {
            synchronized (progresses) {
                return progresses.isEmpty() ? null : progresses.get(progresses.size() - 1);
            }
        }
    }

    /** 会话的动作是异步的，断言前先等它落地 */
    private static boolean waitUntil(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            sleep(5);
        }
        return condition.getAsBoolean();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
