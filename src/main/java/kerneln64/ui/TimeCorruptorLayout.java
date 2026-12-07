package kerneln64.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.*;
import javax.swing.table.JTableHeader;
import javax.swing.text.JTextComponent;

/** Local styling and three-column workspace layout for Kernel Time Corruptor. */
final class TimeCorruptorLayout {
    static final Color INK = new Color(0xeaf1fa);
    static final Color MUTED = new Color(0xaebdce);
    static final Color ACCENT = new Color(0x9ee7db);
    private static final Color BASE = new Color(0x151e2a);
    private static final Color PANEL = new Color(0x243246);
    private static final Color FIELD = new Color(0x192638);
    private static final Color EDGE = new Color(0x445a72);
    private static final Color SELECT = new Color(0x365c72);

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
        style(root);
        root.setBackground(BASE);
        columns.setBackground(BASE);
        status.setForeground(MUTED);
        return root;
    }

    private static JPanel column(JComponent top, JComponent bottom, int width) {
        JPanel column = new JPanel(new BorderLayout(0, 10));
        column.setPreferredSize(new Dimension(width, 0));
        column.setMinimumSize(new Dimension(width, 0));
        column.setOpaque(false);
        column.add(top, BorderLayout.NORTH);
        column.add(bottom, BorderLayout.CENTER);
        return column;
    }

    static JPanel section(String title, JComponent contents) {
        JLabel header = new JLabel(title);
        header.setFont(header.getFont().deriveFont(Font.BOLD, 13f));
        header.setOpaque(true);
        header.setBackground(FIELD);
        header.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(BorderFactory.createLineBorder(EDGE));
        panel.add(header, BorderLayout.NORTH);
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
        button.setBackground(ACCENT);
        button.setForeground(BASE);
        button.setFont(button.getFont().deriveFont(Font.BOLD, 15f));
    }

    private static void style(Component component) {
        component.setForeground(INK);
        if (component instanceof JPanel) component.setBackground(PANEL);
        else if (component instanceof JButton button) {
            button.setContentAreaFilled(false);
            button.setOpaque(true);
            button.setBackground(SELECT);
            button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE),
                    BorderFactory.createEmptyBorder(5, 8, 5, 8)));
        } else if (component instanceof JCheckBox check) {
            check.setOpaque(false);
        } else if (component instanceof JTable table) {
            table.setBackground(FIELD);
            table.setGridColor(EDGE);
            table.setSelectionBackground(SELECT);
            table.setSelectionForeground(INK);
            table.setFillsViewportHeight(true);
        } else if (component instanceof JTableHeader header) {
            header.setBackground(PANEL);
        } else if (component instanceof JList<?> list) {
            list.setBackground(FIELD);
            list.setSelectionBackground(SELECT);
            list.setSelectionForeground(INK);
        } else if (component instanceof JScrollPane scroll) {
            scroll.setBorder(BorderFactory.createLineBorder(EDGE));
            scroll.getViewport().setBackground(FIELD);
        } else if (component instanceof JTextComponent text) {
            text.setBackground(FIELD);
            text.setCaretColor(INK);
        } else if (component instanceof JSlider) {
            component.setBackground(PANEL);
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) style(child);
        }
    }
}
