import javax.swing.JButton;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;

/**
 * 圆形图标按钮。
 * 外观全部来自 Theme token：半透明白底、细描边、柔阴影，按下时整体缩小。
 * 主按钮（播放/暂停）用主题渐变填充。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class GlassIconButton extends JButton {

    /** 四周为阴影预留的空白，圆形本体从 PAD 开始画 */
    public static final int PAD = 6;

    private final Theme theme;
    private final boolean primary;
    private final int diameter;

    private Shape icon;
    private int iconSize;

    /**
     * @param theme 主题 token
     * @param icon 图标形状（24x24 栅格缩放而来）
     * @param iconSize 图标边长
     * @param primary 是否为主按钮（渐变填充）
     */
    public GlassIconButton(Theme theme, Shape icon, int iconSize, boolean primary) {
        this.theme = theme;
        this.icon = icon;
        this.iconSize = iconSize;
        this.primary = primary;
        this.diameter = primary ? theme.iconButtonLargeSize : theme.iconButtonSize;

        setPreferredSize(new Dimension(diameter + PAD * 2, diameter + PAD * 2));
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setRolloverEnabled(true);
        setFocusable(false);
    }

    /** 换图标，用于播放 / 暂停的图标切换 */
    public void setIconShape(Shape shape) {
        this.icon = shape;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);

        Composite previous = Gfx.pushAlpha(g2, isEnabled() ? 1f : theme.disabledAlpha);

        int size = getModel().isPressed() ? diameter - theme.pressedShrink : diameter;
        int offset = PAD + (diameter - size) / 2;
        Shape circle = new Ellipse2D.Float(offset, offset, size, size);

        boolean hovered = getModel().isRollover();
        Gfx.softShadow(g2, circle, hovered ? theme.hoverShadow : theme.buttonShadow);

        if (primary) {
            Color from = hovered ? theme.primaryHoverFrom : theme.accent;
            Color to = hovered ? theme.primaryHoverTo : theme.accentEnd;
            g2.setPaint(new GradientPaint(offset, offset, from, offset + size, offset + size, to));
            g2.fill(circle);
        } else {
            g2.setColor(backgroundForState());
            g2.fill(circle);
            g2.setColor(hovered ? theme.buttonHoverBorder : theme.buttonBorder);
            g2.draw(circle);
        }

        int iconOffset = PAD + (diameter - iconSize) / 2;
        g2.translate(iconOffset, iconOffset);
        g2.setColor(primary ? theme.primaryText : theme.textPrimary);
        g2.fill(icon);

        g2.setComposite(previous);
        g2.dispose();
    }

    private Color backgroundForState() {
        if (getModel().isPressed()) return theme.buttonPressedBg;
        if (getModel().isRollover()) return theme.buttonHoverBg;
        return theme.buttonBg;
    }

    @Override
    public boolean isOpaque() {
        return false;
    }
}
