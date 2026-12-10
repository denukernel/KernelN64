package kerneln64.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import kerneln64.Main;

/** Modeless monitor of the recorder framing, with controls for leaving footage out. */
final class RecordingPreview extends JDialog {
    private final JComboBox<GameRecorder.Framing> framing = new JComboBox<>(GameRecorder.Framing.values());
    private final JLabel status = new JLabel();
    private final PreviewFrame view = new PreviewFrame();
    private GameRecorder.Preset lastPreset;
    private GameRecorder.Framing lastFraming;
    private BufferedImage lastSource;
    private boolean updating;

    RecordingPreview(Action pause, Action split, Action stop, Consumer<GameRecorder.Framing> changeFraming,
                     Consumer<RecordingPreview> close) {
        super(Main.hMainWindow, "Recording Preview", false);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setAutoRequestFocus(false);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) { close.accept(RecordingPreview.this); }
        });
        framing.addActionListener(event -> {
            if (!updating) changeFraming.accept((GameRecorder.Framing) framing.getSelectedItem());
        });
        JLabel framingLabel = new JLabel("Framing");
        framingLabel.setLabelFor(framing);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        controls.add(framingLabel);
        controls.add(framing);
        controls.add(new JButton(pause));
        controls.add(new JButton(split));
        controls.add(new JButton(stop));

        JPanel footer = new JPanel(new BorderLayout());
        footer.add(status, BorderLayout.NORTH);
        footer.add(controls, BorderLayout.CENTER);
        add(view, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
        pack();
        setLocationByPlatform(true);
    }

    void showFrame(BufferedImage source, GameRecorder.Preset preset, GameRecorder.Framing layout, String message) {
        status.setText(message);
        framing.setEnabled(preset != null);
        if (layout != null && framing.getSelectedItem() != layout) {
            updating = true;
            framing.setSelectedItem(layout);
            updating = false;
        }
        if (lastSource == source && lastPreset == preset && lastFraming == layout) return;
        lastSource = source;
        lastPreset = preset;
        lastFraming = layout;
        if (source == null) view.image = null;
        else {
            double scale = Math.min(1.0, 480.0 / Math.max(preset.width, preset.height));
            int width = (int) Math.round(preset.width * scale);
            int height = (int) Math.round(preset.height * scale);
            if (view.image == null || view.image.getWidth() != width || view.image.getHeight() != height) {
                view.image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            }
            GameRecorder.renderFrame(source, view.image, layout);
        }
        view.repaint();
    }

    private static final class PreviewFrame extends JComponent {
        private BufferedImage image;

        PreviewFrame() { setPreferredSize(new Dimension(560, 360)); }

        @Override protected void paintComponent(Graphics graphics) {
            graphics.setColor(Color.BLACK);
            graphics.fillRect(0, 0, getWidth(), getHeight());
            if (image == null) return;
            double scale = Math.min(getWidth() / (double) image.getWidth(), getHeight() / (double) image.getHeight());
            int width = (int) Math.round(image.getWidth() * scale);
            int height = (int) Math.round(image.getHeight() * scale);
            graphics.drawImage(image, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
        }
    }
}
