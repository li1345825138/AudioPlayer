/**
 * 造一个已经装载好指定曲目的音频引擎。
 *
 * 这是接缝上的第二个适配器位：生产用 Clip 适配器（读盘解码，慢），测试用内存替身（瞬时）。
 * 装载可能要好几秒，所以契约是「返回时装载已完成」，调用方负责把它放到工作线程上。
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
