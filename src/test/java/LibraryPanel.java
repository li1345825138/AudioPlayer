import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 一个临时曲库，以及对着它开的面板，引擎换成内存替身。只摆弄用户按得到、看得见的控件。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
class LibraryPanel implements AutoCloseable {

    final Path dir;

    final FakeEngine.Factory engines = new FakeEngine.Factory();

    private final List<String> fileNames;

    private MusicControlPanel panel;

    LibraryPanel(String... fileNames) throws Exception {
        this.fileNames = new ArrayList<>(List.of(fileNames));
        this.dir = PanelProbe.createLibraryOfFiles(fileNames);
        SwingUtilities.invokeAndWait(() -> panel = new MusicControlPanel(dir + File.separator, engines));
    }

    /** 程序开着的时候又往目录里放了一个文件 */
    void add(String fileName) throws Exception {
        Files.createFile(dir.resolve(fileName));
        fileNames.add(fileName);
    }

    /** 按一下这个按钮，等界面处理完 */
    void click(String button) throws Exception {
        SwingUtilities.invokeAndWait(() -> press(button));
    }

    /** 同上，已经在界面线程上时用 */
    void press(String button) {
        ((AbstractButton) control(button)).doClick(0);
    }

    /** 等界面线程处理完已经排着的，再读这个标签 */
    String text(String label) throws Exception {
        String[] text = new String[1];
        SwingUtilities.invokeAndWait(() -> text[0] = label(label).getText());
        return text[0];
    }

    JLabel label(String name) {
        return (JLabel) control(name);
    }

    @SuppressWarnings("unchecked")
    JList<Object> list() {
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
    public void close() throws Exception {
        PanelProbe.deleteLibraryOfFiles(dir, fileNames.toArray(String[]::new));
    }
}
