import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 从外面摆弄控制面板的脚手架：造临时曲库、读写私有成员、离屏渲染。
 * 绘制自检与同目录下的预览、基准共用这一份。
 *
 * @author li1345825138
 * @date 12/25/2026
 */
final class PanelProbe {

    private PanelProbe() {
    }

    /** 在临时目录里造一批只有文件名的曲目：绘制路径不会去读这些文件，也免得弹出"没有音乐文件"的警告 */
    static Path createLibrary(String... tracks) throws IOException {
        return createLibraryOfFiles(wavFiles(tracks));
    }

    static void deleteLibrary(Path dir, String... tracks) {
        deleteLibraryOfFiles(dir, wavFiles(tracks));
    }

    /** 同上，但给的是完整文件名，扩展名由调用方决定 */
    static Path createLibraryOfFiles(String... fileNames) throws IOException {
        Path dir = Files.createTempDirectory("audioplayer-songs");
        for (String fileName : fileNames) {
            Files.createFile(dir.resolve(fileName));
        }
        return dir;
    }

    static void deleteLibraryOfFiles(Path dir, String... fileNames) {
        if (dir == null) return;
        try {
            for (String fileName : fileNames) {
                Files.deleteIfExists(dir.resolve(fileName));
            }
            Files.deleteIfExists(dir);
        } catch (IOException ignored) {
            // 临时目录删不掉不影响结论
        }
    }

    private static String[] wavFiles(String... tracks) {
        return Arrays.stream(tracks).map(track -> track + ".wav").toArray(String[]::new);
    }

    /** 把模型状态同步到界面，等价于面板内部的状态刷新路径 */
    static void syncPanel(MusicControlPanel panel) throws Exception {
        invoke(panel, "syncTitle");
        invoke(panel, "syncListSelection");
        invoke(panel, "refreshControls");
        invoke(panel, "renderProgress");
    }

    static BufferedImage render(MusicControlPanel panel) {
        BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        panel.paint(g2);
        g2.dispose();
        return image;
    }

    static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** 调用私有方法。参数只支持字符串，目前够用 */
    static Object invoke(Object target, String name, String... args) throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        Arrays.fill(types, String.class);
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, (Object[]) args);
    }
}
