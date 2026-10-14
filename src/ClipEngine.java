import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.File;
import java.io.IOException;

/**
 * 用 Clip 实现的音频引擎，接缝的生产侧适配器。
 *
 * Clip 会把整段 PCM 预加载进内存，本机那首 32 分钟的 wav 就是 320MB，装载耗时以秒计——
 * 所以装载必须放到工作线程上。
 * 装载失败与关闭失败仍然 System.exit(-1)（既有行为，原样保留在这里）。
 *
 * @author li1345825138
 * @date 11/24/2022
 */
public class ClipEngine implements AudioEngine {

    /** 引擎侧事件的去处。由播放会话提供 */
    private final AudioEngine.Listener listener;

    // 播放状态。取术语表里的三种，回零/关流之前先置状态，免得自己引起的停止被当成"播完了"
    private volatile PlaybackState state = PlaybackState.Stopped;

    // 状态变化的信号，兼作 setState 与判活之间的同步点
    private final Object stateLock = new Object();

    // 是否单曲循环。只是标志位，真正的循环在开始播放时（或播放中切换时）才交给 Clip
    private volatile boolean repeat;

    // 用户是否已经要求暂停
    private volatile boolean paused;

    // 音频线是否已经关闭，用来让关闭动作可重复调用
    private volatile boolean closed;

    // 出声本身失败了。等待方靠它判定"再等也不会有声音"
    private volatile boolean failed;

    // 曲目文件路径
    private String trackPath;

    // Audio Input Stream from music file
    private AudioInputStream audioInputStream;

    // Music clip to play music
    private Clip clip;

    /**
     * @param listener 引擎侧事件（曲目播完 / 被外力停）的去处
     */
    public ClipEngine(AudioEngine.Listener listener) {
        this.listener = listener;
    }

    /**
     * 读盘并解码一首曲目。耗时以秒计，调用方负责放到工作线程上。
     * @param trackPath 曲目文件路径
     */
    public void load(String trackPath) {
        this.trackPath = trackPath;
        long start = System.currentTimeMillis();
        try {
            openLine();
            Diag.log("加载完成 " + trackPath + "，耗时 " + (System.currentTimeMillis() - start) + "ms");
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

    /** 打开音频线并挂上事件监听 */
    private void openLine() throws UnsupportedAudioFileException, IOException, LineUnavailableException {
        this.audioInputStream = AudioSystem.getAudioInputStream(new File(this.trackPath));
        this.clip = AudioSystem.getClip();
        this.clip.open(this.audioInputStream);
        this.clip.setFramePosition(0);
        this.state = PlaybackState.Stopped;
        // 曲目自然播完时没有任何人会来改状态，靠这条事件把状态收成 Stopped 并报给会话。
        // 不能靠轮询 clip.isRunning()：它在 start() 之后要过一会儿才变 true，
        // 会把"刚开始播"误判成"已播完"——音乐就自己停了。
        this.clip.addLineListener(event -> {
            if (event.getType() != LineEvent.Type.STOP) return;
            boolean spontaneous;
            synchronized (stateLock) {
                // 我们自己停的时候会先把状态置成 Paused / Stopped，
                // 只有状态还停在 Playing 时来的 STOP 才是曲目播完了
                spontaneous = this.state == PlaybackState.Playing;
                this.state = PlaybackState.Stopped;
                stateLock.notifyAll();
            }
            if (spontaneous) listener.stopped();
        });
    }

    @Override
    public void play() {
        synchronized (this) {
            if (this.clip == null || this.closed || this.failed) return;
            try {
                this.paused = false;
                // loop 也是"从当前位置开始播放"，所以它同时承担了开始播放与开启循环两件事
                if (this.repeat) {
                    this.clip.loop(Clip.LOOP_CONTINUOUSLY);
                } else {
                    this.clip.start();
                }
                setState(PlaybackState.Playing);
            } catch (Throwable t) {
                // 出声失败必须留下痕迹：否则状态还停在原处，调用方以为一直在播
                fail(t);
                throw t;
            }
        }
    }

    @Override
    public void pause() {
        if (this.clip == null) return;
        synchronized (this) {
            this.paused = true;
            boolean wasPlaying = this.state == PlaybackState.Playing;
            // 先置状态再停线：否则监听器会把这声停止当成曲目播完
            setState(PlaybackState.Paused);
            if (!wasPlaying) return;   // 还没开播，没有正在响的声音要停
            awaitStopped();
        }
    }

    @Override
    public void rewind() {
        synchronized (this) {
            if (this.clip == null || this.closed) return;
            // 同样先置状态，免得这次主动停被监听器当成播完
            setState(PlaybackState.Stopped);
            awaitStopped();
            this.clip.setFramePosition(0);
            this.paused = false;
            this.repeat = false;
        }
    }

    @Override
    public void seek(long positionMs) {
        if (this.clip == null || this.closed) return;
        long microseconds = positionMs * 1000;
        if (microseconds < 0) microseconds = 0;
        long maxMicros = this.clip.getMicrosecondLength();
        if (microseconds > maxMicros) microseconds = maxMicros;
        this.clip.setMicrosecondPosition(microseconds);
    }

    @Override
    public void setRepeat(boolean repeat) {
        this.repeat = repeat;
        // Clip.loop 是播放动作不是设置项：只在真的在播时才用它切换循环，
        // 否则会对一个还没开播的 Clip 发出播放指令。
        // 与 pause / close 抢同一把锁，免得检查完 isRunning 又在对方关流时去操作 Clip。
        synchronized (this) {
            if (this.clip == null || !this.clip.isRunning()) return;
            this.clip.loop(repeat ? Clip.LOOP_CONTINUOUSLY : 0);
        }
    }

    @Override
    public Progress progress() {
        if (this.clip == null) return new Progress(0, 0);
        long total = this.clip.getMicrosecondLength() / 1000;
        long position = this.clip.getMicrosecondPosition() / 1000;
        // DataLine 的位置是"音频线打开以来的累计量"，循环播放时它会一直超过总时长，
        // 取余才是本轮循环内的位置——否则时间表播到末尾就卡住不回零
        if (total > 0 && position > total) {
            position %= total;
        }
        return new Progress(position, total);
    }

    @Override
    public boolean isUsable() {
        return this.clip != null && !this.closed && !this.failed;
    }

    @Override
    public void close() {
        synchronized (this) {
            // 幂等：被取代的启动与取而代之的停止可能都会来关同一个引擎，
            // 第二次关闭抛异常会走到下面的 System.exit(-1)，把整个程序带走
            if (this.closed) return;
            if (this.audioInputStream == null || this.clip == null) return;
            this.closed = true;
            setState(PlaybackState.Stopped);
            try {
                awaitStopped();
                this.clip.close();
                this.audioInputStream.close();
            } catch (Exception e) {
                Diag.log("关闭音频流失败", e);
                System.err.println("Exception occur on stop music");
                System.exit(-1);
            }
        }
    }

    /** 停稳音频线。stop() 是异步的，回零与关流之前都得先等它真的停下来 */
    private void awaitStopped() {
        if (!this.clip.isRunning()) return;
        this.clip.stop();
        while (this.clip.isRunning());  // wait for complete stop
    }

    private void fail(Throwable t) {
        Diag.log("出声失败", t);
        this.failed = true;
        setState(PlaybackState.Stopped);
    }

    private void setState(PlaybackState next) {
        synchronized (stateLock) {
            this.state = next;
            stateLock.notifyAll();
        }
    }

    // ================= 以下三个方法只服务于尚未切到会话的旧面板路径，第 2 步连同调用点一起删掉 =================

    /**
     * 出声，但用户在启动途中已经要求过暂停就放弃。
     * {@link #play()} 是「续播」语义（会把暂停标志清掉），而旧面板路径在装载完成后提交出声时，
     * 需要的是「这中间如果被要求暂停，就别出声」——原来由 run() 里的同一条守卫承担。
     */
    public void playUnlessPaused() {
        synchronized (this) {
            if (this.paused) {
                Diag.log("放弃播放：启动途中已被暂停");
                return;
            }
        }
        play();
    }

    /**
     * 阻塞等待音频开始播放，取代原来的自旋忙等
     * @param timeoutMs 最长等待毫秒数
     * @return 是否已经进入播放状态
     */
    public boolean awaitPlaying(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (stateLock) {
            while (this.state != PlaybackState.Playing) {
                // 用户在启动期间按了暂停，这不是启动失败，不必空等到超时
                if (this.paused) return false;
                // 出声已经报错，再等也不会有声音
                if (this.failed) return false;
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) return false;
                try {
                    stateLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    /** 引擎是否还在一次播放会话之中（正在播或暂停） */
    public boolean isActive() {
        return this.state != PlaybackState.Stopped;
    }
}
