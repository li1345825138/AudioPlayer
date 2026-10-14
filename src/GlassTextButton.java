import javax.swing.JButton;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;

/**
 * 圆角文字按钮（刷新曲库）。
 * 用主题渐变填充白字，对应原型的 .btn-text.primary。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class GlassTextButton extends JButton {

    /** 四周为阴影预留的空白 */
    public static final int PAD = 5;

    private static final int PAD_X = 14;
    private static final int PAD_Y = 8;

    private final Theme theme;

    public GlassTextButton(Theme theme, String text) {
        super(text);
        this.theme = theme;
        setFont(theme.fontButton);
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
        int width = metrics.stringWidth(getText()) + PAD_X * 2 + PAD * 2;
        int height = metrics.getHeight() + PAD_Y * 2 + PAD * 2;
        return new Dimension(width, height);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);
        Gfx.antialiasText(g2);

        Composite previous = Gfx.pushAlpha(g2, isEnabled() ? 1f : theme.disabledAlpha);

        int width = getWidth() - PAD * 2;
        int height = getHeight() - PAD * 2;
        Shape body = new RoundRectangle2D.Float(PAD, PAD, width, height, theme.radiusMd, theme.radiusMd);

        boolean hovered = getModel().isRollover();
        Gfx.softShadow(g2, body, hovered ? theme.hoverShadow : theme.buttonShadow);

        Color start = hovered ? theme.primaryHoverFrom : theme.accent;
        Color end = hovered ? theme.primaryHoverTo : theme.accentEnd;
        g2.setPaint(new GradientPaint(PAD, PAD, start, PAD + width, PAD + height, end));
        g2.fill(body);

        g2.setFont(getFont());
        g2.setColor(theme.primaryText);
        FontMetrics metrics = g2.getFontMetrics();
        int textX = (getWidth() - metrics.stringWidth(getText())) / 2;
        int textY = (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent();
        g2.drawString(getText(), textX, textY);

        g2.setComposite(previous);
        g2.dispose();
    }
}
