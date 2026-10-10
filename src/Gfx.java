import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;

/**
 * 绘制辅助。
 * Swing 没有 CSS 的 box-shadow，这里用由外向内逐渐加深的描边近似柔阴影。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Gfx {

    private Gfx() {
    }

    /** 打开抗锯齿 */
    public static void antialias(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }

    /**
     * 用一层透明度绘制整个图形，用于表达"禁用"
     * @param g2 画笔
     * @param alpha 不透明度
     * @return 调用前的合成模式，调用方应恢复它
     */
    public static Composite pushAlpha(Graphics2D g2, float alpha) {
        Composite previous = g2.getComposite();
        g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
        return previous;
    }

    /**
     * 柔阴影：从外到内画若干圈描边，越靠内越深，近似 CSS 的模糊投影
     * @param g2 画笔
     * @param shape 投影轮廓
     * @param shadow 阴影 token
     */
    public static void softShadow(Graphics2D g2, Shape shape, Theme.Shadow shadow) {
        if (shadow.spread() <= 0) return;
        Composite previousComposite = g2.getComposite();
        Stroke previousStroke = g2.getStroke();

        Color color = shadow.color();
        int baseAlpha = Math.max(1, Math.round(shadow.alpha() * 255 / (shadow.spread() + 1)));
        g2.translate(0, shadow.offsetY());
        for (int ring = shadow.spread(); ring >= 1; ring--) {
            g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), baseAlpha));
            g2.setStroke(new BasicStroke(ring * 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(shape);
        }
        g2.translate(0, -shadow.offsetY());

        g2.setStroke(previousStroke);
        g2.setComposite(previousComposite);
    }
}
