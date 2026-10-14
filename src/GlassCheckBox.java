import javax.swing.JCheckBox;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;

/**
 * 自绘复选框（Repeat）。
 * 方形勾选框 + 右侧文字，全部按 Theme token 绘制，不使用系统外观。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class GlassCheckBox extends JCheckBox {

    private static final int GAP = 6;

    /** 对勾占方框内的比例，取自原型的视觉比例 */
    private static final double CHECK_RATIO = 0.62;

    private final Theme theme;

    /** 选中态的对勾。尺寸只由 token 决定，构造期算一次，不必每帧重建路径 */
    private final Shape checkShape;

    private final double checkSize;

    /** 两种描边同样只由 token 决定，构造期各建一次 */
    private final BasicStroke borderStroke;

    private final BasicStroke checkStroke;

    public GlassCheckBox(Theme theme, String text) {
        super(text);
        this.theme = theme;
        // 与 paintComponent 里同一个算式：去掉描边后剩下的方框内高
        this.checkSize = (theme.checkboxSize - Math.round(theme.checkboxBorderWidth)) * CHECK_RATIO;
        this.checkShape = Icons.check(this.checkSize);
        this.borderStroke = new BasicStroke(theme.checkboxBorderWidth);
        this.checkStroke = new BasicStroke(theme.checkStrokeWidth,
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
        setFont(theme.fontLabel);
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setRolloverEnabled(true);
        setFocusable(false);
    }

    @Override
    public Dimension getPreferredSize() {
        FontMetrics metrics = getFontMetrics(getFont());
        int width = theme.checkboxSize + GAP + metrics.stringWidth(getText());
        int height = Math.max(theme.checkboxSize, metrics.getHeight());
        return new Dimension(width, height);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);
        Gfx.antialiasText(g2);

        Composite previous = Gfx.pushAlpha(g2, isEnabled() ? 1f : theme.disabledAlpha);

        int box = theme.checkboxSize;
        int border = Math.round(theme.checkboxBorderWidth);
        int boxY = (getHeight() - box) / 2;
        int inset = border / 2;
        int body = box - border;
        Shape frame = new RoundRectangle2D.Float(inset, boxY + inset, body, body,
                theme.checkboxRadius, theme.checkboxRadius);

        if (isSelected()) {
            g2.setColor(theme.accent);
            g2.fill(frame);
            g2.translate(inset + (body - checkSize) / 2, boxY + inset + (body - checkSize) / 2);
            g2.setColor(theme.primaryText);
            g2.setStroke(checkStroke);
            g2.draw(checkShape);
        } else {
            g2.setColor(getModel().isRollover() ? theme.accent : theme.border);
            g2.setStroke(borderStroke);
            g2.draw(frame);
        }

        g2.setFont(getFont());
        g2.setColor(theme.textSecondary);
        FontMetrics metrics = g2.getFontMetrics();
        int textX = box + GAP;
        int textY = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
        g2.drawString(getText(), textX, textY);

        g2.setComposite(previous);
        g2.dispose();
    }
}
