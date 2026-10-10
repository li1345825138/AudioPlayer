import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 诊断日志。
 * 播放路径的失败在界面上看不出来（音乐停了但没报错），所以这里同时写 stderr 与工作目录下的
 * audioplayer-diag.log，双击启动也能拿到。
 *
 * 默认关闭：日志的文件 I/O 会改变线程时序，足以把竞态类的 bug 挡掉（本项目真踩过），
 * 所以出现问题时才用 java -Daudioplayer.diag=true -jar AudioPlayer.jar 显式打开。
 *
 * @author li1345825138
 * @date 10/10/2026
 */
public final class Diag {

    /** 默认关闭，可用 -Daudioplayer.diag=true 打开 */
    private static final boolean ENABLED = Boolean.getBoolean("audioplayer.diag");

    private static final Path LOG = Path.of("audioplayer-diag.log");

    private Diag() {
    }

    /** 供调用方在构造昂贵的诊断信息之前先判断，避免白做 */
    public static boolean isEnabled() {
        return ENABLED;
    }

    public static void log(String message) {
        if (!ENABLED) return;
        String line = String.format("%1$tH:%1$tM:%1$tS.%1$tL [%2$d] %3$s",
                System.currentTimeMillis(), Thread.currentThread().threadId(), message);
        System.err.println(line);
        try {
            Files.writeString(LOG, line + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 诊断日志写不进去不该影响播放
        }
    }

    public static void log(String message, Throwable error) {
        StringBuilder text = new StringBuilder(message).append(" -> ").append(error);
        for (StackTraceElement element : error.getStackTrace()) {
            text.append("\n        at ").append(element);
        }
        log(text.toString());
    }
}
