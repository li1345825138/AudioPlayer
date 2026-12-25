import com.sun.management.ThreadMXBean;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 离屏绘制基准。
 * 把控制面板的若干状态反复渲染到 BufferedImage，统计平均帧耗时与每帧堆分配字节数，
 * 用来比较绘制路径优化前后的差别。这是开发工具，不打进 jar。
 *
 * 本机没有音频设备，这里只量绘制与分配，量不到真实播放中的 CPU。
 *
 * 用法：java -cp out:test-out:tools-out PaintBench
 *
 * @author li1345825138
 * @date 10/14/2026
 */
public class PaintBench {

    /** 先跑掉 JIT 预热与各类一次性初始化，再开始计数 */
    private static final int WARMUP = 500;
    private static final int ITERATIONS = 3000;

    private static final String[] TRACKS = {
            "夏日倾情", "夜空中最亮的星", "稻香", "平凡之路",
            "成都", "南山南", "送你一朵小红花", "年少有为",
    };

    public static void main(String[] args) throws Exception {
        Path songsDir = createLibrary();
        int exitCode = 0;
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    run(songsDir);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        } catch (Exception e) {
            e.printStackTrace();
            exitCode = 1;
        }
        // AWT 线程是非守护线程，不显式退出进程会挂着不退
        System.exit(exitCode);
    }

    private static void run(Path songsDir) throws Exception {
        ThreadMXBean threads = allocationBean();

        JFrame frame = new JFrame();
        frame.setUndecorated(true);
        // 引擎换成内存替身：要量"播放中"就得真的把会话驱到播放中，而替身不必开音频设备
        MusicControlPanel panel = new MusicControlPanel(songsDir + File.separator, new FakeEngine.Factory());
        frame.add(panel);
        frame.pack();

        Object model = field(panel, "model");
        PlaybackSession playback = (PlaybackSession) field(panel, "playback");
        javax.swing.JSlider slider = (javax.swing.JSlider) field(panel, "progressSlider");
        GlassIconButton playButton = (GlassIconButton) field(panel, "playPauseMusicBtn");
        GlassListCellRenderer renderer = (GlassListCellRenderer) field(panel, "listRenderer");

        BufferedImage target = new BufferedImage(panel.getWidth(), panel.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = target.createGraphics();

        System.out.println("面板尺寸        " + panel.getWidth() + "x" + panel.getHeight()
                + "，滑块 " + slider.getWidth() + "x" + slider.getHeight()
                + "（整块 " + (slider.getWidth() * slider.getHeight()) + " px²）");
        System.out.println("字体族          " + Theme.GLASSMORPHISM.fontFamily);
        System.out.println();
        System.out.printf("%-18s %14s %16s%n", "场景", "平均帧耗时(µs)", "每帧分配(字节)");
        System.out.println("-".repeat(52));

        // 1. 空闲：没有选中曲目，列表与按钮都是静止的
        measure(panel, g2, threads, "空闲");

        // 1.5 只画面板背景：把子控件全藏起来，看清这一帧的分配有多少出自面板自己
        for (java.awt.Component child : panel.getComponents()) child.setVisible(false);
        measure(panel, g2, threads, "仅面板背景");
        for (java.awt.Component child : panel.getComponents()) child.setVisible(true);

        // 1.6 两组子控件分开量：曲库列表（连它那块实底）vs 控制行，找出这 40KB 的大头
        javax.swing.JPanel listPanel = (javax.swing.JPanel) field(panel, "listPanel");
        listPanel.setVisible(false);
        panel.validate();
        measure(panel, g2, threads, "仅控制行");
        listPanel.setVisible(true);
        for (java.awt.Component child : panel.getComponents()) {
            child.setVisible(child == listPanel);
        }
        panel.validate();
        measure(panel, g2, threads, "仅曲库列表");
        for (java.awt.Component child : panel.getComponents()) child.setVisible(true);
        panel.validate();

        // 2. 选中一首并悬停列表条目、悬停上一首按钮：阴影从 4 圈变 8 圈
        invoke(model, "selectTrack", 0);
        syncPanel(panel);
        renderer.setHoverIndex(2);
        ((GlassIconButton) field(panel, "previousMusicBtn")).getModel().setRollover(true);
        measure(panel, g2, threads, "选中+悬停");

        renderer.setHoverIndex(-1);
        ((GlassIconButton) field(panel, "previousMusicBtn")).getModel().setRollover(false);

        // 3. 播放中：进度约 39%
        playback.play(TRACKS[0] + ".wav");
        invoke(model, "setDurationMs", 225_000L);
        invoke(model, "tick", 88_000L);
        syncPanel(panel);
        measure(panel, g2, threads, "播放中");

        // 4. 播放中且鼠标停在进度条上：把手显形，带光晕
        playButton.getModel().setRollover(true);
        setField(slider.getUI(), "trackHovered", true);
        measure(panel, g2, threads, "播放中+悬停进度条");

        // 5. 拖动进度条：量"拖动一步"要重画多大范围、代价多少
        dragBench(panel, g2, threads, slider);

        g2.dispose();
        frame.dispose();
    }

    private static void measure(MusicControlPanel panel, Graphics2D g2, ThreadMXBean threads,
                                String label) {
        for (int i = 0; i < WARMUP; i++) {
            paint(panel, g2);
        }
        long allocatedBefore = threads.getThreadAllocatedBytes(Thread.currentThread().threadId());
        long start = System.nanoTime();
        for (int i = 0; i < ITERATIONS; i++) {
            paint(panel, g2);
        }
        long elapsed = System.nanoTime() - start;
        long allocated = threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - allocatedBefore;

        System.out.printf("%-18s %14.1f %16d%n", label,
                elapsed / 1000.0 / ITERATIONS, allocated / ITERATIONS);
    }

    /**
     * 拖动一步的代价。
     * 拖动的重绘范围先落到不透明的祖先面板上，所以这一步的真实代价
     * = 按该范围把面板连同子控件重画一遍。
     */
    private static void dragBench(MusicControlPanel panel, Graphics2D g2, ThreadMXBean threads,
                                  javax.swing.JSlider slider) {
        slider.setValue(49);
        java.awt.Rectangle before = MusicControlPanel.thumbBoundsOf(slider);
        slider.setValue(50);
        java.awt.Rectangle after = MusicControlPanel.thumbBoundsOf(slider);
        System.out.println();
        System.out.println("拖动进度条一步：把手从 " + before + " 移到 " + after);

        java.awt.Rectangle whole = slider.getBounds();
        // 把手几何是滑块局部坐标，重绘范围也是；落到面板上要挪到滑块自己的位置
        java.awt.Rectangle precise = MusicControlPanel.repaintRegionOf(slider, after, before);
        precise.translate(slider.getX(), slider.getY());

        report(panel, g2, threads, "改动后的精确矩形", precise);
        report(panel, g2, threads, "改动前的整块口径", whole);
    }

    private static void report(MusicControlPanel panel, Graphics2D g2, ThreadMXBean threads,
                               String label, java.awt.Rectangle region) {
        long area = (long) region.width * region.height;

        int reps = 2000;
        for (int i = 0; i < WARMUP; i++) paintRegion(panel, g2, region);
        long allocatedBefore = threads.getThreadAllocatedBytes(Thread.currentThread().threadId());
        long start = System.nanoTime();
        for (int i = 0; i < reps; i++) paintRegion(panel, g2, region);
        long elapsed = System.nanoTime() - start;
        long allocated = threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - allocatedBefore;

        System.out.printf("  %-16s %s → %6d px²，%.1f µs，%d 字节/步%n",
                label, region, area, elapsed / 1000.0 / reps, allocated / reps);
    }

    private static void paint(MusicControlPanel panel, Graphics2D g2) {
        reset(g2);
        panel.paint(g2);
    }

    private static void paintRegion(MusicControlPanel panel, Graphics2D g2, java.awt.Rectangle region) {
        reset(g2);
        g2.setClip(region);
        panel.paint(g2);
    }

    private static void reset(Graphics2D g2) {
        g2.setClip(null);
        g2.setComposite(java.awt.AlphaComposite.SrcOver);
        g2.setTransform(new java.awt.geom.AffineTransform());
    }

    private static ThreadMXBean allocationBean() {
        com.sun.management.ThreadMXBean bean =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("本 JVM 不支持线程分配统计，基准跑不了");
        }
        bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    /** 只造出文件名即可：绘制路径不会去读这些文件 */
    private static Path createLibrary() throws Exception {
        Path dir = Files.createTempDirectory("audioplayer-paint-bench");
        for (String track : List.of(TRACKS)) {
            Files.createFile(dir.resolve(track + ".wav"));
        }
        return dir;
    }

    private static void syncPanel(MusicControlPanel panel) throws Exception {
        invoke(panel, "syncTitle");
        invoke(panel, "syncListSelection");
        invoke(panel, "refreshControls");
        invoke(panel, "renderProgress");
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
