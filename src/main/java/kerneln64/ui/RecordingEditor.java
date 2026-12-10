package kerneln64.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import kerneln64.Main;
import kerneln64.ui.RecordingMedia.Cut;

/** Marks sections to remove and exports the remaining footage as a new file. */
final class RecordingEditor extends JDialog {
    private static final String TITLE = "Edit Recording";
    private static RecordingEditor current;
    private final Path source;
    private final VideoFrame frame = new VideoFrame();
    private final JSlider timeline = new JSlider(0, 0, 0);
    private final JLabel position = new JLabel();
    private final JLabel selection = new JLabel();
    private final JLabel remaining = new JLabel();
    private final JLabel status = new JLabel("Opening recording…");
    private final JButton markStart = new JButton("Set Cut Start");
    private final JButton markEnd = new JButton("Set Cut End");
    private final JButton beforeCut = new JButton("Before Cut");
    private final JButton afterCut = new JButton("After Cut");
    private final JButton addCut = new JButton("Add Cut");
    private final JButton removeCut = new JButton("Undo Selected Cut");
    private final JButton export = new JButton("Export Edited Copy…");
    private final DefaultListModel<String> cutLabels = new DefaultListModel<>();
    private final JList<String> cutList = new JList<>(cutLabels);
    private final List<Cut> cuts = new ArrayList<>();
    private RecordingMedia.Info media;
    private int start = -1, end = -1;
    private boolean exporting, previewInFlight;

    static void choose(Path folder) {
        if (current != null && current.isDisplayable()) {
            current.toFront();
            return;
        }
        JFileChooser picker = FileChooserFolders.create("chooser.recording-open", folder.toFile());
        picker.setDialogTitle(TITLE);
        picker.setAcceptAllFileFilterUsed(false);
        picker.setFileFilter(new FileNameExtensionFilter("MP4 video", "mp4"));
        if (picker.showOpenDialog(Main.hMainWindow) != JFileChooser.APPROVE_OPTION) return;
        RecordingEditor editor = new RecordingEditor(picker.getSelectedFile().toPath().toAbsolutePath());
        current = editor;
        editor.loadSource();
        editor.setVisible(true);
    }

    private RecordingEditor(Path source) {
        super(Main.hMainWindow, TITLE + " - " + source.getFileName(), false);
        this.source = source;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (current == RecordingEditor.this) current = null;
            }
        });
        JPanel content = new JPanel(new BorderLayout(10, 8));
        content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        content.add(frame, BorderLayout.CENTER);

        JPanel timelinePanel = new JPanel(new BorderLayout());
        timeline.getAccessibleContext().setAccessibleName("Recording timeline");
        timelinePanel.add(timeline, BorderLayout.CENTER);
        timelinePanel.add(position, BorderLayout.EAST);

        JPanel marks = row(markStart, markEnd, addCut, beforeCut, afterCut);
        JPanel rangePanel = new JPanel(new BorderLayout());
        rangePanel.add(marks, BorderLayout.NORTH);
        rangePanel.add(selection, BorderLayout.SOUTH);
        JPanel seek = new JPanel(new BorderLayout());
        seek.add(timelinePanel, BorderLayout.NORTH);
        seek.add(rangePanel, BorderLayout.CENTER);

        cutList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        cutList.setVisibleRowCount(3);
        JLabel cutsLabel = new JLabel("Sections to Remove");
        cutsLabel.setLabelFor(cutList);
        JPanel cutPanel = new JPanel(new BorderLayout());
        cutPanel.add(cutsLabel, BorderLayout.NORTH);
        cutPanel.add(new JScrollPane(cutList), BorderLayout.CENTER);
        cutPanel.add(row(removeCut, remaining, export), BorderLayout.SOUTH);

        JPanel bottom = new JPanel(new BorderLayout(0, 6));
        bottom.add(seek, BorderLayout.NORTH);
        bottom.add(cutPanel, BorderLayout.CENTER);
        bottom.add(status, BorderLayout.SOUTH);
        content.add(bottom, BorderLayout.SOUTH);
        setContentPane(content);

        timeline.addChangeListener(event -> {
            refreshControls();
            if (!timeline.getValueIsAdjusting()) seekPreview();
        });
        markStart.addActionListener(event -> { start = timeline.getValue(); refreshControls(); });
        markEnd.addActionListener(event -> { end = timeline.getValue(); refreshControls(); });
        beforeCut.addActionListener(event -> timeline.setValue(Math.max(0, start - 1)));
        afterCut.addActionListener(event -> timeline.setValue(end));
        addCut.addActionListener(event -> addCut());
        removeCut.addActionListener(event -> {
            int index = cutList.getSelectedIndex();
            if (index >= 0) {
                cuts.remove(index);
                refreshCuts();
            }
        });
        cutList.addListSelectionListener(event -> {
            int index = cutList.getSelectedIndex();
            if (!event.getValueIsAdjusting() && index >= 0 && index < cuts.size()) {
                Cut cut = cuts.get(index);
                start = cut.start();
                end = cut.end();
                timeline.setValue(start);
            }
            refreshControls();
        });
        export.addActionListener(event -> exportCopy());
        refreshControls();
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(Main.hMainWindow);
    }

    private static JPanel row(JComponent... components) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEADING));
        for (JComponent component : components) panel.add(component);
        return panel;
    }

    private void loadSource() {
        new SwingWorker<RecordingMedia.Info, Void>() {
            @Override protected RecordingMedia.Info doInBackground() throws Exception { return RecordingMedia.open(source); }

            @Override protected void done() {
                if (!isDisplayable()) return;
                try {
                    media = get();
                    timeline.setMaximum(media.milliseconds());
                    status.setText(" ");
                    refreshControls();
                    seekPreview();
                } catch (InterruptedException | ExecutionException error) {
                    status.setText(errorText(error));
                }
            }
        }.execute();
    }

    private void seekPreview() {
        if (media == null || previewInFlight || exporting || !isDisplayable()) return;
        int target = timeline.getValue();
        previewInFlight = true;
        new SwingWorker<BufferedImage, Void>() {
            @Override protected BufferedImage doInBackground() throws Exception {
                return RecordingMedia.preview(source, media, target);
            }

            @Override protected void done() {
                previewInFlight = false;
                if (!isDisplayable() || exporting) return;
                if (timeline.getValue() != target) {
                    if (!timeline.getValueIsAdjusting()) seekPreview();
                    return;
                }
                try {
                    frame.image = get();
                    frame.repaint();
                    status.setText(" ");
                } catch (InterruptedException | ExecutionException error) {
                    status.setText(errorText(error));
                }
            }
        }.execute();
    }

    private void addCut() {
        if (start < 0 || end <= start) return;
        List<Cut> ordered = new ArrayList<>(cuts);
        ordered.add(new Cut(start, end));
        ordered.sort(Comparator.comparingInt(Cut::start));
        cuts.clear();
        for (Cut cut : ordered) {
            if (!cuts.isEmpty() && cut.start() <= cuts.getLast().end()) {
                Cut previous = cuts.removeLast();
                cut = new Cut(previous.start(), Math.max(previous.end(), cut.end()));
            }
            cuts.add(cut);
        }
        refreshCuts();
        for (int i = 0; i < cuts.size(); i++) {
            Cut cut = cuts.get(i);
            if (cut.start() <= start && cut.end() >= end) {
                cutList.setSelectedIndex(i);
                break;
            }
        }
    }

    private void refreshCuts() {
        cutList.clearSelection();
        cutLabels.clear();
        for (Cut cut : cuts) cutLabels.addElement(time(cut.start()) + "  to  " + time(cut.end()));
        refreshControls();
    }

    private int remainingTime() {
        return media.milliseconds() - cuts.stream().mapToInt(cut -> cut.end() - cut.start()).sum();
    }

    private void refreshControls() {
        boolean ready = media != null && !exporting;
        boolean marked = start >= 0 && end > start;
        timeline.setEnabled(ready);
        markStart.setEnabled(ready);
        markEnd.setEnabled(ready);
        addCut.setEnabled(ready && marked);
        beforeCut.setEnabled(ready && start >= 0);
        afterCut.setEnabled(ready && end >= 0);
        cutList.setEnabled(ready);
        removeCut.setEnabled(ready && !cutList.isSelectionEmpty());
        export.setEnabled(ready && !cuts.isEmpty() && remainingTime() > 0);
        int length = media == null ? 0 : media.milliseconds();
        position.setText(time(timeline.getValue()) + " / " + time(length));
        selection.setText("Cut start  " + (start < 0 ? "—" : time(start)) + "    Cut end  " + (end < 0 ? "—" : time(end)));
        remaining.setText("Remaining  " + time(media == null ? 0 : remainingTime()));
    }

    private void exportCopy() {
        JFileChooser picker = FileChooserFolders.create("chooser.recording-export", source.getParent().toFile());
        picker.setDialogTitle("Export Edited MP4");
        picker.setFileFilter(new FileNameExtensionFilter("MP4 video", "mp4"));
        String filename = source.getFileName().toString().replaceFirst("(?i)\\.mp4$", "");
        picker.setSelectedFile(picker.getCurrentDirectory().toPath().resolve(filename + "-edited.mp4").toFile());
        if (picker.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path chosen = picker.getSelectedFile().toPath().toAbsolutePath();
        Path output = chosen.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp4") ? chosen
                : chosen.resolveSibling(chosen.getFileName() + ".mp4");
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
            JOptionPane.showMessageDialog(this, "Choose a new name for the edited copy.", TITLE, JOptionPane.WARNING_MESSAGE);
            return;
        }
        List<Cut> exportedCuts = List.copyOf(cuts);
        exporting = true;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        status.setText("Exporting edited MP4…");
        refreshControls();
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                RecordingMedia.export(source, output, exportedCuts);
                return null;
            }

            @Override protected void done() {
                exporting = false;
                setDefaultCloseOperation(DISPOSE_ON_CLOSE);
                refreshControls();
                try {
                    get();
                    status.setText("Saved " + output.getFileName());
                } catch (InterruptedException | ExecutionException error) {
                    status.setText(errorText(error));
                }
            }
        }.execute();
    }

    private static String errorText(Exception error) {
        Throwable cause = error.getCause();
        return cause == null || cause.getMessage() == null ? error.toString() : cause.getMessage();
    }

    private static String time(int milliseconds) {
        return String.format(Locale.ROOT, "%02d:%02d.%03d", milliseconds / 60000,
                milliseconds / 1000 % 60, milliseconds % 1000);
    }

    private static final class VideoFrame extends JComponent {
        BufferedImage image;

        VideoFrame() { setPreferredSize(new Dimension(640, 360)); }

        @Override protected void paintComponent(Graphics graphics) {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(0, 0, getWidth(), getHeight());
            if (image == null) return;
            double scale = Math.min(getWidth() / (double) image.getWidth(), getHeight() / (double) image.getHeight());
            int width = (int) Math.round(image.getWidth() * scale);
            int height = (int) Math.round(image.getHeight() * scale);
            graphics.drawImage(image, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
        }
    }
}
