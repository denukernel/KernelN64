package kerneln64.ui;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** File operations for the offline recording editor, called from background workers. */
final class RecordingMedia {
    private static final long TICKS_PER_MILLISECOND = 10_000;
    private static final int EDITOR_API_VERSION = 1;
    private static boolean editorLoaded;

    record Info(int milliseconds, int width, int height) {}
    record Cut(int start, int end) {}

    private RecordingMedia() {}

    static Info open(Path file) throws IOException {
        loadEditor();
        long[] metadata = inspectV1(file.toString());
        long milliseconds = (metadata[0] + TICKS_PER_MILLISECOND - 1) / TICKS_PER_MILLISECOND;
        if (milliseconds <= 0 || milliseconds > Integer.MAX_VALUE)
            throw new IOException("The recording duration is outside the editor's supported range.");
        return new Info((int) milliseconds, (int) metadata[1], (int) metadata[2]);
    }

    private static synchronized void loadEditor() throws IOException {
        if (editorLoaded) return;
        try {
            Mp4Encoder.loadBundledLibrary("KernelN64RecordingEditor");
            if (apiVersion() != EDITOR_API_VERSION) {
                throw new IOException("The recording editor DLL does not match this release. Extract the complete release into a new folder.");
            }
            editorLoaded = true;
        } catch (UnsatisfiedLinkError error) {
            throw new IOException("The recording editor DLL could not load. Extract the complete release into a new folder.", error);
        }
    }

    static BufferedImage preview(Path file, Info metadata, int position) throws IOException {
        BufferedImage frame = new BufferedImage(metadata.width(), metadata.height(), BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) frame.getRaster().getDataBuffer()).getData();
        readFrameV1(file.toString(), position * TICKS_PER_MILLISECOND, pixels);
        return frame;
    }

    static void export(Path input, Path output, List<Cut> cuts) throws IOException {
        long[] removed = new long[cuts.size() * 2];
        for (int i = 0; i < cuts.size(); i++) {
            Cut cut = cuts.get(i);
            removed[i * 2] = cut.start() * TICKS_PER_MILLISECOND;
            removed[i * 2 + 1] = cut.end() * TICKS_PER_MILLISECOND;
        }
        Path temp = Files.createTempFile(output.getParent(), ".kerneln64-edit-", ".mp4");
        try {
            exportEditedV1(input.toString(), temp.toString(), removed);
            Files.move(temp, output);
        } finally {
            try { Files.deleteIfExists(temp); }
            catch (IOException error) { System.err.println("Could not remove the temporary export: " + temp); }
        }
    }

    private static native int apiVersion();
    private static native long[] inspectV1(String path) throws IOException;
    private static native void readFrameV1(String path, long time, int[] pixels) throws IOException;
    private static native void exportEditedV1(String input, String output, long[] deleted) throws IOException;
}
