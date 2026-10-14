import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 绘制辅助。
 * Swing 没有 CSS 的 box-shadow，这里用由外向内逐渐加深的描边近似柔阴影。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Gfx {

    /**
     * 柔阴影每一圈的画笔。
     * 圈上的颜色与描边只由 Shadow token 决定，但原先每次绘制都重新造一遍，
     * 悬停时一个按钮就是 8 个 Color 加 8 个 BasicStroke。token 只有固定几个，按 token 缓存。
     */
    private static final Map<Theme.Shadow, RingStyle[]> RING_CACHE = new ConcurrentHashMap<>();

    private record RingStyle(Color color, BasicStroke stroke) {
    }

    private Gfx() {
    }

    /** 打开图形抗锯齿。画文字的地方还要再调 antialiasText，这里刻意不开文字抗锯齿 */
    public static void antialias(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    /** 打开文字抗锯齿。只在真的要 drawString 的画笔上调用 */
    public static void antialiasText(Graphics2D g2) {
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

        g2.translate(0, shadow.offsetY());
        for (RingStyle ring : rings(shadow)) {
            g2.setColor(ring.color());
            g2.setStroke(ring.stroke());
            g2.draw(shape);
        }
        g2.translate(0, -shadow.offsetY());

        g2.setStroke(previousStroke);
        g2.setComposite(previousComposite);
    }

    /** 由外向内的一圈圈描边，越靠内越深 */
    private static RingStyle[] rings(Theme.Shadow shadow) {
        return RING_CACHE.computeIfAbsent(shadow, s -> {
            Color color = s.color();
            int baseAlpha = Math.max(1, Math.round(s.alpha() * 255 / (s.spread() + 1)));
            Color ringColor = new Color(color.getRed(), color.getGreen(), color.getBlue(), baseAlpha);
            RingStyle[] rings = new RingStyle[s.spread()];
            for (int i = 0; i < s.spread(); i++) {
                int ring = s.spread() - i;
                rings[i] = new RingStyle(ringColor,
                        new BasicStroke(ring * 2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            }
            return rings;
        });
    }
}
