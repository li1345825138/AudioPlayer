import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * 断言套件共用的等待：会话与界面的动作是异步的，断言前先等它落地。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class Await {

    /**
     * 等待的上限，只是防挂死：这些动作在引擎替身上都是毫秒级的。
     * 要短于 {@link FakeEngine.Factory#gate} 自己放行的 5 秒，否则等到的可能是闸门超时之后的结果。
     * 等音频线停住、等引擎上报的，另有上限 {@link FakeLine#WAIT_SECONDS}：引擎自己等播放线程退出就可能等满 2 秒。
     */
    static final long LIMIT_MS = 3000;

    private Await() {
    }

    /** 等到条件成立。等满上限仍不成立，或者等待被中断，返回 false */
    static boolean until(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + LIMIT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    /** 等到闸门打开。等满上限仍没有打开，或者等待被中断，返回 false */
    static boolean opened(CountDownLatch gate) {
        try {
            return gate.await(LIMIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
