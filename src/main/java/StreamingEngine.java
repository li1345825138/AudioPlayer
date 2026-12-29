import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * 流式实现的音频引擎，接缝的生产侧适配器。
 *
 * {@link FrameSource} 顺序读帧，{@link SourceDataLine} 写满即阻塞形成天然背压，
 * 常驻内存只有约一秒的读缓冲，与曲目总长无关——旧 Clip 实现会把整段 PCM 灌进堆
 * （本机那首 32 分钟的 wav 就是 320MB，装载要数秒）。
 *
 * 线程模型：引擎命令由播放会话的单线程按序调用，而读帧写线要一直跑，所以
 * {@link #play} 只负责起一根播放线程并立刻返回；{@link #pause()} / {@link #close()} /
 * {@link #seek(long)} / {@link #rewind()} 会先让那根线程退出再动音频线，
 * 出声期间不会有第二个写者。
 *
 * 任何失败都不退出进程：装载失败把原因抛给调用方，播到中途失败报给监听者，关闭失败只写诊断日志。
 *
 * @author li1345825138
 * @date 11/20/2026
 */
public final class StreamingEngine implements AudioEngine {

    /** 读缓冲的音频时长目标（毫秒）。写满即阻塞，常驻内存约等于这个值 */
    private static final long READ_BUFFER_MS = 1000;

    /** 等播放线程退出的上限。写缓冲一秒以内，超过这个数说明线已经不听使唤了 */
    private static final long PLAYER_JOIN_MS = 2000;

    /** 播放线程与音频线的守护：读帧、seek、关流都在它后面 */
    private final Object lock = new Object();

    // 这一次出声的事件交给谁，每次 play 换一个。只在 lock 之后动：上报前要在判定停下的同一次加锁里取出来
    private AudioEngine.Listener listener;

    // 是否算在播。暂停与停止在引擎里没有区别，三态的播放状态归播放会话
    private boolean playing;

    // 是否单曲循环。真正的循环是播放循环读到 data 末尾时回跳第 0 帧
    private volatile boolean repeat;

    // 播放循环此刻不该出声。暂停、seek、回零、关流都用它让循环在下一轮退出
    private volatile boolean halted;

    /**
     * 播放循环被要求停下过几次，写线返回之后靠它辨认这期间有没有人打断。只看 halted 不够：
     * 等播放线程退出是有上限的，等不及的话，打断它的人会先放行，等它回来时 halted 已经又是 false。只在 lock 之后动。
     */
    private int halts;

    // 音频线是否已经关闭，用来让关闭动作可重复调用
    private volatile boolean closed;

    // 出声失败或播到中途失败过，这条引擎不能再用
    private volatile boolean failed;

    // 按帧读取的数据源，读取与跳转只在 lock 之后动
    private final FrameSource source;

    // 输出音频线
    private final SourceDataLine line;

    /**
     * 读缓冲。position 与 limit 之间是已经从帧源读出、还没写进音频线的那一段。
     * 暂停会打断写到一半的 write，而帧源的读取位置已经越过这一块；播放线程随后退出，所以没写完的
     * 要留在这里，由继续时新起的那一根先补上。跳转、回零与关闭丢弃它。
     * 内容只由播放线程读写（同一时刻最多一根），position 与 limit 只在 lock 之后动。
     */
    private final ByteBuffer unwritten;

    // 播放循环线程；每轮播放起一根，退出后留着引用供判活
    private Thread player;

    /**
     * 音频线的帧计数与曲目帧号之间的偏移。
     * 线的位置是"打开以来的累计量"，跳转与回零之后要重新对齐，否则进度不归零。
     * 只在 lock 之后写；进度读数不加锁地读它，播放循环读盘时一直占着 lock，不能让界面跟着等。
     */
    private volatile long lineFrameOffset;

    /**
     * 自己播完了，还没有再出声、跳转或回零。这期间进度就是总时长，不看音频线的位置：Repeat 循环过的话，
     * 取余会把恰好在末尾读成在开头；设备才开始出声的话，位置还会往前走。写入规则与 lineFrameOffset 相同。
     */
    private volatile boolean playedToEnd;

    /**
     * 音频线的帧计数走到这里，写进去的才算全部放完；等尾音返回之后靠它辨认尾音放完了没有。
     * 每写进去一段就往后挪，跳转与回零之后重新对齐。只在 lock 之后动。
     */
    private long lineEnd;

    /**
     * 这一次出声从音频线的哪一帧起。出声、继续与跳转都重新取，回零之后由下一次出声取。只在 lock 之后动。
     * 位置一直没有越过它，说明设备还没开始出声，不能当成出声之后坏了。
     */
    private long soundStart;

    private StreamingEngine(FrameSource source, SourceDataLine line) {
        this.source = source;
        this.line = line;
        this.unwritten = ByteBuffer.allocate(bufferBytes(source.format())).limit(0);
    }

    /**
     * 打开曲目并准备好音频线。只解析头部、不解码：WAV 只读几十字节；MP3 要把整个文件的 MP3 帧头扫一遍，
     * 耗时与文件大小成正比，几 MB 的文件仍以毫秒计。
     * @param trackPath 曲目文件路径
     * @return 已经装载好的引擎
     * @throws IOException 装载失败，约定同 {@link AudioEngineFactory#create}
     */
    public static StreamingEngine open(String trackPath) throws IOException {
        long start = System.currentTimeMillis();
        // 系统给的"找不到文件"随系统语言变，这一种最常见（曲目被删了还没刷新曲库），自己说清楚
        if (!new File(trackPath).isFile()) throw new UserFacingException("The file is missing: " + trackPath);
        StreamingEngine engine = openLine(trackPath);
        Diag.log("加载完成 " + trackPath + "，耗时 " + (System.currentTimeMillis() - start) + "ms"
                + "，读缓冲 " + bufferBytes(engine.source.format()) / 1024 + "KB");
        return engine;
    }

    /** 开帧源与音频线。帧源拿到而线拿不到时把帧源一起收掉，别留半个打开的文件 */
    private static StreamingEngine openLine(String trackPath) throws IOException {
        FrameSource opened = FrameSource.open(new File(trackPath));
        AudioFormat format = opened.format();
        try {
            return openOn(opened, AudioSystem.getSourceDataLine(format));
        } catch (LineUnavailableException | RuntimeException e) {
            closeQuietly(opened);
            Diag.log("打开音频线失败 " + trackPath, e);
            // 说清楚问题在设备这一头，别让用户以为是文件坏了
            throw new UserFacingException("The audio output device could not be opened for " + format, e);
        }
    }

    /**
     * 打开给定的输出音频线，在它上面装好引擎。包内可见是为了让断言换掉输出音频线，生产代码一律走 {@link #open}。
     * @param source 已经打开的帧源，成功之后归引擎关闭
     * @param line 还没有打开的输出音频线
     */
    static StreamingEngine openOn(FrameSource source, SourceDataLine line) throws LineUnavailableException {
        line.open(source.format(), bufferBytes(source.format()));
        return new StreamingEngine(source, line);
    }

    @Override
    public void play(AudioEngine.Listener listener) throws IOException {
        synchronized (lock) {
            // 不能悄悄返回：调用方会以为已经在播，界面停在"播放中"却没有声音
            if (closed || failed) throw new UserFacingException("The audio output is no longer available");
            halted = false;
            try {
                // 要在线转起来之前取，转起来位置就会走
                soundStart = line.getLongFramePosition();
                // 先让线转起来：暂停后继续只是重新 start，线的缓冲与计数都不动
                line.start();
            } catch (Throwable t) {
                // 出声失败必须留下痕迹：否则状态还停在原处，调用方以为一直在播
                fail("出声失败", t);
                throw t;
            }
            this.listener = listener;
            playedToEnd = false;
            playing = true;
            ensurePlayer();
        }
    }

    /** 播放线程不在跑就起一根，保证同一时刻最多一个写者。调用方需持有 lock */
    private void ensurePlayer() {
        if (player == null || !player.isAlive()) {
            player = Thread.ofVirtual().name("audioplayer-engine").start(this::runPlayer);
        }
    }

    @Override
    public void pause() {
        synchronized (lock) {
            if (closed) return;
            halt();
            playing = false;
        }
        // stop() 让阻塞中的 write / drain 立即返回，播放循环下一轮看到 halted 就退出，没写完的留给下一次 play()
        this.line.stop();
        awaitPlayerExit();
    }

    @Override
    public void rewind() {
        synchronized (lock) {
            if (closed) return;
            halt();
            playing = false;
        }
        reposition("回零失败", () -> {
            source.seekFrame(0);
            // 线上的累计位置不回退，靠偏移把它重新对齐到第 0 帧
            lineEnd = line.getLongFramePosition();
            lineFrameOffset = lineEnd;
            playedToEnd = false;
            halted = false;
            repeat = false;
        });
    }

    @Override
    public void seek(long positionMs) {
        long targetFrame;
        synchronized (lock) {
            if (closed || failed) return;
            targetFrame = source.frameForMs(positionMs);
            // halted 只让播放循环退出，对外状态不变——这是"跳转"，不是"暂停"
            halt();
        }
        reposition("跳转失败", () -> {
            source.seekFrame(targetFrame);
            // 缓冲里已写入的旧位置音频必须丢掉，否则跳转后还会响最多一秒的旧内容
            lineEnd = line.getLongFramePosition();
            soundStart = lineEnd;
            lineFrameOffset = lineEnd - targetFrame;
            playedToEnd = false;
            halted = false;
            if (playing) {
                line.start();
                ensurePlayer();
            }
        });
    }

    /**
     * 跳转与回零共用：先让播放线程退出，再持有 lock 挪位置。
     * 中途抛出异常时，播放循环已经停下，音频线停在什么状态也说不准，这条引擎不能再用，与播到中途失败之后一样。
     * 这里不在播放循环里，所以由调用方拿到异常，不报给监听者。
     */
    private void reposition(String failure, Runnable move) {
        try {
            stopPlayer();
            synchronized (lock) {
                move.run();
            }
        } catch (Throwable t) {
            fail(failure, t);
            throw t;
        }
    }

    @Override
    public void setRepeat(boolean repeat) {
        // 循环是播放循环读到 data 末尾时的行为，这里只翻标志，无需打断播放
        this.repeat = repeat;
    }

    @Override
    public Progress progress() {
        long offset = this.lineFrameOffset;
        long totalMs = source.durationMs();
        if (closed) return new Progress(0, totalMs);
        if (playedToEnd) return new Progress(totalMs, totalMs);
        long linePosition;
        try {
            linePosition = line.getLongFramePosition();
        } catch (IllegalStateException e) {
            // 进度线程读到一半，引擎正好被关掉：这一拍不再报位置
            return new Progress(0, totalMs);
        }
        long frames = source.frameCount();
        long played = linePosition - offset;
        if (frames > 0 && played > frames) {
            // 循环播放时线的位置一路累加、永远超过总时长，取余才是本轮内的位置——
            // 否则时间表播到末尾就卡住不回零
            played %= frames;
        }
        if (played < 0) played = 0;
        return new Progress(Math.min(totalMs, source.msForFrame(played)), totalMs);
    }

    @Override
    public boolean isUsable() {
        return !this.closed && !this.failed;
    }

    @Override
    public void close() {
        synchronized (lock) {
            // 幂等：被取代的启动与取而代之的停止可能都会来关同一个引擎
            if (this.closed) return;
            this.closed = true;
            halt();
            this.playing = false;
        }
        try {
            stopPlayer();
            this.line.close();
        } catch (Exception e) {
            Diag.log("关闭音频线失败", e);
        }
        // 音频线关不掉也要把文件放掉：程序会继续跑，漏掉的句柄会一直占着这首曲目
        try {
            this.source.close();
        } catch (IOException e) {
            Diag.log("关闭曲目文件失败", e);
        }
    }

    /** 播放线程从头到尾做的事。播到中途失败只从这里上报：播放循环里不论哪一步抛出异常，都到这里来 */
    private void runPlayer() {
        try {
            pump();
        } catch (Throwable t) {
            AudioEngine.Listener reporting;
            synchronized (lock) {
                // 有人正要它停下，就不算它自己停的（线被关掉时写线也会抛异常）。
                // 真坏了的话，下次出声还会再碰到
                if (!canSound()) {
                    Diag.log("播放循环已被要求停下，这个异常不上报", t);
                    return;
                }
                fail("播到中途失败", t);
                reporting = listener;
            }
            reporting.failed(t);
        }
    }

    /**
     * 播放循环：读帧 → 写线。写满阻塞在 write 内部，锁不在它手上，
     * 所以暂停/跳转/关流随时能接管；缓冲只有一秒音频，最长等这一秒。
     */
    private void pump() throws IOException {
        while (true) {
            int from;
            int length;
            int haltsBefore;
            synchronized (lock) {
                if (!canSound()) return;
                // 上一块写完了才读新的：被暂停打断的那一块先补上，一帧不丢
                if (!unwritten.hasRemaining()) {
                    int read = source.read(unwritten.array(), 0, unwritten.capacity());
                    // 总帧数为 0 的曲目没有内容可循环，回跳只会原地空转：开着 Repeat 也算自己播完
                    if (read < 0 && repeat && source.frameCount() > 0) {
                        // 一轮播完：回跳第 0 帧，进度靠取余自然回零
                        source.seekFrame(0);
                        continue;
                    }
                    unwritten.clear().limit(Math.max(read, 0));
                }
                from = unwritten.position();
                length = unwritten.remaining();
                haltsBefore = halts;
            }
            if (length == 0) {
                // 没有剩下的，也读不出新的：到末尾了
                if (finishNaturally(haltsBefore)) return;
                continue;
            }
            // 写到一半被停线打断时提前返回，返回值才是真正写进去的字节数
            int written = this.line.write(unwritten.array(), from, length);
            synchronized (lock) {
                // 一点也没写进去，要么是被打断了，要么是输出设备失效。打断的人都是先在锁里 halt() 再停线，
                // 所以被打断的这时一定看得到。没人打断就是失效：留着这一块会原地空转，丢掉会被当成自己播完
                if (written <= 0 && halts == haltsBefore) {
                    throw deviceLost();
                }
                // 等不及这根线程退出就跳转的话，这一段已经被丢弃（limit 为 0），不能再往前推，也不算进 lineEnd
                int before = unwritten.position();
                unwritten.position(Math.min(from + written, unwritten.limit()));
                lineEnd += (unwritten.position() - before) / source.format().getFrameSize();
            }
        }
    }

    /**
     * 曲目写完了：等缓冲里的尾音放完，再把状态收成停止并报给会话。
     * @param haltsBefore 判定到末尾时的 {@link #halts}
     * @return 等的时候被人打断过则为 false，什么也没有报，该不该接着出声、从哪里出声要重新看
     * @throws UserFacingException 没有人打断，尾音却没放完
     */
    private boolean finishNaturally(int haltsBefore) throws UserFacingException {
        // drain 会等缓冲播完；pause / close 调 stop() 会让它立即返回
        this.line.drain();
        AudioEngine.Listener reporting;
        synchronized (lock) {
            // 暂停/停止/跳转/关流都会让 drain 提前返回，尾音没放完不怪设备。只看此刻该不该出声不够，理由同 halts
            if (halts != haltsBefore || !canSound()) return false;
            // 没人打断，drain 却没等到尾音放完：设备失效时位置不再动，JDK 的 drain 等一会儿就自己返回。
            // 设备迟迟没开始出声时它也会这样返回，那不是坏了：这一次出声以来一帧也没放出来的，照样算自己播完
            long position = line.getLongFramePosition();
            if (position < lineEnd && position > soundStart) throw deviceLost();
            playedToEnd = true;
            playing = false;
            reporting = listener;
        }
        reporting.finished();
        return true;
    }

    /** 输出设备失效。写不进去与尾音没放完是同一件事，给用户看的原因只有这一句 */
    private static UserFacingException deviceLost() {
        return new UserFacingException("The audio output device stopped working");
    }

    /** 要求播放循环停下。之后还要停线，才能叫醒阻塞中的 write；先后不能反过来，见 {@link #pump}。调用方需持有 lock */
    private void halt() {
        halted = true;
        halts++;
    }

    /** 播放循环是否还该出声。关闭与出声失败都会把 playing 一并收掉，不必另查。调用方需持有 lock */
    private boolean canSound() {
        return !halted && playing;
    }

    /** 让播放循环退出，并丢掉线上没播的与手上没写完的音频。跳转与回零都要先把这一步做完再动帧源 */
    private void stopPlayer() {
        // 先停线把阻塞中的 write 叫醒，等写者真的退出，再 flush——
        // 反过来会把正要写入的那一小块留在缓冲里
        this.line.stop();
        awaitPlayerExit();
        this.line.flush();
        synchronized (lock) {
            unwritten.limit(0);
        }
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

    /** 读缓冲字节数：约一秒音频，向下取整到整帧。line.open 与 write 都要求整帧 */
    private static int bufferBytes(AudioFormat format) {
        int frameSize = Math.max(1, format.getFrameSize());
        long bytes = Math.round(format.getFrameRate() * frameSize * READ_BUFFER_MS / 1000.0);
        return (int) ((bytes / frameSize) * frameSize);
    }

    /** 这条引擎从此不能再用。what 是哪一种播放失败，只写进诊断日志 */
    private void fail(String what, Throwable t) {
        Diag.log(what, t);
        this.failed = true;
        this.halted = true;
        synchronized (lock) {
            this.playing = false;
        }
    }

    private static void closeQuietly(FrameSource opened) {
        try {
            opened.close();
        } catch (IOException ignored) {
        }
    }
}
