import javax.sound.sampled.AudioFormat;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 播放失败时给用户看的原因的行为测试。
 * 失败有三个来处：装载、出声、播到中途。不论从哪里来，提示里写什么都由播放会话按同一条规则决定，
 * 所以每条规则都在三处各断言一遍。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class PlaybackFailureReasonTest {

    /** 等通知到达用的上限。替身上都是毫秒级的，3 秒只是防挂死 */
    private static final long WAIT_MS = 3000;

    private static final String FAIL_FOR_LOG = "fail-for-log";

    private static final String READ_FAILED = "The file could not be read: the system reported an error";

    private static final String UNEXPECTED = "The player ran into an unexpected error";

    /** @param args 不带参数时跑全部断言；带 {@link #FAIL_FOR_LOG} 时只制造几次失败，供 {@link #originalsAreLogged} 另起的 JVM 用 */
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals(FAIL_FOR_LOG)) {
            for (Stage stage : Stage.values()) {
                for (Throwable cause : hiddenCauses(stage)) reasonShown(stage, cause);
            }
            System.exit(0);
        }
        ownReasonIsShownAsWritten();
        readErrorsShowOneFixedSentence();
        everythingElseShowsOneGeneralSentence();
        engineReasonsAreShownAsWritten();
        originalsAreLogged();

        System.exit(Expect.report(PlaybackFailureReasonTest.class));
    }

    /** 程序自己写给用户看的原因最具体，不能被固定的句子盖掉 */
    private static void ownReasonIsShownAsWritten() throws Exception {
        Expect.section("程序自己的原因");
        for (Stage stage : Stage.values()) {
            Expect.equal(reasonShown(stage, new UserFacingException("This is not a WAV file")),
                    "This is not a WAV file", stage + "：原样显示");
            Expect.equal(reasonShown(stage, new UserFacingException("The audio output device could not be opened",
                    new IOException("设备忙"))), "The audio output device could not be opened", stage + "：带着起因时也只显示自己那句");
        }
    }

    /** 系统给出的文字随系统语言变，在中文 Windows 上是中文，不能原样给用户看 */
    private static void readErrorsShowOneFixedSentence() throws Exception {
        Expect.section("系统报告的读盘错误");
        for (Stage stage : Stage.values()) {
            Expect.equal(reasonShown(stage, new IOException("另一个程序已锁定文件的一部分，进程无法访问。")),
                    READ_FAILED, stage + "：读盘错误");
            Expect.equal(reasonShown(stage, new FileNotFoundException("D:\\songs\\a.wav (拒绝访问。)")),
                    READ_FAILED, stage + "：系统不让打开");
            Expect.equal(reasonShown(stage, new EOFException()), READ_FAILED, stage + "：没带信息的读盘错误");
        }
    }

    /** 程序没料到的错误，信息是写给程序员看的，类名对用户更没有意义 */
    private static void everythingElseShowsOneGeneralSentence() throws Exception {
        Expect.section("没料到的错误");
        for (Stage stage : Stage.values()) {
            Expect.equal(reasonShown(stage, new IllegalStateException("Line refused to start")),
                    UNEXPECTED, stage + "：程序内部的说法");
            Expect.equal(reasonShown(stage, new NullPointerException()), UNEXPECTED, stage + "：没带信息的异常");
            Expect.equal(reasonShown(stage, new NoClassDefFoundError("javazoom/jl/decoder/Decoder")),
                    UNEXPECTED, stage + "：不是 Exception 的错误");
        }
    }

    /** 装载用真实的流式播放引擎。两种失败都发生在打开音频线之前或之时，没有音频设备也能跑 */
    private static void engineReasonsAreShownAsWritten() throws Exception {
        Expect.section("流式播放引擎自己的原因");
        Path directory = Files.createTempDirectory("reason");
        Path wav = directory.resolve("a.wav");
        try {
            Expect.equal(play(wav.toString(), StreamingEngine::open).reason(), "The file is missing: " + wav, "文件不存在");

            // 64 位采样：文件本身是合法的线性 PCM，但没有哪个输出设备收得下，有没有音频设备都一样打不开
            Files.write(wav, emptyWav(64));
            Expect.equal(play(wav.toString(), StreamingEngine::open).reason(),
                    "The audio output device could not be opened for " + new AudioFormat(8000f, 64, 1, true, false),
                    "输出设备打不开");
        } finally {
            Files.deleteIfExists(wav);
            Files.delete(directory);
        }
    }

    /** 提示里只剩固定的句子，出了什么错要能从日志里查。日志只能在启动时打开，还会写到工作目录，所以另起一个 JVM，在临时目录里跑 */
    private static void originalsAreLogged() throws Exception {
        Expect.section("诊断日志");
        StringBuilder classpath = new StringBuilder();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            classpath.append(new File(entry).getAbsolutePath()).append(File.pathSeparator);
        }
        Path directory = Files.createTempDirectory("reason");
        try {
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Daudioplayer.diag=true", "-Dstderr.encoding=UTF-8", "-cp", classpath.toString(),
                    PlaybackFailureReasonTest.class.getName(), FAIL_FOR_LOG)
                    .directory(directory.toFile()).redirectErrorStream(true).start();
            String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Expect.equal(process.waitFor(), 0, "子进程正常结束，输出：" + log);
            for (Stage stage : Stage.values()) {
                for (Throwable cause : hiddenCauses(stage)) {
                    Expect.isTrue(log.contains(cause.toString()), stage + "：留下类型与原文 " + cause + "，输出：" + log);
                }
            }
        } finally {
            Files.deleteIfExists(directory.resolve("audioplayer-diag.log"));
            Files.delete(directory);
        }
    }

    /** 信息不给用户看的两种，信息里带上来处，好在日志里分清是哪一次 */
    private static List<Throwable> hiddenCauses(Stage stage) {
        return List.of(new IOException(stage + "时设备未就绪"), new IllegalStateException(stage + "时内部状态不对"));
    }

    // ================= 小工具 =================

    /** 播放失败的来处 */
    private enum Stage { 装载, 出声, 播到中途 }

    /** 让一首曲目在这个阶段因这个异常失败，返回通知里给用户看的原因；一直没有通知则为 null */
    private static String reasonShown(Stage stage, Throwable cause) throws Exception {
        CompletableFuture<FakeEngine> loaded = new CompletableFuture<>();
        Notices notices = play("a.wav", (trackPath, listener) -> {
            if (stage == Stage.装载) FakeEngine.<RuntimeException>throwAny(cause);
            FakeEngine engine = new FakeEngine(trackPath, listener);
            if (stage == Stage.出声) engine.setPlayFailure(cause);
            loaded.complete(engine);
            return engine;
        });
        if (stage == Stage.播到中途) {
            notices.sounding.get(WAIT_MS, TimeUnit.MILLISECONDS);
            loaded.join().breakDown(cause);
        }
        return notices.reason();
    }

    /** 一个 8000Hz 单声道、没有内容的 WAV */
    private static byte[] emptyWav(int bits) {
        int frameSize = bits / 8;
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".getBytes()).putInt(36).put("WAVE".getBytes())
                .put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(8000).putInt(8000 * frameSize).putShort((short) frameSize).putShort((short) bits)
                .put("data".getBytes()).putInt(0).array();
    }

    private static Notices play(String trackPath, AudioEngineFactory engines) {
        Notices notices = new Notices();
        new PlaybackSession(engines, notices).play(trackPath);
        return notices;
    }

    /** 会话报出来的通知，只留这里关心的两样 */
    private static final class Notices implements PlaybackSession.Observer {

        /** 报过进度，即已经出声 */
        private final CompletableFuture<Progress> sounding = new CompletableFuture<>();

        private final CompletableFuture<String> failure = new CompletableFuture<>();

        @Override
        public void stateChanged(PlaybackState state) {
        }

        @Override
        public void progressChanged(Progress progress) {
            sounding.complete(progress);
        }

        @Override
        public void playbackFailed(String trackPath, String reason) {
            failure.complete(reason);
        }

        /** 等到播放失败的通知，返回其中的原因；一直没有则为 null */
        private String reason() {
            return failure.completeOnTimeout(null, WAIT_MS, TimeUnit.MILLISECONDS).join();
        }
    }
}
