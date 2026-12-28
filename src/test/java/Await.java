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
     * 接着真实引擎的等待另有上限，见 {@link FakeLine#WAIT_SECONDS}。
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
}
