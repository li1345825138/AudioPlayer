import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 打开诊断日志跑一遍某个套件，供断言日志内容用。
 * 日志只能在启动时打开，还会写到工作目录，所以另起一个 JVM，在临时目录里跑。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class DiagnosticJvm {

    private DiagnosticJvm() {
    }

    /**
     * 跑到结束，断言它正常退出。
     * @param suite 要跑的套件
     * @param args 交给它的 main，由它自己认出这是来产生日志的，不是来跑断言的
     * @return 它的全部输出，诊断日志就在里面
     */
    static String run(Class<?> suite, String... args) throws Exception {
        // 工作目录换了，相对路径就不作数了
        StringBuilder classpath = new StringBuilder();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            classpath.append(new File(entry).getAbsolutePath()).append(File.pathSeparator);
        }
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Daudioplayer.diag=true", "-Dstderr.encoding=UTF-8", "-cp", classpath.toString(), suite.getName()));
        command.addAll(List.of(args));

        Path directory = Files.createTempDirectory("audioplayer-diag");
        try {
            Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Expect.equal(process.waitFor(), 0, "子进程正常结束，输出：" + output);
            return output;
        } finally {
            Files.deleteIfExists(directory.resolve("audioplayer-diag.log"));
            Files.delete(directory);
        }
    }
}
