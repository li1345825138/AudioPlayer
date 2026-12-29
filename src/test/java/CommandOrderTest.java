import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 引擎命令按下达的先后逐条执行，前一条做完才轮到后一条。
 * 倒过来的话，"先播后停"会变成界面已经显示停止、声音却还在响。
 *
 * 不靠连着下很多条命令去碰出一次颠倒：第一条先卡在引擎里，后面的都立刻做得完，再看它们有没有抢到前面。
 * 不保序的执行方式一定会让它们抢先，保序的一定不会，等多久都一样。
 * 看的是做完的先后，不是开始的先后：各用一根线程时，开始的先后多半碰巧是对的。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class CommandOrderTest {

    /** 会话向引擎下达的全部命令，照引擎替身流水里的写法 */
    private static final List<String> CALLS = List.of("play", "pause", "rewind", "seek", "repeat=true", "repeat=false", "close");

    public static void main(String[] args) {
        commandsFinishInTheOrderGiven();
        soundsBeforeThePauseGivenDuringTheLoad();

        System.exit(Expect.report(CommandOrderTest.class));
    }

    private static void commandsFinishInTheOrderGiven() {
        Expect.section("出声很慢，后面的命令都很快");
        List<String> done = Collections.synchronizedList(new ArrayList<>());
        Hold slow = new Hold();     // 只拦第一次出声
        PlaybackSession session = new PlaybackSession(trackPath -> {
            FakeEngine engine = new FakeEngine(trackPath);
            for (String call : CALLS) {
                engine.during(call, () -> {
                    if (call.equals("play")) slow.stay();
                    done.add(call + " " + trackPath);
                });
            }
            done.add("装载 " + trackPath);
            return engine;
        }, new RecordedNotices());

        session.play("a.wav");
        Expect.isTrue(slow.reached(), "引擎正在出声，还没有做完");
        session.setRepeat(true);
        session.seek(30_000);
        session.pause();
        session.play("a.wav");
        session.stop();
        Expect.equal(session.state(), PlaybackState.Stopped, "用户最后按的是停止");
        session.play("b.wav");

        // 给后面的命令抢先的机会。不保序时马上就有，保序时等满上限也没有
        boolean overtaken = Await.until(() -> done.size() > 1);
        Expect.isFalse(overtaken, "第一条没有做完，后面的一条也没有执行，做完的是：" + List.copyOf(done));
        slow.release();
        List<String> expected = List.of("装载 a.wav", "play a.wav",
                "repeat=true a.wav",
                "seek a.wav",
                "repeat=false a.wav", "pause a.wav",
                "play a.wav",
                "rewind a.wav",
                "close a.wav", "装载 b.wav", "play b.wav");
        Expect.isTrue(Await.until(() -> done.size() == expected.size()), "全部命令都做完");
        Expect.equal(List.copyOf(done), expected, "按下达的先后逐条做完");
        session.forget();
    }

    /** 装载完、还没出声的那一刻按了暂停。出声属于装载那条命令，要做完才轮到暂停，否则界面已经显示暂停、声音却还在响 */
    private static void soundsBeforeThePauseGivenDuringTheLoad() {
        Expect.section("装载完、出声之前按了暂停");
        FakeEngine engine = new FakeEngine("a.wav");
        Hold loading = new Hold();
        engine.duringProgress(loading::stay);       // 会话装载完先读总时长，之后才出声
        PlaybackSession session = new PlaybackSession(trackPath -> engine, new RecordedNotices());

        session.play("a.wav");
        Expect.isTrue(loading.reached(), "装载完，正在读总时长");
        session.pause();
        loading.release();
        Expect.isTrue(Await.until(() -> engine.calls().size() == 3), "出声与暂停都已执行");
        Expect.equal(engine.calls(), List.of("play", "repeat=false", "pause"), "先出声，再暂停");
        session.forget();
    }
}
