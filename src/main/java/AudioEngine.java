import java.io.IOException;

/**
 * 音频引擎：播放会话与音频设备之间的那道接缝。
 *
 * 接口刻意只留下会话真正需要的东西。引擎侧那些容易背错的语义——「循环是播放动作不是设置项」、
 * 「暂停要等音频线停稳」、「关过的引擎不能再出声」——全部留在实现里，不进这里。
 *
 * 调用方与实现方共同要守的约定：
 * - 所有方法都不得在 EDT 上做耗时操作；{@link #pause()} 与 {@link #close()} 会等音频线停稳。
 * - {@link Listener} 只在引擎**自己**停下来时报：播完报 {@link Listener#finished()}，播到中途失败报
 *   {@link Listener#failed(Throwable)}，同一次停下只报其中一条。由 {@link #pause()} / {@link #close()} /
 *   {@link #rewind()} 引起的停止两条都不报，由实现自己把住。
 * - 事件属于哪一次出声，由监听者区分：每次 {@link #play} 传入一个，此后停下就报给它，直到下一次 {@link #play}。
 *   实现要在判定停下的同一次加锁里取出监听者，免得刚换上来的那一个收到前一次的事件。
 *   {@link #seek} 与 {@link #rewind()} 不换监听者。
 * - 命令执行时没料到的异常直接抛给调用方，不再经监听者报一遍。调用方当作这条引擎坏了，关掉它，不再使用。
 *   例外是下这条命令的那一次播放已经被停止、重播或继续取代：引擎归后来的那一次，由那一次自己的回零与出声决定它还能不能用。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
public interface AudioEngine {

    /** 引擎侧发生的事。一个监听者只管一次出声 */
    interface Listener {

        /** 曲目自己播完了。引擎仍然可用，回零之后可以再播 */
        void finished();

        /**
         * 播到中途无法继续，停下了：读盘失败、输出设备失效，或任何没料到的异常。报出来时 {@link #isUsable()} 已经是 false。
         * @param cause 失败的原因，与装载失败同一条约定：见 {@link AudioEngineFactory#create}
         */
        void failed(Throwable cause);
    }

    /**
     * 从当前位置出声。首次播放与暂停后续播是同一个动作。
     * @param listener 这一次出声的事件交给谁
     * @throws IOException 出不了声，与装载失败同一条约定：见 {@link AudioEngineFactory#create}
     */
    void play(Listener listener) throws IOException;

    /** 暂停，保留播放位置 */
    void pause();

    /** 回到起点并停下，但保留音频线与已打开的曲目 */
    void rewind();

    /** 跳到指定位置（毫秒），超出范围由实现钳制 */
    void seek(long positionMs);

    /** 是否单曲循环 */
    void setRepeat(boolean repeat);

    /** 当前进度读数 */
    Progress progress();

    /** 音频线还在、没关过、没失败过。关过的引擎再出声会抛异常，复用之前必须先问这一句 */
    boolean isUsable();

    /** 释放音频线。关闭失败由实现自己写诊断日志，不抛出，也不退出进程 */
    void close();
}
