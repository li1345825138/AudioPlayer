/**
 * 造一个已经装载好指定曲目的音频引擎。
 *
 * 这是接缝上的第二个适配器位：生产用流式适配器（只解析 WAV 头，毫秒级），测试用内存替身（瞬时）。
 * 装载要读盘并打开音频设备，所以契约是「返回时装载已完成」，调用方负责把它放到工作线程上。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
@FunctionalInterface
public interface AudioEngineFactory {

    /**
     * @param trackPath 曲目路径
     * @param listener 引擎侧事件（播完了 / 被外力停）
     * @return 已经装载好的引擎
     */
    AudioEngine create(String trackPath, AudioEngine.Listener listener);
}
