import java.awt.Color;
import java.awt.Font;
import java.util.function.Consumer;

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
    public final int marginSide;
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
    public static final Theme GLASSMORPHISM = build(t -> {
        t.accent = new Color(0x6C63FF);
        t.accentEnd = new Color(0xA855F7);
        t.textPrimary = new Color(0x1A1A2E);
        t.textSecondary = new Color(0x666677);
        t.textMuted = new Color(0x888899);
        t.border = new Color(0xE0E0E0);
        t.listSurface = new Color(0xF8F9FC);
        t.gradientTop = new Color(0xFAFAFC);
        t.gradientBottom = new Color(0xF1EEFF);
        t.buttonBg = new Color(255, 255, 255, 178);
        t.buttonHoverBg = new Color(255, 255, 255, 235);
        t.buttonPressedBg = new Color(0, 0, 0, 18);
        t.buttonBorder = new Color(255, 255, 255, 140);
        t.buttonHoverBorder = new Color(108, 99, 255, 90);
        t.primaryText = Color.WHITE;
        t.primaryHoverFrom = new Color(0x7C73FF);
        t.primaryHoverTo = new Color(0xB865F7);
        t.listHoverBg = new Color(0xEEF0F5);
        t.scrollThumb = new Color(0xC8C8D4);
        t.scrollThumbHover = new Color(0xA8A8BC);
        t.trackBg = new Color(224, 224, 224, 128);
        t.disabledTrackBg = new Color(224, 224, 224, 110);

        t.iconButtonSize = 36;
        t.iconButtonLargeSize = 44;
        t.iconSize = 20;
        t.iconLargeSize = 24;
        t.pressedShrink = 2;
        t.radiusSm = 6;
        t.radiusMd = 10;
        t.trackHeight = 4;
        t.thumbDiameter = 12;
        t.thumbHoverDiameter = 18;
        t.thumbBorderWidth = 3;
        t.scrollBarWidth = 8;
        t.checkboxSize = 16;
        t.checkboxRadius = 4;
        t.marginTop = 20;
        t.marginSide = 30;
        t.checkboxBorderWidth = 2f;
        t.checkStrokeWidth = 2f;

        // 原型 glassmorphism 没有定义 --btn-primary-shadow，回落到 --btn-shadow: 0 2px 8px rgba(0,0,0,.06)
        t.buttonShadow = new Shadow(2, 4, Color.BLACK, 0.10f);
        // --btn-hover-shadow: 0 4px 16px rgba(108,99,255,.15)
        t.hoverShadow = new Shadow(4, 8, new Color(108, 99, 255), 0.15f);
        t.thumbGlow = new Shadow(1, 4, new Color(108, 99, 255), 0.35f);

        t.disabledAlpha = 0.4f;

        t.fontFamily = Fonts.resolveKaiFamily();
        Font base = new Font(t.fontFamily, Font.PLAIN, 12);
        t.fontTitle = base.deriveFont(Font.PLAIN, 14f);
        t.fontItem = base.deriveFont(Font.PLAIN, 12f);
        t.fontLabel = base.deriveFont(Font.PLAIN, 11f);
        t.fontButton = base.deriveFont(Font.PLAIN, 12f);
        t.fontTime = base.deriveFont(Font.PLAIN, 11f);
        t.fontListHeading = base.deriveFont(Font.PLAIN, 11f);
    });

    private Theme(Builder builder) {
        this.accent = builder.accent;
        this.accentEnd = builder.accentEnd;
        this.textPrimary = builder.textPrimary;
        this.textSecondary = builder.textSecondary;
        this.textMuted = builder.textMuted;
        this.border = builder.border;
        this.listSurface = builder.listSurface;
        this.gradientTop = builder.gradientTop;
        this.gradientBottom = builder.gradientBottom;
        this.buttonBg = builder.buttonBg;
        this.buttonHoverBg = builder.buttonHoverBg;
        this.buttonPressedBg = builder.buttonPressedBg;
        this.buttonBorder = builder.buttonBorder;
        this.buttonHoverBorder = builder.buttonHoverBorder;
        this.primaryText = builder.primaryText;
        this.primaryHoverFrom = builder.primaryHoverFrom;
        this.primaryHoverTo = builder.primaryHoverTo;
        this.listHoverBg = builder.listHoverBg;
        this.scrollThumb = builder.scrollThumb;
        this.scrollThumbHover = builder.scrollThumbHover;
        this.trackBg = builder.trackBg;
        this.disabledTrackBg = builder.disabledTrackBg;
        this.iconButtonSize = builder.iconButtonSize;
        this.iconButtonLargeSize = builder.iconButtonLargeSize;
        this.iconSize = builder.iconSize;
        this.iconLargeSize = builder.iconLargeSize;
        this.pressedShrink = builder.pressedShrink;
        this.radiusSm = builder.radiusSm;
        this.radiusMd = builder.radiusMd;
        this.trackHeight = builder.trackHeight;
        this.thumbDiameter = builder.thumbDiameter;
        this.thumbHoverDiameter = builder.thumbHoverDiameter;
        this.thumbBorderWidth = builder.thumbBorderWidth;
        this.scrollBarWidth = builder.scrollBarWidth;
        this.checkboxSize = builder.checkboxSize;
        this.checkboxRadius = builder.checkboxRadius;
        this.marginTop = builder.marginTop;
        this.marginSide = builder.marginSide;
        this.checkboxBorderWidth = builder.checkboxBorderWidth;
        this.checkStrokeWidth = builder.checkStrokeWidth;
        this.buttonShadow = builder.buttonShadow;
        this.hoverShadow = builder.hoverShadow;
        this.thumbGlow = builder.thumbGlow;
        this.disabledAlpha = builder.disabledAlpha;
        this.fontFamily = builder.fontFamily;
        this.fontTitle = builder.fontTitle;
        this.fontItem = builder.fontItem;
        this.fontLabel = builder.fontLabel;
        this.fontButton = builder.fontButton;
        this.fontTime = builder.fontTime;
        this.fontListHeading = builder.fontListHeading;
    }

    private static Theme build(Consumer<Builder> customizer) {
        Builder builder = new Builder();
        customizer.accept(builder);
        return new Theme(builder);
    }

    /**
     * 一处柔阴影的完整描述。
     * 偏移、扩散、颜色、透明度总是结伴出现，合成一个值对象，免得四处成组传参。
     */
    public record Shadow(int offsetY, int spread, Color color, float alpha) {
    }

    /** token 的收集器。字段直接赋值，只在 build 内部使用。 */
    private static final class Builder {
        private Color accent;
        private Color accentEnd;
        private Color textPrimary;
        private Color textSecondary;
        private Color textMuted;
        private Color border;
        private Color listSurface;
        private Color gradientTop;
        private Color gradientBottom;
        private Color buttonBg;
        private Color buttonHoverBg;
        private Color buttonPressedBg;
        private Color buttonBorder;
        private Color buttonHoverBorder;
        private Color primaryText;
        private Color primaryHoverFrom;
        private Color primaryHoverTo;
        private Color listHoverBg;
        private Color scrollThumb;
        private Color scrollThumbHover;
        private Color trackBg;
        private Color disabledTrackBg;
        private int iconButtonSize;
        private int iconButtonLargeSize;
        private int iconSize;
        private int iconLargeSize;
        private int pressedShrink;
        private int radiusSm;
        private int radiusMd;
        private int trackHeight;
        private int thumbDiameter;
        private int thumbHoverDiameter;
        private int thumbBorderWidth;
        private int scrollBarWidth;
        private int checkboxSize;
        private int checkboxRadius;
        private int marginTop;
        private int marginSide;
        private float checkboxBorderWidth;
        private float checkStrokeWidth;
        private Shadow buttonShadow;
        private Shadow hoverShadow;
        private Shadow thumbGlow;
        private float disabledAlpha;
        private String fontFamily;
        private Font fontTitle;
        private Font fontItem;
        private Font fontLabel;
        private Font fontButton;
        private Font fontTime;
        private Font fontListHeading;
    }
}
