package kerneln64.debugger;

import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.JToolTip;
import javax.swing.Popup;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import kerneln64.Main;

/** Component-local two-second hover for addresses in the active ROM. */
public final class RomAddressHover {
    static final int DELAY_MS = 2000;
    private static final String HEX_LITERAL = "(?:0[xX]|\\$)[0-9a-fA-F]{1,8}";
    private static final Pattern LUA = Pattern.compile("(?<![\\w.])" + HEX_LITERAL + "(?![\\w.])");
    private static final Pattern DEBUG = Pattern.compile("(?<![\\w.])(?:" + HEX_LITERAL
        + "|[0-9a-fA-F]{16}|[0-9a-fA-F]{8})(?![\\w.])");

    private RomAddressHover() {}

    public static void text(JTextComponent component, BooleanSupplier valid, boolean acceptBareHex) {
        text(component, valid, acceptBareHex, null);
    }

    public static void text(JTextComponent component, BooleanSupplier valid, boolean acceptBareHex,
            BiFunction<Integer, Point, String> alternative) {
        install(component, valid, point -> textAddress(component, point, acceptBareHex ? DEBUG : LUA), alternative);
    }

    public static void table(JTable table, BooleanSupplier valid, TableAddress address) {
        install(table, valid, point -> {
            int row = table.rowAtPoint(point), column = table.columnAtPoint(point);
            return row < 0 || column < 0 ? null : address.at(table.convertRowIndexToModel(row), table.convertColumnIndexToModel(column));
        }, null);
    }

    @FunctionalInterface
    public interface TableAddress { Integer at(int row, int column); }

    public static Integer hex(String value) {
        String digits = value.strip().replaceFirst("^(?:0[xX]|\\$)", "");
        if (!digits.matches("[0-9a-fA-F]{1,16}")) return null;
        long raw = Long.parseUnsignedLong(digits, 16);
        long upper = raw >>> 32;
        return upper == 0 || (upper == 0xFFFFFFFFL && (int) raw < 0) ? (int) raw : null;
    }

    static String details(String hash, int address) {
        KernelRomMap map = KernelRomMap.current(hash);
        return map == null ? String.format(Locale.ROOT, "%08X (unknown address • no ROM map loaded)", address)
            : map.describeAddress(address);
    }

    static Integer textAddress(JTextComponent component, Point point, boolean acceptBareHex) {
        return textAddress(component, point, acceptBareHex ? DEBUG : LUA);
    }

    private static Integer textAddress(JTextComponent component, Point point, Pattern pattern) {
        int offset = component.viewToModel2D(point);
        if (offset < 0) return null;
        // The window includes the longest token and a boundary character on either side.
        int first = Math.max(0, offset - 17);
        int count = Math.min(component.getDocument().getLength() - first, 35);
        if (count <= 0) return null;
        try {
            var tokens = pattern.matcher(component.getText(first, count));
            while (tokens.find()) {
                int from = first + tokens.start(), to = first + tokens.end();
                if (offset < from || offset > to) continue;
                var left = component.modelToView2D(from);
                var right = component.modelToView2D(to);
                if (left != null && right != null && point.x >= left.getX() && point.x < right.getX()
                        && point.y >= left.getY() && point.y < left.getMaxY()) return hex(tokens.group());
            }
        } catch (BadLocationException ignored) { }
        return null;
    }

    private static void install(JComponent component, BooleanSupplier valid, Function<Point, Integer> lookup,
            BiFunction<Integer, Point, String> alternative) {
        var hover = new Hover(component, valid, lookup, alternative);
        component.addMouseListener(hover);
        component.addMouseMotionListener(hover);
        component.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !component.isShowing()) hover.clear();
        });
        component.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent event) { hover.clear(); }
        });
    }

    private static final class Hover extends MouseAdapter {
        private final JComponent component;
        private final BooleanSupplier valid;
        private final Function<Point, Integer> lookup;
        private final BiFunction<Integer, Point, String> alternative;
        private final Timer delay, visibleCheck;
        private Integer address;
        private String hash;
        private KernelRomMap map;
        private Popup popup;

        Hover(JComponent component, BooleanSupplier valid, Function<Point, Integer> lookup,
                BiFunction<Integer, Point, String> alternative) {
            this.component = component;
            this.valid = valid;
            this.lookup = lookup;
            this.alternative = alternative;
            delay = new Timer(DELAY_MS, event -> show());
            delay.setRepeats(false);
            visibleCheck = new Timer(150, event -> {
                if (!stillOverAddress()) clear();
            });
        }

        @Override public void mouseMoved(MouseEvent event) {
            String currentHash = Main.currentRomHash;
            Integer current = currentHash != null && valid.getAsBoolean() ? lookup.apply(event.getPoint()) : null;
            KernelRomMap currentMap = KernelRomMap.current(currentHash);
            if (Objects.equals(address, current) && Objects.equals(hash, currentHash) && currentMap == map) return;
            clear();
            if (current == null) return;
            address = current;
            hash = currentHash;
            map = currentMap;
            delay.start();
        }

        @Override public void mouseEntered(MouseEvent event) { mouseMoved(event); }
        @Override public void mouseExited(MouseEvent event) { clear(); }
        @Override public void mousePressed(MouseEvent event) { clear(); }
        @Override public void mouseDragged(MouseEvent event) { clear(); }

        private boolean stillOverAddress() {
            if (!component.isShowing() || !valid.getAsBoolean() || !Objects.equals(hash, Main.currentRomHash)
                    || map != KernelRomMap.current(hash)
                    || KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow() == null) return false;
            Point mouse = component.getMousePosition();
            return mouse != null && Objects.equals(address, lookup.apply(mouse));
        }

        private void show() {
            if (!stillOverAddress()) { clear(); return; }
            Point mouse = component.getMousePosition();
            if (mouse == null) { clear(); return; }
            String label = alternative != null && (map == null || map.addressSymbol(address) == null)
                ? alternative.apply(address, mouse) : null;
            SwingUtilities.convertPointToScreen(mouse, component);
            JToolTip tip = component.createToolTip();
            tip.setTipText(label == null ? details(hash, address) : label);
            popup = PopupFactory.getSharedInstance().getPopup(component, tip, mouse.x + 12, mouse.y + 18);
            popup.show();
            visibleCheck.start();
        }

        private void clear() {
            delay.stop();
            visibleCheck.stop();
            if (popup != null) popup.hide();
            popup = null;
            address = null;
            hash = null;
            map = null;
        }
    }
}
