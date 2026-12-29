import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 拦住头一个走到这里的线程，直到放行；后来的不拦。
 * 要考察的时机只有一瞬间时，把被测的线程停在那一步，等别的动作做完再放它走，不靠多跑几轮去碰。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class Hold {

    private final CountDownLatch reached = new CountDownLatch(1);

    private final CountDownLatch released = new CountDownLatch(1);

    private volatile Thread held;

    /**
     * 由被测的线程调用。
     * 没有人放行时，等满 {@link FakeLine#WAIT_SECONDS} 也会放它走。比 {@link Await#LIMIT_MS} 长：放行之前可能要先等满那个上限。
     * @return 这一次就是被拦下的那一次
     */
    boolean stay() {
        if (!first()) return false;
        reached.countDown();
        try {
            released.await(FakeLine.WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return true;
    }

    private synchronized boolean first() {
        if (held != null) return false;
        held = Thread.currentThread();
        return true;
    }

    /** 等到有线程被拦下。等满上限也没有时返回 false */
    boolean reached() {
        return Await.opened(reached);
    }

    void release() {
        released.countDown();
    }

    /** 被拦下的那根线程，还没有拦到则为 null */
    Thread held() {
        return held;
    }
}
