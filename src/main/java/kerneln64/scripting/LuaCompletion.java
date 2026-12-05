package kerneln64.scripting;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Map;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.text.BadLocationException;

/** Ctrl+Space completion and call signatures without executing the current script. */
final class LuaCompletion {
    private final JTextArea editor;
    private final BooleanSupplier modFolder;
    private final JList<LuaCompletionCatalog.Item> list = new JList<>();
    private final Timer signatureTimeout = new Timer(4500, event -> hideSignature());
    private javax.swing.JToolTip arguments;
    private JComponent choices, signature;
    private Map<String, LuaCompletionCatalog.Item> items;
    private int start;
    private boolean refreshQueued;

    LuaCompletion(JTextArea editor, BooleanSupplier modFolder) {
        this.editor = editor;
        this.modFolder = modFolder;
        signatureTimeout.setRepeats(false);
        list.setFocusable(false);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(JList<?> owner, Object value,
                    int index, boolean selected, boolean focus) {
                var item = (LuaCompletionCatalog.Item) value;
                return super.getListCellRendererComponent(owner, item.name(), index, selected, focus);
            }
        });
        list.addListSelectionListener(event -> {
            var item = list.getSelectedValue();
            if (arguments != null) arguments.setTipText(item == null ? "" : item.signature());
        });
        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int row = list.locationToIndex(event.getPoint());
                if (event.getClickCount() == 2 && row >= 0 && list.getCellBounds(row, row).contains(event.getPoint()))
                    accept();
            }
        });
        editor.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ctrl SPACE"), "lua.complete");
        editor.getActionMap().put("lua.complete", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { open(); }
        });
        editor.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent event) { navigate(event); }
        });
        editor.addFocusListener(new FocusAdapter() {
            @Override public void focusLost(FocusEvent event) { close(); }
        });
        editor.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { close(); }
        });
        editor.addCaretListener(event -> {
            if (choices == null || refreshQueued) return;
            refreshQueued = true;
            SwingUtilities.invokeLater(() -> {
                refreshQueued = false;
                if (choices != null) refresh();
            });
        });
    }

    private void open() {
        close();
        if (!editor.isShowing() || !editor.isEditable()) return;
        String text = editor.getText();
        int caret = editor.getCaretPosition();
        if (text.length() > LuaScripts.MAX_SOURCE || LuaCompletionCatalog.inCommentOrString(text, caret)) return;
        String masked = LuaCompletionCatalog.mask(text);
        items = LuaCompletionCatalog.functions(masked, modFolder.getAsBoolean());
        var context = LuaCompletionCatalog.context(text, caret);
        var call = LuaCompletionCatalog.enclosingCall(masked, caret, items);
        if ((context == null || context.prefix().isEmpty()) && call != null) {
            showSignature(call);
            return;
        }
        if (context == null) return;
        start = context.start();
        if (!refresh()) {
            if (call != null) showSignature(call);
            return;
        }
        list.setFont(editor.getFont());
        arguments = editor.createToolTip();
        arguments.setTipText(list.getSelectedValue().signature());
        var panel = new JPanel(new BorderLayout());
        var separator = UIManager.getColor("Separator.foreground");
        panel.setBorder(BorderFactory.createLineBorder(separator == null ? editor.getForeground() : separator));
        var scroll = new JScrollPane(list);
        scroll.setFocusable(false);
        scroll.getVerticalScrollBar().setFocusable(false);
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(arguments, BorderLayout.SOUTH);
        panel.setPreferredSize(new Dimension(505, 192));
        choices = popup(panel);
    }

    private boolean refresh() {
        var context = LuaCompletionCatalog.context(editor.getText(), editor.getCaretPosition());
        if (context == null || context.start() != start || editor.getSelectionStart() != editor.getSelectionEnd()) {
            close();
            return false;
        }
        var matches = LuaCompletionCatalog.matching(items, context.prefix());
        if (matches.isEmpty()) {
            close();
            return false;
        }
        var previous = list.getSelectedValue();
        list.setListData(matches.toArray(LuaCompletionCatalog.Item[]::new));
        int index = previous == null ? -1 : matches.indexOf(previous);
        list.setSelectedIndex(index < 0 ? 0 : index);
        list.ensureIndexIsVisible(list.getSelectedIndex());
        return true;
    }

    private void navigate(KeyEvent event) {
        if (choices == null) {
            if (signature != null && event.getKeyCode() == KeyEvent.VK_ESCAPE) {
                hideSignature();
                event.consume();
            }
            return;
        }
        int row = list.getSelectedIndex();
        switch (event.getKeyCode()) {
            case KeyEvent.VK_UP -> list.setSelectedIndex(Math.max(0, row - 1));
            case KeyEvent.VK_DOWN -> list.setSelectedIndex(Math.min(list.getModel().getSize() - 1, row + 1));
            case KeyEvent.VK_ENTER, KeyEvent.VK_TAB -> accept();
            case KeyEvent.VK_ESCAPE -> close();
            default -> { return; }
        }
        if (choices != null) list.ensureIndexIsVisible(list.getSelectedIndex());
        event.consume();
    }

    private void accept() {
        var item = list.getSelectedValue();
        var context = LuaCompletionCatalog.context(editor.getText(), editor.getCaretPosition());
        close();
        if (item == null || context == null || context.start() != start) return;
        String text = editor.getText();
        int next = context.end();
        while (next < text.length() && (text.charAt(next) == ' ' || text.charAt(next) == '\t')) next++;
        boolean parenthesis = next < text.length() && text.charAt(next) == '(';
        boolean shorthand = next < text.length() && "{'\"".indexOf(text.charAt(next)) >= 0;
        String replacement = item.name() + (parenthesis || shorthand ? "" : "()");
        editor.select(context.start(), context.end());
        editor.replaceSelection(replacement);
        if (parenthesis) editor.setCaretPosition(context.start() + item.name().length() + next - context.end() + 1);
        else if (!shorthand && !item.arguments().isEmpty()) editor.setCaretPosition(editor.getCaretPosition() - 1);
        showSignature(item);
    }

    private void showSignature(LuaCompletionCatalog.Item item) {
        var tip = editor.createToolTip();
        tip.setTipText(item.signature());
        signature = popup(tip);
        if (signature != null) signatureTimeout.restart();
    }

    private JComponent popup(JComponent contents) {
        try {
            var caret = editor.modelToView2D(editor.getCaretPosition());
            if (caret == null || !editor.getVisibleRect().contains(caret.getX(), caret.getCenterY())) return null;
            var root = SwingUtilities.getRootPane(editor);
            if (root == null) return null;
            JLayeredPane layer = root.getLayeredPane();
            Point position = SwingUtilities.convertPoint(editor, (int) caret.getX(), (int) caret.getMaxY() + 2, layer);
            Dimension preferred = contents.getPreferredSize();
            int width = Math.min(preferred.width, layer.getWidth()), height = Math.min(preferred.height, layer.getHeight());
            position.x = Math.max(0, Math.min(position.x, layer.getWidth() - width));
            if (position.y + height > layer.getHeight())
                position.y = Math.max(0, position.y - height - (int) caret.getHeight() - 4);
            contents.setBounds(position.x, position.y, width, height);
            layer.add(contents, JLayeredPane.POPUP_LAYER);
            layer.revalidate();
            layer.repaint(contents.getBounds());
            return contents;
        } catch (BadLocationException ignored) { return null; }
    }

    void close() {
        remove(choices);
        choices = null;
        arguments = null;
        hideSignature();
    }

    private void hideSignature() {
        signatureTimeout.stop();
        remove(signature);
        signature = null;
    }

    private static void remove(JComponent contents) {
        if (contents == null || contents.getParent() == null) return;
        var parent = contents.getParent();
        var bounds = contents.getBounds();
        parent.remove(contents);
        parent.repaint(bounds.x, bounds.y, bounds.width, bounds.height);
    }
}
