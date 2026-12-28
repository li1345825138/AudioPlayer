import javax.sound.sampled.LineUnavailableException;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 流式播放引擎把事件交给谁：每次出声传入的监听者只收到这一次的事件，恰好一次。
 * 引擎与帧源都是真的，只有输出音频线换成 {@link FakeLine}；最后一组再接上真实的播放会话。
 *
 * 暂停、跳转与回零牵涉到文档没有说死的行为，所以对 {@link FakeLine.Unspecified#ALL} 各跑一遍。
 * 判定播完与取出监听者之间的竞态另见 {@link ListenerHandoverTest}。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EngineListenerTest {

    public static void main(String[] args) throws Exception {
        File wav = SampleTrack.wav(20_000);
        File mp3 = SampleTrack.mp3(100);
        for (FakeLine.Unspecified unspecified : FakeLine.Unspecified.ALL) {
            for (File track : List.of(wav, mp3)) {
                String variant = (track == wav ? "WAV " : "MP3 ") + unspecified;
                eachPlayReportsToItsOwnListener(variant, track, new FakeLine(unspecified));
                resumedPlayReportsToTheNewListener(variant, track, new FakeLine(unspecified));
                seekKeepsTheListener(variant, track, new FakeLine(unspecified));
            }
            failureGoesToTheCurrentListener("WAV " + unspecified, SampleTrack.wav(20_000), new FakeLine(unspecified));
            sessionIgnoresTheEarlierRun("WAV " + unspecified, wav, new FakeLine(unspecified));
        }

        System.exit(Expect.report(EngineListenerTest.class));
    }

    private static void eachPlayReportsToItsOwnListener(String variant, File track, FakeLine line) throws Exception {
        Expect.section("播完、回零后再播一遍，" + variant);
        RecordedEvents first = new RecordedEvents();
        RecordedEvents second = new RecordedEvents();
        StreamingEngine engine = StreamingEngine.openOn(FrameSource.open(track), line);
        try {
            engine.play(first);
            Expect.isTrue(first.awaitNext(), "前一次播完，报给前一次的监听者");
            engine.rewind();
            engine.play(second);
            Expect.isTrue(second.awaitNext(), "后一次播完，报给后一次的监听者");
        } finally {
            engine.close();
        }
        expectFinishedOnce(first, "前一次");
        expectFinishedOnce(second, "后一次");
    }

    private static void resumedPlayReportsToTheNewListener(String variant, File track, FakeLine line) throws Exception {
        Expect.section("暂停后继续，" + variant);
        RecordedEvents beforePause = new RecordedEvents();
        RecordedEvents afterPause = new RecordedEvents();
        FrameSource source = FrameSource.open(track);
        StreamingEngine engine = StreamingEngine.openOn(source, line);
        try {
            line.holdAt(source.frameCount() / 2);
            engine.play(beforePause);
            Expect.isTrue(line.awaitBlocked(), "播到一半");
            engine.pause();
            line.release();
            engine.play(afterPause);
            Expect.isTrue(afterPause.awaitNext(), "播完报给继续时传入的监听者");
        } finally {
            engine.close();
        }
        expectNothing(beforePause, "暂停之前的那一次");
        expectFinishedOnce(afterPause, "继续的那一次");
    }

    private static void seekKeepsTheListener(String variant, File track, FakeLine line) throws Exception {
        Expect.section("跳转后播完，回零再播，" + variant);
        RecordedEvents first = new RecordedEvents();
        RecordedEvents second = new RecordedEvents();
        FrameSource source = FrameSource.open(track);
        StreamingEngine engine = StreamingEngine.openOn(source, line);
        try {
            line.holdAt(source.frameCount() / 4);
            engine.play(first);
            Expect.isTrue(line.awaitBlocked(), "播到四分之一");
            engine.seek(source.durationMs() / 2);
            line.release();
            Expect.isTrue(first.awaitNext(), "跳转不换监听者，播完仍报给这一次的");

            line.holdAt(line.getLongFramePosition() + source.frameCount() / 4);
            engine.rewind();
            engine.play(second);
            Expect.isTrue(line.awaitBlocked(), "回零后再播到四分之一");
            engine.rewind();
            line.release();
        } finally {
            engine.close();
        }
        expectFinishedOnce(first, "跳转过的那一次");
        expectNothing(second, "播到一半被回零的那一次");
    }

    private static void failureGoesToTheCurrentListener(String variant, File track, FakeLine line) throws Exception {
        Expect.section("后一次播到中途读不下去，" + variant);
        RecordedEvents first = new RecordedEvents();
        RecordedEvents second = new RecordedEvents();
        StreamingEngine engine = StreamingEngine.openOn(FrameSource.open(track), line);
        try {
            engine.play(first);
            Expect.isTrue(first.awaitNext(), "前一次播完");
            try (FileChannel file = FileChannel.open(track.toPath(), StandardOpenOption.WRITE)) {
                file.truncate(file.size() / 2);
            }
            engine.rewind();
            engine.play(second);
            Expect.isTrue(second.awaitNext(), "后一次停下，报给后一次的监听者");
        } finally {
            engine.close();
        }
        expectFinishedOnce(first, "前一次");
        Expect.equal(second.failures().size(), 1, "后一次的失败恰好报一次");
        Expect.equal(second.finishedCount(), 0, "后一次没有报自己播完");
    }

    /** 引擎已经判定播完、还没报到会话的那一刻，用户接连按了停止和播放。卡住的只是上报，其余都按真实的先后发生 */
    private static void sessionIgnoresTheEarlierRun(String variant, File track, FakeLine line) throws Exception {
        Expect.section("接上播放会话，前一遍迟到的播完，" + variant);
        LateReport late = new LateReport();
        Notices notices = new Notices();
        PlaybackSession session = new PlaybackSession(path -> late.holdReportsOf(openOn(line, path)), notices);

        session.play(track.getPath());
        Expect.isTrue(await(late.decided), "前一遍播完，正要上报");
        line.holdAt(line.getLongFramePosition() + 5_000);   // 后一遍播到四分之一就停住
        session.stop();
        session.play(track.getPath());
        late.letThrough.countDown();
        Expect.isTrue(await(late.delivered), "停止并重播之后，前一遍的播完才报到会话");

        Expect.isTrue(line.awaitBlocked(), "引擎仍在出声");
        Expect.equal(session.state(), PlaybackState.Playing, "会话也仍是播放中，与引擎一致");

        line.release();
        Expect.isTrue(await(notices.stoppedTwice), "后一遍自己播完，回到停止");
        Expect.equal(notices.states, List.of(PlaybackState.Playing, PlaybackState.Stopped,
                PlaybackState.Playing, PlaybackState.Stopped), "停止只报了用户按下的与后一遍播完的");
        Expect.isTrue(Arrays.equals(line.writtenSinceFlush(), SampleTrack.pcm(track)), "后一遍从头到尾完整写出");
        Expect.equal(notices.failures, List.of(), "没有播放失败提示");
        session.forget();
    }

    // ================= 小工具 =================

    private static StreamingEngine openOn(FakeLine line, String trackPath) throws IOException {
        try {
            return StreamingEngine.openOn(FrameSource.open(new File(trackPath)), line);
        } catch (LineUnavailableException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 把引擎的"自己播完"卡在上报途中：引擎已经判定，会话还没收到 */
    private static final class LateReport {

        private final CountDownLatch decided = new CountDownLatch(1);

        private final CountDownLatch letThrough = new CountDownLatch(1);

        private final CountDownLatch delivered = new CountDownLatch(1);

        /** 原样转发给真实的引擎，只在出声时把监听者包一层 */
        AudioEngine holdReportsOf(AudioEngine engine) {
            return (AudioEngine) Proxy.newProxyInstance(AudioEngine.class.getClassLoader(),
                    new Class<?>[]{AudioEngine.class}, (proxy, method, args) -> {
                        if (method.getName().equals("play")) args[0] = held((AudioEngine.Listener) args[0]);
                        try {
                            return method.invoke(engine, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        private AudioEngine.Listener held(AudioEngine.Listener listener) {
            return new AudioEngine.Listener() {
                @Override
                public void finished() {
                    decided.countDown();
                    try {
                        await(letThrough);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    listener.finished();
                    delivered.countDown();
                }

                @Override
                public void failed(Throwable cause) {
                    listener.failed(cause);
                }
            };
        }
    }

    private static final class Notices implements PlaybackSession.Observer {

        private final List<PlaybackState> states = new CopyOnWriteArrayList<>();

        private final List<String> failures = new CopyOnWriteArrayList<>();

        private final CountDownLatch stoppedTwice = new CountDownLatch(2);

        @Override
        public void stateChanged(PlaybackState state) {
            states.add(state);
            if (state == PlaybackState.Stopped) stoppedTwice.countDown();
        }

        @Override
        public void progressChanged(Progress progress) {
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            failures.add(reason);
        }
    }

    private static boolean await(CountDownLatch latch) throws InterruptedException {
        return latch.await(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static void expectFinishedOnce(RecordedEvents events, String which) {
        Expect.equal(events.finishedCount(), 1, which + "的播完恰好报一次");
        Expect.equal(events.failures().size(), 0, which + "没有报播到中途失败");
    }

    private static void expectNothing(RecordedEvents events, String which) {
        Expect.equal(events.finishedCount() + events.failures().size(), 0, which + "什么都没有报");
    }
}
