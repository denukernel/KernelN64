package kerneln64.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.*;

/** Workspace layout using the same Swing appearance as the main emulator UI. */
final class TimeCorruptorLayout {
    private TimeCorruptorLayout() {}

    static JPanel workspace(JComponent tools, JComponent states, JComponent generator, JComponent history,
                            JComponent stockpile, JLabel status) {
        JPanel columns = new JPanel(new GridBagLayout());
        var cell = new GridBagConstraints();
        cell.gridy = 0;
        cell.weighty = 1;
        cell.fill = GridBagConstraints.BOTH;
        cell.insets = new Insets(0, 0, 0, 10);
        columns.add(column(tools, states, 210), cell);
        cell.gridx = 1;
        columns.add(column(generator, history, 252), cell);
        cell.gridx = 2;
        cell.weightx = 1;
        cell.insets = new Insets(0, 0, 0, 0);
        columns.add(stockpile, cell);
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        root.add(columns, BorderLayout.CENTER);
        status.setBorder(BorderFactory.createEmptyBorder(4, 6, 3, 6));
        root.add(status, BorderLayout.SOUTH);
        root.setPreferredSize(new Dimension(1070, 642));
        return root;
    }

    private static JPanel column(JComponent top, JComponent bottom, int width) {
        JPanel column = new JPanel(new BorderLayout(0, 10));
        column.setPreferredSize(new Dimension(width, 0));
        column.setMinimumSize(new Dimension(width, 0));
        column.add(top, BorderLayout.NORTH);
        column.add(bottom, BorderLayout.CENTER);
        return column;
    }

    static JPanel section(String title, JComponent contents) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createTitledBorder(title));
        contents.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        panel.add(contents, BorderLayout.CENTER);
        return panel;
    }

    static JPanel toolbar(Component... components) {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEADING, 5, 4));
        for (Component child : components) bar.add(child);
        return bar;
    }

    static void primary(JButton button) {
        button.setFont(button.getFont().deriveFont(Font.BOLD));
    }
}
