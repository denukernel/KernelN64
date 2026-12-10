package kerneln64.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Windows Media Foundation encoder. Open, write and close it on one worker thread. */
final class Mp4Encoder {
    static final int DEFAULT_FRAME_RATE = 30;
    static final int AUDIO_RATE = 44_100;
    static final int AUDIO_BITRATE = 128_000;
    private static boolean loaded;

    private Mp4Encoder() {}

    static synchronized void load() throws IOException {
        if (loaded) return;
        try {
            String name = System.mapLibraryName("KernelN64Recorder");
            Path build = Path.of("dist", "KernelN64", "lib", name).toAbsolutePath();
            if (Files.isRegularFile(build)) System.load(build.toString());
            else System.loadLibrary("KernelN64Recorder");
            loaded = true;
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("The MP4 encoder requires the Windows release with Media Foundation enabled. "
                    + error.getMessage());
        }
    }

    static native long openConfigured(String path, int width, int height, int frameRate, int bitrate) throws IOException;
    static native void write(long encoder, int[] rgb, byte[] pcm) throws IOException;
    static native void close(long encoder, boolean finish) throws IOException;
}
