import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 记下引擎上报的事件，并让测试等到它上报。
 *
 * 要断言"恰好一次"，先用 {@link #awaitNext} 等到事件，再关闭引擎，然后才数：
 * 关闭会等播放线程退出，那之后不会再有新的事件。暂停、回零与跳转同样会等它退出。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class RecordedEvents implements AudioEngine.Listener {

    private final AtomicInteger finished = new AtomicInteger();

    private final List<Throwable> failures = new CopyOnWriteArrayList<>();

    /** 上报了、还没被 {@link #awaitNext} 等过的事件数 */
    private final Semaphore reported = new Semaphore(0);

    @Override
    public void finished() {
        finished.incrementAndGet();
        reported.release();
    }

    @Override
    public void failed(Throwable cause) {
        failures.add(cause);
        reported.release();
    }

    /**
     * 等到下一个事件，不论是哪一种。每个事件只能被等到一次，所以同一条引擎播两遍可以等两次。
     * @return 等满上限也没有事件时为 false
     */
    boolean awaitNext() throws InterruptedException {
        return reported.tryAcquire(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
    }

    /** "自己播完"上报了几次 */
    int finishedCount() {
        return finished.get();
    }

    /** "播到中途失败"上报的原因，按先后顺序 */
    List<Throwable> failures() {
        return failures;
    }
}
