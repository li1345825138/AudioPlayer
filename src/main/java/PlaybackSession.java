import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 播放会话：从按下播放（或在播放中切歌）开始，到被停止、被切歌取代或曲目播完为止的那一段过程。
 *
 * 它是「一次播放」的唯一 owner —— 播放状态、引擎的存活、进度轮询，以及手上留着的那一首，
 * 全都在这里。调用方只需要说「播这一首」「暂停」「停止」，然后听 {@link Observer} 的通知去画界面；
 * 不必再背「先回零后出声」「装载途中被取代要关掉自己开的那条」「同一首别重新读盘」这些时序。
 *
 * 引擎从哪来由 {@link AudioEngineFactory} 决定：生产是流式适配器，测试是内存替身。
 * 真正会坏的那几条规则（装载是异步的、引擎可能自己停、出声会失败）因此可以断言。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
public final class PlaybackSession {

    /**
     * 会话对外的通知。
     *
     * **回调所在的线程不固定**：状态变化通常发生在调用方自己的线程上（界面按下按钮那一下），
     * 进度与"引擎自己停了"则发生在会话的工作线程上。所以界面侧实现它时必须自己切回 EDT。
     *
     * **回调要立刻返回，尤其不能停下来等别的线程**：进度是会话拿着锁报的，等的那根线程若正要停止或切歌，
     * 两边就互相等住了。切回 EDT 只能是排进队列，不能等它做完。
     */
    public interface Observer {

        /** 播放状态变了 */
        void stateChanged(PlaybackState state);

        /**
         * 进度变了。停止与播完也会报一次，位置归零。
         * 一次播放结束或被取代之后，它读到的位置不会再报出来，所以归零之后不会又来一个旧位置。
         */
        void progressChanged(Progress progress);

        /**
         * 播放失败：这一次播放会话不是因为用户操作、也不是因为曲目播完而结束。
         * 每次失败恰好报一次，并且排在"回到停止、进度归零"那两条通知之后。
         * 已被停止或切歌取代的那一次失败了不报——用户想听的已经不是它。
         * @param trackPath 没播成的那首曲目的文件路径
         * @param reason 为什么播不了，写给用户看的英文
         */
        void playbackFailed(String trackPath, String reason);
    }

    /** 一首已经装载好的曲目：路径与播它的那条引擎，总是一起换 */
    private record LoadedTrack(String path, AudioEngine engine) {
    }

    /** 排进命令队列的一条引擎命令。引擎会抛出什么说不准，所以什么都可以抛 */
    @FunctionalInterface
    private interface EngineCommand {
        void run() throws Exception;
    }

    /** 进度刷新间隔。200ms 足够让进度条看起来是连续的 */
    private static final long TICK_MS = 200;

    /** 读盘失败时给用户看的原因。系统给出的文字随系统语言变，在中文 Windows 上是中文，所以换成固定的一句 */
    private static final String READ_FAILED = "The file could not be read: the system reported an error";

    /** 程序没料到的错误给用户看的原因 */
    private static final String UNEXPECTED = "The player ran into an unexpected error";

    private final AudioEngineFactory engines;

    private final Observer observer;

    /**
     * 引擎命令的执行者：**单线程**。
     * 顺序是有意义的——"先播后停"不能被倒过来执行，否则界面已经显示停止、声音却响着。
     * 每次一个新线程的池给不了这个保证。顺带它也保证同一时刻只有一次装载在跑。
     */
    private final ExecutorService commands =
            Executors.newSingleThreadExecutor(Thread.ofVirtual().name("audioplayer-commands").factory());

    private final Object lock = new Object();

    private PlaybackState state = PlaybackState.Stopped;

    /** 手上留着的那一首，没有则为 null。单槽缓存就藏在这里，不是接口的一部分 */
    private LoadedTrack loaded;

    private boolean repeat;

    /** 最近一次读到的总时长。收尾时用它，免得绕开命令线程去动音频线 */
    private long knownDurationMs;

    /** 这一次播放最近一次读到的位置。换代就归零，只有暂停后继续例外：那是从原来的位置接着走 */
    private long knownPositionMs;

    /**
     * 当前这一代。换代就是换上一个新对象，判活用对象同一性，
     * 不让一个裸 long 在方法之间流传（见规格的 Implementation Decisions）。
     * 换代的有：按下播放（包括暂停后继续与切歌）、停止、放掉这一首、自己播完、播放失败。
     * 暂停、跳转与开关 Repeat 不换代，仍算同一次播放。
     */
    private Object generation = new Object();

    public PlaybackSession(AudioEngineFactory engines, Observer observer) {
        this.engines = engines;
        this.observer = observer;
    }

    public PlaybackState state() {
        synchronized (lock) {
            return state;
        }
    }

    /** Repeat 是否生效。它只在播放中有效，离开播放中会自动取消 */
    public boolean repeat() {
        synchronized (lock) {
            return repeat;
        }
    }

    /**
     * 此刻的进度：最近一次读到的位置与总时长。停止、切歌或重播的那一刻起位置就是 0，不会还是之前那一次的。
     * 收到 {@link Observer#progressChanged} 之后要过一会儿才用得上的，到时候应该来问这里：
     * 当初报的那一个可能已经过时。
     */
    public Progress progress() {
        synchronized (lock) {
            return new Progress(knownPositionMs, knownDurationMs);
        }
    }

    /**
     * 播放一首曲目。
     * 暂停中且还是同一首，就地续播；否则从头出声；不是手上那一首的话，先把手上的放掉。
     * 已经在手上的同一首不会重新读盘。
     * @param trackPath 曲目文件路径
     */
    public void play(String trackPath) {
        Object ticket;
        AudioEngine reusable;
        LoadedTrack doomed = null;
        boolean resume;
        synchronized (lock) {
            ticket = new Object();
            generation = ticket;
            boolean reuse = loaded != null && trackPath.equals(loaded.path()) && loaded.engine().isUsable();
            reusable = reuse ? loaded.engine() : null;
            if (reusable == null) {
                doomed = loaded;
                loaded = null;
                // 新的一首装载完之前总时长未知，别拿上一首的顶替
                knownDurationMs = 0;
            }
            // 停止≠暂停：从停止态起播要回零，从暂停态续播不能回零
            resume = reusable != null && state == PlaybackState.Paused;
            if (!resume) knownPositionMs = 0;
            repeat = false;
            state = PlaybackState.Playing;
        }
        if (doomed != null) release(doomed);
        // 立刻算作在播：装载慢不是失败，界面不该先显示一会儿停止再跳成播放
        observer.stateChanged(PlaybackState.Playing);

        if (reusable != null) {
            enqueue("出声", trackPath, ticket, () -> {
                if (!resume) reusable.rewind();
                reusable.play(new EngineEvents(ticket));
                startTicking(ticket);
            });
            return;
        }
        enqueue("装载", trackPath, ticket, () -> load(trackPath, ticket));
    }

    /** 播放与暂停之间切换。按钮用；调用方不必自己判断当前是什么状态 */
    public void togglePlayPause(String trackPath) {
        if (state() == PlaybackState.Playing) {
            pause();
        } else {
            play(trackPath);
        }
    }

    /** 暂停，保留播放位置。Repeat 只在播放中有效，这里一并取消 */
    public void pause() {
        Runnable command;
        synchronized (lock) {
            if (state != PlaybackState.Playing) return;
            state = PlaybackState.Paused;
            repeat = false;
            // 还在装载的话没有命令可下：装载完成时看到状态不是"播放中"，就不会出声
            command = commandForLoaded("暂停", engine -> {
                // 界面上的勾已经取消，引擎也要跟着取消，否则界面显示未勾选、引擎还在单曲循环
                engine.setRepeat(false);
                engine.pause();
            });
        }
        observer.stateChanged(PlaybackState.Paused);
        command.run();
    }

    /** 停止并把进度归零。音频线留着不关——这一首还在手上，再播不必重新读盘 */
    public void stop() {
        Runnable command;
        long duration;
        synchronized (lock) {
            endGeneration();
            command = commandForLoaded("回零", AudioEngine::rewind);
            duration = knownDurationMs;
        }
        command.run();
        notifyStopped(duration);
    }

    /**
     * 跳到指定位置
     * @param positionMs 目标位置（毫秒）
     */
    public void seek(long positionMs) {
        Runnable command;
        synchronized (lock) {
            command = commandForLoaded("跳转", engine -> engine.seek(positionMs));
        }
        command.run();
    }

    /**
     * 放掉手上留着的那一首并回到停止态。
     * 给"曲库变了"用：同一个路径上的文件可能已经被换掉，缓存里的音频不再作数。
     */
    public void forget() {
        LoadedTrack stale;
        synchronized (lock) {
            endGeneration();
            stale = loaded;
            loaded = null;
            knownDurationMs = 0;
        }
        if (stale != null) release(stale);
    }

    /** 单曲循环。只在播放中生效 */
    public void setRepeat(boolean repeat) {
        Runnable command;
        synchronized (lock) {
            this.repeat = repeat;
            command = commandForLoaded("切换 Repeat ", engine -> engine.setRepeat(repeat));
        }
        command.run();
    }

    /**
     * 备好一条下给手上那一首的命令，由调用方放锁之后再运行它，排进队列。手上没有曲目的话，运行它什么也不做。
     * 下给哪条引擎、算在哪一次播放头上，都在备好的这一刻定下，所以要与改状态放在同一次加锁里。调用方需持有 lock。
     */
    private Runnable commandForLoaded(String what, Consumer<AudioEngine> command) {
        LoadedTrack current = loaded;
        Object ticket = generation;
        if (current == null) return () -> { };
        return () -> enqueue(what, current.path(), ticket, () -> command.accept(current.engine()));
    }

    /** 引擎命令都从这里排进队列，按先后逐条执行。参数见 {@link #runCommand} */
    private void enqueue(String what, String trackPath, Object ticket, EngineCommand command) {
        commands.execute(() -> runCommand(what, trackPath, ticket, command));
    }

    /**
     * 执行一条引擎命令。出了意外只在这里接住，走播放失败的收尾；要不要提示由 {@link #endAsFailure} 按代际与状态决定，
     * 各条命令不必自己判断。只有装载完成后读总时长自己接，见 {@link #load}：那一步的日志要写明读不出的是什么。
     * @param what 这条命令叫什么，只写进诊断日志
     * @param ticket 下这条命令时的代际，即它属于哪一次播放。不属于任何一次的传 null，出了意外只写日志
     */
    private void runCommand(String what, String trackPath, Object ticket, EngineCommand command) {
        try {
            command.run();
        } catch (Throwable t) {
            abandon(what + "失败", ticket, trackPath, t);
        }
    }

    /** 关掉一条已经不要的引擎。它不属于任何一次播放，关不掉也不能算到后来那一次头上 */
    private void release(LoadedTrack track) {
        enqueue("关闭", track.path(), null, track.engine()::close);
    }

    /** 装载一首（开帧源与音频线）。要碰音频设备，所以整段都在命令线程上 */
    private void load(String trackPath, Object ticket) throws IOException {
        synchronized (lock) {
            // 排队期间已被停止或切歌取代：不装载。连按切歌时，被跳过的那几首就不耽误最后选中的那一首
            if (ticket != generation) return;
        }
        AudioEngine created = engines.create(trackPath);
        boolean superseded;
        boolean stillWanted;
        boolean wantRepeat;
        synchronized (lock) {
            superseded = ticket != generation;
            stillWanted = state == PlaybackState.Playing;
            wantRepeat = repeat;
            if (!superseded) loaded = new LoadedTrack(trackPath, created);
        }
        if (superseded) {
            // 装载期间已被停止或切歌取代：刚开的那条自己关掉，否则 mixer line 一直泄漏
            release(new LoadedTrack(trackPath, created));
            return;
        }
        if (!created.isUsable()) {
            // 没有异常原文可记，日志只有这一句，所以不经过 abandon
            Diag.log("引擎装载后不可用 " + trackPath);
            endAsFailure(ticket, trackPath, new UserFacingException("The audio output is not available"));
            return;
        }
        long loadedDuration;
        try {
            // 在命令线程上读一次总时长（与其它引擎操作同一根线程），收尾时就不必再去问引擎
            loadedDuration = created.progress().durationMs();
        } catch (Throwable t) {
            abandon("装载后读不出总时长", ticket, trackPath, t);
            return;
        }
        synchronized (lock) {
            // 读时长期间可能已经被停止或切歌取代，那就别把这一首的写回去
            if (ticket == generation) knownDurationMs = loadedDuration;
        }
        if (!stillWanted) {
            // 装载途中用户按了暂停或停止：这一首留在手上等下次播，但不要出声
            Diag.log("装载完成时已不是播放中，不出声：" + trackPath);
            return;
        }
        // 当场执行，不再排一次队：这期间下达的命令可能已经排在后面，出声要赶在它们之前
        runCommand("出声", trackPath, ticket, () -> {
            // 新开的一条本来就在起点，不必回零——回零只发生在复用一条已经在手上的引擎时
            if (wantRepeat) created.setRepeat(true);
            created.play(new EngineEvents(ticket));
            startTicking(ticket);
        });
    }

    /**
     * 引擎报上来的事，每次出声配一个，带着这一次播放的代际。
     * 引擎在自己的线程上报，用户可能抢先一步停止、重播或切歌。代际对不上就是迟到的，不理：
     * 前一次的播完或失败，不能算到后一次头上，哪怕两次用的是同一条引擎。
     */
    private final class EngineEvents implements AudioEngine.Listener {

        private final Object ticket;

        EngineEvents(Object ticket) {
            this.ticket = ticket;
        }

        @Override
        public void finished() {
            long duration;
            synchronized (lock) {
                // 暂停不换代，所以还要看状态：刚暂停就报到的播完不算，继续时引擎读到末尾会再报一次
                if (ticket != generation || state != PlaybackState.Playing) return;
                endGeneration();
                duration = knownDurationMs;
            }
            notifyStopped(duration);
        }

        @Override
        public void failed(Throwable cause) {
            String trackPath;
            synchronized (lock) {
                // 暂停不换代，照常算播放失败：这一首仍是用户想播的，而它已经播不下去
                if (ticket != generation) return;
                trackPath = loaded.path();
            }
            abandon("播放中途失败", ticket, trackPath, cause);
        }
    }

    /**
     * 出了意外：先把哪一步失败与异常原文写进诊断日志，再走播放失败的收尾。已经被取代的那一次同样留下日志。
     * @param what 是哪一步失败的
     */
    private void abandon(String what, Object ticket, String trackPath, Throwable cause) {
        Diag.log(what + " " + trackPath, cause);
        endAsFailure(ticket, trackPath, cause);
    }

    /**
     * 播放失败的收尾，各种情况都走这里（装载失败、引擎装载后不可用或读不出总时长、出声失败、播到中途失败、
     * 出声之后读不出进度、暂停或跳转之类的引擎命令出了意外）：
     * 回到停止，并把原因报出去。手上那一条（如果有）已经不可用，当场放掉，下次播放重新装载。
     * 已被停止或切歌取代的那一次什么都不做：收尾早已由取代它的那个动作做过，用户也不关心它了。
     */
    private void endAsFailure(Object ticket, String trackPath, Throwable cause) {
        LoadedTrack broken;
        boolean alreadyStopped;
        long duration;
        synchronized (lock) {
            if (ticket != generation) return;
            alreadyStopped = state == PlaybackState.Stopped;
            endGeneration();
            broken = loaded;
            loaded = null;
            duration = knownDurationMs;
        }
        if (broken != null) release(broken);
        // 停止之后引擎回零才出的意外：用户已经要它停了，停止也早就报过，丢掉这条引擎就够了
        if (alreadyStopped) return;
        notifyStopped(duration);
        observer.playbackFailed(trackPath, reasonOf(cause));
    }

    /**
     * 播放失败时给用户看的原因，全程序只在这里决定。
     * 只有程序自己写给用户看的才原样显示，其余的换成固定的句子；换掉的原文由 {@link #abandon} 写进诊断日志。
     */
    private static String reasonOf(Throwable cause) {
        if (cause instanceof UserFacingException) return cause.getMessage();
        return cause instanceof IOException ? READ_FAILED : UNEXPECTED;
    }

    /**
     * 换代并回到停止态，位置归零：当前这一代作废，在途的装载与进度轮询随后都会看到自己已经过期。
     * 调用方需持有 lock。
     */
    private void endGeneration() {
        generation = new Object();
        state = PlaybackState.Stopped;
        repeat = false;
        knownPositionMs = 0;
    }

    private void notifyStopped(long durationMs) {
        observer.stateChanged(PlaybackState.Stopped);
        observer.progressChanged(new Progress(0, durationMs));
    }

    /**
     * 起一根进度线程。
     * 不能占用命令线程——那根线程要留着按序执行引擎命令，而这里是要一直睡醒循环的。
     */
    private void startTicking(Object ticket) {
        Thread.ofVirtual().name("audioplayer-progress").start(() -> tick(ticket));
    }

    /** 进度轮询。换代之后自行退出——回到停止态、换掉引擎都必然换代，只查这一样就够 */
    private void tick(Object ticket) {
        while (true) {
            LoadedTrack current;
            synchronized (lock) {
                if (ticket != generation) return;
                current = loaded;
            }
            Progress progress;
            try {
                progress = current.engine().progress();
            } catch (Throwable t) {
                // 不接的话这根线程就此结束：进度条停住不走，声音照常，用户得不到任何提示
                abandon("读不出进度", ticket, current.path(), t);
                return;
            }
            synchronized (lock) {
                // 读的这一会儿可能已经被停止或切歌取代，那就别把换代前的位置报出去
                if (ticket != generation) return;
                knownPositionMs = progress.positionMs();
                knownDurationMs = progress.durationMs();
                // 确认与上报在同一次加锁里，不能拆开。换代也要拿这把锁：要么排在这次上报之后，
                // 要么先换掉、这里就不报。所以换代之后再发的归零，后面不会还跟着一个旧位置
                observer.progressChanged(progress);
            }
            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
