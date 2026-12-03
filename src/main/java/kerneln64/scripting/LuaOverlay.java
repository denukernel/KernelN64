package kerneln64.scripting;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice.WindowTranslucency;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import kerneln64.Main;
import org.luaj.vm2.LuaError;

final class LuaOverlay {
    record Drawing(int x, int y, int width, int height, Color color, String text, boolean line) {
        void paint(Graphics2D graphics) {
            graphics.setColor(color);
            if (text != null) graphics.drawString(text, x, y);
            else if (line) graphics.drawLine(x, y, width, height);
            else graphics.drawRect(x, y, width, height);
        }
    }

    private final ArrayList<Drawing> buffer = new ArrayList<>();
    private boolean dirty;
    volatile List<Drawing> drawings = List.of();

    void begin() {
        dirty = false;
        buffer.clear();
    }

    void clear() {
        dirty = true;
        buffer.clear();
    }

    void add(Drawing drawing) {
        if (buffer.size() >= 128) throw new LuaError("at most 128 overlay commands per callback");
        buffer.add(drawing);
        dirty = true;
    }

    void publish() {
        if (dirty && !drawings.equals(buffer)) {
            boolean wasEmpty = drawings.isEmpty();
            drawings = List.copyOf(buffer);
            if (wasEmpty && !drawings.isEmpty()) SwingUtilities.invokeLater(LuaOverlay::startDisplay);
        }
    }

    void reset() {
        begin();
        drawings = List.of();
    }

    // This window is separate from the heavyweight OpenGL and D3D11 canvases.
    // Its pixels are drawn by Swing and do not become part of guest captures.
    private static JWindow window;
    private static Timer timer;
    private static View view;
    private static boolean allowedOnScreen;

    static void updateVisibility() {
        if (window != null) {
            allowedOnScreen = LuaConsoleDialog.applyCaptureAffinity(window) || !LuaConsoleDialog.isStreamerMode();
            refresh();
        }
    }

    private static void startDisplay() {
        if (timer == null) timer = new Timer(16, event -> refresh());
        if (!timer.isRunning()) {
            timer.start();
            refresh();
        }
    }

    private static void refresh() {
        JFrame owner = Main.hMainWindow;
        List<Drawing> visible = LuaScripts.overlayDrawings();
        if (owner == null || visible.isEmpty()) {
            if (window != null) window.dispose();
            window = null;
            view = null;
            timer.stop();
            return;
        }
        var content = owner.getContentPane();
        Component surface = content.getLayout() instanceof BorderLayout layout
                ? layout.getLayoutComponent(BorderLayout.CENTER) : null;
        if (!owner.isActive() || surface == null || !surface.isShowing()
                || MenuSelectionManager.defaultManager().getSelectedPath().length != 0) {
            if (window != null) window.setVisible(false);
            return;
        }
        if (window == null || window.getOwner() != owner) {
            if (window != null) window.dispose();
            if (!owner.getGraphicsConfiguration().getDevice().isWindowTranslucencySupported(
                    WindowTranslucency.PERPIXEL_TRANSLUCENT)) {
                timer.stop();
                return;
            }
            window = new JWindow(owner);
            window.setType(Window.Type.POPUP);
            window.setFocusableWindowState(false);
            window.setAutoRequestFocus(false);
            window.setEnabled(false);
            window.setBackground(new Color(0, true));
            view = new View();
            window.setContentPane(view);
        }
        Point origin = surface.getLocationOnScreen();
        Rectangle bounds = new Rectangle(origin.x, origin.y, surface.getWidth(), surface.getHeight());
        if (!window.getBounds().equals(bounds)) window.setBounds(bounds);
        if (!window.isDisplayable()) {
            window.addNotify();
            allowedOnScreen = !LuaConsoleDialog.isStreamerMode() || LuaConsoleDialog.applyCaptureAffinity(window);
        }
        if (!allowedOnScreen) {
            if (window.isVisible()) window.setVisible(false);
            return;
        }
        if (!view.drawings.equals(visible)) {
            view.drawings = visible;
            view.repaint();
        }
        if (!window.isVisible()) window.setVisible(true);
    }

    private static final class View extends JPanel {
        private List<Drawing> drawings = List.of();

        View() {
            setOpaque(false);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D canvas = (Graphics2D) graphics.create();
            try {
                canvas.setComposite(java.awt.AlphaComposite.Clear);
                canvas.fillRect(0, 0, getWidth(), getHeight());
                canvas.setComposite(java.awt.AlphaComposite.SrcOver);
                canvas.scale(getWidth() / 320.0, getHeight() / 240.0);
                canvas.setFont(new Font(Font.MONOSPACED, Font.BOLD, 12));
                canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                for (Drawing drawing : drawings) drawing.paint(canvas);
            } finally {
                canvas.dispose();
            }
        }
    }
}
