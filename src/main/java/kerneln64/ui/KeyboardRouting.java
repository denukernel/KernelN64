package kerneln64.ui;
import kerneln64.Main;


import java.awt.*;
import java.awt.event.*;
import javax.swing.*;
import basiccontroller.BasicKeyboardPlugin;

/** Routes emulator shortcuts and game controller chords before Swing accelerators. */
public final class KeyboardRouting {
    private static boolean installed;
    private static boolean recorderStopKeyDown;
    private KeyboardRouting() {}
    static void install() {
        if(installed)return;
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(KeyboardRouting::dispatch);
        installed=true;
    }
    public static boolean dispatch(KeyEvent event) {
        Component source=event.getComponent();
        boolean inMainWindow = Main.hMainWindow != null && (source == Main.hMainWindow
                || SwingUtilities.getWindowAncestor(source) == Main.hMainWindow);
        if (!inMainWindow) return false;
        if (stopRecordingShortcut(event)) return true;
        if (event.getKeyCode() == KeyEvent.VK_F12
                && event.getModifiersEx() == (InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK)) {
            if (event.getID() == KeyEvent.KEY_RELEASED) MainWindowVisibility.toggleStreamerMode();
            event.consume();
            return true;
        }
        if (dispatchGameplay(event, source)) return true;
        if (Main.hMainWindow.getJMenuBar() instanceof MenuBar menu && menu.dispatchNativeShortcut(event)) {
            event.consume();
            return true;
        }
        return false;
    }

    private static boolean dispatchGameplay(KeyEvent event, Component source) {
        if(Main.cpu==null || !Main.cpu.running || Main.pif==null || !gameSurface(source)
                || MenuSelectionManager.defaultManager().getSelectedPath().length!=0)return false;
        if (event.getID() == KeyEvent.KEY_PRESSED && event.getKeyCode() == KeyEvent.VK_ESCAPE
                && kerneln64.scripting.LuaMovies.abortPlayback()) {
            event.consume();
            return true;
        }
        BasicKeyboardPlugin keyboard=Main.pif.controllerPlugin instanceof BasicKeyboardPlugin pad?pad:null;
        if(keyboard==null)return selectSlot(event);
        boolean mapped=keyboard.usesKey(event.getKeyCode(),event.getKeyLocation());
        // Releases for an unassigned hotkey must still reach its listener even
        // if the player pressed a controller modifier in the meantime.
        if(event.getID()==KeyEvent.KEY_RELEASED && !mapped)return false;
        // Speed controls remain available while a controller modifier (such as
        // the default Ctrl R trigger) is held. Explicit game bindings still win.
        if(!mapped && (event.getKeyCode()==KeyEvent.VK_F3 || event.getKeyCode()==KeyEvent.VK_F4 || event.getKeyCode()==KeyEvent.VK_SHIFT))return false;
        boolean controllerModifier=keyboard.controllerModifierDown();
        if(!mapped && !controllerModifier)return selectSlot(event);
        if(mapped) {
            if(event.getID()==KeyEvent.KEY_PRESSED)keyboard.wmKeyDown(event.getKeyCode(),event.getKeyLocation());
            else if(event.getID()==KeyEvent.KEY_RELEASED)keyboard.wmKeyUp(event.getKeyCode(),event.getKeyLocation());
        }
        event.consume();return true;
    }

    private static boolean stopRecordingShortcut(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.VK_F10) return false;
        if (event.getID() == KeyEvent.KEY_PRESSED && !recorderStopKeyDown) {
            // Shift can be held for emulator fast-forward. Windows also uses Shift+F10 for its context menu.
            if ((event.getModifiersEx() & ~InputEvent.SHIFT_DOWN_MASK) != 0 || !GameRecorder.stop()) return false;
            recorderStopKeyDown = true;
        }
        if (!recorderStopKeyDown) return false;
        // Keep the release away from native menu handling even if the MP4 already finished saving.
        if (event.getID() == KeyEvent.KEY_RELEASED) recorderStopKeyDown = false;
        event.consume();
        return true;
    }

    private static boolean gameSurface(Component source) {
        if(source instanceof Canvas || source==Main.hMainWindow || PausedFrame.isGamePreview(source))return true;
        // Firmware framebuffer views can leave focus on their Swing container.
        // Keep editors, buttons, dialogs and menus under normal Swing routing.
        return !Main.cheats.isEnabled() && source instanceof JComponent
            && !(source instanceof javax.swing.text.JTextComponent || source instanceof AbstractButton
                || source instanceof JComboBox<?> || source instanceof JList<?> || source instanceof JTree
                || source instanceof JTable || source instanceof JSpinner || source instanceof JSlider)
            && SwingUtilities.isDescendingFrom(source,Main.hMainWindow.getContentPane());
    }
    private static boolean selectSlot(KeyEvent event) {
        if(event.getID()!=KeyEvent.KEY_PRESSED || event.getModifiersEx()!=0
                || !(Main.hMainWindow.getJMenuBar() instanceof MenuBar menu))return false;
        int key=event.getKeyCode();
        int slot=key>=KeyEvent.VK_1 && key<=KeyEvent.VK_9?key-KeyEvent.VK_0:
                key>=KeyEvent.VK_NUMPAD1 && key<=KeyEvent.VK_NUMPAD9?key-KeyEvent.VK_NUMPAD0:0;
        if(slot==0)return false;
        menu.selectStateSlot(slot);event.consume();return true;
    }
    public static void attach(Component canvas) {
        canvas.addMouseListener(new MouseAdapter(){public void mousePressed(MouseEvent event){canvas.requestFocusInWindow();}});
        if(Main.hMainWindow.getKeyListeners().length>0)canvas.addKeyListener(Main.hMainWindow.getKeyListeners()[0]);
        canvas.addFocusListener(new FocusAdapter(){public void focusLost(FocusEvent e){
            release();
        }});
    }
    public static void release() {
        recorderStopKeyDown = false;
        Main.releaseTemporaryKeys();
        if(Main.pif!=null && Main.pif.controllerPlugin instanceof BasicKeyboardPlugin keyboard)keyboard.releaseAll();
    }
}
