package kerneln64.ui;

import kerneln64.AppInfo;
import kerneln64.Main;
import kerneln64.corruptor.Corruptor;
import kerneln64.corruptor.Corruptor.Mode;
import kerneln64.scripting.LuaConsoleDialog;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.concurrent.ThreadLocalRandom;

final class CorruptorDialog extends JFrame {
    private static CorruptorDialog window;
    private final EnumMap<Mode, JCheckBox> modes = new EnumMap<>(Mode.class);
    private final JSpinner seed = new JSpinner(new SpinnerNumberModel(1, Integer.MIN_VALUE, Integer.MAX_VALUE, 1));
    private final JSpinner strength = new JSpinner(new SpinnerNumberModel(100, 1, 100, 1));
    private final JLabel status = new JLabel("Open a ROM to apply live effects.");

    static void showTool() {
        if (window == null) window = new CorruptorDialog();
        window.setVisible(true);
        window.toFront();
    }

    private CorruptorDialog() {
        AppInfo.brandToolWindow(this, "Corruptor");
        setDefaultCloseOperation(HIDE_ON_CLOSE);

        JPanel live = new JPanel(new GridLayout(0, 1, 0, 4));
        live.setBorder(BorderFactory.createTitledBorder("Live graphics"));
        addMode(live, Mode.DISPLAY_LIST, "Display list colors", true);
        addMode(live, Mode.TILE_SHIFT, "Display list texture shifts", false);
        addMode(live, Mode.TEXTURE, "Texture colors", true);
        addMode(live, Mode.FONT, "Font and HUD glyph shapes", true);

        JPanel parameters = new JPanel();
        parameters.add(new JLabel("Seed"));
        ((JSpinner.DefaultEditor) seed.getEditor()).getTextField().setColumns(12);
        parameters.add(seed);
        JButton roll = new JButton("New Seed");
        roll.addActionListener(event -> seed.setValue(ThreadLocalRandom.current().nextInt()));
        parameters.add(roll);
        parameters.add(new JLabel("Coverage (%)"));
        parameters.add(strength);
        live.add(parameters);

        JPanel controls = new JPanel();
        JButton apply = new JButton("Apply Live Effects");
        apply.addActionListener(event -> applyLive());
        JButton clear = new JButton("Clear Live Effects");
        clear.addActionListener(event -> {
            Corruptor.reset();
            status.setText("Live effects cleared.");
        });
        controls.add(apply);
        controls.add(clear);
        JButton lua = new JButton("Open Lua Scripting");
        lua.addActionListener(event -> LuaConsoleDialog.showConsole());
        controls.add(lua);
        live.add(controls);

        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        body.add(live, BorderLayout.CENTER);
        body.add(status, BorderLayout.SOUTH);
        setContentPane(body);
        pack();
        setLocationRelativeTo(Main.hMainWindow);
    }

    private void addMode(JPanel panel, Mode mode, String label, boolean enabled) {
        JCheckBox item = new JCheckBox(label, enabled);
        modes.put(mode, item);
        panel.add(item);
    }

    private void applyLive() {
        if (Main.cpu == null || !Main.cpu.running) {
            status.setText("Open a ROM to apply live effects.");
            return;
        }
        try {
            seed.commitEdit();
            strength.commitEdit();
        } catch (java.text.ParseException error) {
            status.setText("Enter a valid seed and coverage.");
            return;
        }
        EnumSet<Mode> selected = EnumSet.noneOf(Mode.class);
        modes.forEach((mode, item) -> { if (item.isSelected()) selected.add(mode); });
        Corruptor.setManual(selected, (Integer) seed.getValue(), (Integer) strength.getValue());
        status.setText(selected.isEmpty() ? "Manual effects cleared." : "Applied to the current ROM.");
    }

}
