package kerneln64.scripting;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import kerneln64.ui.ToolColors.Role;

/** Scrolls alongside the text and marks the line reported by the Lua parser. */
final class LuaLineNumbers extends JComponent implements DocumentListener {
    private static final int MARKER_WIDTH = 12;
    private final JTextArea editor;
    private LuaDiagnostics.Problem problem;

    static JScrollPane scroll(JTextArea editor) {
        var scroll = new JScrollPane(editor);
        scroll.setRowHeaderView(new LuaLineNumbers(editor));
        return scroll;
    }

    private LuaLineNumbers(JTextArea editor) {
        this.editor = editor;
        editor.getDocument().addDocumentListener(this);
        editor.addCaretListener(event -> repaint());
        editor.addPropertyChangeListener("font", event -> changed());
    }

    void problem(LuaDiagnostics.Problem next) {
        problem = next;
        setToolTipText(next == null || next.line() <= 0 ? null : next.message());
        repaint();
    }

    @Override public String getToolTipText(MouseEvent event) {
        if (problem == null || problem.line() <= 0 || event.getX() >= MARKER_WIDTH) return null;
        try { return lineAt(event.getY()) == problem.line() - 1 ? problem.message() : null; }
        catch (BadLocationException ignored) { return null; }
    }

    @Override public Dimension getPreferredSize() {
        int digits = Math.max(2, Integer.toString(editor.getLineCount()).length());
        int width = digits * editor.getFontMetrics(editor.getFont()).charWidth('0') + MARKER_WIDTH + 9;
        return new Dimension(width, editor.getPreferredSize().height);
    }

    @Override protected void paintComponent(Graphics g) {
        Color background = editor.getBackground(), muted = Role.MUTED.on(background);
        g.setColor(background);
        g.fillRect(0, 0, getWidth(), getHeight());
        Rectangle clip = g.getClipBounds();
        if (clip == null || editor.getWidth() == 0) return;
        g.setFont(editor.getFont());
        var metrics = g.getFontMetrics();
        try {
            int first = lineAt(clip.y);
            int active = editor.getLineOfOffset(editor.getCaretPosition());
            for (int row = first; row < editor.getLineCount(); row++) {
                var bounds = editor.modelToView2D(editor.getLineStartOffset(row));
                if (bounds == null || bounds.getY() >= clip.y + clip.height) break;
                int y = (int) bounds.getY(), baseline = y + metrics.getAscent();
                boolean error = problem != null && row + 1 == problem.line();
                g.setColor(error ? Role.ERROR.on(background) : row == active ? editor.getForeground() : muted);
                String label = Integer.toString(row + 1);
                g.drawString(label, getWidth() - 7 - metrics.stringWidth(label), baseline);
                if (error) g.fillOval(3, y + (metrics.getHeight() - 7) / 2, 7, 7);
            }
        } catch (BadLocationException ignored) { }
    }

    private int lineAt(int y) throws BadLocationException {
        int offset = editor.viewToModel2D(new Point(editor.getInsets().left, y));
        return editor.getLineOfOffset(Math.max(0, offset));
    }

    private void changed() { revalidate(); repaint(); }
    @Override public void insertUpdate(DocumentEvent event) { changed(); }
    @Override public void removeUpdate(DocumentEvent event) { changed(); }
    @Override public void changedUpdate(DocumentEvent event) { changed(); }
}
