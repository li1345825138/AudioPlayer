import java.awt.Color;
import java.awt.Font;

/**
 * 主题 token。
 * 界面所有颜色、圆角、阴影、字号都从这里取，绘制代码不写死任何风格数值。
 * 目前只实现 Glassmorphism 一种，新增风格 = 新增一组 token，绘制代码不动。
 * 见 docs/adr/2026-10-10-glassmorphism-theme-only.md
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Theme {

    // ---- 颜色 ----
    public final Color accent;
    public final Color accentEnd;
    public final Color textPrimary;
    public final Color textSecondary;
    public final Color textMuted;
    public final Color border;
    public final Color listSurface;
    public final Color gradientTop;
    public final Color gradientBottom;
    public final Color buttonBg;
    public final Color buttonHoverBg;
    public final Color buttonPressedBg;
    public final Color buttonBorder;
    public final Color buttonHoverBorder;
    public final Color primaryText;
    /** 主按钮悬停时的渐变起点与终点，对应原型的 --btn-primary-hover */
    public final Color primaryHoverFrom;
    public final Color primaryHoverTo;
    public final Color listHoverBg;
    public final Color scrollThumb;
    public final Color scrollThumbHover;
    /** 进度条未播部分的底色，原型是 rgba(224,224,224,0.5)，半透明以便透出渐变底 */
    public final Color trackBg;
    public final Color disabledTrackBg;

    // ---- 尺寸 ----
    public final int iconButtonSize;
    public final int iconButtonLargeSize;
    public final int iconSize;
    public final int iconLargeSize;
    /** 按钮按下时圆形本体缩小的像素数 */
    public final int pressedShrink;
    public final int radiusSm;
    public final int radiusMd;
    public final int trackHeight;
    public final int thumbDiameter;
    public final int thumbHoverDiameter;
    public final int thumbBorderWidth;
    public final int scrollBarWidth;
    public final int checkboxSize;
    public final int checkboxRadius;
    public final int marginTop;
    /** 复选框描边宽度与对勾笔画宽度 */
    public final float checkboxBorderWidth;
    public final float checkStrokeWidth;

    // ---- 阴影 ----
    public final Shadow buttonShadow;
    public final Shadow hoverShadow;
    public final Shadow thumbGlow;

    /** 被禁用控件的整体不透明度，对应原型里的 opacity: 0.4 */
    public final float disabledAlpha;

    // ---- 字体 ----
    /** 实际解析到的字体族名（中文楷体，找不到时按 Fonts 的候选链回退） */
    public final String fontFamily;
    public final Font fontTitle;
    public final Font fontItem;
    public final Font fontLabel;
    public final Font fontButton;
    /** 时间显示用的字体。楷体的数字本身等宽，所以不另配等宽字体，整套界面统一一个族 */
    public final Font fontTime;
    public final Font fontListHeading;

    /** Glassmorphism 主题，本项目的固定外观 */
    public static final Theme GLASSMORPHISM = new Theme();

    /**
     * Glassmorphism 的全部取值。字段都是 final，漏赋一个就编译不过。
     * 将来真要加第二种风格，再把取值改成从外面传进来，绘制代码不受影响。
     */
    private Theme() {
        this.accent = new Color(0x6C63FF);
        this.accentEnd = new Color(0xA855F7);
        this.textPrimary = new Color(0x1A1A2E);
        this.textSecondary = new Color(0x666677);
        this.textMuted = new Color(0x888899);
        this.border = new Color(0xE0E0E0);
        this.listSurface = new Color(0xF8F9FC);
        this.gradientTop = new Color(0xFAFAFC);
        this.gradientBottom = new Color(0xF1EEFF);
        this.buttonBg = new Color(255, 255, 255, 178);
        this.buttonHoverBg = new Color(255, 255, 255, 235);
        this.buttonPressedBg = new Color(0, 0, 0, 18);
        this.buttonBorder = new Color(255, 255, 255, 140);
        this.buttonHoverBorder = new Color(108, 99, 255, 90);
        this.primaryText = Color.WHITE;
        this.primaryHoverFrom = new Color(0x7C73FF);
        this.primaryHoverTo = new Color(0xB865F7);
        this.listHoverBg = new Color(0xEEF0F5);
        this.scrollThumb = new Color(0xC8C8D4);
        this.scrollThumbHover = new Color(0xA8A8BC);
        this.trackBg = new Color(224, 224, 224, 128);
        this.disabledTrackBg = new Color(224, 224, 224, 110);

        this.iconButtonSize = 36;
        this.iconButtonLargeSize = 44;
        this.iconSize = 20;
        this.iconLargeSize = 24;
        this.pressedShrink = 2;
        this.radiusSm = 6;
        this.radiusMd = 10;
        this.trackHeight = 4;
        this.thumbDiameter = 12;
        this.thumbHoverDiameter = 18;
        this.thumbBorderWidth = 3;
        this.scrollBarWidth = 8;
        this.checkboxSize = 16;
        this.checkboxRadius = 4;
        this.marginTop = 20;
        this.checkboxBorderWidth = 2f;
        this.checkStrokeWidth = 2f;

        // 原型 glassmorphism 没有定义 --btn-primary-shadow，回落到 --btn-shadow: 0 2px 8px rgba(0,0,0,.06)
        this.buttonShadow = new Shadow(2, 4, Color.BLACK, 0.10f);
        // --btn-hover-shadow: 0 4px 16px rgba(108,99,255,.15)
        this.hoverShadow = new Shadow(4, 8, new Color(108, 99, 255), 0.15f);
        this.thumbGlow = new Shadow(1, 4, new Color(108, 99, 255), 0.35f);

        this.disabledAlpha = 0.4f;

        this.fontFamily = Fonts.resolveKaiFamily();
        Font base = new Font(this.fontFamily, Font.PLAIN, 12);
        this.fontTitle = base.deriveFont(Font.PLAIN, 14f);
        this.fontItem = base.deriveFont(Font.PLAIN, 12f);
        this.fontLabel = base.deriveFont(Font.PLAIN, 11f);
        this.fontButton = base.deriveFont(Font.PLAIN, 12f);
        this.fontTime = base.deriveFont(Font.PLAIN, 11f);
        this.fontListHeading = base.deriveFont(Font.PLAIN, 11f);
    }

    /**
     * 一处柔阴影的完整描述。
     * 偏移、扩散、颜色、透明度总是结伴出现，合成一个值对象，免得四处成组传参。
     */
    public record Shadow(int offsetY, int spread, Color color, float alpha) {
    }
}
