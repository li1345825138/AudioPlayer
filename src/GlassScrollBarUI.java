import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;

/**
 * 细自绘滚动条。
 * 系统默认的金属滚动条压在浅色列表上非常突兀，这里只保留一条圆角滑块，没有箭头按钮。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class GlassScrollBarUI extends BasicScrollBarUI {

    private static final int THUMB_INSET = 2;

    private final Theme theme;

    public GlassScrollBarUI(Theme theme) {
        this.theme = theme;
    }

    @Override
    protected JButton createDecreaseButton(int orientation) {
        return invisibleButton();
    }

    @Override
    protected JButton createIncreaseButton(int orientation) {
        return invisibleButton();
    }

    private JButton invisibleButton() {
        JButton button = new JButton();
        button.setPreferredSize(new Dimension(0, 0));
        button.setMinimumSize(new Dimension(0, 0));
        button.setMaximumSize(new Dimension(0, 0));
        button.setFocusable(false);
        return button;
    }

    @Override
    protected void paintTrack(Graphics g, JComponent c, Rectangle trackBounds) {
        // 轨道完全透明，只留滑块
    }

    @Override
    protected void paintThumb(Graphics g, JComponent c, Rectangle bounds) {
        if (bounds.isEmpty() || !scrollbar.isEnabled()) return;

        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);

        int width = bounds.width - THUMB_INSET * 2;
        int height = bounds.height - THUMB_INSET * 2;
        Shape thumb = new RoundRectangle2D.Float(
                bounds.x + THUMB_INSET, bounds.y + THUMB_INSET, width, height,
                width, width);

        g2.setColor(isThumbRollover() ? theme.scrollThumbHover : theme.scrollThumb);
        g2.fill(thumb);

        g2.dispose();
    }

    @Override
    protected void configureScrollBarColors() {
        this.thumbColor = theme.scrollThumb;
        this.trackColor = new Color(0, 0, 0, 0);
    }

    @Override
    public Dimension getPreferredSize(JComponent c) {
        return new Dimension(theme.scrollBarWidth, super.getPreferredSize(c).height);
    }
}
