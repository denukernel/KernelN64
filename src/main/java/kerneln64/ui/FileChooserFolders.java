package kerneln64.ui;

import java.io.File;
import javax.swing.JFileChooser;
import kerneln64.Main;

/** Remembers the last approved location for each kind of file picker. */
public final class FileChooserFolders {
    public static final String ROM = "last.rom.dir";

    private FileChooserFolders() {}

    public static File directory(String key, File fallback) {
        String saved = Main.config.getProperty(key);
        if (saved != null && !saved.isBlank()) {
            File directory = new File(saved);
            if (directory.isDirectory()) return directory.getAbsoluteFile();
        }
        return fallback == null ? null : fallback.getAbsoluteFile();
    }

    public static JFileChooser create(String key, File fallback) {
        JFileChooser chooser = new NativeFileChooser(directory(key, fallback));
        rememberOnApproval(chooser, key);
        return chooser;
    }

    public static void rememberOnApproval(JFileChooser chooser, String key) {
        chooser.addActionListener(event -> {
            if (!JFileChooser.APPROVE_SELECTION.equals(event.getActionCommand())) return;
            File selected = chooser.getSelectedFile();
            if (selected == null && chooser.isMultiSelectionEnabled()) {
                File[] files = chooser.getSelectedFiles();
                if (files.length > 0) selected = files[0];
            }
            File folder = selected == null ? chooser.getCurrentDirectory() : selected.getAbsoluteFile().getParentFile();
            rememberDirectory(key, folder);
        });
    }

    static void rememberDirectory(String key, File directory) {
        if (directory == null || !directory.isDirectory()) return;
        String path = directory.getAbsolutePath();
        if (!path.equals(Main.config.setProperty(key, path))) Main.saveConfig();
    }
}
