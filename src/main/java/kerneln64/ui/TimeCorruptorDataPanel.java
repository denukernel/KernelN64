package kerneln64.ui;

import java.awt.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.concurrent.*;
import javax.swing.*;
import kerneln64.Main;
import kerneln64.cpu.Cpu;
import kerneln64.corruptor.Sm64DataCorruption;
import kerneln64.corruptor.Sm64InstrumentCorruption;
import kerneln64.corruptor.Sm64M64Corruption;
import kerneln64.corruptor.TimeCorruption;
import kerneln64.ui.TimeCorruptorDialog.Preview;

/** ROM asset controls and restart coordination. */
final class TimeCorruptorDataPanel extends JPanel {
    private record RestartResult(String message, Preview resumed) {}
    private final JComboBox<Sm64DataCorruption.Graphics> graphics = new JComboBox<>(Sm64DataCorruption.Graphics.values());
    private final EnumMap<Sm64M64Corruption.Mode, JCheckBox> music = new EnumMap<>(Sm64M64Corruption.Mode.class);
    private final JComboBox<Sm64InstrumentCorruption.Mode> instruments = new JComboBox<>(Sm64InstrumentCorruption.Mode.values());
    private final JComboBox<Sm64InstrumentCorruption.Instrument> replacement = new JComboBox<>();
    private final JLabel replacementLabel = new JLabel("replacement instrument");
    private final JCheckBox all = new JCheckBox("all music sequences", true);
    private final JList<String> sequences = new JList<>();
    private final JLabel status = new JLabel("apply and restart requires the supported 24 mb extended rom.");
    private final JButton apply = new JButton("apply and restart");
    private final JButton original = new JButton("go back to original");
    private final JSpinner seed;
    private final JSpinner intensity;
    private final JCheckBox lockSeed;
    private final TimeCorruptorDialog parent;
    private Cpu changedCpu;
    private boolean busy;
    private final JSpinner dataSeed;
    private final JSpinner dataIntensity;

    TimeCorruptorDataPanel(JSpinner seed, JSpinner intensity, JCheckBox lockSeed, TimeCorruptorDialog parent) {
        super(new BorderLayout(8, 8));
        this.seed = seed; this.intensity = intensity; this.lockSeed = lockSeed; this.parent = parent;
        dataSeed = new JSpinner(seed.getModel()); dataIntensity = new JSpinner(intensity.getModel());
        JCheckBox useSeed = new JCheckBox("use this seed"); useSeed.setModel(lockSeed.getModel());
        JPanel fields = new JPanel(new GridLayout(0, 2, 6, 8));
        fields.add(new JLabel("fast3d randomizer")); fields.add(graphics);
        fields.add(new JLabel("seed")); fields.add(TimeCorruptorLayout.toolbar(dataSeed, useSeed));
        fields.add(new JLabel("intensity (%)")); fields.add(dataIntensity);
        fields.add(new JLabel("instrument randomizer")); fields.add(instruments);
        fields.add(replacementLabel); fields.add(replacement);
        instruments.setToolTipText("Use the selected music sequences and intensity to shuffle or replace instrument slots.");
        replacement.setMaximumRowCount(14);
        instruments.addActionListener(event -> refreshReplacement());
        refreshReplacement();
        JPanel musicEffects = new JPanel(new GridLayout(0, 3, 8, 2));
        musicEffects.setBorder(BorderFactory.createTitledBorder("m64 effects"));
        for (var mode : Sm64M64Corruption.Mode.values()) {
            if (mode == Sm64M64Corruption.Mode.OFF) continue;
            JCheckBox check = new JCheckBox(mode.toString());
            if (mode == Sm64M64Corruption.Mode.FULL_REMIX)
                check.setToolTipText("scatter note pitches, start times and lengths, and jump ahead in eligible phrases at the original tempo");
            music.put(mode, check);
            musicEffects.add(check);
        }
        JPanel options = new JPanel(new BorderLayout(0, 8));
        options.add(fields, BorderLayout.NORTH);
        options.add(musicEffects, BorderLayout.SOUTH);
        add(options, BorderLayout.NORTH);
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
        graphics.setToolTipText("faceless mario flattens vertex uvs. tiny texture scale shrinks texture lookup through fast3d texture commands.");
        apply.addActionListener(event -> apply());
        original.addActionListener(event -> restore());
    }

    private void apply() {
        try {
            dataSeed.commitEdit(); dataIntensity.commitEdit();
            int chosenSeed = lockSeed.isSelected() ? (Integer) seed.getValue() : ThreadLocalRandom.current().nextInt();
            seed.setValue(chosenSeed);
            Set<Integer> selected = new TreeSet<>();
            if (all.isSelected()) for (int id = 1; id <= 34; id++) selected.add(id);
            else for (int index : sequences.getSelectedIndices()) selected.add(index + 1);
            var modes = EnumSet.noneOf(Sm64M64Corruption.Mode.class);
            music.forEach((mode, check) -> { if (check.isSelected()) modes.add(mode); });
            var instrumentMode = instruments.getItemAt(instruments.getSelectedIndex());
            if ((!modes.isEmpty() || instrumentMode != Sm64InstrumentCorruption.Mode.OFF) && selected.isEmpty())
                throw new IllegalArgumentException("Select at least one music sequence.");
            var settings = new Sm64DataCorruption.Settings((Sm64DataCorruption.Graphics) graphics.getSelectedItem(),
                    modes, selected, chosenSeed, (Integer) intensity.getValue(), instrumentMode,
                    (Sm64InstrumentCorruption.Instrument) replacement.getSelectedItem());
            Cpu expected = Main.cpu;
            Preview preview = parent.previewForRestart(expected);
            work(() -> {
                synchronized (Main.class) {
                    verify(expected, true);
                    byte[] clean = RomLifecycle.originalRomImage();
                    var corruption = new Sm64DataCorruption(clean, settings);
                    byte[] image = corruption.romImage(clean);
                    boolean carryPreview = preview != null && parent.previewIsActive(preview);
                    boolean freshAudio = corruption.instrumentSlotsChanged() > 0 || Sm64DataCorruption.activeInstrumentBanksChanged();
                    var previousRom = carryPreview ? Sm64DataCorruption.captureRestartSource(expected) : null;
                    RomLifecycle.restartCorruptedRom(expected, image);
                    Cpu restarted = Main.cpu;
                    changedCpu = restarted;
                    restarted.submitCommand(() -> corruption.startRomEffects(restarted)).get();
                    String result = "rom restarted with " + corruption.changedBytes() + " bytes changed";
                    if (corruption.remixedSequenceCount() > 0) {
                        result += "; full remix on " + corruption.remixedSequenceCount() + " sequences (section jumps on "
                                + corruption.sectionJumpSequenceCount() + ")";
                    }
                    if (corruption.instrumentSlotsChanged() > 0) {
                        result += "; " + corruption.instrumentSlotsChanged() + " instrument slots changed across "
                                + corruption.instrumentSequencesChanged() + " sequences";
                    }
                    return resumePreview(result + ".", carryPreview ? preview : null, previousRom, freshAudio);
                }
            });
        } catch (Exception error) { fail(error); }
    }

    private void restore() {
        Cpu expected = Main.cpu;
        Preview preview = parent.previewForRestart(expected);
        work(() -> {
            synchronized (Main.class) {
                verify(expected, false);
                if (changedCpu != expected) throw new IllegalStateException("This corruption session has ended.");
                boolean carryPreview = preview != null && parent.previewIsActive(preview);
                boolean freshAudio = Sm64DataCorruption.activeInstrumentBanksChanged();
                var previousRom = carryPreview ? Sm64DataCorruption.captureRestartSource(expected) : null;
                RomLifecycle.restoreOriginalRom(expected);
                changedCpu = null;
                return resumePreview("original rom restored.", carryPreview ? preview : null, previousRom, freshAudio);
            }
        });
    }

    private RestartResult resumePreview(String message, Preview preview, Sm64DataCorruption.RestartSource previousRom,
                                        boolean freshAudio)
            throws IOException {
        if (preview == null) return new RestartResult(message, null);
        if (freshAudio) return new RestartResult(message + " rdram preview ended for the audio bank restart.", null);
        try {
            return new RestartResult(message + " rdram preview resumed.",
                    parent.resumeAfterRomRestart(Main.cpu, preview, previousRom));
        } catch (Exception error) {
            Throwable cause = error;
            while ((cause instanceof ExecutionException || cause instanceof UncheckedIOException)
                    && cause.getCause() != null) cause = cause.getCause();
            throw new IOException(message + " the rdram preview could not resume.\n" + cause.getMessage(), cause);
        }
    }
    private static void verify(Cpu expected, boolean requireRunning) {
        if (expected == null || expected != Main.cpu || Main.currentRomFile == null || requireRunning && !expected.running)
            throw new IllegalStateException("Open the supported ROM first.");
    }
    void refresh(boolean parentBusy) {
        boolean enabled = !busy && !parentBusy && Main.cpu != null && Main.cpu.running;
        apply.setEnabled(enabled);
        original.setEnabled(!busy && !parentBusy && changedCpu != null && changedCpu == Main.cpu && Main.currentRomFile != null);
        graphics.setEnabled(enabled); all.setEnabled(enabled);
        boolean instrumentSupported = TimeCorruption.supportsSm64(RomLifecycle.originalRomHash());
        instruments.setEnabled(enabled && instrumentSupported);
        if (instrumentSupported && replacement.getItemCount() == 0 && Main.mem != null && Main.mem.rom != null) {
            replacement.setModel(new DefaultComboBoxModel<>(
                    Sm64InstrumentCorruption.instruments(Main.mem.rom).toArray(Sm64InstrumentCorruption.Instrument[]::new)));
        }
        refreshReplacement();
        music.values().forEach(check -> check.setEnabled(enabled));
        sequences.setEnabled(enabled && !all.isSelected());
        dataSeed.setEnabled(enabled); dataIntensity.setEnabled(enabled);
    }
    private void refreshReplacement() {
        boolean enabled = instruments.isEnabled() && instruments.getSelectedItem() == Sm64InstrumentCorruption.Mode.REPLACE;
        replacement.setEnabled(enabled);
        replacementLabel.setEnabled(enabled);
    }
    boolean busy() { return busy; }
    private void work(Callable<RestartResult> action) {
        if (busy) return;
        busy = true; status.setText("working..."); parent.refresh();
        CompletableFuture.supplyAsync(() -> {
            try { return action.call(); }
            catch (Exception error) { throw new CompletionException(error); }
        }).whenComplete((result, error) -> SwingUtilities.invokeLater(() -> {
            busy = false;
            if (error == null) {
                status.setText(result.message());
                parent.showResumedPreview(result.resumed());
            } else fail(error);
            parent.refresh();
        }));
    }
    private void fail(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException) && error.getCause() != null) error = error.getCause();
        status.setText("operation failed.");
        JOptionPane.showMessageDialog(this, error.getMessage(), "kernel time corruptor", JOptionPane.ERROR_MESSAGE);
    }
}
