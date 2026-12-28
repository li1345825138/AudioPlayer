import javax.swing.JFrame;
import javax.swing.JSlider;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 离屏预览渲染器。
 * 把控制面板的若干状态渲染成 PNG，用于人工比对原型。
 * 这是开发工具，不打进 jar，也不属于自动化测试（见规格的 Testing Decisions）。
 *
 * 用法：java -cp target/classes:target/test-classes PreviewRenderer <输出目录>
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class PreviewRenderer {

    private static final String[] TRACKS = {
            "夏日倾情 - 林俊杰", "夜空中最亮的星 - 逃跑计划", "稻香 - 周杰伦", "平凡之路 - 朴树",
            "成都 - 赵雷", "南山南 - 马頔", "送你一朵小红花 - 赵英俊", "年少有为 - 李荣浩",
    };

    public static void main(String[] args) throws Exception {
        Path outputDir = Path.of(args.length > 0 ? args[0] : "prototype/render");
        Files.createDirectories(outputDir);
        Path songsDir = PanelProbe.createLibrary(TRACKS);

        // AWT 线程是非守护线程，异常时若不显式退出，进程会挂着不退
        int exitCode = 0;
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    renderStates(songsDir, outputDir);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            System.out.println("预览 PNG 已写入 " + outputDir.toAbsolutePath());
            // 字体族直接决定观感，把实际解析到的族名打出来，免得看到回退字体还以为渲染对了
            System.out.println("界面字体族 = " + Fonts.resolveKaiFamily());
        } catch (Exception e) {
            e.printStackTrace();
            exitCode = 1;
        } finally {
            PanelProbe.deleteLibrary(songsDir, TRACKS);
        }
        System.exit(exitCode);
    }

    private static void renderStates(Path songsDir, Path outputDir) throws Exception {
        JFrame frame = new JFrame();
        frame.setUndecorated(true);
        // 引擎换成内存替身：状态归播放会话之后，渲染"播放中"必须真的把会话驱到播放中，
        // 而替身不必开音频设备
        FakeEngine.Factory engines = new FakeEngine.Factory();
        MusicControlPanel panel = new MusicControlPanel(songsDir + File.separator, engines);
        frame.add(panel);
        frame.pack();

        PlaybackModel model = (PlaybackModel) PanelProbe.field(panel, "model");
        PlaybackSession playback = (PlaybackSession) PanelProbe.field(panel, "playback");
        GlassIconButton playButton = (GlassIconButton) PanelProbe.field(panel, "playPauseMusicBtn");
        GlassIconButton previousButton = (GlassIconButton) PanelProbe.field(panel, "previousMusicBtn");
        GlassListCellRenderer renderer = (GlassListCellRenderer) PanelProbe.field(panel, "listRenderer");
        JSlider slider = (JSlider) PanelProbe.field(panel, "progressSlider");

        // 1. 初始：没有选中任何曲目，主按钮与停止按钮均为禁用态
        writePng(panel, outputDir.resolve("01-idle.png"));

        // 2. 选中第一首，停在停止态；列表可点，所以悬停反馈应该看得见
        model.selectTrack(0);
        PanelProbe.syncPanel(panel);
        renderer.setHoverIndex(2);
        previousButton.getModel().setRollover(true);
        BufferedImage selected = writePng(panel, outputDir.resolve("02-selected-hover.png"));
        writeZoom(selected, outputDir.resolve("05-buttons-zoom.png"));
        renderer.setHoverIndex(-1);
        previousButton.getModel().setRollover(false);

        // 3. 播放中，进度约 39%；进度条把手按原型只在悬停时显形
        playback.play(TRACKS[0] + ".wav");
        PanelProbe.invoke(panel, "refreshControls");
        model.setDurationMs(225_000L);
        model.tick(88_000L);
        PanelProbe.syncPanel(panel);
        writePng(panel, outputDir.resolve("03-playing.png"));

        // 4. 播放中悬停：主按钮变浅、进度条把手显形
        playButton.getModel().setRollover(true);
        PanelProbe.setField(slider.getUI(), "trackHovered", true);
        writePng(panel, outputDir.resolve("04-playing-hover.png"));

        // 5. 播放中勾选 Repeat：确认自绘对勾画得对
        javax.swing.JCheckBox repeat = (javax.swing.JCheckBox) PanelProbe.field(panel, "repeatCheckBox");
        // 只置勾选态看绘制：setSelected 不触发 ActionListener，不经过会话
        repeat.setSelected(true);
        BufferedImage repeating = writePng(panel, outputDir.resolve("06-repeat-checked.png"));
        writeZoom(repeating, outputDir.resolve("07-repeat-zoom.png"));

        frame.dispose();
    }

    /** 把控制行放大三倍，好看清图标与描边 */
    private static void writeZoom(BufferedImage source, Path target) throws IOException {
        int x = 195;
        int y = 45;
        int width = Math.min(380, source.getWidth() - x);
        int height = Math.min(70, source.getHeight() - y);
        int zoom = 3;

        BufferedImage scaled = new BufferedImage(width * zoom, height * zoom, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = scaled.createGraphics();
        g2.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.drawImage(source.getSubimage(x, y, width, height), 0, 0, width * zoom, height * zoom, null);
        g2.dispose();
        javax.imageio.ImageIO.write(scaled, "png", target.toFile());
    }

    private static BufferedImage writePng(MusicControlPanel panel, Path target) throws IOException {
        BufferedImage image = PanelProbe.render(panel);
        javax.imageio.ImageIO.write(image, "png", target.toFile());
        return image;
    }
}
