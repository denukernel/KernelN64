package kerneln64.ui;
import kerneln64.Main;


import java.awt.*;
import java.util.List;
import javax.swing.*;

final class CompatibilityDialog extends JDialog {
    CompatibilityDialog() {
        super(Main.hMainWindow, "Local Compatibility Database", true);
        List<String> hashes = CompatibilityDatabase.hashes();
        DefaultListModel<String> names = new DefaultListModel<>();
        for (String hash : hashes) names.addElement(CompatibilityDatabase.get(hash, "name", hash) + " — " + hash.substring(0, 8));
        JList<String> list = new JList<>(names); list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JComboBox<String> status = new JComboBox<>(new String[] {"Unknown", "Boots", "Playable", "Issues", "Broken"});
        JTextArea notes = new JTextArea(10, 40); notes.setLineWrap(true); notes.setWrapStyleWord(true);
        JLabel tested = new JLabel("Select a ROM to view or edit your observations.");
        JTextField graphics = new JTextField(), audio = new JTextField(), input = new JTextField();
        graphics.setEditable(false); audio.setEditable(false); input.setEditable(false);
        JPanel fields = new JPanel(new GridLayout(0, 2, 8, 6));
        fields.add(new JLabel("Your Compatibility Rating:")); fields.add(status);
        fields.add(new JLabel("Saved Graphics Plugin:")); fields.add(graphics);
        fields.add(new JLabel("Saved Audio Plugin:")); fields.add(audio);
        fields.add(new JLabel("Saved Controller Plugin:")); fields.add(input);
        JPanel right = new JPanel(new BorderLayout(8, 8)); right.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        right.add(fields, BorderLayout.NORTH); right.add(new JScrollPane(notes), BorderLayout.CENTER); right.add(tested, BorderLayout.SOUTH);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(list), right);
        JButton matrix = new JButton("Scene Matrix...");
        matrix.addActionListener(e -> {
            int index = list.getSelectedIndex();
            if (index >= 0) showMatrix(hashes.get(index), names.get(index));
        }); split.setDividerLocation(255);
        add(new JLabel("  Local notes for each exact ROM revision; ratings are entered by you."), BorderLayout.NORTH); add(split, BorderLayout.CENTER);
        JButton save = new JButton("Save Notes"), capture = new JButton("Store Current Plugins"), use = new JButton("Use Saved Plugins"), close = new JButton("Close");
        list.addListSelectionListener(e -> {
            int index = list.getSelectedIndex(); if (index < 0 || e.getValueIsAdjusting()) return;
            String hash = hashes.get(index);
            status.setSelectedItem(CompatibilityDatabase.get(hash, "status", "Unknown")); notes.setText(CompatibilityDatabase.get(hash, "notes", ""));
            graphics.setText(CompatibilityDatabase.get(hash, "graphics", "")); audio.setText(CompatibilityDatabase.get(hash, "audio", "")); input.setText(CompatibilityDatabase.get(hash, "input", ""));
            tested.setText("Last noted: " + CompatibilityDatabase.get(hash, "tested", "not yet rated"));
        });
        capture.addActionListener(e -> {
            graphics.setText(Main.video != null && Main.video.gfxPlugin != null ? Main.video.gfxPlugin.getClass().getName() : PluginSettings.CLASSES[0][PluginSettings.selected(0)]);
            audio.setText(Main.audio != null && Main.audio.audioPlugin != null ? Main.audio.audioPlugin.getClass().getName() : PluginSettings.CLASSES[1][PluginSettings.selected(1)]);
            input.setText(Main.pif != null && Main.pif.controllerPlugin != null ? Main.pif.controllerPlugin.getClass().getName() : PluginSettings.CLASSES[2][PluginSettings.selected(2)]);
        });
        save.addActionListener(e -> {
            int index = list.getSelectedIndex(); if (index < 0) return;
            try { CompatibilityDatabase.update(hashes.get(index), (String)status.getSelectedItem(), notes.getText(), graphics.getText(), audio.getText(), input.getText()); tested.setText("Notes saved."); }
            catch (Exception error) { HostMessages.error("Compatibility Notes", error); }
        });
        use.addActionListener(e -> {
            String[] values = {graphics.getText(), audio.getText(), input.getText()};
            for (int i = 0; i < 3; i++) {
                if (values[i].isEmpty()) continue;
                if (!java.util.Arrays.asList(PluginSettings.CLASSES[i]).contains(values[i])) {
                    HostMessages.error("Plugin Profile", new IllegalArgumentException("Unavailable plugin: " + values[i])); return;
                }
            }
            for (int i = 0; i < 3; i++) if (!values[i].isEmpty()) Main.setPluginSetting(PluginSettings.KEYS[i], values[i]);
            Main.saveConfig(); tested.setText("Plugin selections saved. Restart or open a ROM to apply.");
        });
        close.addActionListener(e -> dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT)); buttons.add(matrix); buttons.add(capture); buttons.add(use); buttons.add(save); buttons.add(close); add(buttons, BorderLayout.SOUTH);
        boolean any = !hashes.isEmpty(); save.setEnabled(any); capture.setEnabled(any); use.setEnabled(any);
        matrix.setEnabled(any);
        if (any) list.setSelectedIndex(Math.max(0, hashes.indexOf(Main.currentRomHash)));
        setSize(930, 470); setLocationRelativeTo(Main.hMainWindow); setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }

    private void showMatrix(String hash, String name) {
        JDialog dialog = new JDialog(this, "Scene Matrix: " + name, true);
        SceneTable model = new SceneTable(hash);
        JTable table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JButton add = new JButton("Add Scene Result...");
        JButton edit = new JButton("Edit Selected...");
        edit.setEnabled(false);
        table.getSelectionModel().addListSelectionListener(e -> edit.setEnabled(table.getSelectedRow() >= 0));
        add.addActionListener(e -> editScene(dialog, model, null));
        edit.addActionListener(e -> {
            int row = table.getSelectedRow();
            if (row >= 0) editScene(dialog, model, model.rows.get(table.convertRowIndexToModel(row)));
        });
        JButton done = new JButton("Close");
        done.addActionListener(e -> dialog.dispose());
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(add); actions.add(edit); actions.add(done);
        dialog.add(new JScrollPane(table), BorderLayout.CENTER);
        dialog.add(actions, BorderLayout.SOUTH);
        dialog.setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        dialog.setSize(1100, 400);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    private void editScene(JDialog owner, SceneTable model, CompatibilityDatabase.SceneResult old) {
        JTextField scene = new JTextField(old == null ? "" : old.scene(), 24);
        String activeGraphics = Main.video != null && Main.video.gfxPlugin != null
            ? Main.video.gfxPlugin.getClass().getName() : PluginSettings.CLASSES[0][PluginSettings.selected(0)];
        JComboBox<String> renderer = new JComboBox<>(PluginSettings.CLASSES[0]);
        renderer.setSelectedItem(old == null ? activeGraphics : old.renderer());
        scene.setEditable(old == null);
        renderer.setEnabled(old == null);
        String[] labels = {"Boot / reach scene", "Graphics", "Audio", "Save / load"};
        String[] saved = old == null ? new String[4] : new String[]{old.boot(), old.graphics(), old.audio(), old.saveLoad()};
        var ratings = new java.util.ArrayList<JComboBox<String>>();
        JTextArea notes = new JTextArea(old == null ? "" : old.notes(), 4, 24);
        notes.setLineWrap(true); notes.setWrapStyleWord(true);
        JPanel fields = new JPanel(new GridLayout(0, 2, 8, 6));
        fields.add(new JLabel("Scene")); fields.add(scene);
        fields.add(new JLabel("Graphics plugin")); fields.add(renderer);
        for (int i = 0; i < labels.length; i++) {
            JComboBox<String> rating = new JComboBox<>(new String[]{"Untested", "Pass", "Issues", "Fail"});
            if (saved[i] != null) rating.setSelectedItem(saved[i]);
            fields.add(new JLabel(labels[i])); fields.add(rating); ratings.add(rating);
        }
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.add(fields, BorderLayout.NORTH);
        panel.add(new JScrollPane(notes), BorderLayout.CENTER);
        while (JOptionPane.showConfirmDialog(owner, panel, "Scene Result", JOptionPane.OK_CANCEL_OPTION)
                == JOptionPane.OK_OPTION) {
            String title = scene.getText().strip();
            String backend = (String) renderer.getSelectedItem();
            if (title.isEmpty() || title.length() > 160 || backend == null) {
                JOptionPane.showMessageDialog(owner, "Enter a scene name of 1 to 160 characters.");
                continue;
            }
            if (old == null && model.rows.stream().anyMatch(row -> row.scene().equals(title) && backend.equals(row.renderer()))) {
                JOptionPane.showMessageDialog(owner, "This scene and renderer already have a result. Edit the existing row.");
                continue;
            }
            String[] values = ratings.stream().map(rating -> (String) rating.getSelectedItem()).toArray(String[]::new);
            try {
                CompatibilityDatabase.saveScene(model.hash, new CompatibilityDatabase.SceneResult(title, backend,
                    values[0], values[1], values[2], values[3], notes.getText(), ""));
                model.reload();
            } catch (java.io.IOException error) {
                HostMessages.error("Scene Matrix", error);
            }
            return;
        }
    }

    private static final class SceneTable extends javax.swing.table.AbstractTableModel {
        private static final String[] COLUMNS = {"Scene", "Renderer", "Boot", "Graphics", "Audio", "Save / Load", "Notes", "Tested"};
        final String hash;
        List<CompatibilityDatabase.SceneResult> rows;
        SceneTable(String hash) { this.hash = hash; reload(); }
        void reload() { rows = CompatibilityDatabase.scenes(hash); fireTableDataChanged(); }
        public int getRowCount() { return rows.size(); }
        public int getColumnCount() { return COLUMNS.length; }
        public String getColumnName(int column) { return COLUMNS[column]; }
        public Object getValueAt(int row, int column) {
            var result = rows.get(row);
            return switch (column) {
                case 0 -> result.scene();
                case 1 -> result.renderer();
                case 2 -> result.boot();
                case 3 -> result.graphics();
                case 4 -> result.audio();
                case 5 -> result.saveLoad();
                case 6 -> result.notes();
                case 7 -> result.tested();
                default -> throw new IndexOutOfBoundsException(column);
            };
        }
    }
}
