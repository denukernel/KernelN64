package kerneln64.debugger;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import javax.swing.JButton;
import kerneln64.ui.NativeFileChooser;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import kerneln64.Main;

/** ROM map preferences staged until Settings applies them. */
public final class RomMapSettingsPanel extends JPanel {
    public static final String CATEGORY = "ROM Maps";
    private final String hash = Main.currentRomHash;
    private final JButton browse = new JButton("Select ROM Map...");
    private final JButton clear = new JButton("Clear Map");
    private final JTextField path = new JTextField();
    private final JLabel status = new JLabel();
    private Path pendingPath;
    private KernelRomMap pendingMap;
    private boolean dirty, loading;

    public RomMapSettingsPanel() {
        super(new BorderLayout(0, 8));
        path.setEditable(false);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        controls.add(browse);
        controls.add(clear);
        var content = new JPanel(new BorderLayout(0, 8));
        content.add(new JLabel(Main.currentRomFile == null ? "No ROM loaded" : Main.currentRomFile.getName()), BorderLayout.NORTH);
        content.add(path, BorderLayout.CENTER);
        content.add(controls, BorderLayout.SOUTH);
        add(content, BorderLayout.NORTH);
        add(status, BorderLayout.CENTER);
        browse.addActionListener(event -> choose());
        clear.addActionListener(event -> {
            pendingPath = null;
            pendingMap = null;
            dirty = true;
            refresh();
        });
        refresh();
    }

    private void refresh() {
        String selected = RomMapPreferences.savedPath(hash);
        if (dirty) selected = pendingPath == null ? null : pendingPath.toString();
        path.setText(selected == null ? "" : selected);
        path.setToolTipText(selected);
        path.setCaretPosition(0);
        status.setText(loading ? "Reading ROM map..." : dirty ? "Apply to update the ROM map." : RomMapPreferences.status(hash));
        status.setToolTipText(status.getText());
        browse.setEnabled(!loading && hash != null && hash.equals(Main.currentRomHash));
        clear.setEnabled(browse.isEnabled() && selected != null);
    }

    private void choose() {
        if (!hash.equals(Main.currentRomHash)) { refresh(); return; }
        JFileChooser chooser = new NativeFileChooser(null);
        Path directory = pendingPath == null ? lastDirectory() : pendingPath.getParent();
        if (directory == null && Main.currentRomFile != null) directory = Main.currentRomFile.toPath().toAbsolutePath().getParent();
        if (directory != null) chooser.setCurrentDirectory(directory.toFile());
        chooser.setDialogTitle("Select ROM Map");
        chooser.setFileFilter(new FileNameExtensionFilter("GNU linker maps (*.map)", "map"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path selected = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        loading = true;
        refresh();
        new SwingWorker<KernelRomMap, Void>() {
            @Override protected KernelRomMap doInBackground() throws IOException { return KernelRomMap.read(selected, hash); }

            @Override protected void done() {
                try {
                    if (!isDisplayable()) return;
                    KernelRomMap map = get();
                    if (!hash.equals(Main.currentRomHash)) throw new IllegalStateException("The active ROM changed.");
                    if (!map.verified && JOptionPane.showConfirmDialog(RomMapSettingsPanel.this,
                            "This map has no ROM SHA-256. Confirm it was generated for this exact ROM build.",
                            "Confirm ROM Map", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE)
                            != JOptionPane.OK_OPTION) return;
                    pendingMap = map;
                    pendingPath = selected;
                    dirty = true;
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException | IllegalStateException error) {
                    Throwable cause = error instanceof ExecutionException ? error.getCause() : error;
                    JOptionPane.showMessageDialog(RomMapSettingsPanel.this, cause.getMessage(), "ROM Map", JOptionPane.ERROR_MESSAGE);
                } finally {
                    loading = false;
                    refresh();
                }
            }
        }.execute();
    }

    private static Path lastDirectory() {
        String saved = RomMapPreferences.lastDirectory();
        if (saved == null) return null;
        try {
            Path directory = Path.of(saved);
            return Files.isDirectory(directory) ? directory : null;
        } catch (InvalidPathException error) { return null; }
    }

    public void apply() {
        if (loading) throw new IllegalStateException("Wait for the ROM map to finish loading.");
        if (!dirty) return;
        RomMapPreferences.save(hash, pendingPath, pendingMap);
        Main.saveConfig();
        dirty = false;
        refresh();
    }
}
