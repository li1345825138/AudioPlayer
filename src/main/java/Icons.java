import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;

/**
 * 图标形状。
 * 路径取自原型里的 Material 风格 SVG（24x24 设计栅格），按目标尺寸等比缩放。
 * 不引入图标库：图标是自绘的 Shape，随主题颜色填充。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Icons {

    /** 所有图标路径都画在 24x24 的设计栅格上 */
    private static final double GRID = 24.0;

    private Icons() {
    }

    /** 播放：M8 5v14l11-7z */
    public static Shape play(double size) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(8, 5);
        path.lineTo(8, 19);
        path.lineTo(19, 12);
        path.closePath();
        return scale(path, size);
    }

    /** 暂停：两条竖条 */
    public static Shape pause(double size) {
        Path2D.Double path = new Path2D.Double();
        path.append(new Rectangle2D.Double(6, 5, 4, 14), false);
        path.append(new Rectangle2D.Double(14, 5, 4, 14), false);
        return scale(path, size);
    }

    /** 上一首：M6 6h2v12H6zm3.5 6l8.5 6V6z */
    public static Shape previous(double size) {
        Path2D.Double path = new Path2D.Double();
        path.append(new Rectangle2D.Double(6, 6, 2, 12), false);
        // 相对起点取自 z 之后的子路径起点，故三角左尖在 (9.5,12)，右边缘是 x=18 的整条竖边
        path.moveTo(9.5, 12);
        path.lineTo(18, 18);
        path.lineTo(18, 6);
        path.closePath();
        return scale(path, size);
    }

    /** 下一首：M6 18l8.5-6L6 6v12zM16 6h2v12h-2z */
    public static Shape next(double size) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(6, 18);
        path.lineTo(14.5, 12);
        path.lineTo(6, 6);
        path.closePath();
        path.append(new Rectangle2D.Double(16, 6, 2, 12), false);
        return scale(path, size);
    }

    /** 停止：居中实心方块 */
    public static Shape stop(double size) {
        return scale(new Rectangle2D.Double(6, 6, 12, 12), size);
    }

    /**
     * 勾选标记。
     * 原型在复选框里用的是圆形箭头的一段折线（1 4 1 10 7 10），视觉上更像残破的刷新图标。
     * 这里改用规整的对勾——复选框表达的是"选中"，对勾才是它该有的形状。
     */
    public static Shape check(double size) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(5, 12);
        path.lineTo(10, 17);
        path.lineTo(19, 7);
        return scale(path, size);
    }

    private static Shape scale(Shape shape, double size) {
        double factor = size / GRID;
        return AffineTransform.getScaleInstance(factor, factor).createTransformedShape(shape);
    }
}
