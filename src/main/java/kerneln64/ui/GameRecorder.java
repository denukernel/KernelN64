package kerneln64.ui;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import javax.swing.JFileChooser;
import javax.swing.AbstractAction;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import kerneln64.Main;

/** Records the rendered game and emulator audio without capturing desktop windows. */
public final class GameRecorder {
    enum Preset {
        HD_WIDE("720p30 widescreen", 1280, 720),
        HD_STANDARD("720p30 standard (4:3)", 960, 720),
        SD_WIDE("480p30 widescreen", 854, 480),
        SD_STANDARD("480p30 standard (4:3)", 640, 480);

        final String label;
        final int width;
        final int height;
        Preset(String label, int width, int height) {
            this.label = label;
            this.width = width;
            this.height = height;
        }
    }

    private static final long FRAME_NANOS = 1_000_000_000L / Mp4Encoder.FRAME_RATE;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static volatile Session active;
    private static final AbstractAction STOP = new AbstractAction("Stop Recording") {
        @Override public void actionPerformed(java.awt.event.ActionEvent event) { stop(); }
    };
    static { STOP.setEnabled(false); }

    private GameRecorder() {}

    static JMenu menu() {
        JMenu menu = new JMenu("MP4 Recording");
        for (Preset preset : Preset.values()) {
            JMenuItem item = new JMenuItem("Start " + preset.label + "...");
            item.addActionListener(event -> choose(preset));
            menu.add(item);
        }
        menu.addSeparator();
        JMenuItem stop = new JMenuItem(STOP);
        stop.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F10, 0));
        menu.add(stop);
        menu.addMenuListener(new MenuListener() {
            @Override public void menuSelected(MenuEvent event) {
                Session recording = active;
                for (int i = 0; i < Preset.values().length; i++)
                    menu.getItem(i).setEnabled(recording == null && Main.cpu != null && Main.cpu.running);
            }
            @Override public void menuDeselected(MenuEvent event) {}
            @Override public void menuCanceled(MenuEvent event) {}
        });
        return menu;
    }

    private static void choose(Preset preset) {
        if (active != null || Main.cpu == null || !Main.cpu.running || Main.currentRomFile == null) return;
        try {
            Path folder = Files.createDirectories(Path.of("Recordings")).toAbsolutePath();
            JFileChooser chooser = new JFileChooser(folder.toFile());
            chooser.setDialogTitle("Save Gameplay Recording");
            chooser.setFileFilter(new FileNameExtensionFilter("MP4 video", "mp4"));
            String name = Main.currentRomFile.getName().replaceFirst("\\.[^.]+$", "");
            chooser.setSelectedFile(folder.resolve(name + "-" + FILE_TIME.format(LocalDateTime.now()) + ".mp4").toFile());
            if (chooser.showSaveDialog(Main.hMainWindow) != JFileChooser.APPROVE_OPTION) return;
            Path output = chooser.getSelectedFile().toPath().toAbsolutePath();
            if (!output.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp4"))
                output = output.resolveSibling(output.getFileName() + ".mp4");
            start(output, preset).whenComplete((path, error) -> {
                if (error != null) HostMessages.error("MP4 Recording", error);
                else if (path != null) System.out.println("Recording saved: " + path);
            });
        } catch (IOException error) {
            HostMessages.error("MP4 Recording", error);
        }
    }

    static synchronized CompletableFuture<Path> start(Path output, Preset preset) throws IOException {
        if (active != null) throw new IOException("A recording is still active.");
        if (Main.cpu == null || !Main.cpu.running) throw new IOException("Open and run a ROM first.");
        if (Files.exists(output)) throw new IOException("That file already exists. Choose a new recording name.");
        Session recording = new Session(output.toAbsolutePath(), preset);
        active = recording;
        recording.worker.start();
        refreshStatus();
        return recording.result;
    }

    static String titleSuffix() {
        Session recording = active;
        return recording == null ? "" : recording.stopping ? " [saving recording]" : " [recording]";
    }

    private static void refreshStatus() {
        SwingUtilities.invokeLater(() -> {
            Session recording = active;
            STOP.setEnabled(recording != null && !recording.stopping);
        });
        EmulationControl.refreshTitle();
    }

    static void captureFrame() {
        Session recording = active;
        if (recording == null || recording.stopping) return;
        long now = System.nanoTime();
        if (now < recording.nextCapture) return;
        recording.nextCapture = Math.max(now, recording.nextCapture + FRAME_NANOS);
        try {
            BufferedImage image = Screenshots.currentFrame();
            if (image != null) {
                recording.latest = image;
                LockSupport.unpark(recording.worker);
            }
        } catch (RuntimeException error) {
            recording.captureError = error;
            recording.requestStop();
        }
    }

    /** Interleaved, signed stereo PCM from the emulator's audio plugins. */
    public static void audio(byte[] pcm, int length, int sampleRate, boolean bigEndian) {
        Session recording = active;
        if (recording != null && !recording.stopping && length > 0 && sampleRate > 0)
            recording.audio.append(pcm, length, sampleRate, bigEndian);
    }

    static void stop() {
        Session recording = active;
        if (recording != null) recording.requestStop();
    }

    public static void stopAndWait() {
        Session recording = active;
        if (recording == null) return;
        recording.requestStop();
        try {
            recording.result.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException error) {
            System.err.println("MP4 recording could not finish: " + error);
        }
    }

    static void fitFrame(BufferedImage source, BufferedImage output) {
        int width = output.getWidth(), height = output.getHeight();
        double scale = Math.min(width / (double) source.getWidth(), height / (double) source.getHeight());
        int fitWidth = (int) Math.round(source.getWidth() * scale);
        int fitHeight = (int) Math.round(source.getHeight() * scale);
        var graphics = output.createGraphics();
        try {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, (width - fitWidth) / 2, (height - fitHeight) / 2, fitWidth, fitHeight, null);
        } finally {
            graphics.dispose();
        }
    }

    private static final class Session {
        final Path output;
        final Preset preset;
        final Thread worker;
        final PcmBuffer audio = new PcmBuffer();
        final CompletableFuture<Path> result = new CompletableFuture<>();
        volatile BufferedImage latest;
        volatile boolean stopping;
        volatile RuntimeException captureError;
        long nextCapture = System.nanoTime();

        Session(Path output, Preset preset) {
            this.output = output;
            this.preset = preset;
            worker = new Thread(this::record, "KernelN64 MP4 writer");
            worker.setDaemon(true);
        }

        void requestStop() {
            stopping = true;
            LockSupport.unpark(worker);
            refreshStatus();
        }

        private void record() {
            Path temp = null;
            Path saved = null;
            Throwable failure = null;
            try {
                Mp4Encoder.load();
                while (latest == null && !stopping) LockSupport.parkNanos(FRAME_NANOS);
                if (!stopping) {
                    temp = Files.createTempFile(output.getParent(), ".kerneln64-", ".mp4");
                    writeVideo(temp);
                    Files.move(temp, output);
                    saved = output;
                }
                if (captureError != null) throw new IOException("Could not read the game framebuffer.", captureError);
            } catch (IOException | RuntimeException | LinkageError error) {
                failure = error;
            } finally {
                if (temp != null && saved == null) {
                    try { Files.deleteIfExists(temp); }
                    catch (IOException error) { System.err.println("Could not remove incomplete recording: " + temp); }
                }
                synchronized (GameRecorder.class) {
                    active = null;
                }
                refreshStatus();
                if (failure == null) result.complete(saved);
                else result.completeExceptionally(failure);
            }
        }

        private void writeVideo(Path temp) throws IOException {
            BufferedImage outputFrame = new BufferedImage(preset.width, preset.height, BufferedImage.TYPE_INT_RGB);
            int[] rgb = ((DataBufferInt) outputFrame.getRaster().getDataBuffer()).getData();
            byte[] pcm = new byte[Mp4Encoder.AUDIO_BYTES];
            long encoder = Mp4Encoder.open(temp.toString(), preset.width, preset.height);
            boolean finish = false;
            try {
                long next = System.nanoTime();
                BufferedImage previous = null;
                do {
                    long now = System.nanoTime();
                    if (now < next) {
                        LockSupport.parkNanos(next - now);
                        continue;
                    }
                    BufferedImage frame = latest;
                    if (frame != previous) {
                        fitFrame(frame, outputFrame);
                        previous = frame;
                    }
                    audio.read(pcm);
                    Mp4Encoder.write(encoder, rgb, pcm);
                    finish = true;
                    next += FRAME_NANOS;
                    // Do not generate an unbounded backlog if the machine cannot encode in real time.
                    if (now - next > 6 * FRAME_NANOS) next = now + FRAME_NANOS;
                } while (!stopping);
            } finally {
                Mp4Encoder.close(encoder, finish);
            }
        }
    }

    /** Keeps audio latency bounded and converts the basic plugin's PCM to the encoder rate. */
    static final class PcmBuffer {
        private final int[] ring = new int[Mp4Encoder.AUDIO_RATE / 8];
        private int head, size, phase, inputRate;
        private int previousLeft, previousRight;

        synchronized void append(byte[] pcm, int length, int rate, boolean bigEndian) {
            if (rate < 4_000 || rate > 192_000) return;
            boolean reset = inputRate != rate;
            if (reset) {
                inputRate = rate;
                phase = 0;
            }
            int high = bigEndian ? 0 : 1;
            int low = 1 - high;
            for (int i = 0; i + 3 < length; i += 4) {
                int left = (short) ((pcm[i + high] << 8) | (pcm[i + low] & 255));
                int right = (short) ((pcm[i + 2 + high] << 8) | (pcm[i + 2 + low] & 255));
                if (reset) {
                    previousLeft = left;
                    previousRight = right;
                    reset = false;
                }
                phase += Mp4Encoder.AUDIO_RATE;
                while (phase >= rate) {
                    phase -= rate;
                    int l = left + (int) ((long) (previousLeft - left) * phase / Mp4Encoder.AUDIO_RATE);
                    int r = right + (int) ((long) (previousRight - right) * phase / Mp4Encoder.AUDIO_RATE);
                    if (size == ring.length) {
                        head = (head + 1) % ring.length;
                        size--;
                    }
                    ring[(head + size++) % ring.length] = (l & 0xffff) | (r << 16);
                }
                previousLeft = left;
                previousRight = right;
            }
        }

        synchronized void read(byte[] pcm) {
            int frames = Math.min(size, pcm.length / 4);
            for (int i = 0; i < frames; i++) {
                int sample = ring[(head + i) % ring.length];
                int position = i * 4;
                pcm[position] = (byte) sample;
                pcm[position + 1] = (byte) (sample >>> 8);
                pcm[position + 2] = (byte) (sample >>> 16);
                pcm[position + 3] = (byte) (sample >>> 24);
            }
            head = (head + frames) % ring.length;
            size -= frames;
            Arrays.fill(pcm, frames * 4, pcm.length, (byte) 0);
        }
    }
}
