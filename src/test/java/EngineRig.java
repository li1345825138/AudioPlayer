import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.SourceDataLine;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 引擎断言共用的一套装配：真实的引擎与帧源，接在 {@link FakeLine} 上，一个场景用一套。
 * 仍有两处不从这里装配，直接调用引擎的测试入口，接口变了要一并改：{@link StreamingEngineSeekTest} 里用自造帧源的那一段；
 * {@link ListenerHandoverTest}，它靠改写引擎的字节码工作，牵进来的类越少越好。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
class EngineRig implements AutoCloseable {

    /** 帧源至多被读这么多次，远超任何一个场景的需要。播放循环空转时到此为止，不让它拖住构建或写满内存 */
    private static final int MAX_READS = 1000;

    final KnownTrack track;
    final FakeLine line;
    final FrameSource source;
    final RecordedEvents events = new RecordedEvents();
    final StreamingEngine engine;

    private final AtomicInteger reads = new AtomicInteger();
    private volatile int failingFrom;
    private volatile Throwable readFailure;

    /** 最近一根读帧源或写音频线的线程，也就是最近一根播放线程 */
    volatile Thread player;

    private final AtomicReference<Runnable> beforeNextWrite = new AtomicReference<>();

    EngineRig(KnownTrack track, FakeLine.Unspecified unspecified) throws Exception {
        FakeLine line = new FakeLine(unspecified);
        this(track, line, line);
    }

    /** @param seenByEngine 引擎拿到的音频线：line 本身，或者在它外面又包了一层、最后仍落到它上面的 */
    EngineRig(KnownTrack track, FakeLine line, SourceDataLine seenByEngine) throws Exception {
        this.track = track;
        this.line = line;
        line.beforeWrite(() -> {
            player = Thread.currentThread();
            Runnable action = beforeNextWrite.getAndSet(null);
            if (action != null) action.run();
        });
        this.source = new WatchedSource(FrameSource.open(track.file()));
        this.engine = StreamingEngine.openOn(source, seenByEngine);
    }

    /** 一个场景。中途抛出异常只算这个场景失败，其余的照跑 */
    @FunctionalInterface
    interface Scenario {
        void run(EngineRig rig) throws Exception;
    }

    /** 有播放线程叫不停。引擎每次等它都要等满两秒的上限，剩下的场景全跑下来要好几分钟，不再跑 */
    private static boolean stuck;

    /** 对音频线文档没有说死的每一种可能各跑一遍 */
    static void run(String name, KnownTrack track, Scenario scenario) {
        for (FakeLine.Unspecified unspecified : FakeLine.Unspecified.ALL) {
            if (stuck) return;
            Expect.section(name + "，" + track.name() + "，" + unspecified);
            try (EngineRig rig = new EngineRig(track, unspecified)) {
                scenario.run(rig);
            } catch (Exception e) {
                Expect.equal(e, null, "场景走到最后");
            }
        }
    }

    // ================= 操作 =================

    void play() throws IOException {
        engine.play(events);
    }

    /**
     * 出声，等音频线走到这一帧停住（按音频线的位置计），引擎写满了等在那里。
     * @return 等满上限也没有停住时为 false。停住本身要算一条断言时用它，不算的用 {@link #playTo}
     */
    boolean playsTo(long linePosition) throws Exception {
        return playsTo(linePosition, events);
    }

    /** 同上，这一次出声的事件交给指定的监听者，不记在 {@link #events} 里 */
    boolean playsTo(long linePosition, AudioEngine.Listener listener) throws Exception {
        line.holdAt(linePosition);
        engine.play(listener);
        return line.awaitBlocked();
    }

    /** 出声，等音频线走到这一帧停住。没有停住就抛出，不算断言 */
    void playTo(long linePosition) throws Exception {
        requireHeld(playsTo(linePosition));
    }

    /** 已经在播：放行到这一帧再停住 */
    void advanceTo(long linePosition) throws Exception {
        line.holdAt(linePosition);
        requireHeld(line.awaitBlocked());
    }

    private void requireHeld(boolean held) {
        if (held) return;
        throw new IllegalStateException("引擎没有写满音频线后停下来等：写出 " + line.written().length + " 字节，上报自己播完 "
                + events.finishedCount() + " 次、播到中途失败 " + events.failures().size() + " 次");
    }

    /** 已经在播：放行，等引擎自己停下来上报。开着 Repeat 时不能用，它不会停 */
    void playOut() throws Exception {
        line.release();
        awaitEvent();
    }

    void awaitEvent() throws InterruptedException {
        if (!events.awaitNext()) throw new IllegalStateException("引擎没有上报任何事件");
    }

    /** 引擎下一次写音频线之前，先在播放线程上执行这段代码 */
    void beforeNextWrite(Runnable action) {
        beforeNextWrite.set(action);
    }

    /** 从现在起帧源一读就抛出它 */
    void failReads(Throwable cause) {
        failReadsFrom(1, cause);
    }

    /** 从第几次读取起（从 1 数）帧源一读就抛出它，不管接口有没有声明这一种 */
    void failReadsFrom(int nth, Throwable cause) {
        failingFrom = nth;
        readFailure = cause;
    }

    // ================= 读数与断言 =================

    long positionMs() {
        return engine.progress().positionMs();
    }

    /** 帧源被引擎读了几次 */
    int reads() {
        return reads.get();
    }

    /** 断言播放线程起过，并且已经退出。没有退出就结束整个套件 */
    void expectPlayerExited(String when) {
        boolean exited = player != null && !player.isAlive();
        Expect.isTrue(exited, when + "，播放线程已经退出");
        if (exited) return;
        stuck = true;
        throw new IllegalStateException("播放线程叫不停，后面的场景不再跑");
    }

    /** 断言这条引擎已经不能再用：它自己这样说，再出声也抛出写给用户看的原因 */
    void expectUnusable(String when) throws IOException {
        Expect.isFalse(engine.isUsable(), when + "引擎不再可用");
        try {
            play();
            Expect.isTrue(false, when + "再出声要抛异常");
        } catch (UserFacingException e) {
            Expect.equal(e.getMessage(), "The audio output is no longer available", when + "再出声的原因");
        }
    }

    /** 断言内容逐字节一致。不一致时报出从哪里开始不同，不打印内容 */
    static void expectSame(byte[] actual, byte[] expected, String what) {
        int at = Arrays.mismatch(actual, expected);
        Expect.equal(at < 0 ? "一致" : "从第 " + at + " 字节起不同，应有 " + expected.length + " 字节，实际 "
                + actual.length + " 字节", "一致", what);
    }

    /** 先关闭引擎再数事件：关闭会等播放线程退出，之后不会再有新的 */
    void closeAndExpect(int finished, int failed) {
        engine.close();
        expectPlayerExited("关闭返回时");
        Expect.equal(events.finishedCount(), finished, "上报自己播完的次数");
        Expect.equal(events.failures().size(), failed, "上报播到中途失败的次数");
    }

    @Override
    public void close() {
        engine.close();
    }

    // ================= 曲目 =================

    /**
     * 一首合成曲目，连同不经过引擎读出的整首 PCM。
     * @param name 失败信息里怎么称呼它
     */
    record KnownTrack(String name, File file, AudioFormat audioFormat, byte[] pcm) {

        static KnownTrack wav(int frames) throws IOException {
            return of(SampleTrack.wav(frames));
        }

        static KnownTrack mp3(int mp3Frames) throws IOException {
            return of(SampleTrack.mp3(mp3Frames));
        }

        /** 已经写好的一首，叫什么由扩展名决定 */
        static KnownTrack of(File file) throws IOException {
            String name = file.getName().endsWith(".wav") ? "WAV" : "MP3";
            try (FrameSource source = FrameSource.open(file)) {
                return new KnownTrack(name, file, source.format(), SampleTrack.pcm(file));
            }
        }

        /** 总帧数 */
        int frames() {
            return pcm.length / audioFormat.getFrameSize();
        }

        /** 这么多毫秒是多少帧 */
        long frame(long ms) {
            return Math.round(ms * audioFormat.getFrameRate() / 1000.0);
        }

        /** 这么多帧是多少毫秒 */
        long ms(long frame) {
            return Math.round(frame * 1000.0 / audioFormat.getFrameRate());
        }

        /** 从某一帧到末尾的内容 */
        byte[] from(long frame) {
            return between(frame, frames());
        }

        /** 两帧之间的内容，不含后一帧；超出末尾的部分不算 */
        byte[] between(long from, long to) {
            int frameSize = audioFormat.getFrameSize();
            return Arrays.copyOfRange(pcm, (int) from * frameSize, (int) Math.min(to, frames()) * frameSize);
        }

        /** 整首重复若干遍 */
        byte[] rounds(int rounds) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            for (int i = 0; i < rounds; i++) all.writeBytes(pcm);
            return all.toByteArray();
        }
    }

    // ================= 帧源 =================

    /** 真实的帧源，外加数读取次数、按测试的要求在读取时抛出异常 */
    private final class WatchedSource implements FrameSource {

        private final FrameSource source;

        WatchedSource(FrameSource source) {
            this.source = source;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            player = Thread.currentThread();
            int nth = reads.incrementAndGet();
            if (nth > MAX_READS) throw new IOException("帧源被读了 " + MAX_READS + " 次还没完，播放循环在空转");
            if (readFailure != null && nth >= failingFrom) FakeEngine.<RuntimeException>throwAny(readFailure);
            return source.read(buffer, offset, length);
        }

        @Override
        public AudioFormat format() {
            return source.format();
        }

        @Override
        public long frameCount() {
            return source.frameCount();
        }

        @Override
        public long positionFrame() {
            return source.positionFrame();
        }

        @Override
        public void seekFrame(long frame) {
            source.seekFrame(frame);
        }

        @Override
        public void close() throws IOException {
            source.close();
        }
    }
}
