import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.awt.Toolkit;

/**
 * Music Gui
 * @author li1345825138
 * @date 09/12/2022
 */
public class AudioPlayerGUI extends JFrame {

    /**
     * Constructor
     * Set up Music Player GUI
     */
    public AudioPlayerGUI(Dimension screenSize) {
        setTitle("Java Audio Player");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        add(new MusicControlPanel("songs/"));
        // pack() 按面板的设计尺寸加上窗口边框算出真实窗口大小，免得把边框厚度写死
        pack();
        int positionX = (screenSize.width - getWidth()) >> 1;
        int positionY = (screenSize.height - getHeight()) >> 1;
        setLocation(positionX, positionY);
        setResizable(false);
        setVisible(true);
    }

    /**
     * Program Main Entry
     * @param args
     */
    public static void main(String[] args) {
        // 播放是流式的：常驻内存只有约一秒的读缓冲，堆上限不再是"能不能开播"的约束
        Diag.log("启动：堆上限 " + Runtime.getRuntime().maxMemory() / 1024 / 1024 + "MB，JDK "
                + System.getProperty("java.version"));
        // Swing 组件只能在事件线程上创建与改动，main 跑在主线程上，要切过去
        SwingUtilities.invokeLater(() -> new AudioPlayerGUI(Toolkit.getDefaultToolkit().getScreenSize()));
    }
}
