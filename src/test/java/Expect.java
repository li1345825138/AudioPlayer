import java.util.ArrayList;
import java.util.List;

/**
 * 极简断言工具。
 * 项目刻意不引入 JUnit 之类的测试框架：每个套件是带 main() 的独立程序，由 Maven 构建逐个另起 JVM 运行。
 * 用法：在测试类里调用 expect 系列方法，末尾用 report() 汇总并以非零退出码表示失败。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Expect {

    private static final List<String> failures = new ArrayList<>();

    private static int checks = 0;

    private static String section = "";

    private Expect() {
    }

    /** 标记后续断言所属的小节，仅用于让失败信息可读 */
    public static void section(String name) {
        section = name;
    }

    /** 断言相等；expected 为 null 时按 null 比较 */
    public static void equal(Object actual, Object expected, String what) {
        checks++;
        boolean ok = (expected == null) ? (actual == null) : expected.equals(actual);
        if (!ok) {
            failures.add(section + " | " + what + " | 期望 [" + expected + "] 实际 [" + actual + "]");
        }
    }

    public static void isTrue(boolean actual, String what) {
        equal(actual, Boolean.TRUE, what);
    }

    public static void isFalse(boolean actual, String what) {
        equal(actual, Boolean.FALSE, what);
    }

    /**
     * 打印汇总
     * @param suite 测试类，仅用于打印名字
     * @return 0 表示全部通过，1 表示存在失败
     */
    public static int report(Class<?> suite) {
        System.out.println(suite.getSimpleName() + ": " + checks + " 项断言，失败 " + failures.size() + " 项");
        for (String failure : failures) {
            System.out.println("    FAIL " + failure);
        }
        return failures.isEmpty() ? 0 : 1;
    }
}
