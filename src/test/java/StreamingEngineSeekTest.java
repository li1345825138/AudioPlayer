import javax.sound.sampled.AudioFormat;
import java.io.File;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 流式播放引擎跳转与回零的断言，以及播放、暂停、跳转之后的进度读数。
 * 引擎与帧源都是真的，只有输出音频线换成 {@link FakeLine}，真实设备上的表现仍靠 Windows 验收清单。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class StreamingEngineSeekTest {

    public static void main(String[] args) throws Exception {
        // 都有两秒多，比音频线一秒的缓冲长，暂停与跳转时总有没播完的
        File wav = SampleTrack.wav(20_000);
        File mp3 = SampleTrack.mp3(100);
        // 冲刷掉的算不算进位置、停着时收不收数据，都可能影响跳转之后的进度，四种都要跑
        for (FakeLine.Unspecified unspecified : FakeLine.Unspecified.ALL) {
            progress("WAV", wav, 2500, unspecified);
            progress("MP3", mp3, 2612, unspecified);
            unreadableAfterSeek("WAV", wav, unspecified);
            unreadableAfterSeek("MP3", mp3, unspecified);
        }
        progressWhileReading();

        System.exit(Expect.report(StreamingEngineSeekTest.class));
    }

    /** 每一步都让音频线停在确定的一帧上再读进度，所以读数是确定的毫秒数 */
    private static void progress(String format, File track, long totalMs, FakeLine.Unspecified unspecified) throws Exception {
        Expect.section("进度读数 " + format + " " + unspecified);
        byte[] whole = SampleTrack.pcm(track);
        FakeLine line = new FakeLine(unspecified);
        RecordedEvents events = new RecordedEvents();
        FrameSource source = FrameSource.open(track);
        StreamingEngine engine = StreamingEngine.openOn(source, line);
        // 四分之一秒的帧数，两种格式都除得尽
        int quarter = (int) source.format().getFrameRate() / 4;
        try {
            Expect.equal(engine.progress(), new Progress(0, totalMs), "没播过时在开头");

            playFor(engine, line, events, quarter * 2);
            Expect.equal(engine.progress(), new Progress(500, totalMs), "播放中");
            engine.pause();
            Expect.equal(engine.progress(), new Progress(500, totalMs), "暂停后停在原处");
            playFor(engine, line, events, quarter);
            Expect.equal(engine.progress(), new Progress(750, totalMs), "继续之后接着走");

            engine.seek(1500);
            Expect.equal(engine.progress(), new Progress(1500, totalMs), "播放中跳转，立刻是新位置");
            playFor(engine, line, events, quarter);
            Expect.equal(engine.progress(), new Progress(1750, totalMs), "跳转之后从新位置接着走");

            engine.pause();
            engine.seek(999_999);
            Expect.equal(engine.progress(), new Progress(totalMs, totalMs), "超出末尾钳到总时长");
            engine.seek(-5);
            Expect.equal(engine.progress(), new Progress(0, totalMs), "负数钳到开头");
            engine.seek(1000);
            engine.seek(250);
            Expect.equal(engine.progress(), new Progress(250, totalMs), "暂停中连续跳转，以最后一次为准");
            playFor(engine, line, events, quarter);
            Expect.equal(engine.progress(), new Progress(500, totalMs), "从最后一次跳到的位置接着走");

            line.release();
            Expect.isTrue(events.awaitNext(), "放行后播完");
            Expect.equal(engine.progress(), new Progress(totalMs, totalMs), "播完时在末尾");
            int target = quarter * source.format().getFrameSize();
            Expect.isTrue(Arrays.equals(line.writtenSinceFlush(), Arrays.copyOfRange(whole, target, whole.length)),
                    "跳转之后写出的，恰好是从最后一次跳到的位置到末尾");

            line.holdAt(line.getLongFramePosition());
            engine.rewind();
            Expect.equal(engine.progress(), new Progress(0, totalMs), "回零之后在开头");
            playFor(engine, line, events, quarter);
            Expect.equal(engine.progress(), new Progress(250, totalMs), "回零之后再播，从开头走起");
            byte[] again = line.writtenSinceFlush();
            Expect.isTrue(again.length > 0 && Arrays.equals(again, Arrays.copyOf(whole, again.length)),
                    "回零之后写出的，从第 0 帧开始");
            engine.setRepeat(true);
            playFor(engine, line, events, source.frameCount());
            Expect.equal(engine.progress(), new Progress(250, totalMs), "Repeat 的第二轮从头算起");
        } finally {
            engine.close();
        }
        Expect.equal(engine.progress(), new Progress(0, totalMs), "关闭之后不再报位置");
        Expect.equal(events.finishedCount(), 1, "自己播完只有放行的那一次");
        Expect.equal(events.failures().size(), 0, "没有上报播到中途失败");
    }

    /** 跳转与回零本身不读盘，也不上报；读不了要等播放循环真的去读，才作为播到中途失败上报，而且只有一次 */
    private static void unreadableAfterSeek(String format, File track, FakeLine.Unspecified unspecified) throws Exception {
        String what = "文件读不了 " + format + " " + unspecified + " ";
        failsOnce(what + "播放中跳转", track, unspecified, (engine, events) -> { }, (engine, events) -> engine.seek(1500));
        failsOnce(what + "暂停中连续跳转", track, unspecified, (engine, events) -> {
            engine.pause();
            engine.seek(1500);
            engine.seek(1000);
        }, StreamingEngine::play);
        failsOnce(what + "回零", track, unspecified, (engine, events) -> engine.rewind(), StreamingEngine::play);
    }

    private interface Operation {
        void on(StreamingEngine engine, RecordedEvents events) throws Exception;
    }

    /**
     * 播到一半文件读不了了，再做两步操作。
     * @param silent 不会让播放循环去读盘、因此什么也不该上报的操作
     * @param reads 让播放循环去读盘的操作
     */
    private static void failsOnce(String what, File track, FakeLine.Unspecified unspecified, Operation silent, Operation reads)
            throws Exception {
        Expect.section(what);
        FakeLine line = new FakeLine(unspecified);
        RecordedEvents events = new RecordedEvents();
        FrameSource source = FrameSource.open(track);
        StreamingEngine engine = StreamingEngine.openOn(source, line);
        try {
            playFor(engine, line, events, 1000);
            source.close();     // 从此读不了：再读这个文件，系统报错
            silent.on(engine, events);
            Expect.equal(events.failures().size(), 0, "还没有去读，不上报");
            reads.on(engine, events);
            Expect.isTrue(events.awaitNext(), "去读的时候上报");
            // 要在关闭之前取：关闭也会冲刷
            Expect.equal(line.writtenSinceFlush().length, 0, "没有写出错位的内容");
        } finally {
            engine.close();
        }
        Expect.equal(events.failures().size(), 1, "播到中途失败恰好上报一次");
        Expect.equal(events.finishedCount(), 0, "没有当成自己播完");
    }

    /** 读盘很慢时，播放循环一直占着引擎的锁。进度条由界面反复来问，不能跟着一起等 */
    private static void progressWhileReading() throws Exception {
        Expect.section("读盘卡住时的进度读数");
        StuckSource source = new StuckSource();
        StreamingEngine engine = StreamingEngine.openOn(source, new FakeLine());
        try {
            engine.seek(1500);
            engine.play(new RecordedEvents());
            Expect.isTrue(source.reading.await(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS), "播放循环卡在读盘里");
            Progress progress = null;
            try {
                progress = CompletableFuture.supplyAsync(engine::progress).get(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (TimeoutException ignored) {
                // 等满了也没有读到，下面的断言会报出来
            }
            Expect.equal(progress, new Progress(1500, 2000), "不必等读盘结束就读得到，而且是跳转之后的位置");
        } finally {
            source.letGo.countDown();
            engine.close();
        }
    }

    /** 两秒长的帧源，读取会卡住，直到测试放行 */
    private static final class StuckSource implements FrameSource {

        final CountDownLatch reading = new CountDownLatch(1);
        final CountDownLatch letGo = new CountDownLatch(1);

        @Override
        public AudioFormat format() {
            return new AudioFormat(8000f, 16, 2, true, false);
        }

        @Override
        public long frameCount() {
            return 16_000;
        }

        @Override
        public long positionFrame() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void seekFrame(long frame) {
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            reading.countDown();
            try {
                letGo.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return -1;
        }

        @Override
        public void close() {
        }
    }

    /** 从音频线现在的位置起再播这么多帧，停在那里 */
    private static void playFor(StreamingEngine engine, FakeLine line, RecordedEvents events, long frames) throws Exception {
        line.holdAt(line.getLongFramePosition() + frames);
        engine.play(events);
        Expect.isTrue(line.awaitBlocked(), "音频线停在指定的一帧上");
    }
}
