import javax.swing.DefaultListCellRenderer;
import javax.swing.JList;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;

/**
 * 曲库列表条目渲染器。
 * 选中态是主题渐变填充的白字胶囊，悬停态是浅灰底，其余为普通文字。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public class GlassListCellRenderer extends DefaultListCellRenderer {

    /** 原型里相邻条目的高亮是连续贴合的，所以不内缩 */
    private static final int INSET = 0;

    /** 条目文字左内边距，对应原型的 li padding-left */
    private static final int TEXT_INSET = 10;

    private final Theme theme;

    /** 当前鼠标悬停的条目索引，-1 表示没有 */
    private volatile int hoverIndex = -1;

    private int index = -1;

    /** 列表被禁用时（播放 / 暂停中）条目文字变淡，让"点不动"看得出来 */
    private boolean listEnabled = true;

    /** 当前单元格是否选中，取自渲染回调的参数 */
    private boolean selected;

    public GlassListCellRenderer(Theme theme) {
        this.theme = theme;
    }

    /** 由面板在鼠标移动时更新 */
    public void setHoverIndex(int hoverIndex) {
        this.hoverIndex = hoverIndex;
    }

    /** 面板靠它算出"上一条悬停的条目"，好只重绘变化的那两行 */
    public int getHoverIndex() {
        return hoverIndex;
    }

    @Override
    public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                  boolean isSelected, boolean cellHasFocus) {
        super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
        this.index = index;
        this.listEnabled = list.isEnabled();
        this.selected = isSelected;
        setOpaque(false);
        setFont(theme.fontItem);
        setBorder(null);
        setText(value == null ? "" : value.toString());
        return this;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Gfx.antialias(g2);
        Gfx.antialiasText(g2);

        int width = getWidth() - INSET * 2;
        int height = getHeight() - INSET * 2;
        Shape pill = new RoundRectangle2D.Float(INSET, INSET, width, height, theme.radiusSm, theme.radiusSm);

        boolean isPill = selected;
        boolean hovered = listEnabled && !selected && index >= 0 && index == hoverIndex;

        if (isPill) {
            // 原型里列表选中态是纯色填充，没有渐变
            g2.setColor(theme.accent);
            g2.fill(pill);
        } else if (hovered) {
            g2.setColor(theme.listHoverBg);
            g2.fill(pill);
        }

        g2.setFont(getFont());
        if (isPill) {
            g2.setColor(theme.primaryText);
        } else {
            g2.setColor(listEnabled ? theme.textPrimary : theme.textMuted);
        }

        Rectangle clip = g2.getClipBounds();
        g2.clipRect(INSET + TEXT_INSET, 0, Math.max(0, width - TEXT_INSET * 2), getHeight());
        FontMetrics metrics = g2.getFontMetrics();
        int baseline = (getHeight() + metrics.getAscent() - metrics.getDescent()) / 2;
        g2.drawString(getText(), INSET + TEXT_INSET, baseline);
        if (clip != null) g2.setClip(clip);

        g2.dispose();
    }
}
