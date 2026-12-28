import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 曲库的测试：songs/ 里有哪些文件，列表就该显示什么；选中一条按播放，请求打开的就该是那一个文件。
 *
 * 引擎换成内存替身，只看面板最终把哪个路径交了出去，不碰音频设备，也不要求文件真的能播。
 * 界面操作一律送到 EDT 上做，断言留在测试线程——播放请求是会话的工作线程发出来的，得等它落地。
 *
 * @author li1345825138
 * @date 12/25/2026
 */
public class MusicLibraryTest {

    /** 等异步动作落地用的上限，只是防挂死 */
    private static final long WAIT_MS = 3000;

    public static void main(String[] args) {
        int exitCode = 0;
        try {
            extensionInsideTheFileName();
            bothFormatsAreListed();
            sameNameShowsTheExtension();
            everyTrackOpensItsOwnFile();
            switchingBetweenSameNames();
            orderFollowsTheDirectory();
            refreshPicksUpNewFiles();
            emptyLibraryNamesBothFormats();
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

    private static void extensionInsideTheFileName() throws Exception {
        Expect.section("文件名里有多个 .wav");
        try (Library library = new Library("demo.wav.wav")) {
            Expect.equal(library.rows(), List.of("demo.wav"), "曲目名只去掉末尾的扩展名");
            String path = library.play("demo.wav");
            Expect.isTrue(path != null && new File(path).isFile(), "曲目名要能拼回真实存在的文件：" + path);
        }

        Expect.section("文件名里夹着另一种扩展名");
        try (Library library = new Library("x.mp3.wav", "y.wav.mp3", "z.MP3.mp3")) {
            Expect.equal(sorted(library.rows()), List.of("x.mp3", "y.wav", "z.MP3"), "曲目名只去掉末尾的扩展名");
            library.expectOpens("x.mp3", "x.mp3.wav");
            library.expectOpens("y.wav", "y.wav.mp3");
            library.expectOpens("z.MP3", "z.MP3.mp3");
        }
    }

    private static void bothFormatsAreListed() throws Exception {
        Expect.section("两种扩展名，不区分大小写");
        try (Library library = new Library("one.wav", "two.mp3", "three.WAV", "four.MP3", "five.Mp3",
                "notes.txt", "cover.jpg", "mp3", "six.mp3.part")) {
            Expect.equal(sorted(library.rows()), List.of("five", "four", "one", "three", "two"),
                    "只列出 wav 与 mp3，曲目名不带扩展名");
        }
    }

    private static void sameNameShowsTheExtension() throws Exception {
        Expect.section("去掉扩展名后重名");
        try (Library library = new Library("a.wav", "a.mp3", "b.wav", "c.mp3")) {
            Expect.equal(sorted(library.rows()), List.of("a.mp3", "a.wav", "b", "c"),
                    "只有重名的那几条带扩展名");
        }
    }

    private static void everyTrackOpensItsOwnFile() throws Exception {
        Expect.section("选中哪条就打开哪个文件");
        try (Library library = new Library("a.wav", "a.mp3", "b.WAV", "c.Mp3")) {
            library.expectOpens("a.wav", "a.wav");
            library.expectOpens("a.mp3", "a.mp3");
            library.expectOpens("b", "b.WAV");
            library.expectOpens("c", "c.Mp3");
        }
    }

    private static void switchingBetweenSameNames() throws Exception {
        Expect.section("在重名的两条之间切歌");
        // 只有这两条，不论排列顺序如何，下一首都是另一条
        try (Library library = new Library("a.wav", "a.mp3")) {
            library.select("a.wav");
            library.request("playPauseMusicBtn");
            Expect.equal(library.request("nextMusicBtn"), library.pathOf("a.mp3"), "切到另一条就打开另一个文件");
            Expect.equal(library.title(), "a.mp3", "标题行跟着显示另一条的曲目名");
        }
    }

    private static void orderFollowsTheDirectory() throws Exception {
        Expect.section("排列顺序");
        Map<String, String> names = Map.of("e.wav", "e", "d.mp3", "d", "c.wav", "c",
                "b.mp3", "b", "a.wav", "a", "f.mp3", "f", "g.wav", "g", "h.mp3", "h");
        try (Library library = new Library(names.keySet().toArray(String[]::new))) {
            List<String> expected = Arrays.stream(library.dir.toFile().list()).map(names::get).toList();
            Expect.equal(library.rows(), expected, "照目录列出的顺序，两种格式混排");
        }
    }

    private static void refreshPicksUpNewFiles() throws Exception {
        Expect.section("刷新曲库");
        try (Library library = new Library("a.wav")) {
            Expect.equal(library.rows(), List.of("a"), "刷新前只有一条");

            library.add("a.mp3");
            library.add("new.MP3");
            library.click("refreshMusicListBtn");

            Expect.equal(sorted(library.rows()), List.of("a.mp3", "a.wav", "new"),
                    "新放入的 MP3 出现在列表里，由此产生的重名也重新判断");
            library.expectOpens("new", "new.MP3");
            library.expectOpens("a.wav", "a.wav");
        }
    }

    private static void emptyLibraryNamesBothFormats() throws Exception {
        Expect.section("空曲库的提示");
        if (GraphicsEnvironment.isHeadless()) {
            System.out.println("没有图形环境，空曲库提示的断言已跳过");
            return;
        }
        // 提示是真的弹出来的模态对话框：等它现身，读完文字立刻关掉
        try (Library library = new Library("notes.txt")) {
            Expect.equal(library.rows(), List.of(), "没有曲目");
            waitUntil(() -> openDialog() != null);
            JDialog dialog = openDialog();
            String message = dialog == null ? "" : messageOf(dialog).toLowerCase(Locale.ROOT);
            Expect.isTrue(message.contains("wav") && message.contains("mp3"),
                    "要同时提到 WAV 与 MP3，实际是：" + message);
            if (dialog != null) SwingUtilities.invokeAndWait(dialog::dispose);
        }
    }

    private static JDialog openDialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog dialog && dialog.isVisible()) return dialog;
        }
        return null;
    }

    private static String messageOf(JDialog dialog) {
        for (Component child : dialog.getContentPane().getComponents()) {
            if (child instanceof JOptionPane pane) return String.valueOf(pane.getMessage());
        }
        return "";
    }

    private static List<String> sorted(List<String> names) {
        return names.stream().sorted().toList();
    }

    /** 一个临时曲库，以及对着它开的面板。对外只有用户做得到、看得见的那几样 */
    private static final class Library implements AutoCloseable {

        private final Path dir;

        private final List<String> fileNames;

        private final FakeEngine.Factory engines = new FakeEngine.Factory();

        private MusicControlPanel panel;

        private Library(String... fileNames) throws Exception {
            this.fileNames = new ArrayList<>(List.of(fileNames));
            this.dir = PanelProbe.createLibraryOfFiles(fileNames);
            SwingUtilities.invokeAndWait(() ->
                    panel = new MusicControlPanel(dir + File.separator, engines));
        }

        /** 列表从上到下每一行显示出来的文字 */
        private List<String> rows() throws Exception {
            List<String> texts = new ArrayList<>();
            SwingUtilities.invokeAndWait(() -> {
                JList<Object> list = list();
                for (int i = 0; i < list.getModel().getSize(); i++) {
                    Object value = list.getModel().getElementAt(i);
                    texts.add(((JLabel) list.getCellRenderer()
                            .getListCellRendererComponent(list, value, i, false, false)).getText());
                }
            });
            return texts;
        }

        /** 程序开着的时候又往目录里放了一个文件 */
        private void add(String fileName) throws Exception {
            Files.createFile(dir.resolve(fileName));
            fileNames.add(fileName);
        }

        private String pathOf(String fileName) {
            return dir.resolve(fileName).toString();
        }

        /** 选中显示为 trackName 的那一条并播放，断言标题显示的是它、请求打开的正是 fileName 这个文件 */
        private void expectOpens(String trackName, String fileName) throws Exception {
            Expect.equal(play(trackName), pathOf(fileName), "曲目 " + trackName + " 打开的文件");
            Expect.equal(title(), trackName, "标题行显示曲目名");
        }

        /** 选中一条、按播放、等请求落地后停止。返回请求打开的路径 */
        private String play(String trackName) throws Exception {
            select(trackName);
            String path = request("playPauseMusicBtn");
            click("stopMusicBtn");
            return path;
        }

        private void select(String trackName) throws Exception {
            int row = rows().indexOf(trackName);
            SwingUtilities.invokeAndWait(() -> list().setSelectedIndex(row));
        }

        /** 按一个会引起播放的按钮，返回由此请求打开的路径；一直没有请求则为 null */
        private String request(String button) throws Exception {
            int before = engines.requested.size();
            click(button);
            return waitUntil(() -> engines.requested.size() > before) ? engines.requested.get(before) : null;
        }

        private String title() throws Exception {
            String[] text = new String[1];
            SwingUtilities.invokeAndWait(() -> text[0] = ((JLabel) control("selectMusicTitle")).getText());
            return text[0];
        }

        private void click(String button) throws Exception {
            SwingUtilities.invokeAndWait(() -> ((AbstractButton) control(button)).doClick(0));
        }

        @SuppressWarnings("unchecked")
        private JList<Object> list() {
            return (JList<Object>) control("musicList");
        }

        private Object control(String name) {
            try {
                return PanelProbe.field(panel, name);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void close() {
            PanelProbe.deleteLibraryOfFiles(dir, fileNames.toArray(String[]::new));
        }
    }

    private static boolean waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(5);
        }
        return condition.getAsBoolean();
    }
}
