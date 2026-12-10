package kerneln64.ui;

import java.awt.Color;
import java.awt.Desktop;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import javax.swing.JFileChooser;
import javax.swing.AbstractAction;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import kerneln64.Main;

/** Records the rendered game and emulator audio without capturing desktop windows. */
public final class GameRecorder {
    enum Framing {
        FIT("Fit Full Frame"), WIDESCREEN("Widescreen"), CROP("Center Crop"), SMALL("Small Screen");

        private final String label;
        Framing(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    enum Preset {
        HD_WIDE("720p widescreen", 1280, 720, 6500, Framing.WIDESCREEN),
        HD_STANDARD("720p standard (4:3)", 960, 720, 6500),
        SD_WIDE("480p widescreen", 854, 480, 3500, Framing.WIDESCREEN),
        SD_STANDARD("480p standard (4:3)", 640, 480, 3500),
        SHORT_HD_CROP("Cropped Screen", 720, 1280, 6500, Framing.CROP),
        SHORT_HD_WIDE("Widescreen", 720, 1280, 6500, Framing.WIDESCREEN),
        SHORT_HD_SMALL("Small Screen", 720, 1280, 6500, Framing.SMALL),
        SHORT_SD_CROP("Cropped Screen", 480, 854, 3500, Framing.CROP),
        SHORT_SD_WIDE("Widescreen", 480, 854, 3500, Framing.WIDESCREEN),
        SHORT_SD_SMALL("Small Screen", 480, 854, 3500, Framing.SMALL);

        final String label;
        final int width;
        final int height;
        final int kilobits;
        final Framing framing;

        Preset(String label, int width, int height, int kilobits) {
            this(label, width, height, kilobits, Framing.FIT);
        }

        Preset(String label, int width, int height, int kilobits, Framing framing) {
            this.label = label;
            this.width = width;
            this.height = height;
            this.kilobits = kilobits;
            this.framing = framing;
        }

        boolean shorts() { return height > width; }

        @Override public String toString() { return label; }
    }

    private record Quality(Preset preset, int frameRate, int bitrate) {
        Quality(Preset preset) { this(preset, Mp4Encoder.DEFAULT_FRAME_RATE, preset.kilobits * 1000); }
    }

    private static final int SHORT_LIMIT_SECONDS = 180;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final String F4_PAUSE_KEY = "recording.pauseOnFastForward";
    private static final String TITLE = "MP4 Recording";
    private static final Path RECORDINGS = Path.of("Recordings").toAbsolutePath();
    private static volatile Session active;
    private static volatile boolean romRestarting;
    private static volatile RecordingPreview preview;
    private static final AbstractAction PAUSE = new AbstractAction("Pause Recording") {
        @Override public void actionPerformed(java.awt.event.ActionEvent event) {
            Session recording = active;
            if (recording != null) recording.toggleManualPause();
        }
    };
    private static final AbstractAction STOP = new AbstractAction("Stop Recording") {
        @Override public void actionPerformed(java.awt.event.ActionEvent event) { stop(); }
    };
    private static final AbstractAction SPLIT = new AbstractAction("Split Recording") {
        @Override public void actionPerformed(java.awt.event.ActionEvent event) {
            Session recording = active;
            if (recording != null) recording.requestSplit();
        }
    };
    private static final Timer OVERLAY_TIMER = new Timer(500, event -> updateOverlay());
    private static final Timer PREVIEW_TIMER = new Timer(100, event -> updatePreview());
    static {
        PAUSE.setEnabled(false);
        STOP.setEnabled(false);
        SPLIT.setEnabled(false);
    }

    private GameRecorder() {}

    static JMenu menu() {
        JMenu menu = new JMenu(TITLE);
        JMenu shorts = new JMenu("YouTube Shorts");
        JMenu shortsHd = new JMenu("720p30 (720 × 1280)");
        JMenu shortsSd = new JMenu("480p30 (480 × 854)");
        shorts.add(shortsHd);
        shorts.add(shortsSd);
        List<JMenuItem> startItems = new ArrayList<>();
        for (Preset preset : Preset.values()) {
            String label = preset.shorts() ? preset.label : "Start " + preset.label.replace("p ", "p30 ");
            JMenuItem item = new JMenuItem(label + "...");
            item.addActionListener(event -> choose(new Quality(preset)));
            if (preset.shorts()) (preset.width == 720 ? shortsHd : shortsSd).add(item);
            else {
                menu.add(item);
                startItems.add(item);
            }
        }
        JMenuItem custom = new JMenuItem("Custom Recording...");
        custom.addActionListener(event -> chooseQuality());
        menu.add(custom);
        menu.add(shorts);
        startItems.add(custom);
        startItems.add(shorts);
        menu.addSeparator();
        menu.add(new JMenuItem(PAUSE));
        JMenuItem split = new JMenuItem(SPLIT);
        split.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0));
        menu.add(split);
        JMenuItem stop = new JMenuItem(STOP);
        stop.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F10, 0));
        menu.add(stop);
        JCheckBoxMenuItem showPreview = new JCheckBoxMenuItem("Show Recording Preview", preview != null);
        showPreview.addActionListener(event -> setPreviewVisible(showPreview.isSelected()));
        menu.add(showPreview);
        JCheckBoxMenuItem f4Pause = new JCheckBoxMenuItem("Pause Recording with F4", pauseOnFastForward());
        f4Pause.addActionListener(event -> {
            Main.config.setProperty(F4_PAUSE_KEY, Boolean.toString(f4Pause.isSelected()));
            fastForwardChanged();
            Main.saveConfig();
        });
        menu.add(f4Pause);
        menu.addSeparator();
        JMenuItem openFolder = new JMenuItem("Open Recordings Folder");
        openFolder.addActionListener(event -> openRecordingsFolder());
        menu.add(openFolder);
        JMenuItem edit = new JMenuItem("Edit Recording...");
        edit.addActionListener(event -> RecordingEditor.choose(RECORDINGS));
        menu.add(edit);
        JMenuItem clear = new JMenuItem("Clear All MP4 Files...");
        clear.addActionListener(event -> confirmClearRecordings());
        menu.add(clear);
        menu.addMenuListener(new MenuListener() {
            @Override public void menuSelected(MenuEvent event) {
                Session recording = active;
                boolean canStart = recording == null && !romRestarting && Main.cpu != null && Main.cpu.running;
                startItems.forEach(item -> item.setEnabled(canStart));
                clear.setEnabled(recording == null);
                f4Pause.setSelected(pauseOnFastForward());
                showPreview.setSelected(preview != null);
            }
            @Override public void menuDeselected(MenuEvent event) {}
            @Override public void menuCanceled(MenuEvent event) {}
        });
        return menu;
    }

    private static void chooseQuality() {
        Preset[] standard = Arrays.stream(Preset.values()).filter(preset -> !preset.shorts()).toArray(Preset[]::new);
        JComboBox<Preset> resolution = new JComboBox<>(standard);
        JComboBox<Integer> rate = new JComboBox<>(new Integer[]{30, 60});
        JSpinner bitrate = new JSpinner(new SpinnerNumberModel(standard[0].kilobits, 500, 20_000, 500));
        JLabel estimate = new JLabel();
        Runnable updateEstimate = () -> {
            int bitsPerSecond = (int) bitrate.getValue() * 1000 + Mp4Encoder.AUDIO_BITRATE;
            estimate.setText(String.format(Locale.ROOT, "About %.1f MB/min", bitsPerSecond * 60 / 8_000_000.0));
        };
        bitrate.addChangeListener(event -> updateEstimate.run());
        resolution.addActionListener(event -> bitrate.setValue(((Preset) resolution.getSelectedItem()).kilobits));
        updateEstimate.run();
        JPanel settings = new JPanel(new GridLayout(0, 2, 10, 6));
        settings.add(new JLabel("Resolution"));
        settings.add(resolution);
        settings.add(new JLabel("Frames per Second"));
        settings.add(rate);
        settings.add(new JLabel("Video Bitrate (kbps)"));
        settings.add(bitrate);
        settings.add(new JLabel("Estimated File Size"));
        settings.add(estimate);
        if (JOptionPane.showConfirmDialog(Main.hMainWindow, settings, "Custom Recording", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        try {
            bitrate.commitEdit();
            choose(new Quality((Preset) resolution.getSelectedItem(), (int) rate.getSelectedItem(),
                    (int) bitrate.getValue() * 1000));
        } catch (java.text.ParseException error) {
            HostMessages.error(TITLE, new IOException("Choose a video bitrate between 500 and 20,000 kbps."));
        }
    }

    private static void openRecordingsFolder() {
        try {
            Desktop.getDesktop().open(Files.createDirectories(RECORDINGS).toFile());
        } catch (IOException | UnsupportedOperationException | SecurityException error) {
            HostMessages.error(TITLE, error);
        }
    }

    private static void confirmClearRecordings() {
        if (active != null) return;
        try {
            List<Path> files = findRecordings();
            if (files.isEmpty()) {
                JOptionPane.showMessageDialog(Main.hMainWindow, "No MP4 files found in " + RECORDINGS, TITLE,
                        JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            int answer = JOptionPane.showConfirmDialog(Main.hMainWindow,
                    "Permanently delete all " + files.size() + " MP4 file(s) in this folder?\n" + RECORDINGS
                            + "\nThis cannot be undone.", TITLE, JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) return;
            int failed = deleteRecordings(files);
            String message = "Deleted " + (files.size() - failed) + " of " + files.size() + " MP4 file(s).";
            if (failed > 0) message += " Check the log for files that could not be deleted.";
            JOptionPane.showMessageDialog(Main.hMainWindow, message, TITLE,
                    failed == 0 ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.WARNING_MESSAGE);
        } catch (IOException | UncheckedIOException | SecurityException error) {
            HostMessages.error(TITLE, error);
        }
    }

    private static List<Path> findRecordings() throws IOException {
        if (Files.notExists(RECORDINGS, LinkOption.NOFOLLOW_LINKS)) return List.of();
        verifyRecordingsFolder();
        try (var entries = Files.list(RECORDINGS)) {
            return entries.filter(GameRecorder::isRecordingFile).toList();
        }
    }

    private static void verifyRecordingsFolder() throws IOException {
        Path expected = RECORDINGS.getParent().toRealPath().resolve(RECORDINGS.getFileName());
        if (!Files.isDirectory(RECORDINGS, LinkOption.NOFOLLOW_LINKS) || !expected.equals(RECORDINGS.toRealPath())) {
            throw new IOException("The Recordings folder must be a local directory to clear its MP4 files.");
        }
    }

    private static boolean isRecordingFile(Path file) {
        return file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp4")
                && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }

    private static synchronized int deleteRecordings(List<Path> files) throws IOException {
        if (active != null) throw new IOException("Stop and save the current recording before clearing MP4 files.");
        verifyRecordingsFolder();
        int failed = 0;
        for (Path file : files) {
            try {
                if (!RECORDINGS.equals(file.getParent()) || !isRecordingFile(file)) {
                    throw new IOException("The file is no longer an MP4 in the Recordings folder.");
                }
                Files.delete(file);
            } catch (IOException | SecurityException error) {
                failed++;
                System.err.println("Could not delete recording " + file + ": " + error.getMessage());
            }
        }
        return failed;
    }

    private static void choose(Quality quality) {
        if (active != null || romRestarting || Main.cpu == null || !Main.cpu.running || Main.currentRomFile == null) return;
        try {
            Path folder = Files.createDirectories(RECORDINGS);
            JFileChooser chooser = FileChooserFolders.create("chooser.recording-save", folder.toFile());
            chooser.setDialogTitle(quality.preset.shorts() ? "Save YouTube Short (3 Minute Limit)" : "Save Gameplay Recording");
            chooser.setFileFilter(new FileNameExtensionFilter("MP4 video", "mp4"));
            String name = Main.currentRomFile.getName().replaceFirst("\\.[^.]+$", "");
            String suffix = quality.preset.shorts() ? "-short-" : "-";
            chooser.setSelectedFile(chooser.getCurrentDirectory().toPath().resolve(name + suffix + FILE_TIME.format(LocalDateTime.now()) + ".mp4").toFile());
            if (chooser.showSaveDialog(Main.hMainWindow) != JFileChooser.APPROVE_OPTION) return;
            Path output = chooser.getSelectedFile().toPath().toAbsolutePath();
            if (!output.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp4"))
                output = output.resolveSibling(output.getFileName() + ".mp4");
            start(output, quality).whenComplete((path, error) -> {
                if (error != null) HostMessages.error(TITLE, error);
            });
        } catch (IOException error) {
            HostMessages.error("MP4 Recording", error);
        }
    }

    static CompletableFuture<Path> start(Path output, Preset preset) throws IOException {
        return start(output, new Quality(preset));
    }

    private static synchronized CompletableFuture<Path> start(Path output, Quality quality) throws IOException {
        if (active != null) throw new IOException("A recording is still active.");
        if (romRestarting) throw new IOException("Wait for the ROM to finish restarting.");
        if (Main.cpu == null || !Main.cpu.running) throw new IOException("Open and run a ROM first.");
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("That file already exists. Choose a new recording name.");
        Session recording = new Session(output.toAbsolutePath(), quality);
        active = recording;
        recording.worker.start();
        refreshStatus();
        return recording.result;
    }

    static String titleSuffix() {
        Session recording = active;
        if (recording == null) return "";
        if (recording.stopping) return " [saving recording]";
        if (recording.restarting) return " [recording waiting for ROM]";
        return recording.paused() ? " [recording paused]" : " [recording]";
    }

    private static void refreshStatus() {
        SwingUtilities.invokeLater(() -> {
            Session recording = active;
            boolean canStop = recording != null && !recording.stopping;
            PAUSE.putValue(AbstractAction.NAME, canStop && recording.paused() ? "Resume Recording" : "Pause Recording");
            PAUSE.setEnabled(canStop && !recording.fastForwardPaused && !recording.restarting);
            STOP.setEnabled(canStop);
            updateOverlay();
            if (recording == null) OVERLAY_TIMER.stop();
            else if (!OVERLAY_TIMER.isRunning()) OVERLAY_TIMER.start();
        });
        EmulationControl.refreshTitle();
    }

    private static void updateOverlay() {
        Session recording = active;
        SPLIT.setEnabled(recording != null && !recording.stopping && !recording.splitRequested && recording.clipFrames > 0);
        if (Main.emulationStatus != null) Main.emulationStatus.showRecording(recording == null ? "" : recording.overlay());
    }

    private static void setPreviewVisible(boolean visible) {
        if (visible) {
            if (preview != null) return;
            preview = new RecordingPreview(PAUSE, SPLIT, STOP, framing -> {
                Session recording = active;
                if (recording != null) recording.framing = framing;
            }, GameRecorder::closePreview);
            updatePreview();
            preview.setVisible(true);
            PREVIEW_TIMER.start();
        } else if (preview != null) {
            RecordingPreview window = preview;
            closePreview(window);
            window.dispose();
        }
    }

    private static void closePreview(RecordingPreview window) {
        if (preview != window) return;
        preview = null;
        PREVIEW_TIMER.stop();
        Session recording = active;
        if (recording != null) recording.previewSource = null;
        EmulationControl.refreshTitle();
    }

    private static void updatePreview() {
        RecordingPreview window = preview;
        if (window == null) return;
        Session recording = active;
        if (recording == null) {
            window.showFrame(null, null, null, "Start recording to preview the output.");
        } else {
            BufferedImage image = recording.previewSource;
            if (image == null) image = recording.latest;
            window.showFrame(image, recording.quality.preset, recording.framing, recording.overlay());
        }
    }

    public static synchronized void fastForwardChanged() {
        Session recording = active;
        if (recording != null) recording.setFastForwardPaused(Main.isFastForward && pauseOnFastForward());
    }

    static synchronized void beginRomRestart() {
        romRestarting = true;
        if (active != null) active.setRestarting(true);
    }

    static synchronized void finishRomRestart(boolean running) {
        romRestarting = false;
        if (active != null && running) active.setRestarting(false);
        EmulationControl.refreshTitle();
    }

    private static boolean pauseOnFastForward() {
        return Boolean.parseBoolean(Main.config.getProperty(F4_PAUSE_KEY, "true"));
    }

    static void captureFrame() {
        Session recording = active;
        if (recording != null) recording.captureFrame();
    }

    /** Interleaved, signed stereo PCM from the emulator's audio plugins. */
    public static void audio(byte[] pcm, int length, int sampleRate, boolean bigEndian) {
        Session recording = active;
        if (recording != null && length > 0 && sampleRate > 0)
            recording.appendAudio(pcm, length, sampleRate, bigEndian);
    }

    static boolean stop() {
        Session recording = active;
        if (recording == null) return false;
        recording.requestStop();
        return true;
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
        renderFrame(source, output, Framing.FIT);
    }

    static void renderFrame(BufferedImage source, BufferedImage output, Framing framing) {
        int width = output.getWidth(), height = output.getHeight();
        int fitWidth, fitHeight;
        if (framing == Framing.WIDESCREEN) {
            // Preserve the full guest frame and HUD in a 16:9 viewport, including inside portrait Shorts.
            fitWidth = width;
            fitHeight = Math.min(height, (int) Math.round(width * 9.0 / 16));
        } else {
            double horizontal = width / (double) source.getWidth();
            double vertical = height / (double) source.getHeight();
            double scale = framing == Framing.CROP ? Math.max(horizontal, vertical) : Math.min(horizontal, vertical);
            if (framing == Framing.SMALL) scale *= 0.70;
            fitWidth = (int) Math.round(source.getWidth() * scale);
            fitHeight = (int) Math.round(source.getHeight() * scale);
        }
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
        final Quality quality;
        final long frameNanos;
        final long frameLimit;
        final Thread worker;
        final PcmBuffer audio = new PcmBuffer();
        final CompletableFuture<Path> result = new CompletableFuture<>();
        volatile BufferedImage latest;
        volatile BufferedImage previewSource;
        volatile Framing framing;
        volatile boolean stopping;
        volatile boolean manualPaused;
        volatile boolean fastForwardPaused = Main.isFastForward && pauseOnFastForward();
        volatile boolean restarting;
        boolean readFailed;
        volatile boolean splitRequested;
        volatile int clipNumber = 1;
        volatile long clipFrames;
        volatile long clipBytes;
        long captureGeneration;
        long nextCapture = System.nanoTime();

        Session(Path output, Quality quality) {
            this.output = output;
            this.quality = quality;
            framing = quality.preset.framing;
            frameNanos = 1_000_000_000L / quality.frameRate;
            // Leave two frames of room for AAC priming and padding in the MP4 container.
            frameLimit = quality.preset.shorts() ? SHORT_LIMIT_SECONDS * quality.frameRate - 2 : Long.MAX_VALUE;
            worker = new Thread(this::record, "KernelN64 MP4 writer");
            worker.setDaemon(true);
        }

        boolean paused() {
            return manualPaused || fastForwardPaused || restarting;
        }

        String overlay() {
            long seconds = clipFrames / quality.frameRate;
            String state = stopping ? "Saving" : restarting ? "Waiting for ROM" : paused() ? "Paused" : "Recording";
            String format = quality.preset.shorts() ? "Short" : "Clip";
            String limit = quality.preset.shorts() ? " / 03:00" : "";
            return String.format(Locale.ROOT, "%s    %s %d    %02d:%02d%s    %.1f MB", state, format, clipNumber,
                    seconds / 60, seconds % 60, limit, clipBytes / 1_000_000.0);
        }

        synchronized void toggleManualPause() {
            if (stopping || fastForwardPaused || restarting) return;
            manualPaused = !manualPaused;
            resetCapture();
        }

        synchronized void setFastForwardPaused(boolean paused) {
            if (stopping || fastForwardPaused == paused) return;
            boolean wasPaused = paused();
            fastForwardPaused = paused;
            if (wasPaused != paused()) resetCapture();
            else refreshStatus();
        }

        synchronized void setRestarting(boolean restarting) {
            if (stopping || this.restarting == restarting) return;
            this.restarting = restarting;
            resetCapture();
        }

        private void resetCapture() {
            captureGeneration++;
            latest = null;
            readFailed = false;
            audio.clear();
            nextCapture = System.nanoTime();
            LockSupport.unpark(worker);
            refreshStatus();
        }

        void captureFrame() {
            long generation;
            RecordingPreview window = preview;
            synchronized (this) {
                long now = System.nanoTime();
                if (stopping || restarting || now < nextCapture || (paused() && window == null)) return;
                long interval = paused() ? 100_000_000L : frameNanos;
                nextCapture = Math.max(now, nextCapture + interval);
                generation = captureGeneration;
            }
            try {
                BufferedImage image = Screenshots.currentFrame();
                synchronized (this) {
                    if (image == null || stopping || generation != captureGeneration) return;
                    readFailed = false;
                    if (window != null && window == preview) previewSource = image;
                    if (!paused()) {
                        latest = image;
                        LockSupport.unpark(worker);
                    }
                }
            } catch (RuntimeException error) {
                synchronized (this) {
                    if (stopping || generation != captureGeneration) return;
                    if (!readFailed) System.err.println("MP4 capture will retry after a framebuffer read error: " + error);
                    readFailed = true;
                }
            }
        }

        synchronized void appendAudio(byte[] pcm, int length, int sampleRate, boolean bigEndian) {
            if (!stopping && !paused()) audio.append(pcm, length, sampleRate, bigEndian);
        }

        void requestStop() {
            if (stopping) return;
            stopping = true;
            LockSupport.unpark(worker);
            refreshStatus();
        }

        synchronized void requestSplit() {
            if (stopping || splitRequested || clipFrames == 0) return;
            splitRequested = true;
            LockSupport.unpark(worker);
            refreshStatus();
        }

        private void record() {
            Path saved = null;
            Throwable failure = null;
            try {
                Mp4Encoder.load();
                Path destination = output;
                while (!stopping) {
                    while (latest == null && !stopping) LockSupport.park();
                    if (stopping) break;
                    if (saveClip(destination)) saved = destination;
                    if (stopping) break;
                    destination = nextClipPath();
                    clipFrames = clipBytes = 0;
                    splitRequested = false;
                    refreshStatus();
                }
            } catch (IOException | RuntimeException | LinkageError error) {
                failure = error;
            } finally {
                synchronized (GameRecorder.class) {
                    active = null;
                }
                refreshStatus();
                if (failure == null) result.complete(saved);
                else result.completeExceptionally(failure);
            }
        }

        private Path nextClipPath() {
            String filename = output.getFileName().toString();
            int extension = filename.lastIndexOf('.');
            String stem = extension < 0 ? filename : filename.substring(0, extension);
            Path destination;
            do {
                clipNumber++;
                destination = output.resolveSibling(String.format(Locale.ROOT, "%s-%03d.mp4", stem, clipNumber));
            } while (Files.exists(destination, LinkOption.NOFOLLOW_LINKS));
            return destination;
        }

        private boolean saveClip(Path destination) throws IOException {
            Path temp = Files.createTempFile(destination.getParent(), ".kerneln64-", ".mp4");
            try {
                if (!writeVideo(temp)) return false;
                Files.move(temp, destination);
                System.out.println("Recording saved: " + destination);
                return true;
            } finally {
                try { Files.deleteIfExists(temp); }
                catch (IOException error) { System.err.println("Could not remove incomplete recording: " + temp); }
            }
        }

        private boolean writeVideo(Path temp) throws IOException {
            Preset preset = quality.preset;
            BufferedImage outputFrame = new BufferedImage(preset.width, preset.height, BufferedImage.TYPE_INT_RGB);
            int[] rgb = ((DataBufferInt) outputFrame.getRaster().getDataBuffer()).getData();
            byte[] pcm = new byte[Mp4Encoder.AUDIO_RATE / quality.frameRate * 4];
            long encoder = Mp4Encoder.openConfigured(temp.toString(), preset.width, preset.height,
                    quality.frameRate, quality.bitrate);
            boolean finish = false;
            try {
                long next = 0;
                long generation = -1;
                BufferedImage previous = null;
                Framing previousFraming = null;
                while (!stopping && !splitRequested) {
                    long now = System.nanoTime();
                    long waitNanos = 0;
                    BufferedImage frame = null;
                    synchronized (this) {
                        if (stopping || splitRequested) break;
                        if (!paused() && latest != null) {
                            if (generation != captureGeneration) {
                                generation = captureGeneration;
                                next = now;
                            }
                            waitNanos = next - now;
                            if (waitNanos <= 0) {
                                frame = latest;
                                audio.read(pcm);
                            }
                        }
                    }
                    if (frame == null) {
                        if (waitNanos > 0) LockSupport.parkNanos(waitNanos);
                        else LockSupport.park();
                        continue;
                    }
                    Framing currentFraming = framing;
                    if (frame != previous || currentFraming != previousFraming) {
                        renderFrame(frame, outputFrame, currentFraming);
                        previous = frame;
                        previousFraming = currentFraming;
                    }
                    Mp4Encoder.write(encoder, rgb, pcm);
                    finish = true;
                    clipFrames++;
                    if (clipFrames == frameLimit) {
                        requestStop();
                        break;
                    }
                    if (clipFrames % (quality.frameRate / 2) == 1) clipBytes = Math.max(clipBytes, temp.toFile().length());
                    next += frameNanos;
                    // Do not generate an unbounded backlog if the machine cannot encode in real time.
                    if (now - next > 6 * frameNanos) next = now + frameNanos;
                }
            } finally {
                Mp4Encoder.close(encoder, finish);
            }
            return finish;
        }
    }

    /** Keeps audio latency bounded and converts the basic plugin's PCM to the encoder rate. */
    static final class PcmBuffer {
        private final int[] ring = new int[Mp4Encoder.AUDIO_RATE / 8];
        private int head, size, phase, inputRate;
        private int previousLeft, previousRight;

        synchronized void clear() {
            head = size = phase = inputRate = 0;
        }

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
