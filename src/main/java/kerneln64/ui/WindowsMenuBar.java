package kerneln64.ui;

import java.awt.CheckboxMenuItem;
import java.awt.Component;
import java.awt.EventQueue;
import java.awt.Menu;
import java.awt.MenuItem;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import java.awt.event.InputEvent;
import java.awt.event.ItemListener;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.KeyStroke;

/** An OS menu bar that shares its actions and state with the regular menu bar. */
final class WindowsMenuBar extends java.awt.MenuBar implements AutoCloseable {
    private final List<MenuBinding> menus = new ArrayList<>();

    WindowsMenuBar(MenuBar source) {
        for (Component component : source.getComponents()) {
            if (component instanceof JMenu menu) {
                MenuBinding binding = new MenuBinding(menu);
                menus.add(binding);
                add((Menu) binding.peer);
            }
        }
    }

    boolean dispatchShortcut(KeyEvent event) {
        if (event.getID() != KeyEvent.KEY_PRESSED) return false;
        KeyStroke key = KeyStroke.getKeyStrokeForEvent(event);
        for (MenuBinding binding : menus) {
            if (binding.dispatchShortcut(key)) return true;
        }
        return false;
    }

    @Override public void close() {
        for (MenuBinding binding : menus) binding.close();
        menus.clear();
    }

    private static final class MenuBinding {
        private final JMenuItem source;
        private final MenuItem peer;
        private final List<MenuBinding> children = new ArrayList<>();
        private final PropertyChangeListener properties = event -> {
            switch (event.getPropertyName()) {
                case "text", "enabled", "accelerator" -> sync();
                default -> {}
            }
        };
        private final ItemListener selection = event -> sync();
        private final ContainerAdapter contents = new ContainerAdapter() {
            @Override public void componentAdded(ContainerEvent event) { scheduleRebuild(); }
            @Override public void componentRemoved(ContainerEvent event) { scheduleRebuild(); }
        };
        private boolean rebuildPending;
        private boolean closed;

        MenuBinding(JMenuItem source) {
            this.source = source;
            if (source instanceof JMenu) {
                peer = new Menu();
            } else if (source instanceof JCheckBoxMenuItem || source instanceof JRadioButtonMenuItem) {
                CheckboxMenuItem check = new CheckboxMenuItem();
                check.addItemListener(event -> activate());
                peer = check;
            } else {
                MenuItem item = new MenuItem();
                item.addActionListener(event -> activate());
                peer = item;
            }
            sync();
            source.addPropertyChangeListener(properties);
            if (peer instanceof CheckboxMenuItem) source.addItemListener(selection);
            if (source instanceof JMenu menu) {
                rebuildChildren();
                menu.getPopupMenu().addContainerListener(contents);
            }
        }

        private void activate() {
            if (closed || !source.isEnabled()) return;
            source.doClick(0);
            if (!closed) sync();
        }

        private void sync() {
            String label = source.getText();
            KeyStroke shortcut = source.getAccelerator();
            if (shortcut != null) {
                String modifiers = InputEvent.getModifiersExText(shortcut.getModifiers());
                label += "    " + (modifiers.isEmpty() ? "" : modifiers + "+") + KeyEvent.getKeyText(shortcut.getKeyCode());
            }
            if (!label.equals(peer.getLabel())) peer.setLabel(label);
            if (source.isEnabled() != peer.isEnabled()) peer.setEnabled(source.isEnabled());
            if (peer instanceof CheckboxMenuItem check && check.getState() != source.isSelected()) {
                check.setState(source.isSelected());
            }
        }

        private void scheduleRebuild() {
            if (rebuildPending) return;
            rebuildPending = true;
            EventQueue.invokeLater(() -> {
                rebuildPending = false;
                if (!closed) rebuildChildren();
            });
        }

        private void rebuildChildren() {
            for (MenuBinding binding : children) binding.close();
            children.clear();
            Menu menu = (Menu) peer;
            menu.removeAll();
            for (Component component : ((JMenu) source).getMenuComponents()) {
                if (component instanceof JMenuItem item) {
                    MenuBinding binding = new MenuBinding(item);
                    children.add(binding);
                    menu.add(binding.peer);
                } else if (component instanceof JPopupMenu.Separator) {
                    menu.addSeparator();
                }
            }
        }

        private boolean dispatchShortcut(KeyStroke key) {
            if (!source.isEnabled()) return false;
            if (key.equals(source.getAccelerator())) {
                activate();
                return true;
            }
            for (MenuBinding binding : children) {
                if (binding.dispatchShortcut(key)) return true;
            }
            return false;
        }

        private void close() {
            closed = true;
            source.removePropertyChangeListener(properties);
            if (peer instanceof CheckboxMenuItem) source.removeItemListener(selection);
            if (source instanceof JMenu menu) menu.getPopupMenu().removeContainerListener(contents);
            for (MenuBinding binding : children) binding.close();
        }
    }
}
