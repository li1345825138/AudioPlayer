import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.File;
import java.io.IOException;

/**
 * Play Audio Stream Thread
 * @author li1345825138
 * @date 11/24/2022
 */
public class AudioStreamRunnable implements Runnable {

    /**
     * Music Playing Status
     */
    public enum MusicStatus {Playing, Pause, Stop};

    // music current status
    private volatile MusicStatus status;

    // 状态变化的信号，供等待开始的调用方阻塞等待，取代自旋忙等
    private final Object statusLock = new Object();

    // 是否单曲循环。只是标志位，真正的循环在开始播放时（或播放中切换时）才交给 Clip
    private volatile boolean repeat;

    // 用户是否已经要求暂停。用来处理"启动还没完成就被暂停"这一种时序
    private volatile boolean paused;

    // 音频流是否已经关闭，用来让关闭动作可重复调用
    private volatile boolean closed;

    // 出声本身失败了。等待方靠它判定"再等也不会有声音"，否则会一直空转下去
    private volatile boolean failed;

    // music file full path
    private String musicFullPath;

    // Audio Input Stream from music file
    private AudioInputStream audioInputStream;

    // Music clip to play music
    private Clip clip;

    /**
     * Play music Runnable Contractor
     * This Constructor didn't set up anything
     * Set up the properties before run it
     */
    public AudioStreamRunnable() {
        this.status = MusicStatus.Stop;
        this.musicFullPath = null;
        this.audioInputStream = null;
        this.clip = null;
    }

    /**
     * Play music Runnable Contractor
     * @param musicPath music files locate root path
     * @param musicName music file name
     */
    public AudioStreamRunnable(String musicPath, String musicName){
        StringBuilder sb = new StringBuilder(musicPath);
        sb.append(musicName).append(".wav");
        this.musicFullPath = sb.toString();
        try {
            initialAudioStream();
        } catch (Exception e) {
            System.err.println("Exception occur on initial the Audio Stream");
            System.exit(-1);
        }
    }

    /**
     * Set up Music Audio properties
     * @param musicPath music files locate root path
     * @param musicName music file name
     */
    public void setMusicProperties(String musicPath, String musicName) {
        StringBuilder sb = new StringBuilder(musicPath);
        sb.append(musicName).append(".wav");
        this.musicFullPath = sb.toString();
        long start = System.currentTimeMillis();
        try {
            initialAudioStream();
            Diag.log("加载完成 " + musicName + "，耗时 " + (System.currentTimeMillis() - start) + "ms");
        } catch (Exception e) {
            // 只捕 Exception 会漏掉 OutOfMemoryError：那样异常会直接掀掉这个虚拟线程，
            // 界面还停在"播放中"，看不出任何征兆
            Diag.log("加载音频失败 " + musicName, e);
            System.err.println("Exception occur on initial the Audio Stream");
            System.exit(-1);
        } catch (Throwable t) {
            Diag.log("加载音频抛出非 Exception 错误 " + musicName, t);
            throw t;
        }
    }

    /**
     * Initial Audio Stream
     */
    private void initialAudioStream() throws UnsupportedAudioFileException, IOException, LineUnavailableException {
        this.audioInputStream = AudioSystem.getAudioInputStream(new File(this.musicFullPath));
        this.clip = AudioSystem.getClip();
        this.clip.open(this.audioInputStream);
        this.clip.setFramePosition(0);
        this.status = MusicStatus.Stop;
        // 曲目自然播完时没有任何人会来改状态，靠这条事件把状态收成 Stop。
        // 不能靠轮询 clip.isRunning()：它在 start() 之后要过一会儿才变 true，
        // 会把"刚开始播"误判成"已播完"，监视线程立刻收尾——音乐就自己停了。
        this.clip.addLineListener(event -> {
            if (event.getType() != LineEvent.Type.STOP) return;
            synchronized (statusLock) {
                // 暂停/停止是我们自己置的状态，别被这条"播完了"盖掉
                if (this.status == MusicStatus.Playing) this.status = MusicStatus.Stop;
                statusLock.notifyAll();
            }
        });
    }

    /**
     * Set is music keep playing repeatly
     * If isLoop is true, music will be playing repeatedly
     * If isLoop is false, music will stop until finished
     * @param repeat repeat condition
     */
    public void setRepeat(boolean repeat) {
        this.repeat = repeat;
        // Clip.loop 是播放动作不是设置项：只在真的在播时才用它切换循环，
        // 否则会对一个还没开播的 Clip 发出播放指令。
        // 与 pause/close 抢同一把锁，免得检查完 isRunning 又在对方关流时去操作 Clip。
        synchronized (this) {
            if (this.clip == null || !this.clip.isRunning()) return;
            this.clip.loop(repeat ? Clip.LOOP_CONTINUOUSLY : 0);
        }
    }

    /**
     * Pause Music play
     * 先置状态再停 clip：否则监视线程会瞬间看到"既没在播也没暂停"，误判成曲目播完。
     * 若暂停发生在启动完成之前，这里只记下标志并叫醒等待方，交由 run() 放弃本次播放。
     */
    public void pauseAudioStream() {
        if (this.clip == null) return;
        synchronized (this) {
            this.paused = true;
            boolean wasPlaying = this.status == MusicStatus.Playing;
            synchronized (statusLock) {
                this.status = MusicStatus.Pause;
                statusLock.notifyAll();
            }
            if (!wasPlaying) return;   // 还没开播，没有正在响的声音要停
            awaitStopped();
        }
    }

    /**
     * 从暂停处继续播放
     * Clip 的 start/stop 不重置播放位置，所以继续播和首次播对 Clip 的操作相同
     */
    public void resumeAudioStream() {
        if (this.clip == null) return;
        synchronized (this) {
            this.paused = false;
            playFromCurrentPosition();
        }
    }

    /**
     * 回到曲目起点并收起播放状态，但保留已经解码好的音频线。
     * 与 stopMusic 的区别就是「不关」：同一首歌再播时可以直接从头放，
     * 不必重新读盘、不必把整段 PCM 再解一遍。代价是这份 PCM 会一直留在堆里。
     */
    public synchronized void rewind() {
        if (this.clip == null || this.closed) return;
        awaitStopped();
        this.clip.setFramePosition(0);
        this.paused = false;
        this.repeat = false;
        synchronized (statusLock) {
            this.status = MusicStatus.Stop;
            statusLock.notifyAll();
        }
    }

    /**
     * 引擎是否还持有可播放的音频线。
     * 关过或出声失败过的引擎再 start 会抛异常，而等待「开始出声」的循环看不出这一点，
     * 会一直空等下去——所以复用之前必须先问这一句。
     */
    public boolean isUsable() {
        return this.clip != null && !this.closed && !this.failed;
    }

    /** 停稳音频线。stop() 是异步的，回零与关流之前都得先等它真的停下来 */
    private void awaitStopped() {
        if (!this.clip.isRunning()) return;
        this.clip.stop();
        while (this.clip.isRunning());  // wait for complete stop
    }

    /** 从当前位置开始出声。调用方需持有 this 锁。 */
    private void playFromCurrentPosition() {
        if (this.paused) {
            Diag.log("放弃播放：启动途中已被暂停");
            return;
        }
        // loop 也是"从当前位置开始播放"，所以它同时承担了开始播放与开启循环两件事
        if (this.repeat) {
            this.clip.loop(Clip.LOOP_CONTINUOUSLY);
        } else {
            this.clip.start();
        }
        synchronized (statusLock) {
            this.status = MusicStatus.Playing;
            statusLock.notifyAll();
        }
        Diag.log("开始出声：repeat=" + this.repeat + " position=" + this.clip.getMicrosecondPosition() / 1000 + "ms"
                + " / 总长 " + this.clip.getMicrosecondLength() / 1000 + "ms");
    }

    /**
     * Close Music Audio Stream
     * @throws IOException if input or output error
     * @throws SecurityException if the clip line cannot be close
     */
    private synchronized void closeAudioStream() throws IOException, SecurityException {
        // 幂等：被取代的启动与取而代之的停止可能都会来关同一个引擎，
        // 第二次关闭抛异常会走到 stopMusic 的 System.exit(-1)，把整个程序带走
        if (this.closed) return;
        if (this.audioInputStream == null || this.clip == null) return;
        this.closed = true;
        awaitStopped();
        this.clip.close();
        this.audioInputStream.close();
    }

    /**
     * 引擎是否还在一次播放会话之中（正在播或暂停）。
     * 曲目自然播完时由 Clip 的 STOP 事件把状态收成 Stop。
     * @return 会话是否仍然活跃
     */
    public boolean isActive() {
        return this.status != MusicStatus.Stop;
    }

    /**
     * Set Music play Status
     * @param status new status
     */
    public synchronized void setStatus(MusicStatus status) {
        this.status = status;
    }

    /**
     * 阻塞等待音频开始播放，取代原来的自旋忙等
     * @param timeoutMs 最长等待毫秒数
     * @return 是否已经进入播放状态
     */
    public boolean awaitPlaying(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (statusLock) {
            while (this.status != MusicStatus.Playing) {
                // 用户在启动期间按了暂停，这不是启动失败，不必空等到超时
                if (this.paused) return false;
                // 出声已经报错，再等也不会有声音
                if (this.failed) return false;
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) return false;
                try {
                    statusLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Get current playback position in milliseconds
     * @return current position in milliseconds, 0 if not playing
     */
    public long getCurrentPosition() {
        if (this.clip == null) return 0;
        long position = this.clip.getMicrosecondPosition() / 1000;
        long total = getTotalDuration();
        // DataLine 的位置是"音频线打开以来的累计量"，循环播放时它会一直超过总时长，
        // 取余才是本轮循环内的位置——否则时间表播到末尾就卡住不回零
        if (total > 0 && position > total) {
            position %= total;
        }
        return position;
    }

    /**
     * Get total duration of the audio clip in milliseconds
     * @return total duration in milliseconds, 0 if not available
     */
    public long getTotalDuration() {
        if (this.clip == null) return 0;
        return this.clip.getMicrosecondLength() / 1000;
    }

    /**
     * Set playback position in milliseconds
     * @param position position in milliseconds
     */
    public void setPosition(long position) {
        if (this.clip == null) return;
        long microseconds = position * 1000;
        if (microseconds < 0) microseconds = 0;
        long maxMicros = this.clip.getMicrosecondLength();
        if (microseconds > maxMicros) microseconds = maxMicros;
        this.clip.setMicrosecondPosition(microseconds);
    }

    /**
     * stop the current playing music
     */
    public synchronized void stopMusic() {
        if (this.clip == null) return;
        // closed 之后不能再去问 Clip 位置，已关闭的数据线行为未定义
        Diag.log("关闭引擎：" + (closed ? "已关闭过" : "已播放到 " + this.clip.getMicrosecondPosition() / 1000 + "ms"));
        try {
            closeAudioStream();
            this.status = MusicStatus.Stop;
        } catch (Exception e) {
            Diag.log("关闭音频流失败", e);
            System.err.println("Exception occur on stop music");
            System.exit(-1);
        }
    }

    @Override
    public void run() {

        // Just for secure check
        if (this.audioInputStream == null || this.clip == null) return;
        try {
            synchronized (this) {
                playFromCurrentPosition();
            }
        } catch (Throwable t) {
            // 出声失败必须留下痕迹并叫醒等待方。否则异常掀掉本线程、状态还停在 Stop，
            // 而界面仍显示"播放中"——等它出声的那个循环会永远空转下去。
            Diag.log("出声失败", t);
            this.failed = true;
            synchronized (statusLock) {
                this.status = MusicStatus.Stop;
                statusLock.notifyAll();
            }
        }
    }
}
