package kerneln64.scripting;

import kerneln64.Main;
import java.awt.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import javax.swing.*;
import javax.swing.event.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;

/** Modeless multi-script workspace. Runtime execution stays on the CPU thread. */
public final class LuaConsoleDialog extends JDialog {
    private static final String STREAMER_MODE = "streamer.mode";
    private static LuaConsoleDialog current;
    private static List<Document> remembered=new ArrayList<>();
    private static final class Document {
        final String id;
        String name,source;
        Path file;
        LuaModFolder folder;
        Document(String name,String source){this(UUID.randomUUID().toString(),name,source);}
        Document(String id,String name,String source){this.id=id;this.name=name;this.source=source;}
        Document(LuaScripts.Script script){this(script.id(),script.name(),script.source());folder=script.folder();}
        LuaScripts.Script script(){return new LuaScripts.Script(id,name,source,folder);}
    }
    private final DefaultListModel<Document> documents=new DefaultListModel<>();
    private final JList<Document> list=new JList<>(documents);
    private final JTextArea editor=new JTextArea(18,70),output=new JTextArea(8,70),errors=new JTextArea(8,70);
    private final WatchTableModel watches = new WatchTableModel();
    private final JLabel state=new JLabel("No script selected");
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
        for(Document doc:remembered)documents.addElement(doc);
        for(var script:LuaScripts.definitions())if(!contains(script.id()))documents.addElement(new Document(script));
        if(documents.isEmpty())documents.addElement(new Document("editor.lua","-- each script has its own globals and callbacks\nprint(emu.romname())\nevent.onframe(function(frame)\n    if frame % 60 == 0 then print(\"frame\", frame) end\nend)\n"));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer(){
            @Override public Component getListCellRendererComponent(JList<?> l,Object value,int index,boolean chosen,boolean focus){
                JLabel label=(JLabel)super.getListCellRendererComponent(l,value,index,chosen,focus);Document doc=(Document)value;
                var snapshot=snapshots.get(doc.id);label.setText(doc.name+" - "+(snapshot==null?"Ready":statusLabel(snapshot.status())));return label;
            }
        });
        list.addListSelectionListener(e->{if(!e.getValueIsAdjusting())select();});
        editor.getDocument().addDocumentListener(new DocumentListener(){
            public void insertUpdate(DocumentEvent e){saveEdit();}public void removeUpdate(DocumentEvent e){saveEdit();}public void changedUpdate(DocumentEvent e){saveEdit();}
        });
        JPanel actions=new JPanel(new GridLayout(0,1));
        JPanel files=new JPanel(new FlowLayout(FlowLayout.LEFT)),runs=new JPanel(new FlowLayout(FlowLayout.LEFT));
        button(files,"New Script",()->add(new Document("script-"+(documents.size()+1)+".lua","")));
        button(files,"Add Files...",this::openScripts);button(files,"Add Mod Folder...",this::openModFolder);button(files,"Save Script As...",this::saveScript);button(files,"Remove",this::remove);
        button(files,"API Help",this::help);
        button(runs,"Run All / Restart",this::runAll);button(runs,"Stop All",LuaScripts::requestStop);
        button(runs,"Open Group...",()->openGroup(false));button(runs,"Save Group...",this::saveGroup);button(runs,"Run Saved Group...",()->openGroup(true));
        button(runs,"Clear Selected Log",()->{if(selected!=null)LuaScripts.clearLog(selected.id);refresh();});
        JPanel selectedActions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        button(selectedActions, "Run / Restart Selected", this::runSelected);
        button(selectedActions, "Stop Selected", () -> {
            if (selected != null) reportFailure(LuaScripts.stopSelected(selected.id));
        });
        button(selectedActions, "Import Replay...", () -> movieFile(false));
        button(selectedActions, "Export Replay...", () -> movieFile(true));
        actions.add(files);actions.add(runs);actions.add(selectedActions);add(actions,BorderLayout.NORTH);
        JTabbedPane logs=new JTabbedPane();logs.addTab("Output",new JScrollPane(output));logs.addTab("Errors",new JScrollPane(errors));
        JTable watchTable = new JTable(watches);
        watchTable.setFillsViewportHeight(true);
        logs.addTab("Watches", new JScrollPane(watchTable));
        JSplitPane editSplit=new JSplitPane(JSplitPane.VERTICAL_SPLIT,new JScrollPane(editor),logs);editSplit.setResizeWeight(.68);
        JScrollPane sidebar=new JScrollPane(list);sidebar.setPreferredSize(new Dimension(250,450));
        JSplitPane split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,sidebar,editSplit);split.setResizeWeight(.23);
        add(split,BorderLayout.CENTER);add(state,BorderLayout.SOUTH);
        timer=new javax.swing.Timer(200,e->refresh());list.setSelectedIndex(0);refresh();
        setSize(1080,690);setLocationRelativeTo(Main.hMainWindow);
    }
    private void button(JPanel row,String text,Runnable action){JButton b=new JButton(text);b.addActionListener(e->{try{action.run();}catch(Exception error){failure(error);}});row.add(b);}
    private void saveEdit(){if(!loading&&selected!=null)selected.source=editor.getText();}
    private boolean contains(String id){for(int i=0;i<documents.size();i++)if(documents.get(i).id.equals(id))return true;return false;}
    private void select(){selected=list.getSelectedValue();loading=true;editor.setText(selected==null?"":selected.source);editor.setEditable(selected!=null);editor.setCaretPosition(0);loading=false;refresh();}
    private void add(Document doc){if(documents.size()>=LuaScripts.MAX_SCRIPTS)throw new IllegalStateException("Use at most 32 scripts");documents.addElement(doc);list.setSelectedValue(doc,true);}
    private void remove(){
        if(selected==null)return;var snapshot=snapshots.get(selected.id);
        if(snapshot!=null&&snapshot.status().equals("running"))throw new IllegalStateException("Stop the selected script before removing it");
        int index=list.getSelectedIndex();documents.remove(index);if(!documents.isEmpty())list.setSelectedIndex(Math.min(index,documents.size()-1));else select();
    }
    private List<LuaScripts.Script> scripts(){saveEdit();List<LuaScripts.Script> group=new ArrayList<>();for(int i=0;i<documents.size();i++)group.add(documents.get(i).script());return group;}
    private void runAll(){
        reportFailure(LuaScripts.runGroup(scripts()));
    }
    private void runSelected() {
        if (selected == null) return;
        saveEdit();
        List<String> order = Collections.list(documents.elements()).stream().map(doc -> doc.id).toList();
        reportFailure(LuaScripts.runSelected(selected.script(), order));
    }
    private void reportFailure(Future<?> future) {
        CompletableFuture.runAsync(()->{try{future.get();}catch(Exception error){SwingUtilities.invokeLater(()->failure(error));}});
    }
    private void refresh(){
        for(var script:LuaScripts.definitions())if(!contains(script.id()))documents.addElement(new Document(script));
        Map<String,LuaScripts.ScriptStatus> next=new HashMap<>();for(var snapshot:LuaScripts.statuses())next.put(snapshot.id(),snapshot);snapshots=next;list.repaint();
        var snapshot=selected==null?null:LuaScripts.script(selected.id);
        state.setText(statusLabel(LuaScripts.snapshot().status())+" | "+(selected==null?"No script selected":selected.name+" - "+(snapshot==null?"Ready":statusLabel(snapshot.status()))));
        text(output,snapshot==null?"":snapshot.output());text(errors,snapshot==null?"":snapshot.errors());
        watches.update(selected == null ? List.of() : LuaScripts.watches(selected.id));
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
    private JFileChooser chooser(Path path,String description,String extension){JFileChooser chooser=protectedChooser(path==null?Path.of("lua/examples"):path.toAbsolutePath().getParent());chooser.setFileFilter(new FileNameExtensionFilter(description,extension));return chooser;}

    private JFileChooser protectedChooser(Path directory) {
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
    private static String readScript(Path path)throws java.io.IOException{
        if(Files.size(path)>1048576)throw new java.io.IOException("Script file is too large");String text=Files.readString(path);if(text.startsWith("\uFEFF"))text=text.substring(1);
        if(text.length()>LuaScripts.MAX_SOURCE)throw new java.io.IOException("Script is too large");return text;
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
            List<Document> additions=new ArrayList<>();for(var file:chooser.getSelectedFiles()){Path path=file.toPath().toAbsolutePath();Document doc=new Document(path.getFileName().toString(),readScript(path));doc.file=path;additions.add(doc);}
            if(documents.size()+additions.size()>LuaScripts.MAX_SCRIPTS)throw new IllegalArgumentException("Use at most 32 scripts");
            for(Document doc:additions)add(doc);
        }catch(Exception error){failure(error);}
    }
    private void openModFolder(){
        JFileChooser folders = protectedChooser(Path.of("lua"));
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
        try{saveEdit();Files.writeString(path,selected.source);selected.file=path;selected.name=path.getFileName().toString();refresh();}catch(Exception error){failure(error);}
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
            LuaScripts.requestStop();documents.clear();selected=null;
            for(var script:group)documents.addElement(new Document(script));
            groupFile=path;list.setSelectedIndex(0);if(run)runAll();
        }catch(Exception error){failure(error);}
    }
    private void help(){showPrompt("Each script has independent globals, callbacks, output and errors.\nRun All / Restart starts the list together; Stop All stops every script.\nRun Saved Group loads and starts a saved group explicitly.\n\nAdd Mod Folder loads one entry script with its folder assets.\nmod.require(path), mod.read_bin(path), mod.patch_bin(address, path, offset, count)\n\nevent.onframe(fn), event.onloadstate(fn), event.onstop(fn)\nemu.pause(), resume(), stop() (stops only the calling script)\njoypad.set(table, port), get(port), clear(port)\n\nLater scripts override the same input fields. Memory writes run in list order.\nSee docs/Lua-scripting.md for the full API.","Lua Scripting",JOptionPane.INFORMATION_MESSAGE,JOptionPane.DEFAULT_OPTION);}
    private void failure(Exception error){Throwable cause=error instanceof ExecutionException&&error.getCause()!=null?error.getCause():error;showPrompt(cause.getMessage(),"Lua Scripting",JOptionPane.ERROR_MESSAGE,JOptionPane.DEFAULT_OPTION);}
    @Override public void dispose(){saveEdit();remembered=new ArrayList<>();for(int i=0;i<documents.size();i++)remembered.add(documents.get(i));timer.stop();super.dispose();}
}
