package kerneln64.ui;

import java.awt.Color;
import java.awt.Window;
import java.util.EnumMap;
import java.util.Locale;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JColorChooser;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;
import kerneln64.Main;

/** Shared Swing appearance for emulator menus, settings, and tools. */
final class Appearance {
    private static final String THEME_KEY = "appearance.theme";
    private static final String COLOR_KEY = "appearance.custom.color";
    private static final String WINDOW_STYLE_KEY = "appearance.windows.style";
    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    private static final Color DEFAULT_CUSTOM = new Color(0x314661);
    private static Theme currentTheme = Theme.SYSTEM;
    private static boolean windowsStyle;

    private enum Theme {
        SYSTEM("System Default", null),
        DARK("Dark", new Color(0x25272D)),
        GRAY("Gray", new Color(0x56585B)),
        NIGHT("Night Mode", new Color(0x251B16)),
        CUSTOM("Custom", null);

        private final String label;
        private final Color surface;

        Theme(String label, Color surface) {
            this.label = label;
            this.surface = surface;
        }
    }

    private Appearance() {}

    static void installSavedTheme() {
        Theme saved;
        try {
            saved = Theme.valueOf(Main.config.getProperty(THEME_KEY, "system").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            saved = Theme.SYSTEM;
        }
        boolean useWindowsStyle = WINDOWS && Boolean.parseBoolean(Main.config.getProperty(WINDOW_STYLE_KEY, "false"));
        try {
            install(saved, customColor(), useWindowsStyle);
            currentTheme = saved;
            windowsStyle = useWindowsStyle;
        } catch (UnsupportedLookAndFeelException | ReflectiveOperationException error) {
            System.err.println("Could not load the saved appearance: " + error.getMessage());
        }
    }

    static JMenu createMenu() {
        JMenu menu = new JMenu("Appearance");
        JCheckBoxMenuItem windowStyle = new JCheckBoxMenuItem("Native Windows Style", windowsStyle);
        if (WINDOWS) {
            windowStyle.setToolTipText("Use native Windows menus, Windows controls, and a compact emulation status bar");
            menu.add(windowStyle);
            menu.addSeparator();
        }
        ButtonGroup group = new ButtonGroup();
        var options = new EnumMap<Theme, JRadioButtonMenuItem>(Theme.class);
        for (Theme theme : Theme.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(theme.label, theme == currentTheme);
            group.add(item);
            menu.add(item);
            options.put(theme, item);
            item.setEnabled(!windowsStyle);
            item.addActionListener(event -> {
                apply(theme, customColor());
                options.get(currentTheme).setSelected(true);
            });
        }
        menu.addSeparator();
        JMenuItem choose = new JMenuItem("Choose Custom Color...");
        choose.setEnabled(!windowsStyle);
        choose.addActionListener(event -> {
            Color color = JColorChooser.showDialog(Main.hMainWindow, "Choose Custom Interface Color", customColor(), false);
            if (color != null) {
                apply(Theme.CUSTOM, color);
                options.get(currentTheme).setSelected(true);
            }
        });
        menu.add(choose);
        windowStyle.addActionListener(event -> {
            setWindowsStyle(windowStyle.isSelected());
            windowStyle.setSelected(windowsStyle);
            options.values().forEach(option -> option.setEnabled(!windowsStyle));
            choose.setEnabled(!windowsStyle);
        });
        return menu;
    }

    static boolean windowsStyle() { return windowsStyle; }

    private static void setWindowsStyle(boolean enabled) {
        if (enabled == windowsStyle) return;
        if (!applyLookAndFeel(currentTheme, customColor(), enabled)) return;
        windowsStyle = enabled;
        Main.config.setProperty(WINDOW_STYLE_KEY, Boolean.toString(enabled));
        refreshWindows();
        Main.saveConfig();
    }

    private static Color customColor() {
        String saved = Main.config.getProperty(COLOR_KEY, "");
        if (saved.matches("#[0-9a-fA-F]{6}")) return new Color(Integer.parseInt(saved.substring(1), 16));
        return DEFAULT_CUSTOM;
    }

    private static void apply(Theme theme, Color custom) {
        if (!applyLookAndFeel(theme, custom, windowsStyle)) return;
        currentTheme = theme;
        Main.config.setProperty(THEME_KEY, theme.name().toLowerCase(Locale.ROOT));
        if (theme == Theme.CUSTOM) Main.config.setProperty(COLOR_KEY, String.format(Locale.ROOT, "#%06x", custom.getRGB() & 0xffffff));
        refreshWindows();
        Main.saveConfig();
    }

    private static boolean applyLookAndFeel(Theme theme, Color custom, boolean useWindowsStyle) {
        try {
            install(theme, custom, useWindowsStyle);
            return true;
        } catch (UnsupportedLookAndFeelException | ReflectiveOperationException error) {
            JOptionPane.showMessageDialog(Main.hMainWindow, "Could not apply the appearance.\n" + error.getMessage(),
                    "Appearance", JOptionPane.ERROR_MESSAGE);
            return false;
        }
    }

    private static void refreshWindows() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JFrame || window instanceof JDialog) SwingUtilities.updateComponentTreeUI(window);
        }
        if (Main.hMainWindow != null && Main.hMainWindow.getJMenuBar() instanceof MenuBar menu)
            menu.setWindowsStyle(windowsStyle);
        if (Main.emulationStatus != null) Main.emulationStatus.setWindowsStyle(windowsStyle);
    }

    private static void install(Theme theme, Color custom, boolean useWindowsStyle)
            throws UnsupportedLookAndFeelException, ReflectiveOperationException {
        if (useWindowsStyle || theme == Theme.SYSTEM) {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } else {
            MetalLookAndFeel.setCurrentTheme(new Palette(theme == Theme.CUSTOM ? custom : theme.surface, theme));
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        }
    }

    private static final class Palette extends DefaultMetalTheme {
        private final ColorUIResource surface, field, text, highlight, border, selection, disabled;

        Palette(Color base, Theme theme) {
            surface = new ColorUIResource(base);
            boolean light = luminance(base) >= 0.179;
            Color backgroundEnd = light ? Color.WHITE : Color.BLACK;
            text = new ColorUIResource(theme == Theme.NIGHT ? new Color(0xFFE5BF) : light ? Color.BLACK : Color.WHITE);
            field = mix(base, backgroundEnd, 0.23);
            highlight = mix(base, text, 0.16);
            border = mix(base, text, 0.42);
            disabled = mix(base, text, 0.62);
            Color accent = switch (theme) {
                case DARK -> new Color(0x3C5F91);
                case NIGHT -> new Color(0x734320);
                default -> mix(base, text, 0.20);
            };
            selection = contrast(accent, text) >= 4.5 ? new ColorUIResource(accent) : mix(base, backgroundEnd, 0.40);
        }

        @Override public String getName() { return "KernelN64"; }
        @Override protected ColorUIResource getPrimary1() { return border; }
        @Override protected ColorUIResource getPrimary2() { return selection; }
        @Override protected ColorUIResource getPrimary3() { return selection; }
        @Override protected ColorUIResource getSecondary1() { return border; }
        @Override protected ColorUIResource getSecondary2() { return highlight; }
        @Override protected ColorUIResource getSecondary3() { return surface; }
        @Override protected ColorUIResource getBlack() { return text; }
        @Override protected ColorUIResource getWhite() { return field; }
        @Override public ColorUIResource getFocusColor() { return text; }
        @Override public ColorUIResource getControlDisabled() { return disabled; }
        @Override public ColorUIResource getInactiveControlTextColor() { return disabled; }
        @Override public ColorUIResource getInactiveSystemTextColor() { return disabled; }

        @Override public void addCustomEntriesToTable(UIDefaults defaults) {
            defaults.putDefaults(new Object[] {
                "TabbedPane.background", surface,
                "Table.gridColor", border,
                "ProgressBar.foreground", border,
                "ProgressBar.selectionForeground", field,
                "ProgressBar.selectionBackground", text,
                "ToolTip.foreground", text,
                "ComboBox.disabledForeground", disabled
            });
        }

        private static ColorUIResource mix(Color first, Color second, double amount) {
            return new ColorUIResource(
                    blend(first.getRed(), second.getRed(), amount),
                    blend(first.getGreen(), second.getGreen(), amount),
                    blend(first.getBlue(), second.getBlue(), amount));
        }

        private static int blend(int first, int second, double amount) {
            return (int) Math.round(first + (second - first) * amount);
        }

        private static double contrast(Color first, Color second) {
            double a = luminance(first) + 0.05;
            double b = luminance(second) + 0.05;
            return Math.max(a, b) / Math.min(a, b);
        }

        private static double luminance(Color color) {
            return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
        }

        private static double linear(int channel) {
            double value = channel / 255.0;
            return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
        }
    }
}
