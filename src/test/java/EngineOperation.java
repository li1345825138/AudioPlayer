import java.util.function.Consumer;

/**
 * 让引擎停下的四种操作。断言"不论用户做的是哪一种"时，对每一种各跑一遍。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
enum EngineOperation {

    PAUSE("暂停", StreamingEngine::pause),
    STOP("停止", StreamingEngine::rewind),
    SEEK("跳转", engine -> engine.seek(EngineOperation.SEEK_MS)),
    CLOSE("关闭", StreamingEngine::close);

    /** 跳转的目标位置（毫秒）。用它的曲目都是两秒半左右，之后剩下的比音频线一秒的缓冲长 */
    static final long SEEK_MS = 500;

    /** 失败信息里怎么称呼它 */
    private final String label;

    private final Consumer<StreamingEngine> action;

    EngineOperation(String label, Consumer<StreamingEngine> action) {
        this.label = label;
        this.action = action;
    }

    void on(StreamingEngine engine) {
        action.accept(engine);
    }

    @Override
    public String toString() {
        return label;
    }
}
