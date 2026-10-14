import javax.swing.JFrame;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 进度条局部重绘的差分自检。
 *
 * 拖动时进度条只为把手那一小块申请重绘。这个范围只要算小一点，把手就会在身后留下擦不掉的
 * 白环与光晕，也就是上一轮那条拖尾。这里不模拟鼠标，直接验证那条规则本身：
 * 「当前把手 ∪ 上一次把手，再按绘制溢出外扩」算出的范围，
 *
 *   1. 必须盖住两次渲染之间真正变化过的每一个像素；
 *   2. 按它局部重绘出来的画面，必须和整块重绘逐像素一致。
 *
 * 只涉及绘制，不碰音频输出；本机没有音频设备也能跑。
 *
 * @author li1345825138
 * @date 10/14/2026
 */
public class PaintDifferentialTest {

    private static final String[] TRACKS = {"夏日倾情", "夜空中最亮的星", "稻香", "平凡之路"};

    public static void main(String[] args) {
        int exitCode = 0;
        try {
            SwingUtilities.invokeAndWait(PaintDifferentialTest::run);
        } catch (Exception e) {
            e.printStackTrace();
            exitCode = 1;
        }
        if (exitCode == 0) {
            exitCode = Expect.report(PaintDifferentialTest.class);
        }
        // AWT 线程是非守护线程，不显式退出进程会挂着不退
        System.exit(exitCode);
    }

    private static void run() {
        Path songsDir = null;
        JFrame frame = new JFrame();
        try {
            songsDir = createLibrary();
            frame.setUndecorated(true);
            // 引擎换成内存替身：面板一进播放中，进度条才会被启用（把手只在启用时画）
            FakeEngine.Factory engines = new FakeEngine.Factory();
            MusicControlPanel panel = new MusicControlPanel(songsDir + File.separator, engines);
            frame.add(panel);
            frame.pack();

            Object model = field(panel, "model");
            JSlider slider = (JSlider) field(panel, "progressSlider");
            PlaybackSession playback = (PlaybackSession) field(panel, "playback");
            invoke(model, "selectTrack", 0);
            playback.play(TRACKS[0] + ".wav");
            invoke(panel, "refreshControls");
            invoke(panel, "renderProgress");
            // 顺带钉住"面板真的接上了会话"：启用态是从会话的状态读出来的，
            // 面板要是还留着自己那份状态，这里就会是禁用的
            Expect.isTrue(slider.isEnabled(), "会话进入播放中之后，进度条应当可用");
            // 把手只在悬停或拖动时显形，而拖尾正是它画出来的——先让它现身
            setField(slider.getUI(), "trackHovered", true);

            Expect.section("拖动一步");
            checkStep(panel, slider, 49, 50, true);
            checkStep(panel, slider, 50, 51, true);
            checkStep(panel, slider, 98, 99, true);

            // 界面自己的两条路径要么给把手矩形（拖动，见 SeekBarUI 的 setThumbLocation），
            // 要么给整块（点击轨道、程序改值——这两种 JSlider 直接申请整块）。
            // 这里额外钉住"给了一个跳得很远的局部矩形"这种更强的情形：将来谁改了上层，
            // 范围也得盖得住。
            Expect.section("把手一次跳很远");
            checkStep(panel, slider, 10, 80, false);
            checkStep(panel, slider, 80, 10, false);

            frame.dispose();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            deleteQuietly(songsDir);
        }
    }

    /**
     * 校验一次值变化的重绘范围。
     * @param localOnly 是否额外断言范围确实远小于整条轨道（拖动一步应当如此，点击大跳不会）
     */
    private static void checkStep(MusicControlPanel panel, JSlider slider, int from, int to,
                                  boolean localOnly) {
        String where = from + "% -> " + to + "%";

        slider.setValue(from);
        Rectangle thumbBefore = MusicControlPanel.thumbBoundsOf(slider);
        BufferedImage before = render(panel);

        slider.setValue(to);
        Rectangle thumbAfter = MusicControlPanel.thumbBoundsOf(slider);
        BufferedImage after = render(panel);

        Rectangle region = MusicControlPanel.repaintRegionOf(slider, thumbAfter, thumbBefore);
        region.translate(slider.getX(), slider.getY());

        Rectangle changed = changedBounds(before, after);
        Expect.isTrue(changed != null, where + "：两次渲染确实有变化，否则这条断言没有意义");
        Expect.isTrue(changed != null && region.contains(changed),
                where + "：重绘范围要盖住所有变化的像素，范围 " + region + "，变化 " + changed);

        // 局部重绘的规矩：画布先处于旧状态，只按重绘范围补画一次
        slider.setValue(from);
        BufferedImage partial = render(panel);
        slider.setValue(to);
        patch(panel, partial, region);
        Expect.isTrue(samePixels(partial, after), where + "：按该范围局部重绘与整块重绘逐像素一致");

        if (localOnly) {
            long area = (long) region.width * region.height;
            long trackArea = (long) slider.getWidth() * slider.getHeight();
            Expect.isTrue(area < trackArea,
                    where + "：重绘面积应当小于整条轨道，" + area + " px² vs " + trackArea + " px²");
        }
    }

    private static BufferedImage render(MusicControlPanel panel) {
        BufferedImage image = new BufferedImage(panel.getWidth(), panel.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = image.createGraphics();
        panel.paint(g2);
        g2.dispose();
        return image;
    }

    /** 按给定范围补画一次，等价于 RepaintManager 收到这块脏区后做的事 */
    private static void patch(MusicControlPanel panel, BufferedImage canvas, Rectangle region) {
        Graphics2D g2 = canvas.createGraphics();
        g2.setClip(region);
        panel.paint(g2);
        g2.dispose();
    }

    /** 两次渲染之间变化过的像素的包围盒，没有变化时返回 null */
    private static Rectangle changedBounds(BufferedImage first, BufferedImage second) {
        int[] a = pixels(first);
        int[] b = pixels(second);
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = -1;
        int maxY = -1;
        int width = first.getWidth();
        for (int i = 0; i < a.length; i++) {
            if (a[i] == b[i]) continue;
            int x = i % width;
            int y = i / width;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        if (maxX < 0) return null;
        return new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private static boolean samePixels(BufferedImage first, BufferedImage second) {
        return Arrays.equals(pixels(first), pixels(second));
    }

    private static int[] pixels(BufferedImage image) {
        return ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
    }

    /** 只造出文件名：绘制路径不会去读这些文件 */
    private static Path createLibrary() throws Exception {
        Path dir = Files.createTempDirectory("audioplayer-paint-test");
        for (String track : TRACKS) {
            Files.createFile(dir.resolve(track + ".wav"));
        }
        return dir;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try {
            for (String name : TRACKS) {
                Files.deleteIfExists(dir.resolve(name + ".wav"));
            }
            Files.deleteIfExists(dir);
        } catch (Exception ignored) {
            // 临时目录删不掉不影响结论
        }
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void invoke(Object target, String name, Object... args) throws Exception {
        for (Method method : target.getClass().getDeclaredMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
            method.setAccessible(true);
            method.invoke(target, args);
            return;
        }
        throw new NoSuchMethodException(name);
    }
}
