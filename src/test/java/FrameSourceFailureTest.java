import javazoom.jl.decoder.Decoder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 两种用普通文件造不出来的读取失败：
 * 定位那一步失败、读取本身却仍读得出来，这时不能放出错位的内容；解码库加载不了，这时仍要说明是解码库的问题。
 *
 * @author li1345825138
 * @date 12/28/2026
 */
public class FrameSourceFailureTest {

    public static void main(String[] args) throws Exception {
        File wav = SampleTrack.wav(20_000);
        try (WavFrameSource opened = WavFrameSource.open(wav)) {
            positioningFails("WAV", wav, file -> construct(WavFrameSource.class, file, opened.format(), 44L, opened.frameCount()));
        }
        File mp3 = SampleTrack.mp3(100);
        positioningFails("MP3", mp3, file -> construct(Mp3FrameSource.class, file, Mp3FrameIndex.scan(mp3)));
        decoderCannotBeLoaded(mp3);

        System.exit(Expect.report(FrameSourceFailureTest.class));
    }

    @FunctionalInterface
    private interface Opener {
        FrameSource on(RandomAccessFile file) throws Exception;
    }

    /** 定位失败若被吞掉，接下来就会从文件停着的地方读出别处的内容，用户听到的与进度对不上，也没有任何提示 */
    private static void positioningFails(String name, File track, Opener opener) throws Exception {
        Expect.section("定位失败，读取本身仍读得出来，" + name);
        byte[] whole = SampleTrack.pcm(track);
        long target = 12_000;
        UnseekableFile file = new UnseekableFile(track);
        try (FrameSource source = opener.on(file)) {
            int frameSize = source.format().getFrameSize();
            byte[] block = new byte[1000 * frameSize];
            source.read(block, 0, block.length);

            file.seekFailure = new IOException("定位不了");
            source.seekFrame(target);
            IOException thrown = null;
            try {
                source.read(block, 0, block.length);
            } catch (IOException e) {
                thrown = e;
            }
            Expect.isTrue(thrown == file.seekFailure, "跳转之后的读取照原样抛出定位失败，实际 " + thrown);
            Expect.equal(source.positionFrame(), target, "读取位置仍是跳转的目标");

            file.seekFailure = null;
            int read = source.read(block, 0, block.length);
            int from = (int) target * frameSize;
            Expect.isTrue(read > 0 && Arrays.equals(block, 0, read, whole, from, from + read), "定位恢复之后，读出的从目标位置开始");
        }
    }

    /** 帧源只在自己打开文件时才拿得到它，所以绕过 open，直接用那个私有的构造器 */
    private static FrameSource construct(Class<? extends FrameSource> type, Object... arguments) throws Exception {
        Constructor<?> constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return (FrameSource) constructor.newInstance(arguments);
    }

    /** 定位得了定位不了由测试决定，读取始终正常 */
    private static final class UnseekableFile extends RandomAccessFile {

        IOException seekFailure;

        UnseekableFile(File file) throws IOException {
            super(file, "r");
        }

        @Override
        public void seek(long position) throws IOException {
            if (seekFailure != null) throw seekFailure;
            super.seek(position);
        }
    }

    /** 用一个看不到解码库的类加载器重新装入帧源，相当于 jar 里漏了解码库 */
    private static void decoderCannotBeLoaded(File mp3) throws Exception {
        Expect.section("解码库加载不了");
        URI decoder = Decoder.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        List<URL> withoutDecoder = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            URI uri = new File(entry).getAbsoluteFile().toURI();
            if (!uri.equals(decoder)) withoutDecoder.add(uri.toURL());
        }
        try (URLClassLoader loader = new URLClassLoader(withoutDecoder.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            Class<?> type = loader.loadClass("Mp3FrameSource");
            Object source = type.getMethod("open", File.class).invoke(null, mp3);
            Throwable thrown = null;
            try {
                type.getMethod("read", byte[].class, int.class, int.class).invoke(source, new byte[4000], 0, 4000);
            } catch (InvocationTargetException e) {
                thrown = e.getCause();
            } finally {
                type.getMethod("close").invoke(source);
            }
            // 那边的类与这边的不是同一个，只能比名字
            Expect.equal(thrown == null ? null : thrown.getClass().getName(), "UserFacingException", "原因是写给用户看的");
            Expect.equal(thrown == null ? null : thrown.getMessage(), "The MP3 decoder could not be loaded", "说明是解码库的问题");
        }
    }
}
