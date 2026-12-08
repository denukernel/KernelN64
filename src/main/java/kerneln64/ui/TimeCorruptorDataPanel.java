package kerneln64.ui;

import java.awt.*;
import java.util.*;
import java.util.concurrent.*;
import javax.swing.*;
import kerneln64.Main;
import kerneln64.cpu.Cpu;
import kerneln64.corruptor.Sm64DataCorruption;
import kerneln64.corruptor.Sm64M64Corruption;

/** ROM/RDRAM asset controls independent of savestate-based Lua recipes. */
final class TimeCorruptorDataPanel extends JPanel {
    private final JComboBox<String> target = new JComboBox<>(new String[] {"rdram", "rom (24 mb extended)"});
    private final JComboBox<Sm64DataCorruption.Graphics> graphics = new JComboBox<>(Sm64DataCorruption.Graphics.values());
    private final JComboBox<Sm64M64Corruption.Mode> music = new JComboBox<>(Sm64M64Corruption.Mode.values());
    private final JCheckBox all = new JCheckBox("all music sequences", true);
    private final JList<String> sequences = new JList<>();
    private final JLabel status = new JLabel("rdram updates loaded assets; rom applies changes and restarts.");
    private final JButton apply = new JButton("apply data corruption");
    private final JButton original = new JButton("go back to original");
    private final JSpinner seed;
    private final JSpinner intensity;
    private final JCheckBox lockSeed;
    private final Runnable refreshParent;
    private Cpu changedCpu;
    private boolean romChanged, busy;
    private volatile Sm64DataCorruption activeData;
    private final JSpinner dataSeed;
    private final JSpinner dataIntensity;

    TimeCorruptorDataPanel(JSpinner seed, JSpinner intensity, JCheckBox lockSeed, Runnable refreshParent) {
        super(new BorderLayout(8, 8));
        this.seed = seed; this.intensity = intensity; this.lockSeed = lockSeed; this.refreshParent = refreshParent;
        dataSeed = new JSpinner(seed.getModel()); dataIntensity = new JSpinner(intensity.getModel());
        JCheckBox useSeed = new JCheckBox("use this seed"); useSeed.setModel(lockSeed.getModel());
        JPanel fields = new JPanel(new GridLayout(0, 2, 6, 8));
        fields.add(new JLabel("memory mode")); fields.add(target);
        fields.add(new JLabel("fast3d randomizer")); fields.add(graphics);
        fields.add(new JLabel("m64 corruptor")); fields.add(music);
        fields.add(new JLabel("seed")); fields.add(TimeCorruptorLayout.toolbar(dataSeed, useSeed));
        fields.add(new JLabel("intensity (%)")); fields.add(dataIntensity);
        add(fields, BorderLayout.NORTH);
        String[] names = {"end level", "title", "bob-omb battlefield", "inside castle", "dire dire docks", "lethal lava land",
                "bowser battle", "snow mountain", "slide", "haunted house", "piranha plant", "hazy maze cave",
                "star select", "wing cap", "metal cap", "bowser message", "bowser course", "high score", "merry-go-round",
                "race", "star spawn", "boss clear", "key catch", "endless stairs", "final bowser", "credits",
                "solved puzzle", "toad message", "peach message", "intro", "finale", "end cake", "file select", "lakitu"};
        String[] labels = new String[names.length];
        for (int i = 0; i < labels.length; i++) labels[i] = String.format("%02x  %s", i + 1, names[i]);
        sequences.setListData(labels);
        sequences.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        sequences.setSelectedIndex(2);
        sequences.setEnabled(false);
        JPanel selection = new JPanel(new BorderLayout(0, 6));
        selection.add(all, BorderLayout.NORTH);
        selection.add(new JScrollPane(sequences), BorderLayout.CENTER);
        selection.setBorder(BorderFactory.createTitledBorder("m64 sequences (sequence 00 sound effects excluded)"));
        add(selection, BorderLayout.CENTER);
        all.addActionListener(event -> sequences.setEnabled(!busy && !all.isSelected()));
        JPanel footer = new JPanel(new BorderLayout(0, 8));
        footer.add(TimeCorruptorLayout.toolbar(apply, original), BorderLayout.NORTH);
        footer.add(status, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
        graphics.setToolTipText("rainbow disables lighting; faceless mario flattens texture coordinates; other modes edit vertex and triangle data.");
        music.setToolTipText("duration changes timing; position moves adjacent matching note events; note length and short notes change gate time.");
        apply.addActionListener(event -> apply());
        original.addActionListener(event -> restore());
        javax.swing.Timer updates = new javax.swing.Timer(500, event -> {
            if (!busy && activeData != null && changedCpu == Main.cpu && !romChanged) status.setText(activeData.liveReport());
        });
        addHierarchyListener(event -> { if (isShowing()) updates.start(); else updates.stop(); });
    }

    private void apply() {
        try {
            dataSeed.commitEdit(); dataIntensity.commitEdit();
            int chosenSeed = lockSeed.isSelected() ? (Integer) seed.getValue() : ThreadLocalRandom.current().nextInt();
            seed.setValue(chosenSeed);
            Set<Integer> selected = new TreeSet<>();
            if (all.isSelected()) for (int id = 1; id <= 34; id++) selected.add(id);
            else for (int index : sequences.getSelectedIndices()) selected.add(index + 1);
            var settings = new Sm64DataCorruption.Settings((Sm64DataCorruption.Graphics) graphics.getSelectedItem(),
                    (Sm64M64Corruption.Mode) music.getSelectedItem(), selected, chosenSeed, (Integer) intensity.getValue());
            boolean rom = target.getSelectedIndex() == 1;
            Cpu expected = Main.cpu;
            work(() -> {
                synchronized (Main.class) {
                    verify(expected, true);
                    byte[] clean = RomLifecycle.originalRomImage();
                    var corruption = new Sm64DataCorruption(clean, settings);
                    if (rom) {
                        RomLifecycle.restartCorruptedRom(expected, corruption.romImage(clean));
                        Cpu restarted = Main.cpu;
                        restarted.submitCommand(() -> corruption.startRomRendering(restarted)).get();
                    }
                    else {
                        if (romChanged && changedCpu == expected) throw new IllegalStateException("Go back to original before switching to rdram.");
                        Future<?> task = expected.submitCommand(() -> corruption.start(expected));
                        task.get();
                    }
                    changedCpu = Main.cpu; romChanged = rom;
                    activeData = rom ? null : corruption;
                    return corruption.changedBytes() + " bytes prepared; " + (rom ? "rom restarted." : "rdram applies when matching assets load.");
                }
            });
        } catch (Exception error) { fail(error); }
    }

    private void restore() {
        Cpu expected = Main.cpu;
        work(() -> {
            synchronized (Main.class) {
                verify(expected, false);
                if (changedCpu != expected) throw new IllegalStateException("This corruption session has ended.");
                if (romChanged || !expected.running) RomLifecycle.restartCorruptedRom(expected, RomLifecycle.originalRomImage());
                else expected.submitCommand(() -> Sm64DataCorruption.stop(expected)).get();
                changedCpu = null; romChanged = false; activeData = null;
                return "original data restored.";
            }
        });
    }
    private static void verify(Cpu expected, boolean requireRunning) {
        if (expected == null || expected != Main.cpu || Main.currentRomFile == null || requireRunning && !expected.running)
            throw new IllegalStateException("Open the supported ROM first.");
    }
    void refresh(boolean parentBusy) {
        boolean enabled = !busy && !parentBusy && Main.cpu != null && Main.cpu.running;
        apply.setEnabled(enabled);
        original.setEnabled(!busy && !parentBusy && changedCpu != null && changedCpu == Main.cpu && Main.currentRomFile != null);
        target.setEnabled(enabled); graphics.setEnabled(enabled); music.setEnabled(enabled); all.setEnabled(enabled);
        sequences.setEnabled(enabled && !all.isSelected());
        dataSeed.setEnabled(enabled); dataIntensity.setEnabled(enabled);
    }
    boolean busy() { return busy; }
    private void work(Callable<String> action) {
        if (busy) return;
        busy = true; status.setText("working..."); refreshParent.run();
        CompletableFuture.supplyAsync(() -> {
            try { return action.call(); }
            catch (Exception error) { throw new CompletionException(error); }
        }).whenComplete((message, error) -> SwingUtilities.invokeLater(() -> {
            busy = false;
            if (error == null) status.setText(message); else fail(error);
            refreshParent.run();
        }));
    }
    private void fail(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) error = error.getCause();
        status.setText("operation failed.");
        JOptionPane.showMessageDialog(this, error.getMessage(), "kernel time corruptor", JOptionPane.ERROR_MESSAGE);
    }
}
