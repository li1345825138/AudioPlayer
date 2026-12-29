import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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

    /** 每次出声传入的监听者，按先后顺序 */
    private final List<AudioEngine.Listener> listeners = Collections.synchronizedList(new ArrayList<>());

    private volatile Progress progress = new Progress(0, 0);

    private volatile boolean usable = true;

    /** 不为 null 时一出声就抛出它，用来伪造"引擎坏了" */
    private volatile Throwable playFailure;

    /** 不为 null 时一读进度就抛出它。生产适配器读进度不抛，用来伪造"没料到的意外" */
    private volatile Throwable progressFailure;

    /** 读进度途中要做的事，不为 null 时每次读进度都做一遍 */
    private volatile Runnable duringProgress;

    /** 见 {@link #during} */
    private final Map<String, Runnable> actions = new ConcurrentHashMap<>();

    FakeEngine(String trackPath) {
        this.trackPath = trackPath;
    }

    @Override
    public void play(AudioEngine.Listener listener) {
        // 先记监听者再记调用：测试看到"出声了"就可能立刻让它报事
        listeners.add(listener);
        called("play");
        Throwable failure = playFailure;
        if (failure != null) {
            // 与生产适配器同一条契约：出声失败之后这条引擎不再可用，调用方不许复用
            usable = false;
            FakeEngine.<RuntimeException>throwAny(failure);
        }
    }

    @Override
    public void pause() {
        called("pause");
    }

    @Override
    public void rewind() {
        called("rewind");
        progress = new Progress(0, progress.durationMs());
    }

    @Override
    public void seek(long positionMs) {
        called("seek");
        progress = new Progress(positionMs, progress.durationMs());
    }

    @Override
    public void setRepeat(boolean repeat) {
        called("repeat=" + repeat);
    }

    @Override
    public Progress progress() {
        // 位置在途中那件事之前就读好：卡在途中时引擎被回零，返回的仍是回零之前的旧位置
        Progress reading = progress;
        Runnable during = duringProgress;
        if (during != null) during.run();
        Throwable failure = progressFailure;
        if (failure != null) FakeEngine.<RuntimeException>throwAny(failure);
        return reading;
    }

    @Override
    public boolean isUsable() {
        return usable;
    }

    @Override
    public void close() {
        called("close");
        usable = false;
    }

    // ================= 给测试用的旋钮 =================

    /** 伪造一次"曲目播完了"，说的是最近一次出声 */
    void finish() {
        latestListener().finished();
    }

    /** 伪造一次"播到中途失败"，说的是最近一次出声，这句话就是程序写给用户看的原因 */
    void breakDown(String reason) {
        breakDown(new UserFacingException(reason));
    }

    /** 伪造一次由任意异常引起的"播到中途失败" */
    void breakDown(Throwable cause) {
        // 与生产适配器同一条契约：报出来的时候，这条引擎已经不可用
        usable = false;
        latestListener().failed(cause);
    }

    private AudioEngine.Listener latestListener() {
        synchronized (listeners) {
            return listeners.get(listeners.size() - 1);
        }
    }

    /** 第 nth 次出声时传入的监听者，从 0 数。后面又出过声的话，拿它报事就是一次迟到的事件 */
    AudioEngine.Listener listenerOf(int nth) {
        return listeners.get(nth);
    }

    void setUsable(boolean usable) {
        this.usable = usable;
    }

    /** 之后一出声就失败，这句话就是程序写给用户看的原因 */
    void setPlayFailure(String reason) {
        setPlayFailure(new UserFacingException(reason));
    }

    /** 之后一出声就抛出这个异常 */
    void setPlayFailure(Throwable cause) {
        this.playFailure = cause;
    }

    /** 之后一读进度就抛出这个异常 */
    void setProgressFailure(Throwable cause) {
        this.progressFailure = cause;
    }

    /** 之后每次读进度，都在位置已经读好、还没有返回的时候做这件事：数次数、认出是哪根线程、卡住一会儿 */
    void duringProgress(Runnable action) {
        this.duringProgress = action;
    }

    /** 抛出任意一种异常，不管接口有没有声明：真实的引擎里，没料到的那些也不会先声明 */
    @SuppressWarnings("unchecked")
    static <T extends Throwable> void throwAny(Throwable cause) throws T {
        throw (T) cause;
    }

    /**
     * 之后每次执行这条命令，记进流水之后先跑这一段，在下命令的线程上。可以用来卡住它，或者让它抛出异常（见 {@link #throwAny}）。
     * 抛了异常也不把这条引擎标成不可用：会话不能指望引擎替它记着。
     * @param call 流水里的写法，如 "seek"、"repeat=true"
     */
    void during(String call, Runnable action) {
        actions.put(call, action);
    }

    private void called(String call) {
        calls.add(call);
        Runnable action = actions.get(call);
        if (action != null) action.run();
    }

    void setProgress(long positionMs, long durationMs) {
        this.progress = new Progress(positionMs, durationMs);
    }

    /** 播到第 30 秒，总长 90 秒，并等会话把它报出来。要等下一次进度刷新 */
    void playToTheMiddle(RecordedNotices notices) {
        setProgress(30_000, 90_000);
        Expect.isTrue(Await.until(() -> new Progress(30_000, 90_000).equals(notices.lastProgress())), "播到中途");
    }

    int count(String call) {
        synchronized (calls) {
            return Collections.frequency(calls, call);
        }
    }

    /** 全部调用，按先后顺序 */
    List<String> calls() {
        synchronized (calls) {
            return List.copyOf(calls);
        }
    }

    /** 最近一次调用，"引擎此刻还在不在出声"看它是不是 play */
    String lastCall() {
        synchronized (calls) {
            return calls.isEmpty() ? null : calls.get(calls.size() - 1);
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

        /** 下一次装载失败，这句话是程序写给用户看的原因，null 表示正常装载。有闸门时先卡在闸门上，放行之后才失败 */
        volatile String loadFailureNext;

        /** 下一次装载出来的是"关过的/坏掉的"引擎 */
        volatile boolean unusableNext;

        /** 下一次装载出来的引擎一出声就失败，这句话是程序写给用户看的原因，null 表示正常出声 */
        volatile String playFailureNext;

        /** 下一次装载出来的引擎一读进度就抛出它，null 表示正常读出 */
        volatile Throwable progressFailureNext;

        /** 下一次装载出来的曲目总时长（毫秒）。真实引擎装载完就能报出总长 */
        volatile long durationNext;

        @Override
        public AudioEngine create(String trackPath) throws IOException {
            // 先把编排读走再登记请求：测试看到请求之后就可能去改闸门，不能影响这一次
            String loadFailure = loadFailureNext;
            loadFailureNext = null;
            CountDownLatch waiting = gate;
            requested.add(trackPath);
            if (loadFailure != null) {
                await(waiting);
                throw new UserFacingException(loadFailure);
            }
            FakeEngine engine = new FakeEngine(trackPath);
            if (unusableNext) {
                unusableNext = false;
                engine.setUsable(false);
            }
            if (playFailureNext != null) {
                engine.setPlayFailure(playFailureNext);
                playFailureNext = null;
            }
            if (progressFailureNext != null) {
                engine.setProgressFailure(progressFailureNext);
                progressFailureNext = null;
            }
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

        /**
         * 建一个接在这里的会话，播这一首，等到它出声。这里此前不能造过引擎。
         * @param observer 会话的通知交给谁
         */
        PlaybackSession startPlaying(String trackPath, PlaybackSession.Observer observer) {
            PlaybackSession session = new PlaybackSession(this, observer);
            session.play(trackPath);
            Expect.isTrue(Await.until(() -> count() == 1 && at(0).count("play") == 1), "先播起来");
            return session;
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
