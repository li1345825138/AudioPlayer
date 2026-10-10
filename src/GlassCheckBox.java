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

    private final Theme theme;

    public GlassCheckBox(Theme theme, String text) {
        super(text);
        this.theme = theme;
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
            double checkSize = body * 0.62;
            Shape check = Icons.check(checkSize);
            g2.translate(inset + (body - checkSize) / 2, boxY + inset + (body - checkSize) / 2);
            g2.setColor(theme.primaryText);
            g2.setStroke(new BasicStroke(theme.checkStrokeWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(check);
        } else {
            g2.setColor(getModel().isRollover() ? theme.accent : theme.border);
            g2.setStroke(new BasicStroke(theme.checkboxBorderWidth));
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
