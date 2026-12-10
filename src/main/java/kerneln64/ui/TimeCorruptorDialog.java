package kerneln64.ui;

import gln64j.GLN64jPlugin;
import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import kernel64gl.Kernel64GLPlugin;
import kerneln64.Main;
import kerneln64.corruptor.Sm64AudioDriverPatch;
import kerneln64.corruptor.Sm64DataCorruption;
import kerneln64.corruptor.TimeCorruption;
import kerneln64.corruptor.TimeCorruption.AsmDomain;
import kerneln64.corruptor.TimeCorruption.AsmMode;
import kerneln64.corruptor.TimeCorruption.Effect;
import kerneln64.corruptor.TimeCorruption.SoundMode;
import kerneln64.corruptor.TimeCorruptorStockpile;
import kerneln64.corruptor.TimeCorruptorStockpile.Entry;
import kerneln64.cpu.Cpu;
import kerneln64.scripting.LuaScripts;
import kerneln64.state.Rewind;
import kerneln64.state.SaveStates;
import kerneln64.state.StateSlots;
import kerneln64.ui.StateFileActions.Session;

final class TimeCorruptorDialog extends JDialog {
    private record Baseline(String label, byte[] bytes) {}
    record Preview(Session session, Entry entry, int startFrame) {}
    private record StockpileRow(Path path, String name, TimeCorruption recipe) {}

    private static TimeCorruptorDialog window;
    private final String scriptId = UUID.randomUUID().toString();
    private final EnumMap<Effect, JCheckBox> effects = new EnumMap<>(Effect.class);
    private final JSpinner seed = new JSpinner(new SpinnerNumberModel(1, Integer.MIN_VALUE, Integer.MAX_VALUE, 1));
    private final JCheckBox lockSeed = new JCheckBox("Use this seed");
    private final JComboBox<AsmDomain> asmDomain = new JComboBox<>(AsmDomain.values());
    private final JComboBox<AsmMode> asmMode = new JComboBox<>(AsmMode.values());
    private final JComboBox<SoundMode> soundMode = new JComboBox<>(SoundMode.values());
    private final JSpinner intensity = new JSpinner(new SpinnerNumberModel(35, 1, 100, 1));
    private final JSlider intensitySlider = new JSlider(1, 100, 35);
    private final DefaultListModel<Entry> stashModel = new DefaultListModel<>();
    private final JList<Entry> stashList = new JList<>(stashModel);
    private final StockpileTable stockpileModel = new StockpileTable();
    private final JTable stockpileTable = new JTable(stockpileModel);
    private final JList<Integer> slots = new JList<>();
    private final JCheckBox loadSlotOnClick = new JCheckBox("Load on selection");
    private final JLabel baselineLabel = new JLabel("No baseline selected");
    private final JLabel status = new JLabel("Save the current state or select an existing savestate.");
    private final JButton save = button("Save As…", this::saveBaseline);
    private final JButton open = button("Open File…", this::openBaseline);
    private final JButton saveSlot = button("Save Slot", this::saveSlot);
    private final JButton loadSlot = button("Load Slot", this::loadSlot);
    private final JButton stockpile = button("Import…", this::openEntry);
    private final JButton corrupt = button("Corrupt", this::corrupt);
    private final JButton intensify = button("Intensify", () -> rerunStash(false));
    private final JButton reroll = button("Reroll", () -> rerunStash(true));
    private final JButton replayStash = button("Replay", () -> replay(stashList.getSelectedValue()));
    private final JButton replayStockpile = button("Replay", () -> withStockpileEntry(this::replay));
    private final JButton restore = button("Restore Baseline", this::restoreBaseline);
    private final JButton keep = button("To Stockpile", this::keepEntry);
    private final JButton screenshot = button("Screenshot", this::saveScreenshot);
    private final JButton rename = button("Rename…", this::renameEntry);
    private final JButton remove = button("Remove", this::removeEntry);
    private final JButton viewScript = button("View Lua", () -> withStockpileEntry(this::viewLua));
    private final JButton clearHistory = button("Clear History", () -> stashModel.clear());
    private Baseline baseline;
    private Preview preview;
    private boolean busy;
    private final JTabbedPane tabs = new JTabbedPane();
    private final TimeCorruptorDataPanel dataPanel = new TimeCorruptorDataPanel(seed, intensity, lockSeed, this);

    static void showTool() {
        if (window == null) window = new TimeCorruptorDialog();
        window.refreshStockpile(null);
        window.refresh();
        window.setVisible(true);
        window.toFront();
    }

    private TimeCorruptorDialog() {
        super(Main.hMainWindow, "Kernel Time Corruptor", Dialog.ModalityType.MODELESS);
        setDefaultCloseOperation(HIDE_ON_CLOSE);
        ((JSpinner.DefaultEditor) intensity.getEditor()).getTextField().setColumns(3);
        ((JSpinner.DefaultEditor) seed.getEditor()).getTextField().setColumns(11);
        intensitySlider.addChangeListener(event -> intensity.setValue(intensitySlider.getValue()));
        intensity.addChangeListener(event -> intensitySlider.setValue((Integer) intensity.getValue()));
        lockSeed.addActionListener(event -> refresh());
        configureLists();
        tabs.addTab("RDRAM", TimeCorruptorLayout.workspace(toolsPanel(), statesPanel(), generatorPanel(), historyPanel(),
                stockpilePanel(), status));
        tabs.addTab("ROM mode", dataPanel);
        setContentPane(tabs);
        TimeCorruptorLayout.primary(corrupt);
        setMinimumSize(new Dimension(918, 604));
        addWindowFocusListener(new WindowAdapter() {
            @Override public void windowGainedFocus(WindowEvent event) { refresh(); }
        });
        pack();
        setLocationRelativeTo(Main.hMainWindow);
    }

    private JPanel generatorPanel() {
        JPanel toggles = new JPanel(new GridLayout(0, 1, 0, 1));
        for (Effect effect : Effect.values()) {
            var check = new JCheckBox(effect.label, effect == Effect.TEXTURES
                    || effect == Effect.TEXT && TimeCorruption.supportsSm64(TimeCorruption.activeRecipeHash()));
            effects.put(effect, check);
            toggles.add(check);
            if (effect == Effect.ASM || effect == Effect.SOUND_SEQUENCER) check.addActionListener(event -> refresh());
        }
        JPanel controls = new JPanel(new BorderLayout(3, 4));
        JPanel input = new JPanel(new BorderLayout());
        input.add(TimeCorruptorLayout.toolbar(new JLabel("Intensity"), intensity), BorderLayout.NORTH);
        intensitySlider.setMajorTickSpacing(25);
        intensitySlider.setMinorTickSpacing(5);
        intensitySlider.setPaintTicks(true);
        input.add(intensitySlider, BorderLayout.CENTER);
        JPanel seedInput = new JPanel(new BorderLayout(6, 0));
        seedInput.add(lockSeed, BorderLayout.WEST);
        seedInput.add(seed, BorderLayout.CENTER);
        input.add(seedInput, BorderLayout.SOUTH);
        controls.add(input, BorderLayout.NORTH);
        controls.add(toggles, BorderLayout.CENTER);
        JPanel range = new JPanel(new BorderLayout(5, 0));
        range.add(new JLabel("ASM range"), BorderLayout.WEST);
        range.add(asmDomain, BorderLayout.CENTER);
        asmDomain.setToolTipText("Intensity sets the number of verified instruction words selected in this VMD range.");
        JPanel mode = new JPanel(new BorderLayout(5, 0));
        mode.add(new JLabel("ASM mode"), BorderLayout.WEST);
        mode.add(asmMode, BorderLayout.CENTER);
        asmMode.setToolTipText("At 100%, NOP combines the camera, movement, animation, and other effects found in the scene sample.");
        JPanel sound = new JPanel(new BorderLayout(5, 0));
        sound.add(new JLabel("Sound mode"), BorderLayout.WEST);
        sound.add(soundMode, BorderLayout.CENTER);
        soundMode.setToolTipText("Use a guarded SM64 US audio driver byte patch with the current seed and intensity.");
        JPanel modes = new JPanel(new GridLayout(0, 1, 0, 4));
        modes.add(range);
        modes.add(mode);
        modes.add(sound);
        controls.add(modes, BorderLayout.SOUTH);
        return TimeCorruptorLayout.section("Generator", controls);
    }

    private JPanel toolsPanel() {
        JPanel controls = new JPanel(new BorderLayout(0, 5));
        controls.add(corrupt, BorderLayout.NORTH);
        JPanel actions = new JPanel(new GridLayout(0, 2, 5, 5));
        actions.add(reroll);
        actions.add(intensify);
        actions.add(screenshot);
        actions.add(button("View Game", () -> {
            setVisible(false);
            Main.hMainWindow.toFront();
            Main.hMainWindow.requestFocus();
        }));
        controls.add(actions, BorderLayout.CENTER);
        controls.add(restore, BorderLayout.SOUTH);
        return TimeCorruptorLayout.section("Corruption Tools", controls);
    }

    private JPanel statesPanel() {
        JPanel controls = new JPanel(new BorderLayout(0, 5));
        controls.add(baselineLabel, BorderLayout.NORTH);
        controls.add(new JScrollPane(slots), BorderLayout.CENTER);
        JPanel footer = new JPanel(new GridLayout(0, 1, 0, 3));
        footer.add(loadSlotOnClick);
        footer.add(buttonPair(loadSlot, saveSlot));
        footer.add(buttonPair(open, save));
        controls.add(footer, BorderLayout.SOUTH);
        return TimeCorruptorLayout.section("Savestates", controls);
    }

    private JPanel historyPanel() {
        JPanel content = new JPanel(new BorderLayout(0, 4));
        content.add(clearHistory, BorderLayout.NORTH);
        content.add(new JScrollPane(stashList), BorderLayout.CENTER);
        content.add(buttonPair(replayStash, keep), BorderLayout.SOUTH);
        return TimeCorruptorLayout.section("Stash History", content);
    }

    private JPanel stockpilePanel() {
        JPanel content = new JPanel(new BorderLayout(0, 4));
        content.add(TimeCorruptorLayout.toolbar(stockpile, replayStockpile, viewScript), BorderLayout.NORTH);
        content.add(new JScrollPane(stockpileTable), BorderLayout.CENTER);
        content.add(TimeCorruptorLayout.toolbar(rename, remove), BorderLayout.SOUTH);
        return TimeCorruptorLayout.section("Stockpile", content);
    }

    private static JPanel buttonPair(JButton first, JButton second) {
        JPanel pair = new JPanel(new GridLayout(1, 2, 4, 0));
        pair.add(first);
        pair.add(second);
        return pair;
    }

    private void configureLists() {
        stashList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        stashList.addListSelectionListener(event -> refresh());
        stockpileTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        stockpileTable.getSelectionModel().addListSelectionListener(event -> refresh());
        stockpileTable.setAutoCreateRowSorter(true);
        stockpileTable.setRowHeight(25);
        stockpileTable.setShowVerticalLines(false);
        stockpileTable.getColumnModel().getColumn(0).setPreferredWidth(210);
        stockpileTable.getColumnModel().getColumn(1).setPreferredWidth(132);
        stockpileTable.getColumnModel().getColumn(2).setPreferredWidth(101);
        stockpileTable.getColumnModel().getColumn(3).setPreferredWidth(66);
        slots.setListData(java.util.stream.IntStream.rangeClosed(1, StateSlots.COUNT).boxed().toArray(Integer[]::new));
        slots.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        slots.setSelectedIndex(0);
        slots.setFixedCellHeight(23);
        DefaultListCellRenderer slotRenderer = new DefaultListCellRenderer();
        slots.setCellRenderer((list, slot, index, selected, focus) ->
                slotRenderer.getListCellRendererComponent(list, "Slot " + slot, index, selected, focus));
        slots.addListSelectionListener(event -> {
            refresh();
            if (!event.getValueIsAdjusting() && loadSlotOnClick.isSelected() && loadSlot.isEnabled()) loadSlot();
        });
        DefaultListCellRenderer stashRenderer = new DefaultListCellRenderer();
        stashList.setCellRenderer((list, entry, index, selected, focus) -> {
            TimeCorruption recipe = entry.recipe();
            String name = "Seed " + recipe.seed() + "  ·  " + recipe.intensity() + "%  ·  "
                    + recipe.effects().size() + " effects";
            return stashRenderer.getListCellRendererComponent(list, name, index, selected, focus);
        });
        stockpileTable.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { showStockpileMenu(event); }
            @Override public void mouseReleased(MouseEvent event) { showStockpileMenu(event); }
        });
    }

    private void showStockpileMenu(MouseEvent event) {
        if (!event.isPopupTrigger() || busy) return;
        int index = stockpileTable.rowAtPoint(event.getPoint());
        if (index < 0) return;
        stockpileTable.setRowSelectionInterval(index, index);
        JPopupMenu menu = new JPopupMenu();
        JMenuItem lua = new JMenuItem("View Custom Lua");
        lua.addActionListener(action -> withStockpileEntry(this::viewLua));
        menu.add(lua);
        JMenuItem replay = new JMenuItem("Replay");
        replay.addActionListener(action -> withStockpileEntry(this::replay));
        replay.setEnabled(replayStockpile.isEnabled());
        menu.add(replay);
        menu.show(stockpileTable, event.getX(), event.getY());
    }

    void refresh() {
        var cpu = Main.cpu;
        boolean running = cpu != null && cpu.running && Main.currentRomHash != null;
        boolean hasPreview = preview != null && cpu == preview.session().cpu();
        boolean active = hasPreview && LuaScripts.previewRunning(cpu, scriptId);
        boolean available = running && !busy && !dataPanel.busy();
        dataPanel.refresh(busy);
        tabs.setEnabledAt(0, !dataPanel.busy());
        tabs.setEnabledAt(1, !busy);
        boolean sm64 = TimeCorruption.supportsSm64(TimeCorruption.activeRecipeHash());
        boolean graphics = running && supportsGraphics();
        effects.forEach((effect, check) -> {
            check.setEnabled(!busy);
            if (effect == Effect.SOUND_SEQUENCER) {
                boolean supported = running && Main.mem != null && Sm64AudioDriverPatch.supportsRom(Main.mem.rom);
                check.setEnabled(available && supported);
                check.setToolTipText(supported ? "Apply the matching SM64 US audio driver patch."
                        : "Requires the matching SM64 US audio driver.");
                return;
            }
            if (effect.needsSm64()) {
                String tip = switch (effect) {
                    case GODDARD -> "Deforms the animated head mesh on the title screen.";
                    case ASM -> "The seed selects verified 32-bit instruction words from the chosen RDRAM range.";
                    case BIRDS -> "Bend bird chirps and fly-away sounds with the current seed and intensity.";
                    case AMBIENT -> "Bend waterfalls, wind, water, and castle grounds ambience.";
                    case BIRD_SWAP -> "Replace bird calls with seeded sound effects from their original sound banks.";
                    case AMBIENT_SWAP -> "Replace ambient sounds with other looping sounds. Intensity controls how many sound types change.";
                    default -> null;
                };
                check.setToolTipText(sm64 ? tip : "Requires the supported SM64 US extended ROM.");
            }
            if (!effect.needsSm64())
                check.setToolTipText(graphics ? null : "Requires Kernel64GL or glN64j.");
        });
        save.setEnabled(available && !active);
        open.setEnabled(!busy);
        slots.setEnabled(!busy);
        loadSlotOnClick.setEnabled(!busy);
        saveSlot.setEnabled(available && !active && slots.getSelectedValue() != null);
        loadSlot.setEnabled(available && slots.getSelectedValue() != null);
        stockpile.setEnabled(!busy);
        corrupt.setEnabled(available && baseline != null);
        Entry selected = stashList.getSelectedValue();
        intensify.setEnabled(available && selected != null && selected.recipe().intensity() < 100);
        reroll.setEnabled(available && selected != null);
        replayStash.setEnabled(available && selected != null);
        StockpileRow stockpileSelection = selectedStockpile();
        boolean savedRecipe = stockpileSelection != null && stockpileSelection.recipe() != null;
        replayStockpile.setEnabled(available && savedRecipe);
        viewScript.setEnabled(!busy && savedRecipe);
        rename.setEnabled(!busy && stockpileSelection != null);
        remove.setEnabled(!busy && stockpileSelection != null);
        restore.setEnabled(available && hasPreview);
        screenshot.setEnabled(available && active);
        keep.setEnabled(!busy && selected != null);
        clearHistory.setEnabled(!busy && !stashModel.isEmpty());
        intensity.setEnabled(!busy);
        intensitySlider.setEnabled(!busy);
        lockSeed.setEnabled(!busy);
        seed.setEnabled(!busy && lockSeed.isSelected());
        asmDomain.setEnabled(!busy && effects.get(Effect.ASM).isSelected());
        asmMode.setEnabled(asmDomain.isEnabled());
        soundMode.setEnabled(!busy && effects.get(Effect.SOUND_SEQUENCER).isSelected());
    }

    private static boolean supportsGraphics() {
        return Main.video != null && (Main.video.gfxPlugin instanceof Kernel64GLPlugin
                || Main.video.gfxPlugin instanceof GLN64jPlugin);
    }

    private void saveBaseline() {
        Session session = currentSession();
        if (session == null) return;
        Path file = choose(Path.of(Main.AUTO_SAVE_DIR), "Save Baseline", "j64state", "baseline", true);
        if (file == null) return;
        saveBaseline(session, file, file.getFileName().toString());
    }

    private void saveBaseline(Session session, Path file, String name) {
        startTask(() -> onCpu(session, () -> {
            if (LuaScripts.previewRunning(session.cpu(), scriptId))
                throw new IOException("Restore the baseline before saving a new one.");
            SaveStates.save(file);
            return new Baseline(name, TimeCorruptorStockpile.readBaseline(file));
        }), selected -> selectBaseline(selected, "Baseline saved. Choose effects and click Corrupt."));
    }

    private void saveSlot() {
        Session session = currentSession();
        Integer slot = slots.getSelectedValue();
        if (session == null || slot == null) return;
        try {
            session.verify();
            Path file = StateSlots.current().path(slot);
            if (Files.exists(file) && JOptionPane.showConfirmDialog(this, "Replace slot " + slot + "?",
                    "Save Slot", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return;
            saveBaseline(session, file, "Slot " + slot);
        } catch (IOException error) { showError(error); }
    }

    private void loadSlot() {
        Session session = currentSession();
        Integer slot = slots.getSelectedValue();
        if (session == null || slot == null) return;
        startTask(() -> onCpu(session, () -> {
            Path file = StateSlots.current().path(slot);
            String originalHash = TimeCorruption.activeRecipeHash();
            if (!Files.isRegularFile(file) && !session.hash().equals(originalHash)
                    && Sm64DataCorruption.canRestoreOriginalBaseline(originalHash)) {
                file = new StateSlots(Path.of(Main.AUTO_SAVE_DIR), session.rom(), originalHash).path(slot);
            }
            if (!Files.isRegularFile(file)) throw new IOException("Slot " + slot + " is empty.");
            byte[] state = TimeCorruptorStockpile.readBaseline(file);
            restoreState(state);
            LuaScripts.stopPreview(session.cpu(), scriptId);
            return new Baseline("Slot " + slot, state);
        }), selected -> {
            preview = null;
            selectBaseline(selected, "Slot restored. Choose effects and click Corrupt.");
        });
    }

    private void openBaseline() {
        Path file = choose(Path.of(Main.AUTO_SAVE_DIR), "Use Savestate", "j64state", "", false);
        if (file == null) return;
        startTask(() -> new Baseline(file.getFileName().toString(), TimeCorruptorStockpile.readBaseline(file)),
                selected -> selectBaseline(selected, "Savestate selected. Choose effects and click Corrupt."));
    }

    private void openEntry() {
        Path file = choose(TimeCorruptorStockpile.DIRECTORY, "Import Stockpile Entry", "ktc", "", false);
        if (file == null) return;
        record Import(Path path, Entry entry) {}
        startTask(() -> {
            Entry entry = TimeCorruptorStockpile.open(file);
            Path directory = TimeCorruptorStockpile.DIRECTORY.toAbsolutePath().normalize();
            Path selected = directory.equals(file.normalize().getParent()) ? file : TimeCorruptorStockpile.keep(entry);
            return new Import(selected, entry);
        }, imported -> {
            Entry entry = imported.entry();
            refreshStockpile(imported.path());
            loadRecipe(entry);
            selectBaseline(new Baseline(file.getFileName().toString(), entry.baseline()),
                    "Entry loaded. Replay it from the stockpile or use its baseline for a fresh seed.");
        });
    }

    private void refreshStockpile(Path selected) {
        if (busy) return;
        StockpileRow current = selectedStockpile();
        Path selection = selected != null ? selected.toAbsolutePath().normalize() : current == null ? null : current.path();
        try {
            var rows = new ArrayList<StockpileRow>();
            for (Path path : TimeCorruptorStockpile.entries()) {
                Path absolute = path.toAbsolutePath().normalize();
                TimeCorruption recipe = null;
                try { recipe = TimeCorruptorStockpile.recipe(absolute); }
                catch (IOException ignored) { /* Keep an invalid entry visible for removal. */ }
                rows.add(new StockpileRow(absolute, itemName(absolute), recipe));
            }
            stockpileModel.replace(rows);
            if (selection != null) {
                for (int i = 0; i < rows.size(); i++) {
                    if (!selection.equals(rows.get(i).path())) continue;
                    int view = stockpileTable.convertRowIndexToView(i);
                    stockpileTable.setRowSelectionInterval(view, view);
                    stockpileTable.scrollRectToVisible(stockpileTable.getCellRect(view, 0, true));
                    break;
                }
            }
        } catch (IOException error) { showError(error); }
    }

    private static String itemName(Path entry) {
        return entry.getFileName().toString().replaceFirst("(-[0-9a-f-]{36})?\\.ktc$", "");
    }

    private StockpileRow selectedStockpile() {
        int view = stockpileTable.getSelectedRow();
        if (view < 0 || view >= stockpileTable.getRowCount()) return null;
        int model = stockpileTable.convertRowIndexToModel(view);
        return model < stockpileModel.getRowCount() ? stockpileModel.rows.get(model) : null;
    }

    private void withStockpileEntry(Consumer<Entry> action) {
        StockpileRow selected = selectedStockpile();
        if (selected != null && selected.recipe() != null) {
            startTask(() -> TimeCorruptorStockpile.open(selected.path()), action);
        }
    }

    private void renameEntry() {
        StockpileRow selected = selectedStockpile();
        if (selected == null) return;
        String value = JOptionPane.showInputDialog(this, "Stockpile item name", selected.name());
        if (value == null) return;
        String name = value.strip();
        if (name.isEmpty() || name.length() > 80 || name.matches(".*[\\\\/:*?\"<>|].*")
                || name.codePoints().anyMatch(Character::isISOControl) || name.endsWith(".")) {
            showError(new IllegalArgumentException("Use a file name of up to 80 characters."));
            return;
        }
        Path destination = selected.path().resolveSibling(name + ".ktc");
        if (destination.equals(selected.path())) return;
        startTask(() -> Files.move(selected.path(), destination), saved -> {
            refreshStockpile(saved);
            status.setText("Stockpile item renamed.");
        });
    }

    private void removeEntry() {
        StockpileRow selected = selectedStockpile();
        if (selected == null) return;
        if (JOptionPane.showConfirmDialog(this, "Remove " + selected.name() + " from the stockpile?",
                "Remove Item", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return;
        startTask(() -> Files.deleteIfExists(selected.path()), ignored -> {
            refreshStockpile(null);
            status.setText("Stockpile item removed.");
        });
    }

    private void loadRecipe(Entry entry) {
        TimeCorruption recipe = entry.recipe();
        seed.setValue(recipe.seed());
        intensity.setValue(recipe.intensity());
        effects.forEach((effect, check) -> check.setSelected(recipe.effects().contains(effect)));
        asmDomain.setSelectedItem(recipe.asmDomain());
        asmMode.setSelectedItem(recipe.asmMode());
        soundMode.setSelectedItem(recipe.soundMode());
    }

    private void selectBaseline(Baseline selected, String message) {
        baseline = selected;
        String label = selected.label();
        baselineLabel.setText(label.length() > 48 ? label.substring(0, 45) + "…" : label);
        baselineLabel.setToolTipText(label);
        status.setText(message);
    }

    private void corrupt() {
        Session session = currentSession();
        if (session == null || baseline == null) return;
        try {
            intensity.commitEdit();
            int amount = (Integer) intensity.getValue();
            EnumSet<Effect> selected = EnumSet.noneOf(Effect.class);
            effects.forEach((effect, check) -> {
                if (check.isSelected()) selected.add(effect);
            });
            if (selected.isEmpty()) throw new IllegalArgumentException("Select at least one supported effect.");
            if (lockSeed.isSelected()) seed.commitEdit();
            int previous = (Integer) seed.getValue();
            int chosenSeed = lockSeed.isSelected() ? previous : newSeed(previous);
            AsmDomain domain = (AsmDomain) asmDomain.getSelectedItem();
            AsmMode mode = selected.contains(Effect.ASM) ? (AsmMode) asmMode.getSelectedItem() : AsmMode.RANDOM;
            SoundMode sound = selected.contains(Effect.SOUND_SEQUENCER)
                    ? (SoundMode) soundMode.getSelectedItem() : SoundMode.NOTE_SCRAMBLE;
            var recipe = new TimeCorruption(TimeCorruption.activeRecipeHash(), chosenSeed, amount, selected,
                    TimeCorruption.CURRENT_VERSION, domain, mode, sound);
            runPreview(session, new Entry(recipe, baseline.bytes()), true, false);
        } catch (ParseException error) {
            showError(new IllegalArgumentException("Enter a valid seed and intensity."));
        } catch (IllegalArgumentException error) {
            showError(error);
        }
    }

    private static int newSeed(int previous) {
        int next = ThreadLocalRandom.current().nextInt();
        return next == previous ? next ^ Integer.MIN_VALUE : next;
    }

    private void rerunStash(boolean rerollSeed) {
        Entry selected = stashList.getSelectedValue();
        if (selected == null) return;
        TimeCorruption original = selected.recipe();
        int nextSeed = rerollSeed ? newSeed(original.seed()) : original.seed();
        int nextIntensity = rerollSeed ? original.intensity() : Math.min(100, original.intensity() + 10);
        int version = rerollSeed && (original.effects().contains(Effect.ASM)
                || original.effects().contains(Effect.SOUND_SEQUENCER))
                ? TimeCorruption.CURRENT_VERSION : original.version();
        var recipe = new TimeCorruption(original.romHash(), nextSeed, nextIntensity, original.effects(), version,
                original.asmDomain(), original.asmMode(), original.soundMode());
        Session session = currentSession();
        if (session != null) runPreview(session, new Entry(recipe, selected.baseline()), true, true);
    }

    private void replay(Entry entry) {
        if (entry == null) return;
        Session session = currentSession();
        if (session != null) runPreview(session, entry, !stashModel.contains(entry), true);
    }

    private void runPreview(Session session, Entry entry, boolean addToStash, boolean useEntryBaseline) {
        TimeCorruption recipe = entry.recipe();
        if (!recipe.romHash().equals(session.hash()) && !recipe.romHash().equals(TimeCorruption.activeRecipeHash())) {
            showError(new IllegalArgumentException("Open the ROM that matches this entry."));
            return;
        }
        startTask(() -> onCpu(session, () -> launchPreview(session, entry, null)), result -> {
            preview = result;
            loadRecipe(entry);
            if (addToStash) addToStash(entry);
            stashList.setSelectedValue(entry, true);
            if (useEntryBaseline) {
                selectBaseline(new Baseline("Baseline from seed " + recipe.seed(), entry.baseline()),
                        "Entry baseline selected.");
            }
            String message = session.cpu().isPaused() ? "Preview loaded. Resume emulation to see the result."
                    : "Preview playing. Select a stash entry to replay, intensify, or keep.";
            var snapshot = LuaScripts.script(scriptId);
            if (snapshot != null && recipe.version() >= TimeCorruption.VMD_VERSION && recipe.effects().contains(Effect.ASM)) {
                String report = vmdReport(snapshot);
                if (!report.isEmpty()) message = report
                        + (session.cpu().isPaused() ? " · Resume to see the preview." : "");
            }
            status.setText(message);
            if (message.contains("sampling instructions")) watchSceneSample(result);
        });
    }

    Preview previewForRestart(Cpu expected) {
        Preview candidate = preview;
        return candidate != null && candidate.session().cpu() == expected && previewIsActive(candidate) ? candidate : null;
    }

    boolean previewIsActive(Preview candidate) {
        return LuaScripts.previewRunning(candidate.session().cpu(), scriptId);
    }

    Preview resumeAfterRomRestart(Cpu cpu, Preview previous, Sm64DataCorruption.RestartSource previousRom) throws Exception {
        Session session = currentSession();
        if (session == null || session.cpu() != cpu) throw new IOException("The active ROM changed.");
        Entry entry = previous.entry();
        TimeCorruption recipe = entry.recipe();
        String originalHash = TimeCorruption.activeRecipeHash();
        if (!recipe.romHash().equals(session.hash()) && !recipe.romHash().equals(originalHash)) {
            // Entries made before combo support could identify the outgoing patched image.
            recipe = new TimeCorruption(originalHash, recipe.seed(), recipe.intensity(), recipe.effects(),
                    recipe.version(), recipe.asmDomain(), recipe.asmMode(), recipe.soundMode());
            entry = new Entry(recipe, entry.baseline());
        }
        Entry resumedEntry = entry;
        return onCpu(session, () -> launchPreview(session, resumedEntry, previousRom));
    }

    void showResumedPreview(Preview resumed) {
        if (resumed == null) return;
        preview = resumed;
        Entry entry = resumed.entry();
        if (!stashModel.contains(entry)) addToStash(entry);
        stashList.setSelectedValue(entry, true);
        selectBaseline(new Baseline("Baseline from seed " + entry.recipe().seed(), entry.baseline()),
                "RDRAM preview resumed with seed " + entry.recipe().seed() + ".");
        var snapshot = LuaScripts.script(scriptId);
        if (snapshot != null && snapshot.output().contains("sampling instructions")) {
            status.setText(vmdReport(snapshot));
            watchSceneSample(resumed);
        }
    }

    private Preview launchPreview(Session session, Entry entry, Sm64DataCorruption.RestartSource previousRom)
            throws IOException {
        TimeCorruption recipe = entry.recipe();
        if (recipe.needsOpenGl() && !supportsGraphics())
            throw new IOException("This recipe uses texture effects that require Kernel64GL or glN64j.");
        var script = new LuaScripts.Script(scriptId, "Kernel Time Corruptor Preview", recipe.luaSource());
        byte[][] baseline = {entry.baseline()};
        LuaScripts.startPreview(session.cpu(), script, () -> {
            try {
                if (SaveStates.restoreCorruptionBaselineAfterRestart(baseline[0], previousRom))
                    baseline[0] = SaveStates.capture();
                Rewind.clear();
            } catch (IOException error) { throw new UncheckedIOException(error); }
        });
        Entry resumed = baseline[0] == entry.baseline() ? entry : new Entry(recipe, baseline[0]);
        return new Preview(session, resumed, Main.video.currentFrame);
    }

    private static String vmdReport(LuaScripts.ScriptSnapshot snapshot) {
        String prefix = "vmd asm: ";
        return snapshot.output().lines().filter(line -> line.startsWith(prefix))
                .reduce((previous, latest) -> latest).map(line -> "VMD ASM · " + line.substring(prefix.length()))
                .orElse("");
    }

    private void watchSceneSample(Preview result) {
        Timer timer = new Timer(125, event -> {
            Timer source = (Timer) event.getSource();
            if (preview != result || !isShowing() || !status.getText().contains("sampling instructions")) {
                source.stop();
                return;
            }
            var snapshot = LuaScripts.script(scriptId);
            if (!LuaScripts.previewRunning(result.session().cpu(), scriptId)) {
                status.setText("Scene sampling ended before the preview finished.");
                source.stop();
            } else if (snapshot != null) {
                String report = vmdReport(snapshot);
                if (!report.isEmpty() && !report.contains("sampling instructions")) {
                    status.setText(report);
                    source.stop();
                }
            }
        });
        timer.start();
    }

    private void addToStash(Entry entry) {
        stashModel.add(0, entry);
        var states = new IdentityHashMap<byte[], Boolean>();
        long total = 0;
        for (int i = 0; i < stashModel.size(); i++) {
            byte[] bytes = stashModel.get(i).baseline();
            if (states.put(bytes, Boolean.TRUE) == null) total += bytes.length;
            if (i > 0 && (i >= 32 || total > 128L * 1024 * 1024)) {
                stashModel.removeRange(i, stashModel.size() - 1);
                break;
            }
        }
    }

    private void restoreBaseline() {
        Preview result = preview;
        if (result == null) return;
        startTask(() -> onCpu(result.session(), () -> {
            restoreState(result.entry().baseline());
            LuaScripts.stopPreview(result.session().cpu(), scriptId);
            return null;
        }), ignored -> status.setText(Sm64DataCorruption.canRestoreOriginalBaseline(TimeCorruption.activeRecipeHash())
                ? "RDRAM baseline restored. ROM mode is still active."
                : "Clean baseline restored. The result remains in stash history."));
    }

    private static void restoreState(byte[] baseline) throws IOException {
        SaveStates.restoreCorruptionBaseline(baseline);
        Rewind.clear();
    }

    private void keepEntry() {
        Entry entry = stashList.getSelectedValue();
        if (entry == null) return;
        startTask(() -> TimeCorruptorStockpile.keep(entry), file -> {
            refreshStockpile(file);
            status.setText("Entry saved. Right-click it in the stockpile to view its Lua.");
        });
    }

    private void viewLua(Entry entry) {
        TimeCorruption recipe = entry.recipe();
        JTextArea source = new JTextArea(recipe.luaSource(), 26, 85);
        source.setEditable(false);
        source.setFont(new Font(Font.MONOSPACED, Font.PLAIN, source.getFont().getSize()));
        source.setCaretPosition(0);
        JDialog viewer = new JDialog(this, "Custom Lua · seed " + recipe.seed(), Dialog.ModalityType.MODELESS);
        viewer.setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel content = new JPanel(new BorderLayout(0, 6));
        content.add(new JScrollPane(source), BorderLayout.CENTER);
        content.add(row(button("Copy Lua", () -> {
            source.selectAll();
            source.copy();
        }), button("Close", viewer::dispose)), BorderLayout.SOUTH);
        viewer.setContentPane(content);
        viewer.pack();
        viewer.setLocationRelativeTo(this);
        viewer.setVisible(true);
        status.setText("Custom Lua opened for seed " + recipe.seed() + ".");
    }

    private void saveScreenshot() {
        Preview result = preview;
        if (result == null) return;
        startTask(() -> onCpu(result.session(), () -> {
            if (!LuaScripts.previewRunning(result.session().cpu(), scriptId))
                throw new IOException("Run the corruption preview first.");
            if (Main.video.currentFrame - result.startFrame() < 4)
                throw new IOException("Resume emulation and wait for the preview to render.");
            BufferedImage frame = Screenshots.currentFrame();
            if (frame == null) throw new IOException("No rendered frame is available.");
            return frame;
        }), frame -> {
            Path file = choose(Path.of("Screenshots"), "Save Screenshot", "png",
                    "time-corruption-" + result.entry().recipe().seed(), true);
            if (file != null) startTask(() -> {
                try (var out = Files.newOutputStream(file)) {
                    if (!ImageIO.write(frame, "png", out)) throw new IOException("PNG encoder unavailable.");
                }
                return file;
            }, saved -> status.setText("Preview screenshot saved."));
        });
    }

    private Session currentSession() {
        var cpu = Main.cpu;
        var rom = Main.currentRomFile;
        var hash = Main.currentRomHash;
        if (cpu != null && cpu.running && rom != null && hash != null) return new Session(cpu, rom, hash);
        showError(new IllegalStateException("Open a ROM first."));
        return null;
    }

    private Path choose(Path directory, String title, String extension, String suggestion, boolean writing) {
        String key = "chooser.time-corruptor." + extension;
        Path location = FileChooserFolders.directory(key, directory.toFile()).toPath();
        if (!Files.isDirectory(location)) {
            if (writing) {
                try { Files.createDirectories(location); }
                catch (IOException error) { showError(error); return null; }
            } else location = Path.of(".").toAbsolutePath();
        }
        JFileChooser chooser = new NativeFileChooser(location.toFile());
        FileChooserFolders.rememberOnApproval(chooser, key);
        chooser.setDialogTitle(title);
        chooser.setFileFilter(new FileNameExtensionFilter(extension.toUpperCase(Locale.ROOT) + " files", extension));
        chooser.setAcceptAllFileFilterUsed(false);
        if (writing) chooser.setSelectedFile(chooser.getCurrentDirectory().toPath().resolve(suggestion + "." + extension).toFile());
        int answer = writing ? chooser.showSaveDialog(this) : chooser.showOpenDialog(this);
        if (answer != JFileChooser.APPROVE_OPTION) return null;
        Path file = chooser.getSelectedFile().toPath().toAbsolutePath();
        if (!writing) return file;
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith("." + extension))
            file = file.resolveSibling(file.getFileName() + "." + extension);
        if (Files.exists(file) && JOptionPane.showConfirmDialog(this, "Replace " + file.getFileName() + "?",
                title, JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return null;
        return file;
    }

    private static <T> T onCpu(Session session, Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(() -> {
            session.verify();
            return action.call();
        });
        session.cpu().submitCommand(task).get();
        return task.get();
    }

    private <T> void startTask(Callable<T> work, Consumer<T> success) {
        busy = true;
        status.setText("Working…");
        refresh();
        CompletableFuture.supplyAsync(() -> {
            try { return work.call(); }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new CompletionException(error);
            } catch (Exception error) { throw new CompletionException(error); }
        }).whenComplete((result, error) -> SwingUtilities.invokeLater(() -> {
            busy = false;
            if (error == null) success.accept(result);
            else showError(error);
            refresh();
        }));
    }

    private void showError(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException
                || error instanceof UncheckedIOException) && error.getCause() != null) error = error.getCause();
        status.setText("Operation failed.");
        String message = error.getMessage();
        JOptionPane.showMessageDialog(this, message == null ? error.toString() : message,
                "Kernel Time Corruptor", JOptionPane.ERROR_MESSAGE);
    }

    private static JButton button(String label, Runnable action) {
        JButton button = new JButton(label);
        button.addActionListener(event -> action.run());
        return button;
    }

    private static JPanel row(java.awt.Component... components) {
        JPanel panel = new JPanel();
        for (var component : components) panel.add(component);
        return panel;
    }

    private static final class StockpileTable extends AbstractTableModel {
        private static final String[] COLUMNS = {"Item", "Game", "Seed", "Strength"};
        private List<StockpileRow> rows = List.of();

        void replace(List<StockpileRow> entries) {
            rows = List.copyOf(entries);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int column) { return COLUMNS[column]; }
        @Override public Class<?> getColumnClass(int column) { return column >= 2 ? Integer.class : String.class; }

        @Override public Object getValueAt(int row, int column) {
            StockpileRow entry = rows.get(row);
            if (column == 0) return entry.name();
            TimeCorruption recipe = entry.recipe();
            if (recipe == null) return column == 1 ? "Unavailable" : null;
            if (column == 1) return TimeCorruption.supportsSm64(recipe.romHash())
                    ? "SM64 US Extended" : recipe.romHash().substring(0, 12);
            return column == 2 ? recipe.seed() : recipe.intensity();
        }
    }
}
