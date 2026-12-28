import javax.sound.sampled.AudioFormat;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * 帧源：把一种文件格式变成 PCM 音频，供流式播放引擎顺序读取。
 * 每种受支持的格式各有一个实现；引擎只认这个接口，不关心手上是哪一种。
 * 位置、长度与跳转都以帧（PCM 采样帧）计。
 *
 * 实现方要守的约定：
 * - 打开即完成装载，读取位置在第 0 帧。装不了就抛带可读原因的 IOException，并且不留下打开着的文件。
 * - {@link #format()} 与 {@link #frameCount()} 打开之后不再变化，关闭之后仍可读：
 *   进度读数在引擎的锁外取它们，可能正好撞上关闭。
 * - 其余方法不必加锁：读取在播放线程、跳转与关闭在命令线程，由引擎把它们错开。
 * - 从头读到末尾，读出的总帧数恰好等于 {@link #frameCount()}：进度与 Repeat 的取余都以它为准。
 * - 读盘失败抛 IOException，没到总帧数却读不出数据也算，不能返回 -1，那会被当成正常播完。
 *   别让其它异常漏出去，播放线程只认这一种。
 * - 抛出的 IOException 一律是 {@link UnplayableTrackException}：信息会原样显示给用户，而系统给出的文字随系统语言变，
 *   所以系统的读写错误要经 {@link UnplayableTrackException#from} 换过再抛。
 *
 * @author li1345825138
 * @date 12/27/2026
 */
public interface FrameSource extends Closeable {

    /** 打开某一种格式的文件，约定同 {@link #open} */
    @FunctionalInterface
    interface Opener {
        FrameSource open(File file) throws IOException;
    }

    /**
     * 按扩展名（不区分大小写）选择帧源。受支持的扩展名只列在这一处，支持一种新格式，就在这里加一行。
     * @return 扩展名没有对应的帧源时为 null
     */
    private static Opener openerFor(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String extension = dot < 0 ? "" : fileName.substring(dot).toLowerCase(Locale.ROOT);
        return switch (extension) {
            case ".wav" -> WavFrameSource::open;
            case ".mp3" -> Mp3FrameSource::open;
            default -> null;
        };
    }

    /** 这个文件名的扩展名有没有对应的帧源。只看名字，不看内容 */
    static boolean supports(String fileName) {
        return openerFor(fileName) != null;
    }

    /**
     * 按扩展名（不区分大小写）选择帧源并打开文件。
     * @param file 曲目文件
     * @return 装载好的帧源，读取位置在第 0 帧
     * @throws IOException 扩展名没有对应的帧源，或者文件装载不了
     */
    static FrameSource open(File file) throws IOException {
        Opener opener = openerFor(file.getName());
        // 原因会展示给用户，界面文字是英文
        if (opener == null) throw new UnplayableTrackException("Unsupported audio file type: " + file.getName());
        return opener.open(file);
    }

    /** 读出的 PCM 的音频格式 */
    AudioFormat format();

    /** 总帧数 */
    long frameCount();

    /** 当前读取位置（帧号，从 0 起）：下一次读取从这一帧开始 */
    long positionFrame();

    /**
     * 把读取位置挪到指定帧，越界钳制到 [0, {@link #frameCount()}]。
     * 之后读到的内容与从头顺序读到该帧时相同。
     * @param frame 目标帧号
     */
    void seekFrame(long frame) throws IOException;

    /**
     * 从当前位置顺序读出 PCM，并把读取位置推进相应的帧数。
     * 没到末尾时至少读出一帧，只读出整帧，可以少于 length。
     * @param length 至多读多少字节，必须满足 {@link #requireWholeFrames}
     * @return 实际读到的字节数，已在末尾时为 -1
     */
    int read(byte[] buffer, int offset, int length) throws IOException;

    /** 校验 {@link #read} 的 length，由各实现在读取之前调用：不是帧大小的整数倍，或者容不下一帧，都抛 IllegalArgumentException */
    default void requireWholeFrames(int length) {
        int frameSize = format().getFrameSize();
        if (length % frameSize != 0) {
            throw new IllegalArgumentException("读取长度必须是帧大小 " + frameSize + " 的整数倍");
        }
        if (length < frameSize) {
            throw new IllegalArgumentException("读取长度 " + length + " 容不下一帧 " + frameSize);
        }
    }

    /** 总时长毫秒；帧率不是正数时返回 0 */
    default long durationMs() {
        return msForFrame(frameCount());
    }

    /** 帧号换算成毫秒；帧率不是正数时返回 0 */
    default long msForFrame(long frame) {
        float rate = format().getFrameRate();
        if (rate <= 0) return 0;
        return Math.round(frame * 1000.0 / rate);
    }

    /** 毫秒换算成帧号，越界钳制到 [0, {@link #frameCount()}]；帧率不是正数时返回 0 */
    default long frameForMs(long ms) {
        float rate = format().getFrameRate();
        if (ms <= 0 || rate <= 0) return 0;
        return Math.min(Math.round(ms * rate / 1000.0), frameCount());
    }
}
