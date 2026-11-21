import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.io.File;
import java.io.IOException;

/**
 * 流式实现的音频引擎，接缝的生产侧适配器。
 *
 * {@link WavFrameSource} 顺序读帧，{@link SourceDataLine} 写满即阻塞形成天然背压，
 * 常驻内存只有约一秒的读缓冲，与曲目总长无关——旧 Clip 实现会把整段 PCM 灌进堆
 * （本机那首 32 分钟的 wav 就是 320MB，装载要数秒）。
 *
 * 线程模型：引擎命令由播放会话的单线程按序调用，而读帧写线要一直跑，所以
 * {@link #play()} 只负责起一根播放线程并立刻返回；{@link #pause()} / {@link #close()} /
 * {@link #seek(long)} / {@link #rewind()} 会先让那根线程退出再动音频线，
 * 出声期间不会有第二个写者。
 *
 * 装载失败与关闭失败仍然 System.exit(-1)（既有行为，原样保留在这里）。
 *
 * @author li1345825138
 * @date 11/20/2026
 */
public final class StreamingEngine implements AudioEngine {

    /** 读缓冲的音频时长目标（毫秒）。写满即阻塞，常驻内存约等于这个值 */
    private static final long READ_BUFFER_MS = 1000;

    /** 等播放线程退出的上限。写缓冲一秒以内，超过这个数说明线已经不听使唤了 */
    private static final long PLAYER_JOIN_MS = 2000;

    /** 引擎侧事件的去处。由播放会话提供 */
    private final AudioEngine.Listener listener;

    /** 播放线程与音频线的守护：读帧、seek、关流都在它后面 */
    private final Object lock = new Object();

    private PlaybackState state = PlaybackState.Stopped;

    // 是否单曲循环。真正的循环是播放循环读到 data 末尾时回跳第 0 帧
    private volatile boolean repeat;

    // 播放循环此刻不该出声。暂停、seek、回零、关流都用它让循环在下一轮退出
    private volatile boolean halted;

    // 音频线是否已经关闭，用来让关闭动作可重复调用
    private volatile boolean closed;

    // 出声本身失败了。等待方靠它判定"再等也不会有声音"
    private volatile boolean failed;

    // 按帧读取的 WAV 数据源，只在 lock 之后动
    private WavFrameSource source;

    // 输出音频线
    private SourceDataLine line;

    // 播放循环线程；每轮播放起一根，退出后留着引用供判活
    private Thread player;

    /**
     * 音频线的帧计数与曲目帧号之间的偏移。
     * 线的位置是"打开以来的累计量"，跳转与回零之后要重新对齐，否则进度不归零。
     */
    private long lineFrameOffset;

    /**
     * @param listener 引擎侧事件（曲目播完 / 被外力停）的去处
     */
    public StreamingEngine(AudioEngine.Listener listener) {
        this.listener = listener;
    }

    /**
     * 打开曲目并准备好音频线。只解析头部，不读音频数据，耗时以毫秒计。
     * @param trackPath 曲目文件路径
     */
    public void load(String trackPath) {
        long start = System.currentTimeMillis();
        try {
            openLine(trackPath);
            Diag.log("加载完成 " + trackPath + "，耗时 " + (System.currentTimeMillis() - start) + "ms"
                    + "，读缓冲 " + bufferBytes(source.format()) / 1024 + "KB");
        } catch (Exception e) {
            Diag.log("加载音频失败 " + trackPath, e);
            System.err.println("Exception occur on initial the Audio Stream");
            System.exit(-1);
        } catch (Throwable t) {
            // 只捕 Exception 会漏掉 OutOfMemoryError：那样异常会直接掀掉工作线程，
            // 界面还停在"播放中"，看不出任何征兆
            Diag.log("加载音频抛出非 Exception 错误 " + trackPath, t);
            throw t;
        }
    }

    /** 开帧源与音频线。帧源拿到而线拿不到时把帧源一起收掉，别留半个打开的文件 */
    private void openLine(String trackPath) throws IOException, LineUnavailableException {
        WavFrameSource opened = WavFrameSource.open(new File(trackPath));
        AudioFormat format = opened.format();
        try {
            this.line = AudioSystem.getSourceDataLine(format);
            this.line.open(format, bufferBytes(format));
        } catch (LineUnavailableException | IllegalArgumentException e) {
            closeQuietly(opened);
            this.line = null;
            throw e;
        }
        this.source = opened;
        this.state = PlaybackState.Stopped;
        this.lineFrameOffset = 0;
        this.halted = false;
    }

    @Override
    public void play() {
        synchronized (lock) {
            if (line == null || closed || failed) return;
            halted = false;
            try {
                // 先让线转起来：暂停后继续只是重新 start，线的缓冲与计数都不动
                line.start();
            } catch (Throwable t) {
                // 出声失败必须留下痕迹：否则状态还停在原处，调用方以为一直在播
                fail(t);
                throw t;
            }
            state = PlaybackState.Playing;
            if (player == null || !player.isAlive()) {
                player = Thread.ofVirtual().name("audioplayer-engine").start(this::pump);
            }
        }
    }

    @Override
    public void pause() {
        synchronized (lock) {
            if (line == null || closed) return;
            halted = true;
            if (state == PlaybackState.Playing) state = PlaybackState.Paused;
        }
        // stop() 让阻塞中的 write / drain 立即返回，播放循环下一轮看到 halted 就退出
        this.line.stop();
        awaitPlayerExit();
    }

    @Override
    public void rewind() {
        synchronized (lock) {
            if (source == null || line == null || closed) return;
            halted = true;
            state = PlaybackState.Stopped;
        }
        stopPlayer();
        synchronized (lock) {
            try {
                source.seekFrame(0);
            } catch (IOException e) {
                Diag.log("回零失败", e);
            }
            // 线上的累计位置不回退，靠偏移把它重新对齐到第 0 帧
            lineFrameOffset = line.getLongFramePosition();
            halted = false;
            repeat = false;
        }
    }

    @Override
    public void seek(long positionMs) {
        boolean resume;
        long targetFrame;
        synchronized (lock) {
            if (source == null || line == null || closed || failed) return;
            resume = state == PlaybackState.Playing;
            targetFrame = source.frameForMs(positionMs);
            // halted 只让播放循环退出，对外状态不变——这是"跳转"，不是"暂停"
            halted = true;
        }
        stopPlayer();
        synchronized (lock) {
            try {
                source.seekFrame(targetFrame);
            } catch (IOException e) {
                Diag.log("跳转失败 position=" + positionMs, e);
            }
            // 缓冲里已写入的旧位置音频必须丢掉，否则跳转后还会响最多一秒的旧内容
            lineFrameOffset = line.getLongFramePosition() - targetFrame;
            halted = false;
            if (resume && !closed && state == PlaybackState.Playing) {
                line.start();
                if (player == null || !player.isAlive()) {
                    player = Thread.ofVirtual().name("audioplayer-engine").start(this::pump);
                }
            }
        }
    }

    @Override
    public void setRepeat(boolean repeat) {
        // 循环是播放循环读到 data 末尾时的行为，这里只翻标志，无需打断播放
        this.repeat = repeat;
    }

    @Override
    public Progress progress() {
        WavFrameSource current;
        SourceDataLine output;
        long offset;
        synchronized (lock) {
            current = this.source;
            output = this.line;
            offset = this.lineFrameOffset;
        }
        if (current == null) return new Progress(0, 0);
        long totalMs = current.durationMs();
        if (output == null || closed) return new Progress(0, totalMs);
        long linePosition;
        try {
            linePosition = output.getLongFramePosition();
        } catch (IllegalStateException e) {
            // 进度线程读到一半，引擎正好被关掉：这一拍不再报位置
            return new Progress(0, totalMs);
        }
        long frames = current.frameCount();
        long played = linePosition - offset;
        if (frames > 0 && played > frames) {
            // 循环播放时线的位置一路累加、永远超过总时长，取余才是本轮内的位置——
            // 否则时间表播到末尾就卡住不回零
            played %= frames;
        }
        if (played < 0) played = 0;
        float rate = current.format().getFrameRate();
        long positionMs = rate > 0 ? Math.min(totalMs, Math.round(played * 1000.0 / rate)) : 0;
        return new Progress(positionMs, totalMs);
    }

    @Override
    public boolean isUsable() {
        return this.line != null && !this.closed && !this.failed;
    }

    @Override
    public void close() {
        synchronized (lock) {
            // 幂等：被取代的启动与取而代之的停止可能都会来关同一个引擎，
            // 第二次关闭抛异常会走到下面的 System.exit(-1)，把整个程序带走
            if (this.closed) return;
            if (this.source == null || this.line == null) return;
            this.closed = true;
            this.halted = true;
            this.state = PlaybackState.Stopped;
        }
        try {
            stopPlayer();
            this.line.close();
            this.source.close();
        } catch (Exception e) {
            Diag.log("关闭音频流失败", e);
            System.err.println("Exception occur on stop music");
            System.exit(-1);
        }
    }

    /**
     * 播放循环：读帧 → 写线。写满阻塞在 write 内部，锁不在它手上，
     * 所以暂停/跳转/关流随时能接管；缓冲只有一秒音频，最长等这一秒。
     */
    private void pump() {
        byte[] buffer;
        synchronized (lock) {
            if (source == null) return;
            buffer = new byte[bufferBytes(source.format())];
        }
        while (true) {
            int read = -1;
            synchronized (lock) {
                if (!canSound()) return;
                try {
                    read = source.read(buffer, 0, buffer.length);
                    if (read < 0 && repeat && !closed) {
                        // 一轮播完：回跳第 0 帧，进度靠取余自然回零
                        source.seekFrame(0);
                        continue;
                    }
                } catch (IOException e) {
                    // 读盘坏了就没有声音可出：收成停止并报给会话，别把界面留在"播放中"
                    Diag.log("播放循环读帧失败", e);
                    fail(e);
                }
            }
            if (failed) {
                listener.stopped();
                return;
            }
            if (read < 0) {
                finishNaturally();
                return;
            }
            try {
                this.line.write(buffer, 0, read);
            } catch (IllegalStateException e) {
                // 线被关掉了，没有声音可出，也不必再报状态
                return;
            }
        }
    }

    /** 曲目自然播完：排空缓冲里的尾音，再把状态收成停止并报给会话 */
    private void finishNaturally() {
        try {
            // drain 会等缓冲播完；pause / close 调 stop() 会让它立即返回
            this.line.drain();
        } catch (IllegalStateException ignored) {
        }
        boolean natural;
        synchronized (lock) {
            // 暂停/停止/关流引起的停止不算，别把界面打回停止态
            natural = !halted && !closed && state == PlaybackState.Playing;
            if (natural) state = PlaybackState.Stopped;
        }
        if (natural) listener.stopped();
    }

    /** 播放循环是否还该出声。调用方需持有 lock */
    private boolean canSound() {
        return !halted && !closed && !failed && state == PlaybackState.Playing;
    }

    /** 让播放循环退出并丢掉线上没播的音频。跳转与回零都要先把这一步做完再动帧源 */
    private void stopPlayer() {
        if (this.line == null) return;
        // 先停线把阻塞中的 write 叫醒，等写者真的退出，再 flush——
        // 反过来会把正要写入的那一小块留在缓冲里
        this.line.stop();
        awaitPlayerExit();
        this.line.flush();
    }

    private void awaitPlayerExit() {
        Thread running = this.player;
        if (running == null || running == Thread.currentThread()) return;
        try {
            running.join(PLAYER_JOIN_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 读缓冲字节数：约一秒音频，向上取整到整帧。line.open 与 write 都要求整帧 */
    private static int bufferBytes(AudioFormat format) {
        int frameSize = Math.max(1, format.getFrameSize());
        long bytes = Math.round(format.getFrameRate() * frameSize * READ_BUFFER_MS / 1000.0);
        return (int) ((bytes / frameSize) * frameSize);
    }

    private void fail(Throwable t) {
        Diag.log("出声失败", t);
        this.failed = true;
        this.halted = true;
        synchronized (lock) {
            this.state = PlaybackState.Stopped;
        }
    }

    private static void closeQuietly(WavFrameSource opened) {
        try {
            opened.close();
        } catch (IOException ignored) {
        }
    }
}
