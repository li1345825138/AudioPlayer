import java.util.ArrayList;
import java.util.List;

/**
 * 播放模型。
 * 曲库、选中曲目、播放状态、进度的唯一真相。
 * 刻意不引用任何 Swing 组件与音频类型，因此可以在无图形环境下直接跑断言测试。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class PlaybackModel {

    /** 曲库，有序 */
    private List<String> library = new ArrayList<>();

    /** 选中曲目的索引，-1 表示未选中 */
    private int selectedIndex = -1;

    /** 当前播放状态 */
    private AudioStreamRunnable.MusicStatus state = AudioStreamRunnable.MusicStatus.Stop;

    /** 当前播放位置（毫秒） */
    private long positionMs;

    /** 当前曲目总时长（毫秒），0 表示未知 */
    private long durationMs;

    /** 用户是否正在拖动进度条 */
    private boolean seeking;

    /**
     * 替换曲库并清空选中与进度
     * @param names 曲目名列表
     */
    public void setLibrary(List<String> names) {
        this.library = new ArrayList<>(names);
        this.selectedIndex = -1;
        this.state = AudioStreamRunnable.MusicStatus.Stop;
        this.positionMs = 0;
        this.durationMs = 0;
        this.seeking = false;
    }

    public int getTrackCount() {
        return library.size();
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    /**
     * 选中曲目
     * @return 选中曲目名，未选中时为 null
     */
    public String getSelectedTrack() {
        if (selectedIndex < 0 || selectedIndex >= library.size()) return null;
        return library.get(selectedIndex);
    }

    /**
     * 选中指定索引的曲目，越界时忽略。选中会回到停止态并把进度归零。
     * @param index 曲目索引
     */
    public void selectTrack(int index) {
        if (index < 0 || index >= library.size()) return;
        this.selectedIndex = index;
        this.state = AudioStreamRunnable.MusicStatus.Stop;
        this.positionMs = 0;
        this.durationMs = 0;
        this.seeking = false;
    }

    /**
     * 切到下一首（末尾回到第一首）。切歌不会自动发生，只能由用户操作触发。
     * 播放状态保持不变，进度归零。
     */
    public void next() {
        switchTo(selectedIndex + 1);
    }

    /**
     * 切到上一首（开头回到最后一首）。播放状态保持不变，进度归零。
     */
    public void previous() {
        switchTo(selectedIndex - 1);
    }

    private void switchTo(int index) {
        if (library.isEmpty() || selectedIndex < 0) return;
        int size = library.size();
        this.selectedIndex = ((index % size) + size) % size;
        this.positionMs = 0;
        this.durationMs = 0;
        this.seeking = false;
    }

    public AudioStreamRunnable.MusicStatus getState() {
        return state;
    }

    /**
     * 播放当前选中曲目。未选中曲目时不会改变状态。
     * @return 是否成功进入播放态
     */
    public boolean play() {
        if (getSelectedTrack() == null) return false;
        this.state = AudioStreamRunnable.MusicStatus.Playing;
        return true;
    }

    /** 暂停播放，非播放态下无效果。暂停保留进度，停止不保留。 */
    public void pause() {
        if (state != AudioStreamRunnable.MusicStatus.Playing) return;
        this.state = AudioStreamRunnable.MusicStatus.Pause;
    }

    /** 停止播放并释放音频流，进度归零。 */
    public void stop() {
        this.state = AudioStreamRunnable.MusicStatus.Stop;
        this.positionMs = 0;
        this.seeking = false;
    }

    /**
     * 一曲播放到末尾。回到停止态并归零进度，**不切歌**。
     */
    public void onTrackEnded() {
        this.state = AudioStreamRunnable.MusicStatus.Stop;
        this.positionMs = 0;
        this.seeking = false;
    }

    public long getPositionMs() {
        return positionMs;
    }

    public long getDurationMs() {
        return durationMs;
    }

    /** 设置当前曲目总时长（毫秒），由播放层在曲目加载后注入 */
    public void setDurationMs(long durationMs) {
        this.durationMs = Math.max(0, durationMs);
        this.positionMs = clampToDuration(this.positionMs);
    }

    /**
     * 播放位置对总时长的百分比（0-100 的整数），总时长未知时为 0
     */
    public int getProgressPercent() {
        if (durationMs <= 0) return 0;
        return (int) Math.round(positionMs * 100.0 / durationMs);
    }

    /**
     * 跳转到指定位置，超出范围会被钳制
     * @param ms 目标位置（毫秒）
     */
    public void seekTo(long ms) {
        this.positionMs = clampToDuration(ms);
    }

    public boolean isSeeking() {
        return seeking;
    }

    /** 用户开始拖动进度条。拖动期间 tick 不会覆盖位置。 */
    public void beginSeek() {
        this.seeking = true;
    }

    /**
     * 用户结束拖动并落到指定位置
     * @param ms 目标位置（毫秒）
     */
    public void endSeek(long ms) {
        this.seeking = false;
        seekTo(ms);
    }

    /**
     * 由播放层注入真实播放位置。拖动期间忽略，免得把用户拖到的位置冲掉。
     * @param ms 当前播放位置（毫秒）
     */
    public void tick(long ms) {
        if (seeking) return;
        this.positionMs = clampToDuration(ms);
    }

    private long clampToDuration(long ms) {
        if (ms < 0) return 0;
        if (durationMs > 0 && ms > durationMs) return durationMs;
        return ms;
    }
}
