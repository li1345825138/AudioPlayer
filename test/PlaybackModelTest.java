import java.util.List;

/**
 * PlaybackModel 的行为测试。
 * 只断言模型对外可见的结果：选中索引、播放状态、进度值。
 * 不断言内部集合类型，不涉及 Swing 组件，不涉及音频输出。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class PlaybackModelTest {

    private static PlaybackModel newModel(List<String> library) {
        PlaybackModel model = new PlaybackModel();
        model.setLibrary(library);
        return model;
    }

    private static PlaybackModel newModel() {
        return newModel(List.of("A", "B", "C"));
    }

    public static void main(String[] args) {
        emptyLibrary();
        selection();
        switching();
        stateTransitions();
        trackEnded();
        progress();
        libraryReset();

        System.exit(Expect.report(PlaybackModelTest.class));
    }

    private static void emptyLibrary() {
        Expect.section("空曲库");
        PlaybackModel model = newModel(List.of());
        Expect.equal(model.getSelectedIndex(), -1, "空曲库无选中");
        Expect.equal(model.getSelectedTrack(), null, "空曲库选中曲目为 null");
        Expect.isFalse(model.play(), "空曲库不能播放");
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "空曲库状态为 Stop");
        model.next();
        model.previous();
        Expect.equal(model.getSelectedIndex(), -1, "空曲库切歌不产生选中");
    }

    private static void selection() {
        Expect.section("选中曲目");
        PlaybackModel model = newModel();
        Expect.equal(model.getSelectedIndex(), -1, "初始无选中");
        Expect.equal(model.getTrackCount(), 3, "曲库数量");
        model.selectTrack(1);
        Expect.equal(model.getSelectedIndex(), 1, "选中索引");
        Expect.equal(model.getSelectedTrack(), "B", "选中曲目名");
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "选中后状态为 Stop");
        Expect.equal(model.getPositionMs(), 0L, "选中后进度归零");

        model.selectTrack(9);
        Expect.equal(model.getSelectedIndex(), 1, "越界选中被忽略");

        model.selectTrack(-1);
        Expect.equal(model.getSelectedIndex(), 1, "负数选中被忽略");
    }

    private static void switching() {
        Expect.section("切歌环绕");
        PlaybackModel model = newModel();
        model.selectTrack(2);
        model.next();
        Expect.equal(model.getSelectedIndex(), 0, "末尾下一首回到第一首");
        model.previous();
        Expect.equal(model.getSelectedIndex(), 2, "开头上一首回到最后一首");

        PlaybackModel single = newModel(List.of("Only"));
        single.selectTrack(0);
        single.next();
        Expect.equal(single.getSelectedIndex(), 0, "单曲下一首停留自己");
        single.previous();
        Expect.equal(single.getSelectedIndex(), 0, "单曲上一首停留自己");

        PlaybackModel unselected = newModel();
        unselected.next();
        Expect.equal(unselected.getSelectedIndex(), -1, "未选中时下一首不产生选中");
    }

    private static void stateTransitions() {
        Expect.section("状态迁移");
        PlaybackModel model = newModel();
        Expect.isFalse(model.play(), "未选中曲目不能播放");
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "未选中曲目播放后状态仍为 Stop");

        model.selectTrack(0);
        Expect.isTrue(model.play(), "选中后可播放");
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Playing, "播放后状态为 Playing");

        model.pause();
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Pause, "暂停后状态为 Pause");

        Expect.isTrue(model.play(), "暂停后可继续播放");
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Playing, "继续播放后状态为 Playing");

        model.setDurationMs(180_000);
        model.seekTo(60_000);
        model.stop();
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "停止后状态为 Stop");
        Expect.equal(model.getPositionMs(), 0L, "停止后进度归零");

        model.pause();
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "Stop 状态下暂停无效果");
    }

    private static void trackEnded() {
        Expect.section("曲末行为");
        PlaybackModel model = newModel();
        model.selectTrack(1);
        model.setDurationMs(120_000);
        model.play();
        model.tick(120_000);

        model.onTrackEnded();
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "曲末回到 Stop");
        Expect.equal(model.getSelectedIndex(), 1, "曲末不切歌");
        Expect.equal(model.getPositionMs(), 0L, "曲末进度归零");
    }

    private static void progress() {
        Expect.section("进度换算");
        PlaybackModel model = newModel();
        model.selectTrack(0);
        model.setDurationMs(200_000);

        model.seekTo(-5_000);
        Expect.equal(model.getPositionMs(), 0L, "负进度钳制为 0");
        model.seekTo(999_000);
        Expect.equal(model.getPositionMs(), 200_000L, "超长进度钳制为总时长");

        model.seekTo(50_000);
        Expect.equal(model.getProgressPercent(), 25, "百分比取整");
        Expect.equal(model.getDurationMs(), 200_000L, "总时长");

        Expect.isFalse(model.isSeeking(), "初始不在拖动中");
        model.beginSeek();
        Expect.isTrue(model.isSeeking(), "拖动中");
        model.tick(150_000);
        Expect.equal(model.getPositionMs(), 50_000L, "拖动期间 tick 不覆盖位置");
        model.endSeek(120_000);
        Expect.isFalse(model.isSeeking(), "结束拖动");
        Expect.equal(model.getPositionMs(), 120_000L, "结束拖动后落到新位置");
        Expect.equal(model.getProgressPercent(), 60, "结束拖动后百分比");

        model.tick(10_000);
        Expect.equal(model.getPositionMs(), 10_000L, "非拖动时 tick 更新位置");

        PlaybackModel zeroDuration = newModel();
        zeroDuration.selectTrack(0);
        zeroDuration.tick(5_000);
        Expect.equal(zeroDuration.getProgressPercent(), 0, "总时长未知时百分比为 0");
    }

    private static void libraryReset() {
        Expect.section("切换曲库");
        PlaybackModel model = newModel();
        model.selectTrack(2);
        model.setDurationMs(60_000);
        model.play();

        model.setLibrary(List.of("X"));

        Expect.equal(model.getSelectedIndex(), -1, "切换曲库后清空选中");
        Expect.equal(model.getState(), AudioStreamRunnable.MusicStatus.Stop, "切换曲库后回到 Stop");
        Expect.equal(model.getPositionMs(), 0L, "切换曲库后进度归零");
        Expect.equal(model.getDurationMs(), 0L, "切换曲库后总时长归零");
    }
}
