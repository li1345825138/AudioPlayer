import javax.swing.JComponent;
import javax.swing.JSlider;
import javax.swing.plaf.basic.BasicSliderUI;
import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;

/**
 * 自己精算重绘范围的滑块。
 * 非不透明的子组件靠祖先组件在脏区里重画背景来擦掉上一次的像素；只要这个区域算少了，
 * 拖动时就会留下上一帧的把手（白环 + 光晕）形成拖尾，所以范围在 repaint 里外扩。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
final class SeekBar extends JSlider {

    private final SeekBarUI seekBarUI;

    /** 上一次申请重绘的把手矩形，用来把"旧把手"一起圈进重绘范围 */
    private final Rectangle lastThumb = new Rectangle();

    SeekBar(Theme theme) {
        super(0, 100, 0);
        this.seekBarUI = new SeekBarUI(this, theme);
        setUI(this.seekBarUI);
    }

    /**
     * 当前把手的布局矩形，也就是上层申请重绘时给的那一块。
     * 这是全类唯一一处只为验证而开的取值口：基准与自检都要从真实几何出发，
     * 否则就得在测试里把 SeekBarUI 的轨道内缩算法抄一份，抄错了测试还照样绿。
     */
    Rectangle thumbBounds() {
        return seekBarUI.thumbBounds();
    }

    /** 一次局部重绘最终会申请的范围。参数是上层前后两次给出的把手矩形 */
    Rectangle repaintRegion(Rectangle requested, Rectangle previous) {
        return seekBarUI.repaintRegion(requested, previous);
    }

    /**
     * 把"只重绘把手那一小块"的申请，外扩成盖得住把手画出来的所有像素的范围。
     *
     * 拖动时上层按把手矩形申请重绘，而把手画出的描边有一半在它外面、
     * 光晕还要再往外扩散、再整体下移——超出去的那一圈不落在任何一次重绘范围里，
     * 擦不掉，攒起来就是拖动时那条把手拖尾。同时必须带上上一帧把手的位置：
     * 点击轨道会让把手一次跳很远，只圈新位置就会在原地留下一颗旧把手。
     */
    @Override
    public void repaint(long tm, int x, int y, int width, int height) {
        if (width <= 0 || height <= 0) return;
        if (x <= 0 && y <= 0 && width >= getWidth() && height >= getHeight()) {
            // 整块重绘已经把旧把手一并擦掉，之后只管新位置
            lastThumb.setBounds(0, 0, 0, 0);
            super.repaint(tm, x, y, width, height);
            return;
        }
        Rectangle requested = new Rectangle(x, y, width, height);
        Rectangle region = repaintRegion(requested, lastThumb);
        lastThumb.setBounds(requested);
        super.repaint(tm, region.x, region.y, region.width, region.height);
    }

    /**
     * 主题化的进度条绘制。
     * track、fill、thumb 三个部分全部取自 Theme token；thumb 与原型一致，只在悬停或拖动时显形。
     *
     * @author li1345825138
     * @date 10/10/2026
     */
    private static class SeekBarUI extends BasicSliderUI {

        private final Theme theme;

        private boolean trackHovered;

        SeekBarUI(JSlider slider, Theme theme) {
            super(slider);
            this.theme = theme;
            // 背景由面板铺，滑块只画轨道与把手
            slider.setOpaque(false);
        }

        @Override
        protected void installListeners(JSlider slider) {
            super.installListeners(slider);
            slider.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    trackHovered = true;
                    slider.repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    trackHovered = false;
                    slider.repaint();
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    slider.repaint();
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    slider.repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize(JComponent c) {
            return new Dimension(200, theme.thumbHoverDiameter + 8);
        }

        @Override
        protected void calculateTrackRect() {
            super.calculateTrackRect();
            // 给 hover 时放大的把手留出空间，免得两端被裁掉
            int inset = theme.thumbHoverDiameter / 2 + 2;
            trackRect.x += inset;
            trackRect.width -= inset * 2;
        }

        @Override
        protected void calculateThumbLocation() {
            super.calculateThumbLocation();
            thumbRect.y = trackRect.y + (trackRect.height - thumbRect.height) / 2;
        }

        @Override
        protected Dimension getThumbSize() {
            // 布局矩形固定用常态直径；hover 时放大的那一圈只在 paintThumb 里画
            return new Dimension(theme.thumbDiameter, theme.thumbDiameter);
        }

        /** 把手的布局矩形。参见 SeekBar.thumbBounds */
        Rectangle thumbBounds() {
            return new Rectangle(thumbRect);
        }

        /**
         * 已播放那一段的矩形。
         * 渐变是从轨道起点铺到把手中心的，长度一变整段颜色都跟着伸缩，
         * 所以这一段整个都要算进重绘范围，不能只圈把手。
         */
        Rectangle fillBounds() {
            int thumbCenter = thumbRect.x + thumbRect.width / 2;
            int fillWidth = Math.max(0, Math.min(trackRect.width, thumbCenter - trackRect.x));
            return new Rectangle(trackRect.x, trackBandY(), fillWidth, theme.trackHeight);
        }

        /**
         * 进度把手画出来时会超出自己布局矩形的像素量。
         * 三笔账：把手按 hover 直径居中画，比布局矩形最多大一圈；描边有一半落在轮廓外；
         * 光晕从轮廓再往外扩散 spread 圈，并整体下移 offsetY。
         * 局部重绘至少要比把手矩形多扩这么多，少一个像素就是一条擦不掉的残影。
         */
        private int thumbPaintPadding() {
            int sizeMismatch = (theme.thumbHoverDiameter - theme.thumbDiameter) / 2;
            return sizeMismatch
                    + (int) Math.ceil(theme.thumbBorderWidth / 2.0)
                    + theme.thumbGlow.spread()
                    + Math.abs(theme.thumbGlow.offsetY());
        }

        /**
         * 一次局部重绘最终申请的区域：当前把手、上一次把手的位置，以及已播放那一段，三者取包围盒，
         * 再按绘制溢出量外扩。已播放那一段必须算进来——它的渐变是从轨道起点铺到把手中心的，
         * 长度一变整段颜色都会跟着变，只圈住把手会留下一条颜色错位的残影。
         */
        Rectangle repaintRegion(Rectangle current, Rectangle previous) {
            int padding = thumbPaintPadding();
            Rectangle region = new Rectangle(current);
            region.grow(padding, padding);
            if (previous.width > 0 && previous.height > 0) {
                Rectangle older = new Rectangle(previous);
                older.grow(padding, padding);
                region = region.union(older);
            }
            Rectangle played = fillBounds();
            if (!played.isEmpty()) {
                region = region.union(played);
            }
            return region;
        }

        /** 轨道底那一条的纵向位置 */
        private int trackBandY() {
            return trackRect.y + (trackRect.height - theme.trackHeight) / 2;
        }

        @Override
        public void paintTrack(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Gfx.antialias(g2);

            int trackY = trackBandY();
            Shape whole = new RoundRectangle2D.Float(trackRect.x, trackY, trackRect.width, theme.trackHeight,
                    theme.trackHeight, theme.trackHeight);

            boolean enabled = slider.isEnabled();
            g2.setColor(enabled ? theme.trackBg : theme.disabledTrackBg);
            g2.fill(whole);

            Rectangle played = fillBounds();
            if (enabled && played.width > 0) {
                Shape fill = new RoundRectangle2D.Float(played.x, played.y, played.width, played.height,
                        theme.trackHeight, theme.trackHeight);
                // 渐变铺满已播放那一段，和原型的 .progress-fill 一致；铺满整条轨道会让颜色永远停在紫色端
                g2.setPaint(new GradientPaint(played.x, played.y, theme.accent,
                        played.x + played.width, played.y, theme.accentEnd));
                g2.fill(fill);
            }

            g2.dispose();
        }

        @Override
        public void paintThumb(Graphics g) {
            if (!slider.isEnabled()) return;
            if (!trackHovered && !slider.getValueIsAdjusting()) return;

            Graphics2D g2 = (Graphics2D) g.create();
            Gfx.antialias(g2);

            int diameter = theme.thumbHoverDiameter;
            int x = thumbRect.x + (thumbRect.width - diameter) / 2;
            int y = thumbRect.y + (thumbRect.height - diameter) / 2;
            Shape thumb = new RoundRectangle2D.Float(x, y, diameter, diameter, diameter, diameter);

            Gfx.softShadow(g2, thumb, theme.thumbGlow);

            g2.setColor(theme.accent);
            g2.fill(thumb);
            g2.setColor(theme.primaryText);
            g2.setStroke(new BasicStroke(theme.thumbBorderWidth));
            g2.draw(thumb);

            g2.dispose();
        }
    }
}
