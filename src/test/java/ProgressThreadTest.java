import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 播放会话定时读取进度的那根线程（进度线程）的行为测试：
 * 一次播放结束之后，它读到的旧位置不能再到达；读不出进度不能让进度条无声停住。
 *
 * 这些时机都只有一瞬间，所以不靠多跑几轮去碰，而是用 {@link Hold} 把进度线程拦在要考察的那一步，
 * 等用户的动作做完，或者正等着它，再放行。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class ProgressThreadTest {

    private static final String FAIL_FOR_LOG = "fail-for-log";

    private static final String UNEXPECTED = "The player ran into an unexpected error";

    /** 引擎停在这里不走，这一次播放报出来的就一直是它 */
    private static final Progress OLD = new Progress(30_000, 90_000);

    private static final Progress ZERO = new Progress(0, 90_000);

    /** @param args 不带参数时跑全部断言；带 {@link #FAIL_FOR_LOG} 时只制造一次失败，供 {@link #originalIsLogged} 另起的 JVM 用 */
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals(FAIL_FOR_LOG)) {
            failingToReadEndsThePlayback(new IllegalStateException("Line went away"), UNEXPECTED, false);
            System.exit(0);
        }
        for (Step step : Step.values()) {
            for (Ending ending : Ending.values()) oldPositionNeverFollowsTheEnd(step, ending);
        }
        pausingKeepsThePosition();
        reportsEveryReadingAtTheSamePace();
        failingToReadEndsThePlayback(new IllegalStateException("Line went away"), UNEXPECTED, false);
        failingToReadEndsThePlayback(new IllegalStateException("Line went away"), UNEXPECTED, true);
        failingToReadEndsThePlayback(new IOException("设备未就绪"),
                "The file could not be read: the system reported an error", false);
        failingToReadEndsThePlayback(new UserFacingException("The audio output is gone"), "The audio output is gone", false);
        for (Ending ending : Ending.values()) supersededReadFailureIsSilent(ending);
        originalIsLogged();

        System.exit(Expect.report(ProgressThreadTest.class));
    }

    /** 这一次播放结束的时候，进度线程可能走到任何一步 */
    private static void oldPositionNeverFollowsTheEnd(Step step, Ending ending) {
        Expect.section("进度线程" + step + "，这时" + ending);
        Hold hold = new Hold();
        Playback playback = new Playback(progress -> {
            if (step != Step.READING && progress.equals(OLD)) hold.stay();
        });
        if (step == Step.READING) playback.engine.duringProgress(hold::stay);
        Expect.isTrue(hold.reached(), "进度线程走到了这一步");
        if (step == Step.SLEEPING) {
            hold.release();
            Expect.isTrue(Await.until(() -> OLD.equals(playback.recorder.lastProgress())), "旧位置已经报完");
        }

        Thread action = Thread.ofPlatform().start(() -> ending.happen(playback));
        Expect.isTrue(Await.until(() -> action.getState() == Thread.State.TERMINATED
                || action.getState() == Thread.State.BLOCKED), "动作已经做完，或者正等着进度线程先报完");
        hold.release();
        Expect.isTrue(ends(action), "动作做完");
        Expect.isTrue(ends(hold.held), "进度线程随之结束");

        Expect.isFalse(playback.recorder.progressesSinceLastState().contains(OLD), "状态变了之后，旧位置不再到达");
        if (ending.stops) Expect.equal(playback.recorder.lastProgress(), ZERO, "最后一次进度是归零");
        Expect.equal(playback.session.progress().positionMs(), 0L, "这时去问会话，位置也是 0");
        playback.nextTrack.countDown();
    }

    /** 暂停不是结束：同一次播放还在，位置要留着 */
    private static void pausingKeepsThePosition() {
        Expect.section("暂停");
        Playback playback = new Playback(progress -> { });
        // 每读一次记下是哪根线程
        List<Thread> readers = Collections.synchronizedList(new ArrayList<>());
        playback.engine.duringProgress(() -> readers.add(Thread.currentThread()));
        Expect.isTrue(Await.until(() -> OLD.equals(playback.recorder.lastProgress())), "播到中途");

        playback.session.pause();
        int before = readers.size();
        // 第三次读取开始时，前两次一定已经报完
        Expect.isTrue(Await.until(() -> readers.size() >= before + 3), "暂停之后仍在读进度");
        List<Progress> whilePaused = playback.recorder.progressesSinceLastState();
        Expect.isTrue(whilePaused.size() >= 2 && whilePaused.stream().allMatch(OLD::equals),
                "进度停在暂停的位置，不归零也不变动，实际是：" + whilePaused);
        Expect.equal(playback.session.state(), PlaybackState.Paused, "仍是暂停");

        // 继续之后的读取都先卡着，问到的只能是会话自己留着的
        CountDownLatch resumed = new CountDownLatch(1);
        playback.engine.duringProgress(() -> Hold.await(resumed));
        playback.session.play("a.wav");
        Expect.equal(playback.session.progress(), OLD, "继续的那一刻去问会话，位置还是暂停时的");
        resumed.countDown();
        Expect.isTrue(ends(readers.getFirst()), "继续之后，暂停之前的那根进度线程结束");
        Expect.isTrue(Await.until(() -> !playback.recorder.progressesSinceLastState().isEmpty()), "继续之后照常报进度");
        Expect.isTrue(playback.recorder.progressesSinceLastState().stream().allMatch(OLD::equals), "从暂停的位置接着走");
        playback.session.stop();
    }

    private static void reportsEveryReadingAtTheSamePace() {
        Expect.section("正常播放");
        Playback playback = new Playback(progress -> { });
        List<Long> readAt = Collections.synchronizedList(new ArrayList<>());
        long[] position = {40_000};
        playback.engine.setProgress(position[0], 90_000);
        // 每读一次就往前走一点：报漏、报重或者颠倒都看得出来
        playback.engine.duringProgress(() -> {
            readAt.add(System.nanoTime());
            position[0] += 200;
            playback.engine.setProgress(position[0], 90_000);
        });
        Expect.isTrue(Await.until(() -> readAt.size() >= 7), "一直在读");
        playback.session.stop();

        List<Long> reported = playback.reported.stream().map(Progress::positionMs)
                .dropWhile(ms -> ms <= 40_000).limit(5).toList();
        Expect.equal(reported, List.of(40_200L, 40_400L, 40_600L, 40_800L, 41_000L), "读到什么报什么，一次不漏");
        List<Long> gapsMs = new ArrayList<>();
        for (int i = 1; i < 7; i++) gapsMs.add((readAt.get(i) - readAt.get(i - 1)) / 1_000_000);
        long shortest = Collections.min(gapsMs);
        Expect.isTrue(shortest >= 190 && shortest < 400, "间隔 200 毫秒，实际是：" + gapsMs);
    }

    /** 声音还在、进度条却停住不走，用户无从知道出了什么事。所以按播放失败收尾 */
    private static void failingToReadEndsThePlayback(Throwable cause, String reason, boolean paused) {
        Expect.section((paused ? "暂停中" : "播放中") + "读不出进度：" + cause);
        Playback playback = new Playback(progress -> { });
        RecordedNotices recorder = playback.recorder;
        Expect.isTrue(Await.until(() -> OLD.equals(recorder.lastProgress())), "播到中途");
        if (paused) playback.session.pause();

        Hold hold = new Hold();
        hold.release();
        playback.engine.duringProgress(() -> {
            hold.stay();
            FakeEngine.<RuntimeException>throwAny(cause);
        });
        Expect.isTrue(hold.reached() && ends(hold.held), "进度线程随之结束");
        Expect.equal(recorder.failuresInContext(),
                List.of(new RecordedNotices.Failure("a.wav", reason, PlaybackState.Stopped, 0)),
                "提示恰好一次，排在回到停止与归零之后");
        Expect.equal(playback.session.state(), PlaybackState.Stopped, "回到停止");
        Expect.equal(recorder.count(PlaybackState.Stopped), 1, "停止只报一次");
        Expect.equal(recorder.progressesSinceLastState(), List.of(ZERO), "进度归零");
        Expect.isTrue(Await.until(() -> playback.engine.count("close") == 1), "这条引擎关掉，不留在手上");

        playback.nextTrack.countDown();
        playback.session.play("a.wav");
        Expect.isTrue(Await.until(() -> playback.engines.count() == 2 && playback.engines.at(1).count("play") == 1),
                "再播时重新装载并出声");
        playback.session.stop();
    }

    /** 已被取代的那一次播放，读进度读到一半才抛出：收尾早已做过，也不能算到现在这一次头上 */
    private static void supersededReadFailureIsSilent(Ending ending) {
        Expect.section("已经" + ending + "，之前那一次才读不出进度");
        Playback playback = new Playback(progress -> { });
        Hold hold = new Hold();
        playback.engine.duringProgress(() -> {
            if (hold.stay()) throw new IllegalStateException("Line went away");
        });
        Expect.isTrue(hold.reached(), "读到一半");
        playback.nextTrack.countDown();
        ending.happen(playback);
        FakeEngine current = ending.current(playback);
        List<String> failures = playback.recorder.failures();
        int stops = playback.recorder.count(PlaybackState.Stopped);
        PlaybackState state = playback.session.state();
        hold.release();

        Expect.isTrue(ends(hold.held), "那根进度线程结束");
        Expect.equal(playback.recorder.failures(), failures, "不因此产生提示");
        Expect.equal(playback.recorder.count(PlaybackState.Stopped), stops, "也不再报一次停止");
        Expect.equal(playback.session.state(), state, "状态不变");
        if (current == null) return;
        int reported = playback.recorder.progressCount();
        Expect.isTrue(Await.until(() -> playback.recorder.progressCount() >= reported + 2), "现在这一次照常报进度");
        Expect.equal(current.count("close"), 0, "它的引擎没有被关掉");
        playback.session.stop();
    }

    /** 提示里只有一句通用的说明，到底为什么读不出要能从日志里查 */
    private static void originalIsLogged() throws Exception {
        Expect.section("诊断日志");
        String log = DiagnosticJvm.run(ProgressThreadTest.class, FAIL_FOR_LOG);
        Expect.isTrue(log.contains("java.lang.IllegalStateException: Line went away"), "留下类型与原文，输出：" + log);
    }

    // ================= 小工具 =================

    /** 进度线程每一轮的三步 */
    private enum Step {
        READING("已经读到旧位置、还没确认要不要报"),
        REPORTING("已经确认要报、旧位置还没到达"),
        SLEEPING("报完旧位置、正等着下一次");

        private final String label;

        Step(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** 一次播放怎么结束的 */
    private enum Ending {
        STOP("按了停止", true) {
            @Override
            void happen(Playback playback) {
                playback.session.stop();
            }
        },
        SWITCH("切到了另一首", false) {
            @Override
            void happen(Playback playback) {
                playback.session.play("b.wav");
            }

            @Override
            FakeEngine current(Playback playback) {
                Expect.isTrue(Await.until(() -> playback.engines.count() == 2
                        && playback.engines.at(1).count("play") == 1), "另一首已经出声");
                return playback.engines.at(1);
            }
        },
        /** 曲库里只有一首时，切歌切到的还是它，用的也是同一条引擎 */
        REPLAY("从头重播了同一首", false) {
            @Override
            void happen(Playback playback) {
                playback.session.play("a.wav");
            }

            @Override
            FakeEngine current(Playback playback) {
                Expect.isTrue(Await.until(() -> playback.engine.count("play") == 2), "同一首重新出声");
                return playback.engine;
            }
        },
        FINISH("曲目播完了", true) {
            @Override
            void happen(Playback playback) {
                playback.engine.finish();
            }
        },
        FAIL("播到中途失败了", true) {
            @Override
            void happen(Playback playback) {
                playback.engine.breakDown("The disk could not be read");
            }
        };

        private final String label;

        /** 结束之后是不是回到停止 */
        private final boolean stops;

        Ending(String label, boolean stops) {
            this.label = label;
            this.stops = stops;
        }

        abstract void happen(Playback playback);

        /** 接下来在播的那一条引擎，等到它出声。回到停止的没有，为 null */
        FakeEngine current(Playback playback) {
            return null;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** 正在播的一首，引擎停在 {@link #OLD}；再装载别的会先卡住，直到 {@link #nextTrack} 放行 */
    private static final class Playback implements PlaybackSession.Observer {

        private final RecordedNotices recorder = new RecordedNotices();

        /** 到达过的全部进度 */
        private final List<Progress> reported = Collections.synchronizedList(new ArrayList<>());

        private final FakeEngine.Factory engines = new FakeEngine.Factory();

        private final CountDownLatch nextTrack = new CountDownLatch(1);

        private final Consumer<Progress> atTheDoor;

        private final PlaybackSession session;

        private final FakeEngine engine;

        /** @param atTheDoor 会话已经决定报这个进度、它还没有到达的时候要做的事 */
        private Playback(Consumer<Progress> atTheDoor) {
            this.atTheDoor = atTheDoor;
            engines.durationNext = OLD.durationMs();
            session = engines.startPlaying("a.wav", this);
            engines.gate = nextTrack;
            engine = engines.at(0);
            engine.setProgress(OLD.positionMs(), OLD.durationMs());
        }

        @Override
        public void stateChanged(PlaybackState state) {
            recorder.stateChanged(state);
        }

        @Override
        public void progressChanged(Progress progress) {
            atTheDoor.accept(progress);
            reported.add(progress);
            recorder.progressChanged(progress);
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            recorder.playbackFailed(trackPath, reason);
        }
    }

    /** 拦住头一个走到这里的线程，直到放行；后来的不拦 */
    private static final class Hold {

        private final CountDownLatch reached = new CountDownLatch(1);

        private final CountDownLatch released = new CountDownLatch(1);

        private volatile Thread held;

        /** 返回 true 表示这一次就是被拦下的那一次 */
        private synchronized boolean first() {
            if (held != null) return false;
            held = Thread.currentThread();
            return true;
        }

        private boolean stay() {
            if (!first()) return false;
            reached.countDown();
            await(released);
            return true;
        }

        private boolean reached() {
            return await(reached);
        }

        private void release() {
            released.countDown();
        }

        private static boolean await(CountDownLatch latch) {
            try {
                return latch.await(Await.LIMIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** 等这根线程结束，等满上限仍没有结束则返回 false */
    private static boolean ends(Thread thread) {
        return thread != null && Await.until(() -> !thread.isAlive());
    }
}
