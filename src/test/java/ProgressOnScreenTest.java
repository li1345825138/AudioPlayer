import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进度到界面上的最后一段：会话报出来之后，还要在界面线程的队列里排一次队才画上去。
 * 用户的点击正在处理的时候，旧位置可能已经排在它后面——会话早已报完，拦不住了，只能由界面自己认出来。
 *
 * 引擎换成内存替身。点击与读界面都在界面线程上做；建面板不必有图形环境。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class ProgressOnScreenTest {

    public static void main(String[] args) {
        int exitCode = 0;
        try {
            oldPositionBehindTheClickIsNotShown("nextMusicBtn", "0:00", "0:00");
            oldPositionBehindTheClickIsNotShown("stopMusicBtn", "0:00", "1:30");
            pausingKeepsThePositionOnScreen();
        } catch (Exception e) {
            e.printStackTrace();
            exitCode = 1;
        }
        if (exitCode == 0) {
            exitCode = Expect.report(ProgressOnScreenTest.class);
        }
        // AWT 线程是非守护线程，不显式退出进程会挂着不退
        System.exit(exitCode);
    }

    /** 点击处理到一半，旧位置排到了它后面 */
    private static void oldPositionBehindTheClickIsNotShown(String button, String current, String total) throws Exception {
        Expect.section("旧位置排在点击后面：" + button);
        try (Screen screen = new Screen()) {
            screen.playTo(30_000, "0:30");
            // 切过去的那一首一直装载不完：它自己的进度不会来，界面上有什么一目了然
            CountDownLatch loading = new CountDownLatch(1);
            screen.engines.gate = loading;

            List<String> shown = new ArrayList<>();
            boolean[] queued = {false};
            SwingUtilities.invokeAndWait(() -> {
                screen.engine().setProgress(45_000, 90_000);
                queued[0] = screen.awaitReports();
                screen.click(button);
                screen.label("currentTimeLabel").addPropertyChangeListener("text", e -> shown.add((String) e.getNewValue()));
            });
            Expect.isTrue(queued[0], "新位置已经报过，正排在点击后面");

            Expect.equal(screen.text("currentTimeLabel"), current, "时间归零");
            Expect.equal(screen.text("totalTimeLabel"), total, "总时长不是上一首的");
            Expect.isFalse(shown.contains("0:45"), "旧位置一下也没有闪过，出现过的是：" + shown);
            loading.countDown();
        }
    }

    private static void pausingKeepsThePositionOnScreen() throws Exception {
        Expect.section("暂停");
        try (Screen screen = new Screen()) {
            screen.playTo(30_000, "0:30");
            SwingUtilities.invokeAndWait(() -> screen.click("playPauseMusicBtn"));
            Expect.isTrue(screen.awaitReports(), "暂停之后仍在读进度");
            Expect.equal(screen.text("currentTimeLabel"), "0:30", "时间停在暂停的位置");
            Expect.equal(screen.text("totalTimeLabel"), "1:30", "总时长不变");
        }
    }

    // ================= 小工具 =================

    /** 两首曲目的临时曲库，以及对着它开的面板 */
    private static final class Screen implements AutoCloseable {

        private static final String[] TRACKS = {"a.wav", "b.wav"};

        private final Path dir = PanelProbe.createLibraryOfFiles(TRACKS);

        private final FakeEngine.Factory engines = new FakeEngine.Factory();

        private final AtomicInteger reads = new AtomicInteger();

        private MusicControlPanel panel;

        private Screen() throws Exception {
            SwingUtilities.invokeAndWait(() -> panel = new MusicControlPanel(dir + File.separator, engines));
        }

        /** 播第一首，等界面上的时间走到这里。总长 90 秒 */
        private void playTo(long positionMs, String shown) throws Exception {
            engines.durationNext = 90_000;
            SwingUtilities.invokeAndWait(() -> {
                ((JList<?>) control("musicList")).setSelectedIndex(0);
                click("playPauseMusicBtn");
            });
            Expect.isTrue(Await.until(() -> engines.count() == 1 && engine().count("play") == 1), "先播起来");
            engine().setProgress(positionMs, 90_000);
            engine().duringProgress(reads::incrementAndGet);
            Expect.isTrue(Await.until(() -> shown.equals(label("currentTimeLabel").getText())), "界面走到 " + shown);
        }

        /** 等到此刻的位置已经由会话报给界面。第三次读取开始时，第二次读到的一定已经报完 */
        private boolean awaitReports() {
            int before = reads.get();
            return Await.until(() -> reads.get() >= before + 3);
        }

        private FakeEngine engine() {
            return engines.at(0);
        }

        /** 只在界面线程上调用 */
        private void click(String button) {
            ((AbstractButton) control(button)).doClick(0);
        }

        /** 等界面线程处理完已经排着的，再读这个标签 */
        private String text(String name) throws Exception {
            String[] text = new String[1];
            SwingUtilities.invokeAndWait(() -> text[0] = label(name).getText());
            return text[0];
        }

        private JLabel label(String name) {
            return (JLabel) control(name);
        }

        private Object control(String name) {
            try {
                return PanelProbe.field(panel, name);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void close() throws Exception {
            SwingUtilities.invokeAndWait(() -> click("stopMusicBtn"));
            PanelProbe.deleteLibraryOfFiles(dir, TRACKS);
        }
    }
}
