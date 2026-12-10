package kerneln64.ui;

import java.io.IOException;
import java.net.URISyntaxException;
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
            loadBundledLibrary("KernelN64Recorder");
            loaded = true;
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("The MP4 encoder requires the Windows release with Media Foundation enabled. "
                    + error.getMessage());
        }
    }

    static void loadBundledLibrary(String library) throws IOException {
        String filename = System.mapLibraryName(library);
        var source = Mp4Encoder.class.getProtectionDomain().getCodeSource();
        if (source != null && source.getLocation() != null && "file".equals(source.getLocation().getProtocol())) {
            Path location;
            try { location = Path.of(source.getLocation().toURI()).toAbsolutePath(); }
            catch (URISyntaxException error) { throw new IOException("Could not locate the KernelN64 installation.", error); }
            if (Files.isRegularFile(location)) {
                Path bundled = location.resolveSibling("lib").resolve(filename);
                if (!Files.isRegularFile(bundled)) {
                    throw new IOException("Missing lib/" + filename + ". Extract the complete KernelN64 release into a new folder.");
                }
                System.load(bundled.toString());
                return;
            }
        }

        // Development launches from a classes directory may supply their own native library path.
        try { System.loadLibrary(library); }
        catch (UnsatisfiedLinkError error) {
            Path build = Path.of("dist", "KernelN64", "lib", filename).toAbsolutePath();
            if (!Files.isRegularFile(build)) throw error;
            System.load(build.toString());
        }
    }

    static native long openConfigured(String path, int width, int height, int frameRate, int bitrate) throws IOException;
    static native void write(long encoder, int[] rgb, byte[] pcm) throws IOException;
    static native void close(long encoder, boolean finish) throws IOException;
}
