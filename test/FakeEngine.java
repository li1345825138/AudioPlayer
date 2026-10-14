import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 内存里的音频引擎替身，接缝的测试侧适配器。
 *
 * 它替的是那头的 Clip：不碰设备、瞬时、而且可以被测试摆布——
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

    /** 出声就抛异常，用来伪造"引擎坏了" */
    private volatile boolean failPlay;

    FakeEngine(String trackPath, AudioEngine.Listener listener) {
        this.trackPath = trackPath;
        this.listener = listener;
    }

    @Override
    public void play() {
        calls.add("play");
        if (failPlay) {
            // 与 Clip 适配器同一条契约：出声失败之后这条引擎不再可用，调用方不许复用
            usable = false;
            throw new IllegalStateException("出声失败");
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

    String trackPath() {
        return trackPath;
    }

    /** 伪造一次"曲目播完了" */
    void finish() {
        listener.stopped();
    }

    void setUsable(boolean usable) {
        this.usable = usable;
    }

    void setFailPlay(boolean failPlay) {
        this.failPlay = failPlay;
    }

    void setProgress(long positionMs, long durationMs) {
        this.progress = new Progress(positionMs, durationMs);
    }

    int count(String call) {
        synchronized (calls) {
            return Collections.frequency(calls, call);
        }
    }

    /** 按调用顺序列出包含该动作的流水，便于断言"回零在出声之前" */
    int indexOf(String call) {
        synchronized (calls) {
            return calls.indexOf(call);
        }
    }

    @Override
    public String toString() {
        return "FakeEngine[" + trackPath + " " + calls + "]";
    }

    /** 造替身的工厂。记下造出过几个，"有没有重新读盘"就看这个数 */
    static final class Factory implements AudioEngineFactory {

        final List<FakeEngine> created = Collections.synchronizedList(new ArrayList<>());

        /** 装载闸门：不为 null 时每次装载都卡在这里，模拟"读盘要几秒" */
        volatile CountDownLatch gate;

        /** 下一次装载抛异常 */
        volatile boolean failNext;

        /** 下一次装载出来的是"关过的/坏掉的"引擎 */
        volatile boolean unusableNext;

        /** 下一次装载出来的引擎一出声就抛异常 */
        volatile boolean failPlayNext;

        /** 下一次装载出来的曲目总时长（毫秒）。真实引擎装载完就能报出总长 */
        volatile long durationNext;

        @Override
        public AudioEngine create(String trackPath, AudioEngine.Listener listener) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("装载失败");
            }
            FakeEngine engine = new FakeEngine(trackPath, listener);
            if (unusableNext) {
                unusableNext = false;
                engine.setUsable(false);
            }
            if (failPlayNext) {
                failPlayNext = false;
                engine.setFailPlay(true);
            }
            if (durationNext > 0) {
                engine.setProgress(0, durationNext);
            }
            created.add(engine);
            CountDownLatch waiting = gate;
            if (waiting != null) {
                try {
                    waiting.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return engine;
        }

        int count() {
            return created.size();
        }

        FakeEngine at(int index) {
            synchronized (created) {
                return created.get(index);
            }
        }

        FakeEngine last() {
            return at(count() - 1);
        }
    }
}
