import java.io.IOException;

/**
 * 带着写给用户看的原因的异常。信息会原样显示在英文的提示对话框里，所以用英文写成用户看得懂的一句话。
 *
 * 程序自己判断出来的原因（格式不支持、文件被截短、输出设备打不开等）用它抛出；其它异常不必转换，照原样抛，
 * 播放会话靠这个类型认出哪些信息可以给用户看。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class UserFacingException extends IOException {

    UserFacingException(String reason) {
        super(reason);
    }

    /** @param cause 底层的起因，供诊断用，不会给用户看 */
    UserFacingException(String reason, Throwable cause) {
        super(reason, cause);
    }

    /** 打开之后文件才被截短：没到末尾，却没有数据可读了 */
    static UserFacingException cutShort() {
        return new UserFacingException("The file could not be read to the end: it was cut short after it was opened");
    }
}
