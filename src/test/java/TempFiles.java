import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;

/**
 * 断言套件共用的临时文件。每个文件单独占一个临时目录，所以文件名可以由用例指定，同名的也不会撞上。
 * 用完就用 {@link #delete} 删掉；没有删的，进程退出时删除。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class TempFiles {

    private TempFiles() {
    }

    /**
     * 写一个临时文件，叫什么名字不要紧时用。
     * @param suffix 扩展名，带点
     * @param parts 内容，按先后拼起来
     */
    static File write(String suffix, byte[]... parts) throws IOException {
        return writeNamed("track" + suffix, parts);
    }

    /** 同上，但文件名完全由用例指定 */
    static File writeNamed(String fileName, byte[]... parts) throws IOException {
        File directory = Files.createTempDirectory("audioplayer-test").toFile();
        File file = new File(directory, fileName);
        // 退出时按登记的倒序删除，目录要空了才删得掉，所以先登记它
        directory.deleteOnExit();
        file.deleteOnExit();
        Files.write(file.toPath(), Bytes.concat(parts));
        return file;
    }

    /** 删掉这里写出的文件，连同它的目录。删不掉就抛出，不吞掉：那多半是被测代码没有关掉文件，在 Windows 上会这样 */
    static void delete(File file) throws IOException {
        Files.deleteIfExists(file.toPath());
        Files.deleteIfExists(file.getParentFile().toPath());
    }

    /** 把文件截短，只留开头这么多字节 */
    static void truncate(File file, long length) throws IOException {
        try (RandomAccessFile opened = new RandomAccessFile(file, "rw")) {
            opened.setLength(length);
        }
    }
}
