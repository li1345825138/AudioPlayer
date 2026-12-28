import java.util.List;

/**
 * PlaybackModel 的行为测试。
 * 只断言模型对外可见的结果：曲库、选中索引、显示进度。
 * 不断言内部集合类型，不涉及 Swing 组件，不涉及音频输出。
 *
 * 播放状态与"手上留着哪一首"已经移出模型，归播放会话（见 test/PlaybackSessionTest.java）；
 * 「一曲放完不切歌」也不再需要断言——会话根本不认识曲库，切不了。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class PlaybackModelTest {

    private static PlaybackModel newModel(List<String> names) {
        PlaybackModel model = new PlaybackModel();
        model.setLibrary(tracks(names));
        return model;
    }

    private static List<Track> tracks(List<String> names) {
        return names.stream().map(name -> new Track(name + ".wav", name)).toList();
    }

    private static PlaybackModel newModel() {
        return newModel(List.of("A", "B", "C"));
    }

    public static void main(String[] args) {
        emptyLibrary();
        selection();
        switching();
        progress();
        libraryReset();

        System.exit(Expect.report(PlaybackModelTest.class));
    }

    private static void emptyLibrary() {
        Expect.section("空曲库");
        PlaybackModel model = newModel(List.of());
        Expect.equal(model.getSelectedIndex(), -1, "空曲库无选中");
        Expect.equal(model.getSelectedTrack(), null, "空曲库选中曲目为 null");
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
        Expect.equal(model.getSelectedTrack().name(), "B", "选中曲目名");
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

        Expect.equal(model.positionAtPercent(60), 120_000L, "百分比换算回毫秒");

        model.tick(10_000);
        Expect.equal(model.getPositionMs(), 10_000L, "非拖动时 tick 更新位置");

        model.resetProgress();
        Expect.equal(model.getPositionMs(), 0L, "停止或播完时显示进度归零");
        Expect.equal(model.getDurationMs(), 200_000L, "归零不动总时长");

        PlaybackModel zeroDuration = newModel();
        zeroDuration.selectTrack(0);
        zeroDuration.tick(5_000);
        Expect.equal(zeroDuration.getProgressPercent(), 0, "总时长未知时百分比为 0");
        Expect.equal(zeroDuration.positionAtPercent(50), 0L, "总时长未知时百分比换算为 0 毫秒");
    }

    private static void libraryReset() {
        Expect.section("切换曲库");
        PlaybackModel model = newModel();
        model.selectTrack(2);
        model.setDurationMs(60_000);

        model.setLibrary(tracks(List.of("X")));

        Expect.equal(model.getSelectedIndex(), -1, "切换曲库后清空选中");
        Expect.equal(model.getPositionMs(), 0L, "切换曲库后进度归零");
        Expect.equal(model.getDurationMs(), 0L, "切换曲库后总时长归零");
    }
}
