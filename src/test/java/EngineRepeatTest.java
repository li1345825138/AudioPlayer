import java.util.ArrayList;
import java.util.List;

/**
 * 流式播放引擎开着 Repeat 时的断言：写出的是整数遍，取消后本轮播完上报一次，零长度曲目不空转。
 * 装配见 {@link EngineRig}。开着 Repeat 时一定要先定住音频线，否则引擎会一直写下去。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class EngineRepeatTest {

    public static void main(String[] args) throws Exception {
        for (EngineRig.KnownTrack track : List.of(EngineRig.KnownTrack.wav(20_000), EngineRig.KnownTrack.mp3(100))) {
            EngineRig.run("Repeat 三遍", track, EngineRepeatTest::repeatsWholeRounds);
            EngineRig.run("开着 Repeat 反复暂停", track, EngineRepeatTest::pausesAcrossRounds);
            EngineRig.run("Repeat 第二轮里跳转", track, EngineRepeatTest::seeksInSecondRound);
            EngineRig.run("回零取消 Repeat", track, EngineRepeatTest::rewindCancelsRepeat);
        }
        for (EngineRig.KnownTrack track : List.of(EngineRig.KnownTrack.wav(300), EngineRig.KnownTrack.mp3(1))) {
            EngineRig.run("比缓冲还短的曲目开着 Repeat", track, EngineRepeatTest::repeatsShortTrack);
        }
        // MP3 没有零长度的曲目：一个 MP3 帧也没有的文件装载不了
        EngineRig.KnownTrack empty = EngineRig.KnownTrack.wav(0);
        EngineRig.run("零长度曲目开着 Repeat", empty, rig -> finishesEmptyTrack(rig, true));
        EngineRig.run("零长度曲目不开 Repeat", empty, rig -> finishesEmptyTrack(rig, false));

        System.exit(Expect.report(EngineRepeatTest.class));
    }

    private static void repeatsWholeRounds(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        long total = track.frames();
        rig.engine.setRepeat(true);
        rig.playTo(track.frame(300));
        Expect.equal(rig.positionMs(), 300L, "第一轮的进度");
        rig.advanceTo(total + track.frame(500));
        Expect.equal(rig.positionMs(), 500L, "第二轮的进度从头算起");
        rig.advanceTo(2 * total + track.frame(200));
        Expect.equal(rig.positionMs(), 200L, "第三轮的进度从头算起");
        Expect.equal(rig.events.finishedCount(), 0, "循环期间不上报自己播完");

        rig.engine.setRepeat(false);
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), track.rounds(3), "写出的内容恰好三遍");
        rig.closeAndExpect(1, 0);
    }

    /** 播到一半才打开 Repeat，跨过两轮的边界反复暂停，暂停中取消 */
    private static void pausesAcrossRounds(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        long total = track.frames();
        List<Long> expected = new ArrayList<>();
        List<Long> readings = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            long at = i * (2 * total + total / 4) / 15;
            rig.playTo(at);
            if (i == 1) rig.engine.setRepeat(true);
            rig.engine.pause();
            rig.expectPlayerExited("第 " + i + " 次暂停返回时");
            expected.add(track.ms(at % total));
            readings.add(rig.positionMs());
        }
        Expect.equal(readings, expected, "每次暂停之后的进度");

        rig.engine.setRepeat(false);
        rig.play();
        rig.playOut();
        EngineRig.expectSame(rig.line.written(), track.rounds(3), "写出的内容恰好三遍");
        rig.closeAndExpect(1, 0);
    }

    private static void seeksInSecondRound(EngineRig rig) throws Exception {
        EngineRig.KnownTrack track = rig.track;
        long total = track.frames();
        rig.engine.setRepeat(true);
        rig.playTo(total + track.frame(500));
        long target = track.frame(1700);
        rig.engine.seek(1700);
        Expect.equal(rig.positionMs(), 1700L, "跳转之后的进度");

        // 跳转不取消 Repeat：播到末尾之后又从头开始
        rig.advanceTo(rig.line.getLongFramePosition() + total - target + track.frame(100));
        Expect.equal(rig.positionMs(), 100L, "跳转后又过一轮的进度");
        // 恰好领先一个缓冲：音频线里若还留着跳转之前的内容，就写不进这么多
        EngineRig.expectSame(rig.line.writtenSinceFlush(),
                Bytes.concat(track.from(target), track.between(0, track.frame(1100))), "跳转之后写出的内容");
        rig.engine.setRepeat(false);
        rig.playOut();
        EngineRig.expectSame(rig.line.writtenSinceFlush(), Bytes.concat(track.from(target), track.pcm()),
                "从目标位置写到末尾，再整整一遍");
        rig.closeAndExpect(1, 0);
    }

    /** Repeat 属于一次播放，回零之后再播只播一遍 */
    private static void rewindCancelsRepeat(EngineRig rig) throws Exception {
        rig.engine.setRepeat(true);
        rig.playTo(rig.track.frame(300));
        rig.engine.rewind();
        // 只放行一遍的长度，不撤掉定住的位置：万一还在循环，引擎会停在这里，不会一直写下去
        rig.line.holdAt(rig.line.getLongFramePosition() + rig.track.frames());
        rig.play();
        rig.awaitEvent();
        EngineRig.expectSame(rig.line.writtenSinceFlush(), rig.track.pcm(), "再播写出的内容恰好一遍");
        rig.closeAndExpect(1, 0);
    }

    /** 一个缓冲里装得下很多遍，最后一遍只写进一部分 */
    private static void repeatsShortTrack(EngineRig rig) throws Exception {
        rig.engine.setRepeat(true);
        rig.playTo(0);
        rig.engine.setRepeat(false);
        rig.playOut();
        int rounds = rig.line.getBufferSize() / rig.track.pcm().length + 1;
        EngineRig.expectSame(rig.line.written(), rig.track.rounds(rounds), "写出的内容恰好 " + rounds + " 遍");
        rig.closeAndExpect(1, 0);
    }

    /** 没有内容可循环，开着 Repeat 也算自己播完；回零之后再播也一样 */
    private static void finishesEmptyTrack(EngineRig rig, boolean repeat) throws Exception {
        for (int pass = 1; pass <= 2; pass++) {
            rig.engine.setRepeat(repeat);
            rig.play();
            rig.awaitEvent();
            Expect.equal(rig.events.finishedCount(), pass, "第 " + pass + " 遍上报自己播完");
            rig.engine.rewind();
        }
        Expect.isTrue(rig.reads() <= 10, "两遍一共只读了几次帧源，实际 " + rig.reads() + " 次");
        Expect.equal(rig.line.written().length, 0, "没有内容可写");
        rig.closeAndExpect(2, 0);
    }
}
