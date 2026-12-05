package kerneln64.ui;

import kerneln64.Main;
import kerneln64.scripting.LuaConsoleDialog;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/** Game-only, top-level capture target. Window changes stay on the EDT. */
final class StreamCapture extends JComponent {
    private static final long FRAME_INTERVAL_NANOS = 1_000_000_000L / 30;
    private static volatile StreamCapture active;
    private final JFrame window = new JFrame("KernelN64 Game Capture");
    private volatile BufferedImage frame;
    private long nextFrame = System.nanoTime();
    private boolean readFailed;

    private StreamCapture() {
        setPreferredSize(new Dimension(640, 480));
        frame = PausedFrame.current();
        window.setUndecorated(true);
        window.setAutoRequestFocus(false);
        window.setLocationByPlatform(true);
        window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        window.setContentPane(this);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (active == StreamCapture.this) active = null;
            }
        });
        MouseAdapter drag = new MouseAdapter() {
            private Point anchor;

            @Override public void mousePressed(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) anchor = event.getPoint();
            }

            @Override public void mouseDragged(MouseEvent event) {
                if (anchor != null) window.setLocation(event.getXOnScreen() - anchor.x,
                        event.getYOnScreen() - anchor.y);
            }

            @Override public void mouseReleased(MouseEvent event) { anchor = null; }
        };
        addMouseListener(drag);
        addMouseMotionListener(drag);
        window.pack();
    }

    static boolean canOpen() {
        return LuaConsoleDialog.isStreamerMode() && Main.currentRomFile != null && Main.cpu != null
                && Main.cpu.running;
    }

    static void open() {
        if (!canOpen()) return;
        StreamCapture capture = active;
        if (capture != null && capture.window.isDisplayable()) {
            capture.window.toFront();
            return;
        }
        capture = new StreamCapture();
        capture.window.setVisible(true);
        active = capture;
    }

    static void close() {
        StreamCapture capture = active;
        active = null;
        if (capture != null) capture.window.dispose();
    }

    static boolean isCaptureWindow(Window window) {
        StreamCapture capture = active;
        return capture != null && capture.window == window;
    }

    /** Called on the emulation thread after video presentation. */
    static void captureFrame() {
        StreamCapture capture = active;
        if (capture == null) return;
        long now = System.nanoTime();
        if (now - capture.nextFrame < 0) return;
        capture.nextFrame = now + FRAME_INTERVAL_NANOS;
        try {
            BufferedImage image = Screenshots.currentFrame();
            if (image != null) {
                capture.frame = image;
                capture.repaint();
            }
            capture.readFailed = false;
        } catch (RuntimeException error) {
            if (!capture.readFailed)
                System.err.println("Cannot read game capture frame: " + error.getMessage());
            capture.readFailed = true;
        }
    }

    @Override protected void paintComponent(Graphics graphics) {
        graphics.setColor(Color.BLACK);
        graphics.fillRect(0, 0, getWidth(), getHeight());
        BufferedImage image = frame;
        if (image == null) return;
        double scale = Math.min(getWidth() / (double) image.getWidth(), getHeight() / (double) image.getHeight());
        int width = (int) Math.round(image.getWidth() * scale);
        int height = (int) Math.round(image.getHeight() * scale);
        graphics.drawImage(image, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
    }
}
