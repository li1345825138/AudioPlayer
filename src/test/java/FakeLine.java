import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Control;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineListener;
import javax.sound.sampled.SourceDataLine;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 内存里的输出音频线，让真实的流式播放引擎在没有音频设备的机器上跑起来。
 *
 * 只模拟 {@link SourceDataLine} 文档写明的行为：写满即阻塞；停线、冲刷、关闭让阻塞中的 write 提前返回，
 * 返回值是已经写入的字节数；位置按已渲染的帧数累加。
 *
 * 渲染不花时间：线在跑，缓冲里有多少就立刻渲染多少，所以平时写不满。要让它写满、停在某一帧，用 {@link #holdAt}，
 * 再用 {@link #awaitBlocked} 等引擎真的停在那里，时机因此由测试决定，不靠睡一段时间去碰。
 * 开着 Repeat 时必须先 holdAt，否则引擎会一直写下去，直到内存用完。
 *
 * 文档没有说死的两处见 {@link Unspecified}，两种可能都能切换。另有几处只取一种，
 * 各自为什么见 docs/adr/2026-12-28-output-line-replaceable-in-tests.md，两边要一起改：
 * - 停线让 drain 返回。文档写的是停着的线会让 drain 一直等到重新开始，JDK（DirectAudioDevice）并不等。
 * - 测试可以让 drain 在尾音没放完时返回，见 {@link #giveUpDraining}。文档写的是等到缓冲放空才返回，JDK 见位置不动就不等了。
 * - 测试可以让音频线拒收数据，见 {@link #refuse}：write 不抛异常，返回已经写入的字节数，之后都返回 0。文档没有说设备失效时会怎样。
 * - 关闭之后 write 返回 0，位置是 0。
 * - write 与 drain 不理会线程中断。
 * - 缓冲恰好是引擎要求的那么大。
 * - 冲刷把缓冲里的全部丢掉。
 * - 缓冲或写入的字节数不是整数帧、对已经打开的线再打开一次，都一定抛异常。
 *
 * 引擎没有用到的方法一律抛 UnsupportedOperationException，不去猜它们该返回什么。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class FakeLine implements SourceDataLine {

    /**
     * 文档没有说死的两处。断言若会受影响，就对 {@link #ALL} 里的每一种各跑一遍。
     * @param takesDataWhileStopped 停着的时候再写：true 先把缓冲填满再返回，false 一个字节也不收
     * @param countsFlushed 被冲刷掉的帧算不算进位置
     */
    record Unspecified(boolean takesDataWhileStopped, boolean countsFlushed) {

        /** 读 JDK 的实现得出的那一种，默认用它 */
        static final Unspecified JDK = new Unspecified(true, true);

        static final List<Unspecified> ALL = List.of(JDK, new Unspecified(true, false),
                new Unspecified(false, true), new Unspecified(false, false));
    }

    /** 等待的上限。只有出了问题才会等满，正常时条件一成立就返回 */
    static final long WAIT_SECONDS = 10;

    private final Unspecified unspecified;

    /** 收下的全部内容，包括后来被冲刷掉的 */
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();

    /** 最近一次冲刷时已经收下多少字节 */
    private int writtenAtFlush;

    private AudioFormat format;
    private int bufferSize;
    private boolean open;
    private boolean started;

    /** 缓冲里还没渲染的字节数 */
    private int queued;

    /** 已渲染的帧数 */
    private long position;

    private long holdAt = Long.MAX_VALUE;
    private boolean refusing;
    private volatile Runnable beforeWrite = () -> { };
    private volatile Runnable afterDrain = () -> { };

    /** 被要求不再等尾音的次数。阻塞中的 drain 发现它变了就返回 */
    private int drainsGivenUp;

    /** 停线、冲刷、关闭的总次数。阻塞中的 write 发现它变了就返回 */
    private int interruptions;

    /** 有线程正阻塞在 write 或 drain 里 */
    private boolean blocked;

    FakeLine() {
        this(Unspecified.JDK);
    }

    FakeLine(Unspecified unspecified) {
        this.unspecified = unspecified;
    }

    // ================= 给测试用的 =================

    /** 位置到了这一帧（按 {@link #getLongFramePosition} 计）就不再渲染。可以反复往后挪 */
    synchronized void holdAt(long frame) {
        holdAt = frame;
        changed();
    }

    /** 撤掉 {@link #holdAt} */
    void release() {
        holdAt(Long.MAX_VALUE);
    }

    /**
     * 等到引擎阻塞在 write 或 drain 里。
     * holdAt 之后、线在跑的时候，这意味着引擎已经走不动了，此后各项读数不会再自己变。
     * @return 等满上限也没有阻塞时为 false
     */
    synchronized boolean awaitBlocked() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        for (long left; !blocked && (left = deadline - System.nanoTime()) > 0; ) {
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
        return blocked;
    }

    /**
     * 从现在起一个字节也不收：阻塞中的 write 立刻返回，之后的都返回 0，不抛异常。
     * 模拟的是设备失效后 write 返回而不写的那一种；一直阻塞的那一种，{@link #holdAt} 之后不放行就是。
     */
    synchronized void refuse() {
        refusing = true;
        changed();
    }

    /**
     * 之后每次 write 一开始先执行这段代码，在调用 write 的线程上，不持有替身的锁。
     * 用来让 write 抛异常，或者把别的操作正好排到某次写入之前。
     */
    void beforeWrite(Runnable action) {
        beforeWrite = action;
    }

    /**
     * 正阻塞着的 drain 立刻返回，不抛异常，缓冲里剩下的仍没有放出来，位置停在 {@link #holdAt} 的那一帧。
     * 模拟的是设备在尾音里失效，或者出声慢，drain 等不到位置动就先返回了；一直等下去的那一种，holdAt 之后不放行就是。
     * 只管这一次，之后的 drain 照常等。JDK 不是这样：它放弃过一次，到下一次写入之前都会立刻返回。
     */
    synchronized void giveUpDraining() {
        drainsGivenUp++;
        changed();
    }

    /**
     * 之后每次 drain 等完、返回引擎之前，先执行这段代码，在调用 drain 的线程上，不持有替身的锁。
     * 用来把别的操作正好排到 drain 返回的同时。
     */
    void afterDrain(Runnable action) {
        afterDrain = action;
    }

    /** 线是不是启动着：start 过，之后没有停线也没有关闭 */
    synchronized boolean started() {
        return started;
    }

    /** 收下的全部内容，包括后来被冲刷掉的 */
    synchronized byte[] written() {
        return written.toByteArray();
    }

    /** 最近一次冲刷之后收下的内容。引擎在跳转与回零时冲刷，所以这就是之后写出的那一段 */
    synchronized byte[] writtenSinceFlush() {
        return Arrays.copyOfRange(written.toByteArray(), writtenAtFlush, written.size());
    }

    // ================= 引擎用到的 =================

    @Override
    public synchronized void open(AudioFormat format, int bufferSize) {
        if (open) throw new IllegalStateException("已经打开");
        if (bufferSize <= 0 || bufferSize % format.getFrameSize() != 0) {
            throw new IllegalArgumentException("缓冲 " + bufferSize + " 字节不是整数帧");
        }
        this.format = format;
        this.bufferSize = bufferSize;
        this.open = true;
    }

    @Override
    public synchronized void start() {
        started = true;
        changed();
    }

    @Override
    public synchronized void stop() {
        started = false;
        interruptions++;
        changed();
    }

    @Override
    public synchronized void flush() {
        if (unspecified.countsFlushed) position += queued / format.getFrameSize();
        queued = 0;
        writtenAtFlush = written.size();
        interruptions++;
        changed();
    }

    @Override
    public synchronized void close() {
        open = false;
        started = false;
        queued = 0;
        position = 0;
        interruptions++;
        changed();
    }

    @Override
    public int write(byte[] data, int offset, int length) {
        beforeWrite.run();
        synchronized (this) {
            if (length < 0 || length % format.getFrameSize() != 0) {
                throw new IllegalArgumentException("写入 " + length + " 字节不是整数帧");
            }
            if (offset < 0 || offset + length > data.length) throw new ArrayIndexOutOfBoundsException();
            if (!open || !started && !unspecified.takesDataWhileStopped) return 0;

            int before = interruptions;
            int done = 0;
            while (!refusing && interruptions == before) {
                int taken = Math.min(length - done, bufferSize - queued);
                written.write(data, offset + done, taken);
                queued += taken;
                done += taken;
                if (done == length) {
                    render();
                    break;
                }
                // 缓冲满了还没写完：停着就返回，在跑就等渲染腾出地方
                if (!started) break;
                if (!render()) block();
            }
            return done;
        }
    }

    @Override
    public void drain() {
        synchronized (this) {
            int before = drainsGivenUp;
            while (started && queued > 0 && drainsGivenUp == before) block();
        }
        afterDrain.run();
    }

    @Override
    public synchronized long getLongFramePosition() {
        return position;
    }

    /** 状态变了：重新渲染，并叫醒阻塞中的线程去看还要不要等 */
    private void changed() {
        render();
        blocked = false;
        notifyAll();
    }

    /** 线在跑就把缓冲里的渲染掉，到 holdAt 为止。返回有没有渲染出东西 */
    private boolean render() {
        if (!started) return false;
        long frames = Math.min(queued / format.getFrameSize(), holdAt - position);
        if (frames <= 0) return false;
        queued -= (int) frames * format.getFrameSize();
        position += frames;
        return true;
    }

    private void block() {
        blocked = true;
        notifyAll();
        try {
            wait();
        } catch (InterruptedException ignored) {
            // 与 JDK 的实现一样不理会中断
        }
    }

    // ================= 引擎没有用到，但答案是现成的 =================

    @Override
    public synchronized boolean isOpen() {
        return open;
    }

    @Override
    public synchronized AudioFormat getFormat() {
        return format;
    }

    @Override
    public synchronized int getBufferSize() {
        return bufferSize;
    }

    @Override
    public synchronized int available() {
        return bufferSize - queued;
    }

    // ================= 引擎没有用到 =================

    @Override
    public void open(AudioFormat format) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void open() {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isRunning() {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isActive() {
        throw new UnsupportedOperationException();
    }

    @Override
    public int getFramePosition() {
        throw new UnsupportedOperationException();
    }

    @Override
    public long getMicrosecondPosition() {
        throw new UnsupportedOperationException();
    }

    @Override
    public float getLevel() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Line.Info getLineInfo() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Control[] getControls() {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isControlSupported(Control.Type control) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Control getControl(Control.Type control) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void addLineListener(LineListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void removeLineListener(LineListener listener) {
        throw new UnsupportedOperationException();
    }
}
