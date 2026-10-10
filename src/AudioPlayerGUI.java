import javax.swing.JFrame;
import java.awt.Dimension;
import java.awt.Toolkit;

/**
 * Music Gui
 * @author li1345825138
 * @date 09/12/2022
 */
public class AudioPlayerGUI extends JFrame {

    // Music Control Panel
    private MusicControlPanel musicControlPanel;

    /**
     * Set up Control Panel Object
     */
    private void setUpControlPanel() {
        this.musicControlPanel = new MusicControlPanel("songs/");
        this.add(this.musicControlPanel);
    }

    /**
     * Constructor
     * Set up Music Player GUI
     */
    public AudioPlayerGUI(Dimension screenSize) {
        setTitle("Java Audio Player");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setUpControlPanel();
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
        // 320MB 的 wav 会被 Clip 整段预加载，堆上限直接决定它能不能开得起来
        Diag.log("启动：堆上限 " + Runtime.getRuntime().maxMemory() / 1024 / 1024 + "MB，JDK "
                + System.getProperty("java.version"));
        Dimension screenSize = Toolkit.getDefaultToolkit().getScreenSize();
        new AudioPlayerGUI(screenSize);
    }
}
