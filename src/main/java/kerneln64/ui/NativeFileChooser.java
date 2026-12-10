package kerneln64.ui;

import d3d11.NativeD3D11;
import java.awt.Component;
import java.awt.EventQueue;
import java.awt.Window;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import kerneln64.Main;

/** Uses the Windows Explorer dialog while retaining the existing picker configuration. */
public final class NativeFileChooser extends JFileChooser {
    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final Logger LOG = Logger.getLogger(NativeFileChooser.class.getName());

    public NativeFileChooser(File directory) {
        super(directory);
    }

    @Override
    public int showDialog(Component parent, String approveButtonText) {
        if (!WINDOWS || !EventQueue.isDispatchThread() || getFileSelectionMode() == FILES_AND_DIRECTORIES
                || (getAccessory() != null && !(getAccessory() instanceof JCheckBox))) {
            return super.showDialog(parent, approveButtonText);
        }

        try {
            NativeD3D11.load();
            String[] paths = choose(parent, approveButtonText);
            if (paths == null) return CANCEL_OPTION;
            File[] files = Arrays.stream(paths).map(File::new).toArray(File[]::new);
            setSelectedFile(files[0]);
            if (isMultiSelectionEnabled()) setSelectedFiles(files);
            fireActionPerformed(APPROVE_SELECTION);
            return APPROVE_OPTION;
        } catch (LinkageError | ExecutionException error) {
            LOG.log(Level.WARNING, "Windows file dialog unavailable", error);
            return super.showDialog(parent, approveButtonText);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return CANCEL_OPTION;
        }
    }

    private String[] choose(Component parent, String approveButtonText) throws InterruptedException, ExecutionException {
        Window owner = parent instanceof Window window ? window
                : parent == null ? Main.hMainWindow : SwingUtilities.getWindowAncestor(parent);
        long handle = owner == null || !owner.isDisplayable() ? 0 : windowHandle(owner);
        boolean save = getDialogType() == SAVE_DIALOG;
        boolean folders = getFileSelectionMode() == DIRECTORIES_ONLY;
        boolean multiple = isMultiSelectionEnabled();
        File directory = getCurrentDirectory();
        File selected = getSelectedFile();
        String title = getDialogTitle();
        JCheckBox checkbox = getAccessory() instanceof JCheckBox box ? box : null;
        String checkboxText = checkbox == null ? null : checkbox.getText();
        boolean[] checked = {checkbox != null && checkbox.isSelected()};

        var filters = new ArrayList<String>();
        int activeFilter = 1;
        for (var filter : getChoosableFileFilters()) {
            if (filter instanceof FileNameExtensionFilter extensions) {
                if (filter == getFileFilter()) activeFilter = filters.size() / 2 + 1;
                filters.add(extensions.getDescription());
                filters.add("*." + String.join(";*.", extensions.getExtensions()));
            }
        }
        if (isAcceptAllFileFilterUsed()) {
            if (getFileFilter() == getAcceptAllFileFilter()) activeFilter = filters.size() / 2 + 1;
            filters.add("All Files");
            filters.add("*.*");
        }
        int filterIndex = activeFilter;
        var loop = getToolkit().getSystemEventQueue().createSecondaryLoop();
        var task = new FutureTask<>(() -> chooseWindows(handle, save, folders, multiple, title, approveButtonText,
                directory == null ? null : directory.getAbsolutePath(), selected == null ? null : selected.getName(),
                filters.toArray(String[]::new), filterIndex, checkboxText, checked)) {
            @Override protected void done() {
                EventQueue.invokeLater(loop::exit);
            }
        };
        Thread dialogThread = new Thread(task, "Windows file dialog");
        dialogThread.setDaemon(true);
        dialogThread.start();
        loop.enter();
        String[] paths = task.get();
        if (paths != null && checkbox != null) checkbox.setSelected(checked[0]);
        return paths;
    }

    private static native long windowHandle(Window owner);

    private static native String[] chooseWindows(long owner, boolean save, boolean folders, boolean multiple,
            String title, String approveButtonText, String directory, String filename, String[] filters,
            int filterIndex, String checkboxText, boolean[] checked);
}
