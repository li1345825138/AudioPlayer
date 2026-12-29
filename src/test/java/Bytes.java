/**
 * 断言套件共用的字节工具。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
final class Bytes {

    private Bytes() {
    }

    /** 按先后拼成一段 */
    static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) total += part.length;
        byte[] out = new byte[total];
        int position = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, position, part.length);
            position += part.length;
        }
        return out;
    }
}
