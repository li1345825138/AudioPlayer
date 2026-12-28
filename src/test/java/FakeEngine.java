import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 内存里的音频引擎替身，接缝的测试侧适配器。
 *
 * 它替的是那头的流式引擎：不碰设备、瞬时、而且可以被测试摆布——
 * 播放会话里那些真正会坏的规则（装载要几秒、装载途中会被取代、引擎会自己停下来），
 * 靠它才能在无音频设备的机器上断言。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
final class FakeEngine implements AudioEngine {

    /** 调用流水，是"先回零后出声""暂停不回零"这类时序断言的依据 */
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());

    private final String trackPath;

    private final AudioEngine.Listener listener;

    private volatile Progress progress = new Progress(0, 0);

    private volatile boolean usable = true;

    /** 不为 null 时一出声就以这句话为原因抛异常，用来伪造"引擎坏了" */
    private volatile String playFailure;

    FakeEngine(String trackPath, AudioEngine.Listener listener) {
        this.trackPath = trackPath;
        this.listener = listener;
    }

    @Override
    public void play() {
        calls.add("play");
        String failure = playFailure;
        if (failure != null) {
            // 与生产适配器同一条契约：出声失败之后这条引擎不再可用，调用方不许复用
            usable = false;
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public void pause() {
        calls.add("pause");
    }

    @Override
    public void rewind() {
        calls.add("rewind");
        progress = new Progress(0, progress.durationMs());
    }

    @Override
    public void seek(long positionMs) {
        calls.add("seek");
        progress = new Progress(positionMs, progress.durationMs());
    }

    @Override
    public void setRepeat(boolean repeat) {
        calls.add("repeat=" + repeat);
    }

    @Override
    public Progress progress() {
        return progress;
    }

    @Override
    public boolean isUsable() {
        return usable;
    }

    @Override
    public void close() {
        calls.add("close");
        usable = false;
    }

    // ================= 给测试用的旋钮 =================

    /** 伪造一次"曲目播完了" */
    void finish() {
        listener.finished();
    }

    /** 伪造一次"播到中途出错停下"，这句话就是失败原因 */
    void breakDown(String reason) {
        // 与生产适配器同一条契约：报出来的时候，这条引擎已经不可用
        usable = false;
        listener.failed(new IOException(reason));
    }

    void setUsable(boolean usable) {
        this.usable = usable;
    }

    void setPlayFailure(String reason) {
        this.playFailure = reason;
    }

    void setProgress(long positionMs, long durationMs) {
        this.progress = new Progress(positionMs, durationMs);
    }

    int count(String call) {
        synchronized (calls) {
            return Collections.frequency(calls, call);
        }
    }

    @Override
    public String toString() {
        return "FakeEngine[" + trackPath + " " + calls + "]";
    }

    /** 造替身的工厂。记下造出过几个，"有没有重新读盘"就看这个数 */
    static final class Factory implements AudioEngineFactory {

        final List<FakeEngine> created = Collections.synchronizedList(new ArrayList<>());

        /** 每次装载请求打开的路径，按先后顺序。"选中的是不是那个文件"就看它 */
        final List<String> requested = Collections.synchronizedList(new ArrayList<>());

        /** 装载闸门：不为 null 时每次装载都卡在这里，模拟"读盘要几秒" */
        volatile CountDownLatch gate;

        /** 下一次装载以这句话为原因失败，null 表示正常装载。有闸门时先卡在闸门上，放行之后才失败 */
        volatile String loadFailureNext;

        /** 下一次装载出来的是"关过的/坏掉的"引擎 */
        volatile boolean unusableNext;

        /** 下一次装载出来的引擎一出声就以这句话为原因抛异常，null 表示正常出声 */
        volatile String playFailureNext;

        /** 下一次装载出来的曲目总时长（毫秒）。真实引擎装载完就能报出总长 */
        volatile long durationNext;

        @Override
        public AudioEngine create(String trackPath, AudioEngine.Listener listener) throws IOException {
            // 先把编排读走再登记请求：测试看到请求之后就可能去改闸门，不能影响这一次
            String loadFailure = loadFailureNext;
            loadFailureNext = null;
            CountDownLatch waiting = gate;
            requested.add(trackPath);
            if (loadFailure != null) {
                await(waiting);
                throw new IOException(loadFailure);
            }
            FakeEngine engine = new FakeEngine(trackPath, listener);
            if (unusableNext) {
                unusableNext = false;
                engine.setUsable(false);
            }
            engine.setPlayFailure(playFailureNext);
            playFailureNext = null;
            if (durationNext > 0) {
                engine.setProgress(0, durationNext);
            }
            created.add(engine);
            await(waiting);
            return engine;
        }

        private static void await(CountDownLatch gate) {
            if (gate == null) return;
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        int count() {
            return created.size();
        }

        FakeEngine at(int index) {
            synchronized (created) {
                return created.get(index);
            }
        }
    }
}
