import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 曲目：曲库里的一个条目。
 *
 * 以完整文件名标识并定位文件，曲目名只用于显示——扩展名有两种、大小写也不固定，
 * 只凭曲目名拼不回原来的文件，所以两样要一起带着。
 *
 * @param fileName 完整文件名（含扩展名），曲目的标识
 * @param name 曲目名，列表与标题行显示的就是它
 * @author li1345825138
 * @date 12/27/2026
 */
public record Track(String fileName, String name) {

    /** 曲库收的扩展名，不区分大小写 */
    private static final List<String> EXTENSIONS = List.of(".wav", ".mp3");

    /** 这个文件名是不是曲库收的曲目 */
    static boolean isTrackFile(String fileName) {
        return EXTENSIONS.stream().anyMatch(extension -> endsWithIgnoreCase(fileName, extension));
    }

    /**
     * 一批曲目文件名对应的曲目，顺序不变。
     * 曲目名要看整批才定得下来：去掉扩展名后重名的那几条，连扩展名一起显示才分得清
     * @param fileNames 曲目文件名，都应当满足 {@link #isTrackFile}
     */
    static List<Track> listOf(List<String> fileNames) {
        Map<String, Long> occurrences = fileNames.stream()
                .collect(Collectors.groupingBy(Track::withoutExtension, Collectors.counting()));
        return fileNames.stream()
                .map(fileName -> {
                    String shortName = withoutExtension(fileName);
                    return new Track(fileName, occurrences.get(shortName) > 1 ? fileName : shortName);
                })
                .toList();
    }

    /** 只截末尾那一段：文件名中间可能本来就带 .wav 或 .mp3，那是曲目名的一部分 */
    private static String withoutExtension(String fileName) {
        return fileName.substring(0, fileName.lastIndexOf('.'));
    }

    private static boolean endsWithIgnoreCase(String text, String suffix) {
        return text.regionMatches(true, text.length() - suffix.length(), suffix, 0, suffix.length());
    }
}
