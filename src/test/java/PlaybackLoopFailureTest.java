import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.SourceDataLine;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * 播放循环失败时的断言：引擎与帧源都是真的，只有输出音频线换成 {@link FakeLine}。
 * 播到中途失败恰好上报一次，用户自己的操作一次也不报，两者撞在一起时也不会多报。
 *
 * 输出设备失效时 write 会怎样没有定论，两种可能都断言：一个字节也不收就返回；一直阻塞，直到有人停线。
 * 后一种目前没有提示，只保证不误报、用户按暂停或停止时叫得出来。两种都没有在真实设备上对照过。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class PlaybackLoopFailureTest {

    /** 输出设备失效时给用户看的原因 */
    private static final String DEVICE_LOST = "The audio output device stopped working";

    /** 跳转断言的目标位置（毫秒）。两首曲目都有两秒以上 */
    private static final long SEEK_MS = 500;

    public static void main(String[] args) throws Exception {
        File wav = SampleTrack.wav(20_000);
        // 都是两秒半左右，比音频线一秒的缓冲长：恰好分三次写完
        for (File track : List.of(wav, SampleTrack.mp3(100))) {
            deviceStopsTakingData(track, false);
            deviceStopsTakingData(track, true);
            deviceNeverTakesData(track);
            deviceBlocks(track, false);
            deviceBlocks(track, true);

            writeThrows(track);
            drainThrows(track);
            sourceThrows(track, new IOException("设备未就绪"));
            sourceThrows(track, new IllegalStateException("内部状态不对"));
            sourceThrows(track, new NoClassDefFoundError("javazoom/jl/decoder/Decoder"));

            for (Operation operation : Operation.values()) {
                operationMeetsFailure(track, operation, "写入返回 0", () -> 0);
                operationMeetsFailure(track, operation, "写入抛异常", () -> {
                    throw new IllegalStateException("线关了");
                });
            }
            failureOutlastsPause(track);

            for (FakeLine.Unspecified unspecified : FakeLine.Unspecified.ALL) pausesLoseNothing(track, unspecified);
            repeatsWholeRounds(track);
        }
        writerOutstaysPause(wav);
        writerOutstaysSeek(wav);
        emptyTrackOnRepeat(SampleTrack.wav(0));

        sessionReportsDeviceLost(wav, false);
        sessionReportsDeviceLost(wav, true);
        sessionReportsUnexpected(wav);
        sessionSurvivesBlockedDevice(wav);
        System.exit(Expect.report(PlaybackLoopFailureTest.class));
    }

    // ================= 没有人打断：恰好上报一次失败 =================

    /** 播到一半，音频线不再收数据，write 返回而不写 */
    private static void deviceStopsTakingData(File track, boolean repeat) throws Exception {
        Expect.section("音频线拒收数据 " + format(track) + (repeat ? "，开着 Repeat" : ""));
        Scene scene = new Scene(track);
        try (scene) {
            scene.engine.setRepeat(repeat);
            scene.playUntilBlockedAt(scene.source.frameCount() / 2);
            int readsBefore = scene.source.reads.get();
            scene.line.refuse();
            scene.line.release();       // 已经收下的照常放完，尾音不该挡着上报
            scene.expectBroken();
            Expect.equal(scene.source.reads.get() - readsBefore, 0, "写不进去之后不再读帧源");
        }
        scene.expectOnlyFailure(DEVICE_LOST);
    }

    /** 第一次写就写不进去 */
    private static void deviceNeverTakesData(File track) throws Exception {
        Expect.section("音频线一开始就拒收 " + format(track));
        Scene scene = new Scene(track);
        try (scene) {
            scene.line.refuse();
            scene.play();
            scene.expectBroken();
        }
        scene.expectOnlyFailure(DEVICE_LOST);
    }

    private static void writeThrows(File track) throws Exception {
        Expect.section("写入抛异常 " + format(track));
        IllegalStateException broken = new IllegalStateException("设备没了");
        Scene scene = new Scene(track);
        try (scene) {
            scene.playUntilBlockedAt(0);
            scene.insteadOfNextWrite(() -> {
                throw broken;
            });
            scene.line.release();
            scene.expectBroken();
        }
        scene.expectOnlyFailure(broken);
    }

    /** 内容都写完了，等尾音时音频线坏了 */
    private static void drainThrows(File track) throws Exception {
        Expect.section("排空尾音抛异常 " + format(track));
        IllegalStateException broken = new IllegalStateException("设备没了");
        Scene scene = new Scene(track);
        try (scene) {
            scene.insteadOfDrain = () -> {
                throw broken;
            };
            scene.play();
            scene.expectBroken();
        }
        scene.expectOnlyFailure(broken);
    }

    /** 第一块照常读出，读第二块时抛 */
    private static void sourceThrows(File track, Throwable broken) throws Exception {
        Expect.section("帧源抛 " + broken.getClass().getSimpleName() + " " + format(track));
        Scene scene = new Scene(track);
        try (scene) {
            scene.source.failAtRead(2, broken);
            scene.play();
            scene.expectBroken();
        }
        scene.expectOnlyFailure(broken);
    }

    // ================= 设备失效而 write 一直阻塞：不误报，叫得出来 =================

    private static void deviceBlocks(File track, boolean repeat) throws Exception {
        Expect.section("写入一直阻塞 " + format(track) + (repeat ? "，开着 Repeat" : ""));
        Scene scene = new Scene(track);
        try (scene) {
            scene.engine.setRepeat(repeat);
            // 此后一直不放行。每次出声都再卡住一次，由不同的操作叫出来
            scene.playUntilBlockedAt(scene.source.frameCount() / 2);
            scene.expectWriterLeaves("暂停", scene.engine::pause);
            scene.playUntilBlocked();
            scene.expectWriterLeaves("跳转", () -> scene.engine.seek(SEEK_MS));
            Expect.isTrue(scene.line.awaitBlocked(), "跳转之后接着出声，又卡住");
            scene.expectWriterLeaves("停止", scene.engine::rewind);
            scene.playUntilBlocked();
            Expect.isTrue(scene.engine.isUsable(), "引擎仍然可用");
            scene.expectWriterLeaves("关闭", scene.engine::close);
        }
        scene.expectNoEvents("始终没有上报任何事件");
    }

    // ================= 用户操作与失败撞在一起：不上报 =================

    /** 让引擎停下的四种操作 */
    private enum Operation {
        暂停 {
            @Override
            void on(StreamingEngine engine) {
                engine.pause();
            }
        },
        停止 {
            @Override
            void on(StreamingEngine engine) {
                engine.rewind();
            }
        },
        跳转 {
            @Override
            void on(StreamingEngine engine) {
                engine.seek(SEEK_MS);
            }
        },
        关闭 {
            @Override
            void on(StreamingEngine engine) {
                engine.close();
            }
        };

        abstract void on(StreamingEngine engine);
    }

    /**
     * 写入刚带着结果回来，播放循环还没来得及处理，用户的操作抢先了一步。
     * 这时分不清是不是停线造成的，按打断算：不上报，手上那一块留着，再出声时补上。
     */
    private static void operationMeetsFailure(File track, Operation operation, String what, IntSupplier outcome) throws Exception {
        Expect.section(operation + "恰好与" + what + " 撞在一起 " + format(track));
        Scene scene = new Scene(track);
        try (scene) {
            scene.playUntilBlockedAt(0);
            scene.insteadOfNextWrite(() -> {
                // 引擎先记下"要停"再停线，所以看到停线时，它一定已经被要求停下
                scene.awaitStop();
                return outcome.getAsInt();
            });
            scene.line.release();
            scene.awaitHookedWrite();
            operation.on(scene.engine);
            if (operation == Operation.关闭) {
                scene.expectNoEvents("不上报任何事件");
                return;
            }
            if (operation != Operation.跳转) {      // 跳转自己会接着出声
                scene.expectNoEvents("不上报任何事件");
                scene.play();
            }
            scene.expectPlaysOutFrom(track, operation == Operation.跳转 ? scene.source.frameForMs(SEEK_MS) : 0);
        }
    }

    /** 上一条的另一半：暂停抢先了，但设备真的坏了，继续时还是写不进去 */
    private static void failureOutlastsPause(File track) throws Exception {
        Expect.section("暂停抢在失效之前，继续时仍写不进去 " + format(track));
        RecordedEvents beforePause = new RecordedEvents();
        Scene scene = new Scene(track);
        try (scene) {
            scene.line.holdAt(0);
            scene.engine.play(beforePause);
            Expect.isTrue(scene.line.awaitBlocked(), "音频线写满，引擎停下来等");
            scene.engine.pause();
            scene.line.refuse();
            scene.play();
            scene.expectBroken();
        }
        Expect.equal(beforePause.failures().size() + beforePause.finishedCount(), 0, "暂停之前的那一次什么也没收到");
        scene.expectOnlyFailure(DEVICE_LOST);
    }

    /**
     * 停线叫不醒 write，暂停等满上限先走了，用户又按了继续，write 这才被打断着回来。
     * 引擎此时已经不是"被要求停下"的状态，但这次写入确实是被打断的。
     */
    private static void writerOutstaysPause(File track) throws Exception {
        Expect.section("暂停等不及播放线程退出 " + format(track));
        writerOutstays(track, 0, scene -> {
            scene.engine.pause();
            scene.play();
        });
    }

    private static void writerOutstaysSeek(File track) throws Exception {
        Expect.section("跳转等不及播放线程退出 " + format(track));
        writerOutstays(track, SEEK_MS, scene -> scene.engine.seek(SEEK_MS));
    }

    private interface Commands {
        void on(Scene scene) throws Exception;
    }

    private static void writerOutstays(File track, long fromMs, Commands commands) throws Exception {
        Scene scene = new Scene(track);
        try (scene) {
            scene.playUntilBlockedAt(0);
            Semaphore given = new Semaphore(0);
            scene.insteadOfNextWrite(() -> {
                given.acquireUninterruptibly();
                return 0;
            });
            scene.line.release();
            scene.awaitHookedWrite();
            commands.on(scene);
            given.release();
            scene.expectPlaysOutFrom(track, scene.source.frameForMs(fromMs));
        }
    }

    // ================= 不该变的 =================

    /** 每次暂停都落在写到一半的时候 */
    private static void pausesLoseNothing(File track, FakeLine.Unspecified unspecified) throws Exception {
        Expect.section("反复暂停继续 " + format(track) + " " + unspecified);
        Scene scene = new Scene(track, new FakeLine(unspecified));
        try (scene) {
            long frames = scene.source.frameCount();
            for (int i = 0; i < 10; i++) {
                scene.playUntilBlockedAt(frames * i / 10);
                scene.expectWriterLeaves("暂停", scene.engine::pause);
            }
            scene.expectNoEvents("暂停不上报任何事件");
            scene.line.release();
            scene.play();
            scene.expectPlaysOutFrom(track, 0);
        }
    }

    private static void repeatsWholeRounds(File track) throws Exception {
        Expect.section("Repeat 三遍后取消 " + format(track));
        byte[] once = SampleTrack.pcm(track);
        Scene scene = new Scene(track);
        try (scene) {
            scene.engine.setRepeat(true);
            scene.playUntilBlockedAt(scene.source.frameCount() * 2 + 10);
            scene.engine.setRepeat(false);
            scene.line.release();
            Expect.isTrue(scene.events.awaitNext(), "本轮播完上报事件");
        }
        Expect.isTrue(Arrays.equals(scene.line.written(), SilentMp3.concat(once, once, once)), "写出的恰好是三遍");
        scene.expectOnlyFinished();
    }

    private static void emptyTrackOnRepeat(File track) throws Exception {
        Expect.section("零长度曲目开着 Repeat");
        Scene scene = new Scene(track);
        try (scene) {
            scene.engine.setRepeat(true);
            scene.play();
            Expect.isTrue(scene.events.awaitNext(), "上报事件");
            Expect.isTrue(scene.engine.isUsable(), "引擎仍然可用");
        }
        Expect.equal(scene.source.reads.get(), 1, "只读一次帧源，不空转");
        scene.expectOnlyFinished();
    }

    // ================= 接上真实的播放会话 =================

    private static void sessionReportsDeviceLost(File track, boolean repeat) throws Exception {
        Expect.section("播放会话：设备失效" + (repeat ? "，开着 Repeat" : ""));
        sessionFails(track, repeat, DEVICE_LOST, scene -> {
            scene.line.refuse();
            scene.line.release();
        });
    }

    private static void sessionReportsUnexpected(File track) throws Exception {
        Expect.section("播放会话：没料到的异常");
        sessionFails(track, false, "The player ran into an unexpected error", scene -> {
            scene.insteadOfNextWrite(() -> {
                throw new IllegalStateException("设备没了");
            });
            scene.line.release();
        });
    }

    private static void sessionFails(File track, boolean repeat, String reason, Consumer<Scene> breakIt)
            throws Exception {
        SessionRig rig = new SessionRig(track);
        Scene broken = rig.playUntilBlocked();
        rig.session.setRepeat(repeat);
        breakIt.accept(broken);

        List<String> seen = rig.awaitNotice("失败 " + track.getPath() + " " + reason);
        if (rig.failures.get() == 0) {      // 上面已经记了一次失败，往下只会空等
            rig.close();
            return;
        }
        int stopped = seen.lastIndexOf("Stopped");
        Expect.isTrue(stopped >= 0 && seen.subList(stopped, seen.size()).contains("归零"), "先回到停止、进度归零，再提示：" + seen);
        Expect.equal(rig.session.state(), PlaybackState.Stopped, "回到停止");
        Expect.isFalse(rig.session.repeat(), "Repeat 随之取消");

        // 引擎命令按序执行：第二次装载时，前一条的关闭已经做完
        Scene next = rig.playUntilBlocked();
        Expect.isTrue(next != broken, "再播一次会重新装载");
        Expect.isFalse(broken.line.isOpen(), "坏掉的那条引擎已经关闭");
        rig.close();
        Expect.equal(rig.failures.get(), 1, "只提示一次");
    }

    private static void sessionSurvivesBlockedDevice(File track) throws Exception {
        Expect.section("播放会话：写入一直阻塞");
        SessionRig rig = new SessionRig(track);
        Scene scene = rig.playUntilBlocked();
        Thread writer = scene.writer;
        rig.session.pause();
        rig.awaitNotice("Paused");
        Expect.isTrue(writer.join(Duration.ofSeconds(FakeLine.WAIT_SECONDS)), "暂停之后播放线程退出");
        Expect.equal(rig.session.state(), PlaybackState.Paused, "停在暂停");

        Expect.isTrue(rig.playUntilBlocked() == scene, "继续时还是同一条引擎");
        writer = scene.writer;
        rig.session.stop();
        rig.awaitNotice("Stopped");
        Expect.isTrue(writer.join(Duration.ofSeconds(FakeLine.WAIT_SECONDS)), "停止之后播放线程退出");
        Expect.equal(rig.session.state(), PlaybackState.Stopped, "回到停止");
        rig.close();
        Expect.equal(rig.failures.get(), 0, "没有提示");
    }

    /** 真实的播放会话接真实的引擎，每次装载的音频线都卡在第 0 帧 */
    private static final class SessionRig implements PlaybackSession.Observer {

        private final File track;

        private final BlockingQueue<Scene> loaded = new LinkedBlockingQueue<>();

        private final BlockingQueue<String> notices = new LinkedBlockingQueue<>();

        final AtomicInteger failures = new AtomicInteger();

        final PlaybackSession session;

        private Scene current;

        SessionRig(File track) {
            this.track = track;
            this.session = new PlaybackSession(this::load, this);
        }

        private AudioEngine load(String trackPath) throws IOException {
            try {
                Scene scene = new Scene(new File(trackPath));
                scene.line.holdAt(0);
                loaded.add(scene);
                return scene.engine;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        /** 按下播放，等引擎卡住。返回正在用的那一条 */
        Scene playUntilBlocked() throws Exception {
            boolean resume = session.state() == PlaybackState.Paused;
            session.play(track.getPath());
            if (!resume) current = loaded.poll(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
            Expect.isTrue(current.line.awaitBlocked(), "音频线写满，引擎停下来等");
            return current;
        }

        /** 等到某一条通知。返回连它在内、还没有等过的全部通知；等满上限则返回等到的那些，并记一次失败 */
        List<String> awaitNotice(String expected) throws InterruptedException {
            List<String> seen = new ArrayList<>();
            String notice;
            do {
                notice = notices.poll(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
                if (notice != null) seen.add(notice);
            } while (notice != null && !notice.equals(expected));
            Expect.equal(notice, expected, "收到通知，之前收到的是 " + seen);
            return seen;
        }

        /** 放掉手上那一条，等它的播放线程退出，之后不会再有新的通知 */
        void close() throws Exception {
            session.forget();
            Expect.isTrue(current.writer.join(Duration.ofSeconds(FakeLine.WAIT_SECONDS)), "关闭之后播放线程退出");
        }

        @Override
        public void stateChanged(PlaybackState state) {
            notices.add(state.name());
        }

        @Override
        public void progressChanged(Progress progress) {
            // 播放中的读数每隔一会儿来一次，这里只关心归零
            if (progress.positionMs() == 0) notices.add("归零");
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            failures.incrementAndGet();
            notices.add("失败 " + trackPath + " " + reason);
        }
    }

    // ================= 小工具 =================

    private static String format(File track) {
        return track.getName().endsWith(".wav") ? "WAV" : "MP3";
    }

    /** 一条真实的引擎，连同它的帧源、替身音频线与上报的事件 */
    private static final class Scene implements AutoCloseable {

        final FakeLine line;

        final ProbedSource source;

        final RecordedEvents events = new RecordedEvents();

        final StreamingEngine engine;

        /** 最近一次写线的线程，也就是播放线程 */
        volatile Thread writer;

        volatile Runnable insteadOfDrain;

        private final AtomicReference<IntSupplier> insteadOfWrite = new AtomicReference<>();

        private final Semaphore hookedWrites = new Semaphore(0);

        private final Semaphore stops = new Semaphore(0);

        Scene(File track) throws Exception {
            this(track, new FakeLine());
        }

        Scene(File track, FakeLine line) throws Exception {
            this.line = line;
            this.source = new ProbedSource(FrameSource.open(track));
            SourceDataLine hooked = (SourceDataLine) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{SourceDataLine.class}, this::onLine);
            this.engine = StreamingEngine.openOn(source, hooked);
        }

        /** 引擎对音频线的每次调用都先经过这里，替身本身办不到的时机在这里制造 */
        private Object onLine(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "write" -> {
                    writer = Thread.currentThread();
                    IntSupplier instead = insteadOfWrite.getAndSet(null);
                    if (instead != null) {
                        hookedWrites.release();
                        return instead.getAsInt();
                    }
                }
                case "drain" -> {
                    if (insteadOfDrain != null) insteadOfDrain.run();
                }
                case "stop" -> stops.release();
                default -> { }
            }
            try {
                return method.invoke(line, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        /** 下一次 write 不碰替身，改为执行这一段，只管一次。阻塞中的那一次不算 */
        void insteadOfNextWrite(IntSupplier action) {
            insteadOfWrite.set(action);
        }

        /** 等到 {@link #insteadOfNextWrite} 的那一次 write 开始 */
        void awaitHookedWrite() throws InterruptedException {
            Expect.isTrue(hookedWrites.tryAcquire(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS), "写到了安排好的那一次");
        }

        /** 等到引擎停线。每次停线只能被等到一次 */
        void awaitStop() {
            try {
                if (!stops.tryAcquire(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("没有等到停线");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        void playUntilBlockedAt(long frame) throws Exception {
            line.holdAt(frame);
            playUntilBlocked();
        }

        /** 出声，事件记在 {@link #events} 里 */
        void play() throws IOException {
            engine.play(events);
        }

        void playUntilBlocked() throws Exception {
            play();
            Expect.isTrue(line.awaitBlocked(), "音频线写满，引擎停下来等");
        }

        /** 播放线程正卡在 write 里，这个操作要能把它叫出来 */
        void expectWriterLeaves(String what, Runnable operation) {
            Thread blocked = writer;
            operation.run();
            Expect.isFalse(blocked.isAlive(), what + "之后播放线程已经退出");
        }

        /** 等到引擎上报，此时它应当已经不能再用 */
        void expectBroken() throws Exception {
            Expect.isTrue(events.awaitNext(), "上报事件");
            Expect.isFalse(engine.isUsable(), "上报之后引擎不再可用");
            try {
                play();
                Expect.isTrue(false, "上报之后再出声要抛异常");
            } catch (UserFacingException e) {
                Expect.equal(e.getMessage(), "The audio output is no longer available", "上报之后再出声的原因");
            }
        }

        // 下面几个数事件的次数，要在播放线程退出之后调用：暂停、停止、关闭都会等它退出

        void expectNoEvents(String what) {
            Expect.equal(events.failures().size() + events.finishedCount(), 0, what);
        }

        void expectOnlyFailure(Throwable cause) {
            Expect.equal(events.failures(), List.of(cause), "播到中途失败恰好上报一次，原因就是那个异常");
            Expect.equal(events.finishedCount(), 0, "不当成自己播完");
        }

        void expectOnlyFailure(String reason) {
            Expect.equal(events.failures().stream().map(Throwable::getMessage).toList(), List.of(reason), "播到中途失败恰好上报一次");
            Expect.isTrue(events.failures().stream().allMatch(UserFacingException.class::isInstance), "原因是写给用户看的");
            Expect.equal(events.finishedCount(), 0, "不当成自己播完");
        }

        void expectOnlyFinished() {
            Expect.equal(events.finishedCount(), 1, "自己播完恰好上报一次");
            Expect.equal(events.failures(), List.of(), "没有上报播到中途失败");
        }

        /** 接着播到末尾，报一次自己播完；最近一次冲刷之后写出的（没有冲刷过就是全部）恰好是从这一帧到末尾。会关闭引擎 */
        void expectPlaysOutFrom(File track, long frame) throws Exception {
            Expect.isTrue(events.awaitNext(), "接着播到末尾");
            byte[] actual = line.writtenSinceFlush();       // 关闭也会冲刷，要在那之前取
            engine.close();
            byte[] all = SampleTrack.pcm(track);
            byte[] expected = Arrays.copyOfRange(all, (int) frame * source.format().getFrameSize(), all.length);
            Expect.isTrue(Arrays.equals(actual, expected), "从第 " + frame + " 帧起写出的内容与帧源逐字节一致，应有 "
                    + expected.length + " 字节，实际 " + actual.length + " 字节");
            expectOnlyFinished();
        }

        @Override
        public void close() {
            engine.close();
        }
    }

    /** 真实的帧源外面包一层：数它被读了几次，并让其中一次失败 */
    private static final class ProbedSource implements FrameSource {

        private final FrameSource real;

        final AtomicInteger reads = new AtomicInteger();

        private int failingRead;

        private Throwable failure;

        ProbedSource(FrameSource real) {
            this.real = real;
        }

        /** 第几次读取（从 1 数起）抛出 failure。要在出声之前调用 */
        void failAtRead(int read, Throwable failure) {
            this.failingRead = read;
            this.failure = failure;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (reads.incrementAndGet() == failingRead) {
                if (failure instanceof IOException e) throw e;
                if (failure instanceof Error e) throw e;
                throw (RuntimeException) failure;
            }
            return real.read(buffer, offset, length);
        }

        @Override
        public AudioFormat format() {
            return real.format();
        }

        @Override
        public long frameCount() {
            return real.frameCount();
        }

        @Override
        public long positionFrame() {
            return real.positionFrame();
        }

        @Override
        public void seekFrame(long frame) {
            real.seekFrame(frame);
        }

        @Override
        public void close() throws IOException {
            real.close();
        }
    }
}
