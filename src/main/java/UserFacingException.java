import java.io.IOException;

/**
 * 曲目文件播不了。异常信息就是失败原因，会原样显示在英文的提示对话框里，所以用英文写成用户看得懂的一句话。
 *
 * 帧源自己判断出来的原因（格式不支持、文件被截短等）直接用它抛出；系统抛出的读写错误经 {@link #from} 换成它，
 * 两种靠类型分开，后者不会盖掉前者。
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

    /**
     * 把读曲目文件时遇到的错误换成能给用户看的。
     * 系统给出的文字随系统语言变，在中文 Windows 上是中文，所以一律换成固定的一句，原文写进诊断日志。
     * @param e 读文件时抛出的，可能来自系统，也可能是帧源自己给出的原因；后者原样交回
     */
    static UserFacingException from(IOException e) {
        if (e instanceof UserFacingException own) return own;
        Diag.log("系统报告的读写错误", e);
        UserFacingException readable =
                new UserFacingException("The file could not be read: the system reported an error");
        readable.initCause(e);
        return readable;
    }
}
