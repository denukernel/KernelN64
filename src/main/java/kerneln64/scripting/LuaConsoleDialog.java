package kerneln64.scripting;

import kerneln64.Main;
import kerneln64.debugger.RomAddressHover;
import kerneln64.ui.CodeTextArea;
import kerneln64.ui.FileChooserFolders;
import kerneln64.ui.NativeFileChooser;
import kerneln64.ui.ToolColors;
import kerneln64.ui.ToolColors.Role;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import javax.swing.*;
import javax.swing.event.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;

/** Modeless multi-script workspace. Runtime execution stays on the CPU thread. */
public final class LuaConsoleDialog extends JDialog {
    private static final String STREAMER_MODE = "streamer.mode";
    private static LuaConsoleDialog current;
    private static List<Document> remembered=new ArrayList<>();
    private static final class Document {
        final String id;
        String name,source;
        Path file;
        String fileSource;
        LuaScripts.Script observedRun;
        LuaModFolder folder;
        LuaBootScripts.Entry bootEntry;
        Document(String name,String source){this(UUID.randomUUID().toString(),name,source);}
        Document(String id,String name,String source){this.id=id;this.name=name;this.source=source;}
        Document(LuaScripts.Script script){
            this(script.id(),script.name(),script.source());
            folder=script.folder();
            file=script.sourceFile();
            if (file != null) fileSource=source;
            observedRun=script;
        }
        boolean usesFileSource() {
            return file != null && folder == null && source.equals(fileSource);
        }
        LuaScripts.Script script(){
            if (folder == null && bootEntry != null && bootEntry.modRoot() != null) {
                try { folder = bootEntry.load().folder(); }
                catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            }
            return new LuaScripts.Script(id,name,source,folder,usesFileSource() ? file : null);
        }
    }
    private final DefaultListModel<Document> documents=new DefaultListModel<>();
    private final JList<Document> list=new JList<>(documents);
    private final CodeTextArea editor = new CodeTextArea(18, 70, LuaSyntaxColors::spans);
    private final JTextArea output = new JTextArea(8, 70);
    private final CodeTextArea errors = new CodeTextArea(8, 70, LuaDiagnostics::errorColors);
    private final JTabbedPane logs = new JTabbedPane();
    private final LuaEditorDiagnostics editorDiagnostics;
    private final LuaCompletion completion;
    private LuaScripts.Script errorSource;
    private String runtimeErrors = "";
    private String runtimeErrorsId;
    private final JPanel findBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
    private final JTextField findField = new JTextField(18);
    private final JLabel findStatus = new JLabel();
    private Object findHighlight;
    private int findOffset = -1;
    private final WatchTableModel watches = new WatchTableModel();
    private final JLabel state=new JLabel("No script selected");
    private final JCheckBox boot = new JCheckBox("Run on ROM Boot");
    private final JButton saveBoot = new JButton("Update Boot Copy");
    private Map<String,LuaScripts.ScriptStatus> snapshots=Map.of();
    private Document selected;
    private Path groupFile;
    private boolean loading;
    private final javax.swing.Timer timer;
    public static boolean isStreamerMode() {
        return Boolean.parseBoolean(Main.config.getProperty(STREAMER_MODE, "false"));
    }

    public static void setStreamerMode(boolean enabled) {
        Main.config.setProperty(STREAMER_MODE, Boolean.toString(enabled));
        if (current != null && current.isDisplayable()) {
            if (!current.updateCaptureAffinity() && enabled) {
                current.setVisible(false);
                current.timer.stop();
            }
        }
        LuaOverlay.updateVisibility();
    }

    public static void showConsole() {
        if (current == null || !current.isDisplayable()) current = new LuaConsoleDialog();
        if (isStreamerMode() && !current.updateCaptureAffinity()) {
            JOptionPane.showMessageDialog(Main.hMainWindow,
                    "Windows could not exclude the Lua window from screen capture.",
                    "Streamer Mode", JOptionPane.WARNING_MESSAGE);
            return;
        }
        current.timer.start();
        current.setVisible(true);
        current.toFront();
    }

    static boolean applyCaptureAffinity(Window window) {
        try {
            d3d11.NativeD3D11.load();
            int result = d3d11.NativeD3D11.setWindowCaptureExcluded(window, isStreamerMode());
            if (result == 0) return true;
            System.err.println("Cannot update Lua window capture affinity (Windows error " + result + ").");
        } catch (LinkageError error) {
            System.err.println("Cannot update Lua window capture affinity: " + error.getMessage());
        }
        return false;
    }

    private boolean updateCaptureAffinity() {
        if (!isDisplayable()) addNotify();
        return applyCaptureAffinity(this);
    }
    private LuaConsoleDialog(){
        super(Main.hMainWindow,"KernelN64 Lua Scripting",false);setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        editor.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));output.setFont(editor.getFont());errors.setFont(editor.getFont());output.setEditable(false);errors.setEditable(false);
        editor.setMargin(new Insets(6, 8, 6, 8));
        output.setMargin(editor.getMargin());
        errors.setMargin(editor.getMargin());
        RomAddressHover.text(editor, () -> Main.cpu != null && Main.cpu.running, false,
            (address, mouse) -> Sm64SoundHover.tooltip(editor, address, mouse));
        completion = new LuaCompletion(editor, () -> selected != null && (selected.folder != null
            || selected.bootEntry != null && selected.bootEntry.modRoot() != null));
        for(Document doc:remembered)documents.addElement(doc);
        for(var script:LuaScripts.definitions())if(!contains(script.id()))documents.addElement(new Document(script));
        if(documents.isEmpty())documents.addElement(new Document("editor.lua","-- each script has its own globals and callbacks\nprint(emu.romname())\nevent.onframe(function(frame)\n    if frame % 60 == 0 then print(\"frame\", frame) end\nend)\n"));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer(){
            @Override public Component getListCellRendererComponent(JList<?> l,Object value,int index,boolean chosen,boolean focus){
                JLabel label=(JLabel)super.getListCellRendererComponent(l,value,index,chosen,focus);Document doc=(Document)value;
                var snapshot=snapshots.get(doc.id);label.setText(doc.name+" - "+(snapshot==null?"Ready":statusLabel(snapshot.status())));
                if (!chosen && snapshot != null) {
                    Role color = switch (snapshot.status()) {
                        case "running" -> Role.STRING;
                        case "script error", "execution limit reached" -> Role.ERROR;
                        default -> Role.MUTED;
                    };
                    label.setForeground(color.on(label.getBackground()));
                }
                return label;
            }
        });
        list.addListSelectionListener(e->{if(!e.getValueIsAdjusting())select();});
        editor.getDocument().addDocumentListener(new DocumentListener(){
            public void insertUpdate(DocumentEvent e){editorChanged();}public void removeUpdate(DocumentEvent e){editorChanged();}public void changedUpdate(DocumentEvent e){editorChanged();}
        });
        JPanel actions=new JPanel(new GridLayout(0,1));
        JPanel files=new JPanel(new FlowLayout(FlowLayout.LEFT)),runs=new JPanel(new FlowLayout(FlowLayout.LEFT));
        button(files,"New Script",()->add(new Document("script-"+(documents.size()+1)+".lua","")));
        button(files,"Add Files...",this::openScripts);button(files,"Add Mod Folder...",this::openModFolder);button(files,"Save Script As...",this::saveScript);button(files,"Remove",this::remove);
        button(files,"API Help",this::help);
        button(runs,"Run All / Restart",this::runAll);button(runs,"Stop All",()->reportFailure(LuaScripts.stopAll()));
        button(runs,"Open Group...",()->openGroup(false));button(runs,"Save Group...",this::saveGroup);button(runs,"Run Saved Group...",()->openGroup(true));
        button(runs,"Clear Selected Log",()->{if(selected!=null)LuaScripts.clearLog(selected.id);refresh();});
        JPanel selectedActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        button(selectedActions, "Run / Restart Selected", this::runSelected);
        button(selectedActions, "Stop Selected", () -> {
            if (selected != null) reportFailure(LuaScripts.stopSelected(selected.id));
        });
        button(selectedActions, "Import Replay...", () -> movieFile(false));
        button(selectedActions, "Export Replay...", () -> movieFile(true));
        boot.setToolTipText("Start the saved script or mod when this exact ROM boots or restarts.");
        boot.addActionListener(e -> changeBoot(boot.isSelected()));
        saveBoot.addActionListener(e -> changeBoot(true));
        selectedActions.add(boot);
        selectedActions.add(saveBoot);
        actions.add(files);actions.add(runs);actions.add(selectedActions);add(actions,BorderLayout.NORTH);
        logs.addTab("Output",new JScrollPane(output));logs.addTab("Errors",new JScrollPane(errors));
        installErrorLinks();
        JTable watchTable = new JTable(watches);
        ToolColors.table(watchTable, (row, column, value) -> switch (column) {
            case 1 -> Role.NUMBER;
            case 2 -> Role.MUTED;
            default -> null;
        });
        watchTable.setFillsViewportHeight(true);
        logs.addTab("Watches", new JScrollPane(watchTable));
        JPanel editorPane = new JPanel(new BorderLayout());
        JScrollPane editorScroll = LuaLineNumbers.scroll(editor);
        editorDiagnostics = new LuaEditorDiagnostics(editor, editorScroll);
        editorPane.add(editorScroll, BorderLayout.CENTER);
        editorPane.add(createFindBar(), BorderLayout.NORTH);
        JSplitPane editSplit=new JSplitPane(JSplitPane.VERTICAL_SPLIT,editorPane,logs);editSplit.setResizeWeight(.68);
        JScrollPane sidebar=new JScrollPane(list);sidebar.setPreferredSize(new Dimension(250,450));
        JSplitPane split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,sidebar,editSplit);split.setResizeWeight(.23);
        add(split,BorderLayout.CENTER);add(state,BorderLayout.SOUTH);
        timer=new javax.swing.Timer(200,e->refresh());list.setSelectedIndex(0);refresh();
        setSize(1080,690);setLocationRelativeTo(Main.hMainWindow);
    }

    private JPanel createFindBar() {
        JLabel label = new JLabel("Find in script:");
        label.setLabelFor(findField);
        findBar.add(label);
        findBar.add(findField);
        button(findBar, "Previous", () -> findMatch(-1));
        button(findBar, "Next", () -> findMatch(1));
        button(findBar, "Close", this::closeFind);
        findBar.add(findStatus);
        findBar.setVisible(false);

        findField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { findMatch(0); }
            @Override public void removeUpdate(DocumentEvent event) { findMatch(0); }
            @Override public void changedUpdate(DocumentEvent event) { findMatch(0); }
        });
        findField.addActionListener(event -> findMatch(1));
        findField.registerKeyboardAction(event -> findMatch(-1), KeyStroke.getKeyStroke("shift ENTER"),
                JComponent.WHEN_FOCUSED);
        getRootPane().registerKeyboardAction(event -> openFind(), KeyStroke.getKeyStroke("ctrl F"),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        getRootPane().registerKeyboardAction(event -> {
            if (findBar.isVisible()) closeFind();
        }, KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        return findBar;
    }

    private void openFind() {
        findBar.setVisible(true);
        if (editor.isFocusOwner() && editor.getSelectedText() != null) {
            findField.setText(editor.getSelectedText());
        }
        if (findOffset < 0) findMatch(0);
        findField.requestFocusInWindow();
        findField.selectAll();
    }

    private void closeFind() {
        int match = findOffset;
        clearFindHighlight();
        findBar.setVisible(false);
        if (match >= 0 && match + findField.getText().length() <= editor.getDocument().getLength()) {
            editor.select(match, match + findField.getText().length());
        }
        editor.requestFocusInWindow();
    }

    private void clearFindHighlight() {
        if (findHighlight != null) {
            editor.getHighlighter().removeHighlight(findHighlight);
            findHighlight = null;
        }
        findOffset = -1;
    }

    private void findMatch(int direction) {
        int anchor = findOffset;
        if (direction == 0 || anchor < 0) {
            anchor = editor.getSelectionStart();
        }
        clearFindHighlight();
        findStatus.setText("");
        String query = findField.getText();
        if (query.isEmpty()) return;

        var matcher = Pattern.compile(query, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(editor.getText());
        int first = -1;
        int last = -1;
        int match = -1;
        while (matcher.find()) {
            int start = matcher.start();
            if (first < 0) first = start;
            last = start;
            if (direction < 0) {
                if (start < anchor) match = start;
            } else if (start > anchor || (direction == 0 && start == anchor)) {
                match = start;
                break;
            }
        }
        if (match < 0) match = direction < 0 ? last : first;
        if (match < 0) {
            findStatus.setText("No matches");
            return;
        }

        try {
            var painter = new DefaultHighlighter.DefaultHighlightPainter(editor.getSelectionColor());
            findHighlight = editor.getHighlighter().addHighlight(match, match + query.length(), painter);
            findOffset = match;
            var bounds = editor.modelToView2D(match);
            if (bounds != null) editor.scrollRectToVisible(bounds.getBounds());
        } catch (BadLocationException error) {
            throw new IllegalStateException(error);
        }
    }

    private void editorChanged() {
        saveEdit();
        if (!loading && findBar.isVisible()) {
            clearFindHighlight();
            SwingUtilities.invokeLater(() -> {
                if (findBar.isVisible()) findMatch(0);
            });
        }
    }

    private void button(JPanel row,String text,Runnable action){JButton b=new JButton(text);b.addActionListener(e->{try{action.run();}catch(Exception error){failure(error);}});row.add(b);}
    private void saveEdit(){if(!loading&&selected!=null)selected.source=editor.getText();}
    private boolean contains(String id){for(int i=0;i<documents.size();i++)if(documents.get(i).id.equals(id))return true;return false;}
    private void select(){completion.close();selected=list.getSelectedValue();loading=true;editor.setText(selected==null?"":selected.source);editor.setEditable(selected!=null);editor.setCaretPosition(0);loading=false;if(findBar.isVisible())findMatch(0);refresh();}
    private void add(Document doc){if(documents.size()>=LuaScripts.MAX_SCRIPTS)throw new IllegalStateException("Use at most 32 scripts");documents.addElement(doc);list.setSelectedValue(doc,true);}
    private void remove(){
        if(selected==null)return;var snapshot=snapshots.get(selected.id);
        if(LuaMixins.applied(Main.cpu, selected.id) || snapshot!=null&&snapshot.status().equals("running"))
            throw new IllegalStateException("Stop the selected script before removing it");
        String hash = Main.currentRomHash;
        if (LuaBootScripts.entries(hash).stream().anyMatch(item -> item.id().equals(selected.id)))
            LuaBootScripts.set(hash, selected.id, null);
        int index=list.getSelectedIndex();documents.remove(index);if(!documents.isEmpty())list.setSelectedIndex(Math.min(index,documents.size()-1));else select();
    }
    private List<LuaScripts.Script> scripts(){saveEdit();List<LuaScripts.Script> group=new ArrayList<>();for(int i=0;i<documents.size();i++)group.add(documents.get(i).script());return group;}
    private void refreshFileBeforeRun(Document doc) {
        if (!doc.usesFileSource()) return;
        try {
            updateFileSource(doc, LuaScripts.readScriptFile(doc.file));
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }
    private void updateFileSource(Document doc, String source) {
        boolean updateEditor = doc.usesFileSource() && !doc.source.equals(source);
        doc.fileSource = source;
        if (!updateEditor) return;
        doc.source = source;
        if (doc == selected) {
            completion.close();
            int caret = editor.getCaretPosition();
            loading = true;
            try {
                editor.setText(source);
                editor.setCaretPosition(Math.min(caret, editor.getDocument().getLength()));
            } finally {
                loading = false;
            }
            if (findBar.isVisible()) findMatch(0);
        }
    }
    private void runAll() {
        saveEdit();
        for (int i=0;i<documents.size();i++) refreshFileBeforeRun(documents.get(i));
        reportFailure(LuaScripts.runGroup(scripts()));
    }
    private void runSelected() {
        if (selected == null) return;
        saveEdit();
        refreshFileBeforeRun(selected);
        List<String> order = Collections.list(documents.elements()).stream().map(doc -> doc.id).toList();
        reportFailure(LuaScripts.runSelected(selected.script(), order));
    }
    private void reportFailure(Future<?> future) {
        CompletableFuture.runAsync(()->{try{future.get();}catch(Exception error){SwingUtilities.invokeLater(()->failure(error));}});
    }
    private void changeBoot(boolean enabled) {
        if (selected == null) return;
        try {
            saveEdit();
            LuaBootScripts.set(Main.currentRomHash, selected.id, enabled ? selected.script() : null);
        } catch (RuntimeException error) { failure(error); }
        refresh();
    }

    private void refresh(){
        for (var script : LuaScripts.definitions()) {
            if (!contains(script.id())) documents.addElement(new Document(script));
        }
        for (int i = 0; i < documents.size(); i++) {
            Document doc = documents.get(i);
            LuaScripts.Script run = LuaScripts.latestDefinition(doc.id);
            if (run == null || doc.observedRun == run) continue;
            doc.observedRun = run;
            if (run.sourceFile() != null && run.sourceFile().equals(doc.file))
                updateFileSource(doc, run.source());
        }
        String hash = Main.currentRomHash;
        List<LuaBootScripts.Entry> startup = LuaBootScripts.entries(hash);
        for (var item : startup) {
            if (contains(item.id())) continue;
            var doc = new Document(item.id(), item.name(), item.source());
            doc.bootEntry = item;
            documents.addElement(doc);
        }
        boolean enrolled = selected != null && startup.stream().anyMatch(item -> item.id().equals(selected.id));
        boot.setEnabled(selected != null && hash != null && Main.cpu != null && Main.cpu.running
                && (enrolled || !LuaMixins.declared(selected.source)));
        boot.setSelected(enrolled);
        saveBoot.setEnabled(boot.isEnabled() && enrolled);
        Map<String,LuaScripts.ScriptStatus> next=new HashMap<>();for(var snapshot:LuaScripts.statuses())next.put(snapshot.id(),snapshot);snapshots=next;list.repaint();
        var console = selected == null ? null : LuaScripts.consoleSnapshot(selected.id);
        var snapshot = console == null ? null : console.snapshot();
        state.setText(statusLabel(LuaScripts.snapshot().status())+" | "+(selected==null?"No script selected":selected.name+" - "+(snapshot==null?"Ready":statusLabel(snapshot.status()))));
        text(output,snapshot==null?"":snapshot.output());
        String bootError = selected == null ? "" : LuaBootScripts.error(hash, selected.id);
        String currentRuntime = snapshot == null ? "" : snapshot.errors();
        String currentId = selected == null ? null : selected.id;
        if (Objects.equals(runtimeErrorsId, currentId) && !currentRuntime.isEmpty() && !currentRuntime.equals(runtimeErrors))
            logs.setSelectedIndex(1);
        runtimeErrorsId = currentId;
        runtimeErrors = currentRuntime;
        errorSource = console == null ? null : console.definition();
        List<String> messages = List.of(LuaDiagnostics.syntaxText(editorDiagnostics.problem()), bootError, currentRuntime);
        String errorText = String.join("\n\n", messages.stream().filter(message -> !message.isEmpty()).toList());
        text(errors, errorText);
        logs.setTitleAt(1, errorText.isEmpty() ? "Errors" : "Errors (!)");
        watches.update(selected == null ? List.of() : LuaScripts.watches(selected.id));
    }

    private record ErrorLink(int line, String name, String source) {}

    private void installErrorLinks() {
        errors.setToolTipText("Click a source location, or press Enter on its line, to open it.");
        var links = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent event) {
                ErrorLink link = errorLink(errorOffset(event.getPoint()));
                errors.setCursor(Cursor.getPredefinedCursor(link == null ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR));
            }

            @Override public void mouseClicked(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event) && event.getClickCount() == 1)
                    openErrorLink(errorLink(errorOffset(event.getPoint())));
            }
        };
        errors.addMouseListener(links);
        errors.addMouseMotionListener(links);
        errors.registerKeyboardAction(event -> openErrorLink(errorLink(errors.getCaretPosition())),
            KeyStroke.getKeyStroke("ENTER"), JComponent.WHEN_FOCUSED);
    }

    private int errorOffset(Point point) {
        int offset = errors.viewToModel2D(point);
        if (offset < 0) return -1;
        try {
            var bounds = errors.modelToView2D(offset);
            return bounds != null && point.y >= bounds.getY() && point.y < bounds.getMaxY() ? offset : -1;
        } catch (BadLocationException ignored) { return -1; }
    }

    private ErrorLink errorLink(int offset) {
        if (offset < 0) return null;
        try {
            int row = errors.getLineOfOffset(offset);
            int start = errors.getLineStartOffset(row);
            String text = errors.getText(start, errors.getLineEndOffset(row) - start);
            var location = LuaDiagnostics.location(text);
            if (location == null) return null;
            if (LuaDiagnostics.isSyntax(location)) {
                var problem = editorDiagnostics.problem();
                return row == 0 && problem != null && problem.line() == location.line()
                    ? new ErrorLink(location.line(), null, null) : null;
            }
            if (errorSource == null) return null;
            LuaModFolder folder = errorSource.folder();
            if (folder != null) {
                var nested = LuaDiagnostics.nestedSyntaxLocation(text);
                String module = nested == null ? null : folder.moduleSource(nested.source());
                if (module != null) return new ErrorLink(nested.line(), nested.source(), module);
            }
            String entry = folder == null ? errorSource.name() : folder.entryName();
            if (entry.equals(location.source())) {
                String source = errorSource.source();
                return new ErrorLink(location.line(), entry, source.equals(editor.getText()) ? null : source);
            }
            String module = folder == null ? null : folder.moduleSource(location.source());
            return module == null ? null : new ErrorLink(location.line(), location.source(), module);
        } catch (BadLocationException ignored) { return null; }
    }

    private void openErrorLink(ErrorLink link) {
        if (link == null) return;
        if (link.source() == null) {
            LuaEditorDiagnostics.jump(editor, link.line());
            return;
        }
        var source = new CodeTextArea(24, 85, LuaSyntaxColors::spans);
        source.setEditable(false);
        source.setFont(editor.getFont());
        source.setMargin(editor.getMargin());
        source.setText(link.source());
        var viewer = new JDialog(this, link.name() + " — Source from Run", false);
        viewer.setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        viewer.add(LuaLineNumbers.scroll(source));
        viewer.getRootPane().registerKeyboardAction(event -> viewer.dispose(),
            KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        viewer.pack();
        viewer.setLocationRelativeTo(this);
        if (isStreamerMode() && !applyCaptureAffinity(viewer)) {
            viewer.dispose();
            failure(new IllegalStateException("Windows could not exclude the Lua source viewer from screen capture."));
            return;
        }
        viewer.setVisible(true);
        LuaEditorDiagnostics.jump(source, link.line());
    }
    private static final class WatchTableModel extends AbstractTableModel {
        private static final List<String> COLUMNS = List.of("Label", "Current", "Previous");
        private List<LuaWatches.Reading> rows = List.of();

        void update(List<LuaWatches.Reading> next) {
            if (rows.equals(next)) return;
            rows = next;
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLUMNS.size(); }
        @Override public String getColumnName(int column) { return COLUMNS.get(column); }
        @Override public Object getValueAt(int row, int column) {
            LuaWatches.Reading reading = rows.get(row);
            return switch (column) {
                case 0 -> reading.name();
                case 1 -> reading.current();
                case 2 -> reading.previous();
                default -> throw new IndexOutOfBoundsException(column);
            };
        }
    }
    private static String statusLabel(String value){return value.isEmpty()?value:Character.toUpperCase(value.charAt(0))+value.substring(1);}
    private static void text(JTextArea area,String value){if(!area.getText().equals(value)){area.setText(value);area.setCaretPosition(area.getDocument().getLength());}}
    private JFileChooser chooser(Path path, String description, String extension) {
        String key = "chooser.lua." + extension;
        Path fallback = path == null ? Path.of("lua/examples") : path.toAbsolutePath().getParent();
        JFileChooser chooser = protectedChooser(FileChooserFolders.directory(key, fallback.toFile()).toPath());
        FileChooserFolders.rememberOnApproval(chooser, key);
        chooser.setFileFilter(new FileNameExtensionFilter(description, extension));
        return chooser;
    }

    private JFileChooser protectedChooser(Path directory) {
        if (!isStreamerMode()) return new NativeFileChooser(directory.toFile());
        return new JFileChooser(directory.toFile()) {
            @Override protected JDialog createDialog(Component parent) {
                JDialog dialog = super.createDialog(parent);
                if (isStreamerMode() && !applyCaptureAffinity(dialog)) {
                    dialog.dispose();
                    throw new IllegalStateException("Windows could not exclude the Lua file chooser from screen capture.");
                }
                return dialog;
            }
        };
    }

    private Object showPrompt(Object message, String title, int type, int options) {
        JOptionPane pane = new JOptionPane(message, type, options);
        JDialog dialog = pane.createDialog(this, title);
        try {
            if (!isStreamerMode() || applyCaptureAffinity(dialog)) {
                dialog.setVisible(true);
                return pane.getValue();
            }
            JOptionPane.showMessageDialog(Main.hMainWindow,
                    "Windows could not exclude the Lua dialog from screen capture.",
                    "Streamer Mode", JOptionPane.WARNING_MESSAGE);
            return null;
        } finally {
            dialog.dispose();
        }
    }
    private void movieFile(boolean save) {
        if (selected == null) return;
        JFileChooser picker = chooser(null, "KernelN64 replays (*.k64movie)", "k64movie");
        int result = save ? picker.showSaveDialog(this) : picker.showOpenDialog(this);
        if (result != JFileChooser.APPROVE_OPTION) return;
        Path file = picker.getSelectedFile().toPath();
        if (save && !file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".k64movie"))
            file = file.resolveSibling(file.getFileName() + ".k64movie");
        if (save && Files.exists(file) && !Objects.equals(showPrompt(
                "Replace the existing replay?", "Export Replay", JOptionPane.QUESTION_MESSAGE,
                JOptionPane.YES_NO_OPTION), JOptionPane.YES_OPTION)) return;
        reportFailure(LuaScripts.movieFile(selected.id, file, save));
    }

    private void openScripts(){
        JFileChooser chooser=chooser(selected==null?null:selected.file,"Lua scripts (*.lua)","lua");chooser.setMultiSelectionEnabled(true);
        if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        try{
            List<Document> additions = new ArrayList<>();
            for (var file : chooser.getSelectedFiles()) {
                Path path = file.toPath().toAbsolutePath();
                Document doc = new Document(path.getFileName().toString(), LuaScripts.readScriptFile(path));
                doc.file = path;
                doc.fileSource = doc.source;
                additions.add(doc);
            }
            if(documents.size()+additions.size()>LuaScripts.MAX_SCRIPTS)throw new IllegalArgumentException("Use at most 32 scripts");
            for(Document doc:additions)add(doc);
        }catch(Exception error){failure(error);}
    }
    private void openModFolder(){
        String key = "chooser.lua.mod-folder";
        JFileChooser folders = protectedChooser(FileChooserFolders.directory(key, Path.of("lua").toFile()).toPath());
        FileChooserFolders.rememberOnApproval(folders, key);
        folders.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        folders.setDialogTitle("Choose Lua Mod Folder");
        if (folders.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path root = folders.getSelectedFile().toPath().toAbsolutePath();
        JFileChooser entries = protectedChooser(root);
        entries.setFileFilter(new FileNameExtensionFilter("Lua entry scripts (*.lua)", "lua"));
        entries.setDialogTitle("Choose Lua Mod Entry Script");
        if (Files.isRegularFile(root.resolve("actor.lua"))) entries.setSelectedFile(root.resolve("actor.lua").toFile());
        if (entries.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path entry = entries.getSelectedFile().toPath().toAbsolutePath();
        try {
            LuaModFolder folder = LuaModFolder.read(root, entry);
            Document doc = new Document(root.getFileName() + "/" + folder.entryName(), folder.entrySource());
            doc.file = entry;
            doc.folder = folder;
            add(doc);
        } catch (Exception error) { failure(error); }
    }
    private boolean replace(Path path){return !Files.exists(path)||Objects.equals(showPrompt("Replace "+path.getFileName()+"?","Save",JOptionPane.QUESTION_MESSAGE,JOptionPane.YES_NO_OPTION),JOptionPane.YES_OPTION);}
    private static Path suffix(Path path,String extension){return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(extension)?path:path.resolveSibling(path.getFileName()+extension);}
    private void saveScript(){
        if(selected==null)return;JFileChooser chooser=chooser(selected.file,"Lua scripts (*.lua)","lua");
        if(chooser.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        Path path=suffix(chooser.getSelectedFile().toPath().toAbsolutePath(),".lua");if(!replace(path))return;
        try{saveEdit();Files.writeString(path,selected.source);selected.file=path;selected.fileSource=selected.source;selected.name=path.getFileName().toString();refresh();}catch(Exception error){failure(error);}
    }
    private void saveGroup(){
        JFileChooser chooser=chooser(groupFile,"Lua script groups (*.luagroup)","luagroup");if(chooser.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        Path path=suffix(chooser.getSelectedFile().toPath().toAbsolutePath(),".luagroup");if(!replace(path))return;
        try{LuaScriptGroups.write(path,scripts());groupFile=path;}catch(Exception error){failure(error);}
    }
    private void openGroup(boolean run){
        JFileChooser chooser=chooser(groupFile,"Lua script groups (*.luagroup)","luagroup");if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        try{
            Path path=chooser.getSelectedFile().toPath().toAbsolutePath();List<LuaScripts.Script> group=LuaScriptGroups.read(path);
            Future<?> transition = run ? LuaScripts.runGroup(group) : LuaScripts.stopAll();
            documents.clear();selected=null;
            for(var script:group)documents.addElement(new Document(script));
            groupFile=path;list.setSelectedIndex(0);reportFailure(transition);
        }catch(Exception error){failure(error);}
    }
    private void help(){showPrompt("Each script has independent globals, callbacks, output and errors.\nRun All / Restart starts the list together; Stop All stops every script.\nRun Saved Group loads and starts a saved group explicitly.\n\nPut -- @mixin on the first line and register mixin.onrom(fn) to edit a temporary cartridge before boot.\nRun and Stop restart the ROM when a mixin is applied. mixin.onboot(fn) can register live callbacks.\n\nAdd Mod Folder loads one entry script with its folder assets.\nmod.require(path), mod.read_bin(path), mod.patch_bin(address, path, offset, count)\n\nevent.onframe(fn), event.onloadstate(fn), event.onstop(fn)\nemu.pause(), resume(), stop() (stops only the calling script callbacks)\njoypad.set(table, port), get(port), clear(port)\n\nLater scripts override the same input fields. Memory writes run in list order.\nSee docs/Lua-scripting.md for the full API.","Lua Scripting",JOptionPane.INFORMATION_MESSAGE,JOptionPane.DEFAULT_OPTION);}
    private void failure(Exception error){Throwable cause=error instanceof ExecutionException&&error.getCause()!=null?error.getCause():error;showPrompt(cause.getMessage(),"Lua Scripting",JOptionPane.ERROR_MESSAGE,JOptionPane.DEFAULT_OPTION);}
    @Override public void dispose(){saveEdit();remembered=new ArrayList<>();for(int i=0;i<documents.size();i++)remembered.add(documents.get(i));timer.stop();completion.close();editorDiagnostics.close();super.dispose();}
}
