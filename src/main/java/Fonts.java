import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 字体族解析。
 * 界面要的是中文楷体，但同一个楷体在不同平台上叫不同名字（Windows 是 KaiTi、macOS 是 STKaiti、
 * 老版本是 KaiTi_GB2312），而 Swing 对不认识的名字不会报错，会静默回落到 Dialog。
 * 所以这里逐个探测候选名，取第一个真正存在的，全都找不到才退回逻辑无衬线字体。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Fonts {

    /** 楷体的各种平台叫法，按优先级排列 */
    private static final String[] KAI_CANDIDATES = {
            "KaiTi",            // Windows 简体楷体
            "楷体",
            "STKaiti",          // macOS / 华文楷体
            "华文楷体",
            "KaiTi_GB2312",     // 老版本 Windows
            "AR PL UKai CN",    // Linux 文鼎楷体
            "AR PL UKai TW",
            "AR PL KaitiM GB",
    };

    /** 找不到任何楷体时，退而求其次找一个有中文字形的族，最后才是逻辑无衬线 */
    private static final String[] CJK_FALLBACKS = {
            "Noto Serif CJK SC",
            "Source Han Serif SC",
            "SimSun",
            "宋体",
    };

    /** 逻辑字体族：任何不存在的名字都会落到 Dialog，不能拿它当"找到了" */
    private static final List<String> LOGICAL_FAMILIES =
            List.of("dialog", "dialoginput", "sansserif", "serif", "monospaced");

    private Fonts() {
    }

    /**
     * 解析出可用的楷体族名。
     * 【实测】KaiTi 的十个数字都是 6px 等宽，"8:88" 与 "1:11" 都量到 24px，
     * 所以时间标签一起用楷体也不会跳动，不需要为数字单独留等宽字体。
     *
     * @return 实际可用的族名；没有任何楷体时返回可用的中文族名，再不行返回逻辑无衬线
     */
    public static String resolveKaiFamily() {
        String kai = firstAvailable(KAI_CANDIDATES);
        if (kai != null) return kai;
        String cjk = firstAvailable(CJK_FALLBACKS);
        return cjk != null ? cjk : Font.SANS_SERIF;
    }

    private static String firstAvailable(String[] candidates) {
        List<String> available = Arrays.stream(GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getAvailableFontFamilyNames(Locale.ROOT))
                .map(name -> name.toLowerCase(Locale.ROOT))
                .toList();

        for (String candidate : candidates) {
            // 名字不存在时 getFamily() 会把我们带到逻辑字体上，据此判定"没找到"
            String family = new Font(candidate, Font.PLAIN, 12).getFamily();
            if (family == null) continue;
            String normalized = family.toLowerCase(Locale.ROOT);
            if (LOGICAL_FAMILIES.contains(normalized)) continue;
            if (available.contains(normalized)) return family;
        }
        return null;
    }
}
