import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.io.File;
import java.nio.file.Path;

/**
 * 曲库文件名与曲目名互相换算的测试。
 * 引擎换成内存替身，只看面板最终把哪个路径交了出去，不碰音频设备。
 *
 * @author li1345825138
 * @date 12/25/2026
 */
public class MusicLibraryTest {

    /** 曲目名本身就以 .wav 结尾，对应的文件是 demo.wav.wav */
    private static final String[] TRACKS = {"demo.wav"};

    public static void main(String[] args) {
        int exitCode = 0;
        try {
            SwingUtilities.invokeAndWait(MusicLibraryTest::run);
        } catch (Exception e) {
            e.printStackTrace();
            exitCode = 1;
        }
        if (exitCode == 0) {
            exitCode = Expect.report(MusicLibraryTest.class);
        }
        // AWT 线程是非守护线程，不显式退出进程会挂着不退
        System.exit(exitCode);
    }

    private static void run() {
        Path songsDir = null;
        try {
            songsDir = PanelProbe.createLibrary(TRACKS);
            MusicControlPanel panel = new MusicControlPanel(songsDir + File.separator, new FakeEngine.Factory());

            Expect.section("文件名里有多个 .wav");
            JList<?> list = (JList<?>) PanelProbe.field(panel, "musicList");
            Object track = list.getModel().getElementAt(0);
            Expect.equal(track, TRACKS[0], "曲目名只去掉末尾的扩展名");
            String path = (String) PanelProbe.invoke(panel, "trackPath", (String) track);
            Expect.isTrue(new File(path).isFile(), "曲目名要能拼回真实存在的文件：" + path);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            PanelProbe.deleteLibrary(songsDir, TRACKS);
        }
    }
}
