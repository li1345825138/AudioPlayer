import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * 跳转与回零时音频线抛出异常：引擎与帧源都是真的，只有输出音频线换成 {@link FakeLine}，再让指定的调用抛异常。
 *
 * 这些调用在下命令的线程上，不在播放循环里，所以失败由命令自己抛给调用方，不经监听者上报；
 * 之后引擎不可再用，与播放循环上报失败之后一致（见 {@link PlaybackLoopFailureTest}）。
 * 播放会话接住之后怎么收尾，全部情形在 {@link CommandFailureTest}，这里只接上真实的引擎各走一遍。
 *
 * JDK 自带的音频线在这些地方不抛异常，没有在真实设备上对照过。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EngineCommandFailureTest {

    /** 音频线卡在这一帧，曲目播到一半 */
    private static final int HELD_AT = 4_000;

    private static final long SEEK_MS = 500;

    private static final Command SEEK = new Command("跳转", engine -> engine.seek(SEEK_MS));

    private static final Command REWIND = new Command("回零", StreamingEngine::rewind);

    public static void main(String[] args) throws Exception {
        EngineRig.KnownTrack wav = EngineRig.KnownTrack.wav(20_000);
        for (EngineRig.KnownTrack track : List.of(wav, EngineRig.KnownTrack.mp3(100))) {
            // 只有跳转会重新启动音频线，回零停下就不再出声
            whilePlaying(track, SEEK, "start");
            for (Command command : List.of(SEEK, REWIND)) {
                whilePlaying(track, command, "stop");
                whilePlaying(track, command, "flush");
                whilePaused(track, command, "flush");
            }
        }
        sessionReportsSeekFailure(wav);
        sessionStaysSilentWhenStopFails(wav);
        System.exit(Expect.report(EngineCommandFailureTest.class));
    }

    private record Command(String label, Consumer<StreamingEngine> action) {
    }

    private static void whilePlaying(EngineRig.KnownTrack track, Command command, String broken) throws Exception {
        Expect.section("播放中" + command.label() + "，音频线的 " + broken + " 抛异常，" + track.name());
        try (HookedRig rig = new HookedRig(track)) {
            rig.playTo(HELD_AT);
            expectBreaksEngine(rig, command, broken);
        }
    }

    private static void whilePaused(EngineRig.KnownTrack track, Command command, String broken) throws Exception {
        Expect.section("暂停中" + command.label() + "，音频线的 " + broken + " 抛异常，" + track.name());
        try (HookedRig rig = new HookedRig(track)) {
            rig.playTo(HELD_AT);
            rig.engine.pause();
            expectBreaksEngine(rig, command, broken);
        }
    }

    // ================= 接上真实的播放会话 =================

    private static void sessionReportsSeekFailure(EngineRig.KnownTrack track) throws Exception {
        Expect.section("播放会话：跳转时音频线启动不了");
        RecordedNotices notices = new RecordedNotices();
        SessionRig rig = new SessionRig(track, HELD_AT, notices);
        HookedRig broken = playUntilHeld(rig);
        breakLine(broken, "start");
        rig.session.seek(SEEK_MS);
        Expect.isTrue(Await.until(() -> !broken.line.isOpen()), "坏掉的那条引擎被关掉");
        Expect.equal(notices.failuresInContext(), List.of(new RecordedNotices.Failure(track.file().getPath(),
                "The player ran into an unexpected error", PlaybackState.Stopped, 0)), "恰好提示一次，在回到停止、进度归零之后");
        Expect.equal(rig.session.state(), PlaybackState.Stopped, "回到停止");

        Expect.isTrue(playUntilHeld(rig) != broken, "再播一次会重新装载");
        Expect.equal(rig.session.state(), PlaybackState.Playing, "照常播放");
        rig.session.forget();
        Expect.equal(notices.failures().size(), 1, "只提示一次");
    }

    private static void sessionStaysSilentWhenStopFails(EngineRig.KnownTrack track) throws Exception {
        Expect.section("播放会话：停止时音频线抛异常");
        RecordedNotices notices = new RecordedNotices();
        SessionRig rig = new SessionRig(track, HELD_AT, notices);
        HookedRig broken = playUntilHeld(rig);
        breakLine(broken, "flush");
        rig.session.stop();
        // 引擎把自己标成不可用早于会话收尾，要等到会话真的把它关掉
        Expect.isTrue(Await.until(() -> !broken.line.isOpen()), "这条引擎被丢弃，音频线已经关闭");
        Expect.equal(rig.session.state(), PlaybackState.Stopped, "状态是停止");
        Expect.equal(notices.count(PlaybackState.Stopped), 1, "停止只报用户按下的那一次");

        Expect.isTrue(playUntilHeld(rig) != broken, "再播一次会重新装载");
        Expect.equal(rig.session.state(), PlaybackState.Playing, "照常播放");
        rig.session.forget();
        Expect.equal(notices.failures(), List.of(), "没有提示");
        Expect.equal(eventCount(broken), 0, "引擎没有上报任何事件");
    }

    /** 从停止播起来，等引擎写满音频线停在那里。返回新装载的那一条 */
    private static HookedRig playUntilHeld(SessionRig rig) throws Exception {
        HookedRig playing = rig.play();
        if (!playing.line.awaitBlocked()) throw new IllegalStateException("没有播起来");
        return playing;
    }

    // ================= 小工具 =================

    /** 引擎下一次对音频线做这种调用时抛出异常。返回要抛的那一个 */
    private static RuntimeException breakLine(HookedRig rig, String call) {
        RuntimeException failure = new IllegalStateException("音频线的 " + call + " 失败");
        rig.hooked.breakNext(call, failure);
        return failure;
    }

    /** 命令把异常原样抛给调用方；之后引擎不可再用，也不再上报任何事件 */
    private static void expectBreaksEngine(HookedRig rig, Command command, String call) throws Exception {
        RuntimeException failure = breakLine(rig, call);
        try {
            command.action().accept(rig.engine);
            Expect.isTrue(false, "异常要抛给调用方");
        } catch (RuntimeException e) {
            Expect.isTrue(e == failure, "抛给调用方的就是那个异常，实际 " + e);
        }
        rig.expectUnusable("");
        rig.line.release();     // 停线本身失败时，播放线程还在写，放它走完手上这一块
        Expect.isTrue(rig.player.join(Duration.ofSeconds(FakeLine.WAIT_SECONDS)), "播放线程退出");
        rig.engine.close();
        Expect.isFalse(rig.line.isOpen(), "音频线已经关闭");
        Expect.equal(eventCount(rig), 0, "没有上报任何事件");
    }

    /** 引擎上报过几次事件，不分哪一种。播放线程退出之后才数得准 */
    private static int eventCount(EngineRig rig) {
        return rig.events.finishedCount() + rig.events.failures().size();
    }
}
