import javax.sound.sampled.SourceDataLine;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;

/**
 * 一套 {@link EngineRig}，引擎与替身音频线之间多垫了一层 {@link HookedLine}。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
class HookedRig extends EngineRig {

    final HookedLine hooked;

    HookedRig(KnownTrack track) throws Exception {
        HookedLine hooked = new HookedLine(new FakeLine());
        super(track, hooked.line, hooked.seenByEngine());
        this.hooked = hooked;
    }

    /** 替身音频线外面包的一层。引擎对音频线的每次调用都先经过这里，替身本身办不到的失败与时机在这里制造 */
    static final class HookedLine {

        private final FakeLine line;

        /** 方法名到要抛的异常 */
        private final Map<String, RuntimeException> broken = new ConcurrentHashMap<>();

        private final AtomicReference<IntSupplier> insteadOfWrite = new AtomicReference<>();

        private final Semaphore hookedWrites = new Semaphore(0);

        private final Semaphore stops = new Semaphore(0);

        private HookedLine(FakeLine line) {
            this.line = line;
        }

        private SourceDataLine seenByEngine() {
            return (SourceDataLine) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{SourceDataLine.class}, this::onLine);
        }

        private Object onLine(Object proxy, Method method, Object[] args) throws Throwable {
            RuntimeException failure = broken.remove(method.getName());
            if (failure != null) throw failure;
            switch (method.getName()) {
                case "write" -> {
                    IntSupplier instead = insteadOfWrite.getAndSet(null);
                    if (instead != null) {
                        hookedWrites.release();
                        return instead.getAsInt();
                    }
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

        /**
         * 引擎下一次对音频线做这种调用时抛出它。只抛一次：之后关闭引擎还要用到停线与冲刷。
         * @param call 方法名，如 "start"、"drain"
         */
        void breakNext(String call, RuntimeException failure) {
            broken.put(call, failure);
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
    }
}
