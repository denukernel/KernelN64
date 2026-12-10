package kerneln64.ui;
import kerneln64.hardware.Audio;
import kerneln64.cpu.Cpu;
import kerneln64.debugger.trace.Debug;
import kerneln64.debugger.DebuggerDialog;
import kerneln64.debugger.KernelThreadDialog;
import kerneln64.memory.Memory;
import kerneln64.debugger.MemorySearchDialog;
import kerneln64.cpu.Registers;
import kerneln64.state.Rewind;
import kerneln64.state.StateSlots;
import kerneln64.Main;


import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.io.File;
import java.util.List;

import javax.swing.*;
import javax.swing.event.MenuEvent;


import java.awt.*;

public class MenuBar extends JMenuBar {
    private StateSlotMenu stateSlots;
    private JMenuItem pauseEmulation, stepEmulation, endEmulation;
    private JMenuItem cheatCodes, gameSharkButton;
    private boolean ending;
    private WindowsMenuBar windowsMenu;
    private JMenu recentRomsMenu, recordingMenu, settingsMenu;
    private List<File> nativeRecentRoms = List.of();
    private Cpu nativeSlotCpu;

    void refreshEmulationControls() {
        if (pauseEmulation == null) return;
        boolean running = Main.cpu != null && Main.cpu.running && !ending;
        pauseEmulation.setEnabled(running); endEmulation.setEnabled(running);
        stepEmulation.setEnabled(running && EmulationControl.canStep());
        pauseEmulation.setText(EmulationControl.paused() ? "Resume Emulation" : "Pause Emulation");
        boolean cheatsAvailable=running && Main.cheats.isEnabled();
        if(cheatCodes!=null)cheatCodes.setEnabled(cheatsAvailable);
        if(gameSharkButton!=null)gameSharkButton.setEnabled(cheatsAvailable);
        refreshNativeContents();
    }

    public MenuBar() {
        setBorderPainted(false);
        add(createFileMenu());
        add(createEmulationMenu());
        add(createSettingsMenu());
        add(createDebugMenu());
        add(createToolsMenu());
        add(createPluginMenu());
        add(createHelpMenu());

        add(Box.createHorizontalGlue()); 
        refreshEmulationControls();
    }

    static void install(JFrame frame) {
        MenuBar menu = new MenuBar();
        frame.setJMenuBar(menu);
        menu.setWindowsStyle(Appearance.windowsStyle());
    }

    void setWindowsStyle(boolean enabled) {
        if (enabled == (windowsMenu != null)) return;
        JFrame frame = Main.hMainWindow;
        MenuSelectionManager.defaultManager().clearSelectedPath();
        if (enabled) {
            refreshRecentRoms();
            nativeRecentRoms = Main.recentRoms.files();
            nativeSlotCpu = stateSlotCpu();
            stateSlots.refresh();
            refreshMenu(settingsMenu);
            refreshMenu(recordingMenu);
            windowsMenu = new WindowsMenuBar(this);
            frame.setMenuBar(windowsMenu);
            setVisible(false);
        } else {
            frame.setMenuBar(null);
            windowsMenu.close();
            windowsMenu = null;
            nativeSlotCpu = null;
            setVisible(true);
        }
        frame.getRootPane().revalidate();
        frame.repaint();
    }

    boolean dispatchNativeShortcut(KeyEvent event) {
        return windowsMenu != null && windowsMenu.dispatchShortcut(event);
    }

    void refreshNativeContents() {
        if (windowsMenu == null) return;
        List<File> recent = Main.recentRoms.files();
        if (!recent.equals(nativeRecentRoms)) {
            nativeRecentRoms = recent;
            refreshRecentRoms();
        }
        Cpu slotCpu = stateSlotCpu();
        if (slotCpu != nativeSlotCpu) {
            nativeSlotCpu = slotCpu;
            stateSlots.refresh();
        }
        refreshMenu(settingsMenu);
        refreshMenu(recordingMenu);
    }

    private static Cpu stateSlotCpu() {
        Cpu cpu = Main.cpu;
        return Main.currentRomFile != null && cpu != null && cpu.running ? cpu : null;
    }

    private static void refreshMenu(JMenu menu) {
        MenuEvent event = new MenuEvent(menu);
        for (var listener : menu.getMenuListeners()) listener.menuSelected(event);
    }

    private JMenu createHelpMenu() {
        JMenu help = new JMenu("Help");
        JMenuItem about = new JMenuItem("About KernelN64 3.0...");
        about.addActionListener(e -> JOptionPane.showMessageDialog(Main.hMainWindow,
                "KernelN64 3.0\nJava Nintendo 64 emulator\nDevelopment preview\n\n"
                + "Third-party credits and licenses are included in\nTHIRD-PARTY-NOTICES.md and the licenses folder.",
                "About KernelN64 3.0", JOptionPane.INFORMATION_MESSAGE));
        help.add(about);
        return help;
    }
    private JMenu createPluginMenu() {
        JMenu plugins = new JMenu("Plugins");

        String[] labels = { "Configure Graphics Plugin...", "Configure Audio Plugin...", "Configure Controller Plugin..." };
        int[] keys = { KeyEvent.VK_V, KeyEvent.VK_U, KeyEvent.VK_X };
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            JMenuItem item = new JMenuItem(labels[i]);
            item.setAccelerator(KeyStroke.getKeyStroke(keys[i], ActionEvent.CTRL_MASK));
            item.addActionListener(e -> PluginSettings.configure(index));
            plugins.add(item);
        }
        plugins.addSeparator();
        JMenuItem select = new JMenuItem("Select Plugins...");
        select.addActionListener(e -> SettingsDialog.show("Plugins"));
        plugins.add(select);

        return plugins;
    }

    private JMenu createFileMenu() {
        JMenu file = new JMenu("File");

        JMenuItem openRom = new JMenuItem("Open ROM...");
        openRom.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_O, ActionEvent.CTRL_MASK));
        openRom.addActionListener(e -> {
            JFileChooser chooser = FileChooserFolders.create(FileChooserFolders.ROM, new java.io.File("."));
            chooser.setDialogTitle("Open ROM");
            chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Nintendo 64 ROMs (*.z64, *.n64, *.v64, *.bin)", "z64", "n64", "v64", "bin"));
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) openRom(chooser.getSelectedFile());
        });

        JMenuItem exit = new JMenuItem("Exit");
        exit.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_Q, ActionEvent.CTRL_MASK));
        exit.addActionListener(e -> Main.exit("Goodbye"));

        file.add(openRom);
        recentRomsMenu = new JMenu("Recent ROMs");
        recentRomsMenu.addMenuListener(new javax.swing.event.MenuListener() {
            public void menuSelected(javax.swing.event.MenuEvent e) {
                refreshRecentRoms();
            }
            public void menuDeselected(javax.swing.event.MenuEvent e) {}
            public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        file.add(recentRomsMenu);
        file.addSeparator();
        JMenuItem saveState = new JMenuItem("Save State");
        saveState.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0));
        saveState.addActionListener(e -> stateAction(false));
        JMenuItem loadState = new JMenuItem("Load State");
        loadState.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F7, 0));
        loadState.addActionListener(e -> stateAction(true));
        JMenuItem screenshot = new JMenuItem("Capture Screenshot");
        screenshot.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F12, 0));
        screenshot.addActionListener(e -> Screenshots.request());
        file.add(screenshot);
        recordingMenu = GameRecorder.menu();
        file.add(recordingMenu);
        file.add(saveState);
        file.add(loadState);
        stateSlots=new StateSlotMenu(this,saveState,loadState);file.add(stateSlots.menu);
        JMenuItem saveAs=new JMenuItem("Save State As...");
        saveAs.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F5,ActionEvent.CTRL_MASK));
        saveAs.addActionListener(e->StateFileActions.choose(this,false,true,stateSlots::refresh));
        JMenuItem loadFrom=new JMenuItem("Load State From...");
        loadFrom.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F7,ActionEvent.CTRL_MASK));
        loadFrom.addActionListener(e->StateFileActions.choose(this,true,true,stateSlots::refresh));
        file.add(saveAs);file.add(loadFrom);
        file.addMenuListener(new javax.swing.event.MenuListener(){
            public void menuSelected(javax.swing.event.MenuEvent e){stateSlots.refresh();}
            public void menuDeselected(javax.swing.event.MenuEvent e){}
            public void menuCanceled(javax.swing.event.MenuEvent e){}
        });
        file.addSeparator();
        file.add(exit);

        return file;
    }

    private void refreshRecentRoms() {
        recentRomsMenu.removeAll();
        List<File> files = Main.recentRoms.files();
        int index = 1;
        for (File rom : files) {
            JMenuItem item = new JMenuItem(index++ + "  " + rom.getName());
            item.setToolTipText(rom.getPath());
            item.addActionListener(event -> openRom(rom));
            recentRomsMenu.add(item);
        }
        if (files.isEmpty()) {
            JMenuItem empty = new JMenuItem("No recent ROMs");
            empty.setEnabled(false);
            recentRomsMenu.add(empty);
        } else {
            recentRomsMenu.addSeparator();
            JMenuItem clear = new JMenuItem("Clear List");
            clear.addActionListener(event -> {
                Main.recentRoms.clear();
                Main.saveConfig();
                refreshNativeContents();
            });
            recentRomsMenu.add(clear);
        }
    }

    private JMenu createEmulationMenu() {
        JMenu emulation = new JMenu("Emulation");
        JMenuItem pause = new JMenuItem("Pause Emulation");
        pauseEmulation = pause;
        pause.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F2, 0));
        pause.addActionListener(e -> EmulationControl.togglePause());
        JMenuItem end = new JMenuItem("End Emulation");
        endEmulation = end;
        end.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_E, ActionEvent.CTRL_MASK));
        end.addActionListener(e -> {
            ending = true; refreshEmulationControls();
            EmulationControl.end().whenComplete((unused,error) -> SwingUtilities.invokeLater(() -> {
                ending = false; refreshEmulationControls();
                if (error != null) HostMessages.error("End Emulation", error);
            }));
        });
        stepEmulation = new JMenuItem("Step One Video Interrupt");
        stepEmulation.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F3, 0));
        stepEmulation.addActionListener(e -> EmulationControl.stepVideoInterrupt());
        emulation.add(pause); emulation.add(stepEmulation); emulation.add(end);
        emulation.addMenuListener(new javax.swing.event.MenuListener() {
            public void menuSelected(javax.swing.event.MenuEvent e) {
                refreshEmulationControls();
            }
            public void menuDeselected(javax.swing.event.MenuEvent e) {}
            public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        return emulation;
    }

    private JMenu createSettingsMenu() {
        JMenu settings = new JMenu("Settings");
        settingsMenu = settings;

        JMenuItem configuration = new JMenuItem("Settings...");
        configuration.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_T, ActionEvent.CTRL_MASK));
        configuration.addActionListener(e -> SettingsDialog.show("General"));
        settings.add(configuration);
        settings.add(Appearance.createMenu());
        JCheckBoxMenuItem streamer = new JCheckBoxMenuItem("Streamer Mode",
                kerneln64.scripting.LuaConsoleDialog.isStreamerMode());
        streamer.setToolTipText("Exclude Lua windows from capture and enable a separate game-only recording window.");
        settings.add(streamer);
        JMenuItem capture = new JMenuItem("Open Capture Window");
        capture.setEnabled(StreamCapture.canOpen());
        capture.setToolTipText("In Bandicam, select KernelN64 Game Capture in Specific window mode.");
        capture.addActionListener(e -> StreamCapture.open());
        settings.add(capture);
        streamer.addActionListener(e -> {
            MainWindowVisibility.toggleStreamerMode();
            capture.setEnabled(StreamCapture.canOpen());
        });
        JMenuItem wipe=new JMenuItem("Wipe All Savestates...");
        wipe.addActionListener(e->StateDeletionActions.choose(this,true,false,()->{if(stateSlots!=null)stateSlots.refresh();}));
        settings.add(wipe);
        JCheckBoxMenuItem inactive = new JCheckBoxMenuItem("Pause When Window Is Inactive", CoreOptions.pauseWhenInactive);
        inactive.addActionListener(e -> {
            CoreOptions.pauseWhenInactive = inactive.isSelected();
            EmulationControl.applyFocusPolicy(); Main.saveConfig();
        });
        settings.add(inactive);
        JMenu cores = new JMenu("CPU Core Style");
        ButtonGroup coreGroup = new ButtonGroup();
        JRadioButtonMenuItem interpreter = new JRadioButtonMenuItem("Interpreter", !Main.CacheInstructions);
        JRadioButtonMenuItem cached = new JRadioButtonMenuItem("Cached Interpreter", Main.CacheInstructions);
        for (JRadioButtonMenuItem core : new JRadioButtonMenuItem[]{interpreter, cached}) {
            coreGroup.add(core); cores.add(core);
            core.addActionListener(e -> { Main.CacheInstructions = cached.isSelected(); Main.saveConfig(); });
        }
        JMenuItem restartNote = new JMenuItem("Applies on next ROM open or restart"); restartNote.setEnabled(false);
        cores.addSeparator(); cores.add(restartNote); settings.add(cores);
        settings.addMenuListener(new javax.swing.event.MenuListener() {
            public void menuSelected(javax.swing.event.MenuEvent e) {
                streamer.setSelected(kerneln64.scripting.LuaConsoleDialog.isStreamerMode());
                capture.setEnabled(StreamCapture.canOpen());
                inactive.setSelected(CoreOptions.pauseWhenInactive);
                interpreter.setSelected(!Main.CacheInstructions); cached.setSelected(Main.CacheInstructions);
            }
            public void menuDeselected(javax.swing.event.MenuEvent e) {}
            public void menuCanceled(javax.swing.event.MenuEvent e) {}
        });
        JCheckBoxMenuItem rewind = new JCheckBoxMenuItem("Enable Rewind (hold Backspace)", Rewind.enabled);
        rewind.addActionListener(e -> { Rewind.setEnabled(rewind.isSelected()); Main.saveConfig(); });
        settings.add(rewind);
        settings.addSeparator();
        JMenu info = new JMenu("Emulation Info");
        String[] names = { "R4300i", "GFX", "AList", "Idle", "VI/s" };
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            JCheckBoxMenuItem item = new JCheckBoxMenuItem(names[i], EmulationStatus.isShown(i));
            item.addActionListener(e -> {
                EmulationStatus.setShown(index, item.isSelected());
                Main.saveConfig();
            });
            info.add(item);
        }
        settings.add(info);

        return settings;
    }

    private JMenu createDebugMenu() {
        JMenu debug = new JMenu("Debug");
        JMenuItem inspector=new JMenuItem("Display List Inspector...");
        inspector.addActionListener(e->kerneln64.debugger.DisplayListInspector.show());debug.add(inspector);
        JMenuItem profiler=new JMenuItem("Performance Profiler...");
        profiler.addActionListener(e->kerneln64.debugger.PerformanceProfiler.show());debug.add(profiler);
        String[] debuggerPages = {"Commands", "Memory", "Breakpoints", "CPU Registers", "FPU Registers", "Trace"};
        for (String page : debuggerPages) {
            JMenuItem item = new JMenuItem(page + "...");
            item.addActionListener(e -> DebuggerDialog.show(page));
            debug.add(item);
        }
        debug.addSeparator();

        JMenuItem kernel = new JMenuItem("Kernel Thread Monitor...");
        kernel.addActionListener(e -> KernelThreadDialog.showMonitor());
        debug.add(kernel);
        debug.addSeparator();

        JCheckBoxMenuItem unhandled = new JCheckBoxMenuItem("Show Unhandled Memory", Main.ShowUnhandledMemory);
        unhandled.addActionListener(e -> {
            Main.ShowUnhandledMemory = unhandled.isSelected();
            Main.saveConfig();
        });

        JCheckBoxMenuItem piff = new JCheckBoxMenuItem("Show PIF RAM Errors", Main.ShowPifRamErrors);
        piff.addActionListener(e -> {
            Main.ShowPifRamErrors = piff.isSelected();
            Main.saveConfig();
        });
        JCheckBoxMenuItem tlbMiss = new JCheckBoxMenuItem("Show TLB Misses", Main.ShowTLBMisses);
        tlbMiss.addActionListener(e -> {
            Main.ShowTLBMisses = tlbMiss.isSelected();
            Main.saveConfig();
        });

        debug.add(unhandled);
        debug.add(piff);
        debug.add(tlbMiss);

        return debug;
    }

    private JMenu createToolsMenu() {
        JMenu tools = new JMenu("Tools");
        JMenuItem exporter = new JMenuItem("3D Exporter...");
        exporter.addActionListener(e -> SceneExporterDialog.showExporter());
        tools.add(exporter);
        JMenuItem lua = new JMenuItem("Lua Scripting...");
        lua.addActionListener(e -> kerneln64.scripting.LuaConsoleDialog.showConsole());
        tools.add(lua);
        JMenuItem corruptor = new JMenuItem("KernelN64 Corruptor...");
        corruptor.addActionListener(e -> CorruptorDialog.showTool());
        tools.add(corruptor);
        JMenuItem timeCorruptor = new JMenuItem("Kernel Time Corruptor...");
        timeCorruptor.addActionListener(e -> TimeCorruptorDialog.showTool());
        tools.add(timeCorruptor);
        JMenuItem cheats = new JMenuItem("GameShark Codes...");
        cheatCodes=cheats;
        cheats.addActionListener(e -> editCheats());
        tools.add(cheats);
        JMenuItem memory = new JMenuItem("Memory Search...");
        memory.addActionListener(e -> {
            if (Main.cpu == null || !Main.cpu.running) { HostMessages.error("Memory Search", new IllegalStateException("Open a ROM first.")); return; }
            new MemorySearchDialog().setVisible(true);
        });
        tools.add(memory);
        JMenuItem compatibility = new JMenuItem("Compatibility Database...");
        compatibility.addActionListener(e -> new CompatibilityDialog().setVisible(true));
        tools.add(compatibility);
        JMenuItem button = new JMenuItem("GameShark Button");
        gameSharkButton=button;
        button.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_F9, 0));
        button.addActionListener(e -> Main.cheats.pressButton());
        tools.add(button);

        JMenuItem dumpInst = new JCheckBoxMenuItem("Dump Instructions", Cpu.dump_inst);
        dumpInst.addActionListener(e -> {
            Cpu.dump_inst = ((JCheckBoxMenuItem) dumpInst).isSelected();
        });

        JMenuItem reset = new JMenuItem("Restart Emulation");
        reset.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_R, ActionEvent.CTRL_MASK));
        reset.addActionListener(e -> {
            reset.setEnabled(false);
            new SwingWorker<Void, Void>() {
                protected Void doInBackground() throws Exception {
                    Main.restartEmulation();
                    return null;
                }
                protected void done() {
                    reset.setEnabled(true);
                    try { get(); }
                    catch (Exception error) {
                        Throwable cause = error;
                        while (cause.getCause() != null) cause = cause.getCause();
                        JOptionPane.showMessageDialog(MenuBar.this, cause.getMessage(), "Restart Emulation", JOptionPane.ERROR_MESSAGE);
                    }
                }
            }.execute();
        });

        tools.add(dumpInst);
        tools.addSeparator();
        tools.add(reset);

        return tools;
    }

    private void openRom(java.io.File rom) {
        new SwingWorker<Void, Void>() {
            protected Void doInBackground() throws Exception { Main.loadRom(rom); return null; }
            protected void done() {
                try { get(); }
                catch (Exception error) {
                    Throwable cause = error;
                    while (cause.getCause() != null) cause = cause.getCause();
                    JOptionPane.showMessageDialog(MenuBar.this, cause.getMessage(), "Open ROM", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    void selectStateSlot(int slot) {
        try {
            StateSlots slots=StateSlots.current();
            if(slots.selected()!=slot)slots.select(slot);
            stateSlots.refresh();
        }catch(Exception error){HostMessages.error("State Slot",error);}
    }

    private void stateAction(boolean load) {
        StateFileActions.choose(this,load,false,stateSlots::refresh);
    }

    private void editCheats() {
        if(Main.currentRomFile==null){JOptionPane.showMessageDialog(this,"Open a ROM first.");return;}
        try{CheatDialog.open();}catch(IOException error){JOptionPane.showMessageDialog(this,error.getMessage(),"Cheats",JOptionPane.ERROR_MESSAGE);}
    }
}
