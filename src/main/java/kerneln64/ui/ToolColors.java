package kerneln64.ui;

import java.awt.Color;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

/** Semantic foreground colors for the editor and inspection tools. */
public final class ToolColors {
    public enum Role {
        KEYWORD(0xCBA6F7, 0x673583),
        FUNCTION(0x89B4FA, 0x1F5094),
        NUMBER(0xF9BD82, 0x854500),
        STRING(0xA6E3A1, 0x246435),
        MUTED(0xA0ACBB, 0x566474),
        ADDRESS(0x8DD9E9, 0x086577),
        WARNING(0xF9E2AF, 0x765000),
        ERROR(0xF38BA8, 0xAA163D);

        private final Color darkSurface, lightSurface;

        Role(int darkSurface, int lightSurface) {
            this.darkSurface = new Color(darkSurface);
            this.lightSurface = new Color(lightSurface);
        }

        public Color on(Color background) {
            double base = luminance(background);
            Color bestContrast = base >= 0.179 ? Color.BLACK : Color.WHITE;
            Color accent = base >= 0.179 ? lightSurface : darkSurface;
            // Custom themes can land between the standard light and dark surfaces.
            while (contrast(luminance(accent), base) < 4.5) {
                Color next = mix(accent, bestContrast, 0.25);
                if (next.equals(accent)) return bestContrast;
                accent = next;
            }
            return accent;
        }
    }

    @FunctionalInterface
    public interface CellRole { Role at(int row, int column, Object value); }

    private ToolColors() {}

    public static void table(JTable table, CellRole roles) {
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public java.awt.Component getTableCellRendererComponent(JTable owner, Object value,
                    boolean selected, boolean focus, int row, int column) {
                super.getTableCellRendererComponent(owner, value, selected, focus, row, column);
                if (!selected) {
                    Color background = owner.getBackground();
                    Role role = roles.at(owner.convertRowIndexToModel(row), owner.convertColumnIndexToModel(column), value);
                    setBackground(background);
                    setForeground(role == null ? owner.getForeground() : role.on(background));
                }
                return this;
            }
        });
    }

    private static Color mix(Color from, Color to, double amount) {
        return new Color(blend(from.getRed(), to.getRed(), amount), blend(from.getGreen(), to.getGreen(), amount),
            blend(from.getBlue(), to.getBlue(), amount));
    }

    private static int blend(int from, int to, double amount) { return (int) Math.round(from + (to - from) * amount); }

    private static double contrast(double first, double second) {
        return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
    }

    private static double luminance(Color color) {
        return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }
}
