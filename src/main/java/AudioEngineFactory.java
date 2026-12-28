import java.io.IOException;

/**
 * 造一个已经装载好指定曲目的音频引擎。
 *
 * 这是接缝上的第二个适配器位：生产用流式适配器（只读文件头或 MP3 帧头，毫秒级），测试用内存替身（瞬时）。
 * 装载要读盘并打开音频设备，所以契约是「返回即装载完成，装载失败则抛出带原因的异常」，
 * 调用方负责把它放到工作线程上，并决定失败了怎么办——实现自己不得退出进程。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
@FunctionalInterface
public interface AudioEngineFactory {

    /**
     * @param trackPath 曲目路径
     * @param listener 引擎侧事件（自己播完 / 播到中途失败）
     * @return 已经装载好的引擎
     * @throws IOException 装载失败：文件损坏、格式不受支持，或音频设备打不开。
     *                     想让用户看到具体的原因，就用 {@link UserFacingException} 抛；
     *                     其它异常照原样抛出，不必转换，给用户看什么由播放会话决定
     */
    AudioEngine create(String trackPath, AudioEngine.Listener listener) throws IOException;
}
