package kerneln64.scripting;

import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.Shape;
import java.util.concurrent.ExecutionException;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import javax.swing.text.LayeredHighlighter;
import javax.swing.text.Position;
import javax.swing.text.View;
import kerneln64.ui.ToolColors.Role;

/** Debounces compile-only checks and applies results to the revision that produced them. */
final class LuaEditorDiagnostics implements DocumentListener {
    private final JTextArea editor;
    private final LuaLineNumbers numbers;
    private final Timer delay;
    private SwingWorker<LuaDiagnostics.Problem, Void> worker;
    private LuaDiagnostics.Problem problem;
    private Object mark;
    private long revision;
    private boolean closed;

    LuaEditorDiagnostics(JTextArea editor, JScrollPane scroll) {
        this.editor = editor;
        numbers = (LuaLineNumbers) scroll.getRowHeader().getView();
        delay = new Timer(300, event -> check());
        delay.setRepeats(false);
        editor.getDocument().addDocumentListener(this);
    }

    LuaDiagnostics.Problem problem() { return problem; }

    private void changed() {
        revision++;
        show(null);
        delay.restart();
    }

    private void check() {
        if (closed || worker != null || !editor.isEditable()) return;
        long requested = revision;
        String text = editor.getText();
        worker = new SwingWorker<>() {
            @Override protected LuaDiagnostics.Problem doInBackground() { return LuaDiagnostics.compile(text); }

            @Override protected void done() {
                worker = null;
                if (closed) return;
                if (requested != revision) {
                    if (!delay.isRunning()) delay.restart();
                    return;
                }
                try { show(get()); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch (ExecutionException error) { show(new LuaDiagnostics.Problem(0, "Syntax check failed.")); }
            }
        };
        worker.execute();
    }

    private void show(LuaDiagnostics.Problem next) {
        if (mark != null) editor.getHighlighter().removeHighlight(mark);
        mark = null;
        problem = next;
        numbers.problem(next);
        if (next == null || next.line() <= 0 || next.line() > editor.getLineCount()) return;
        try {
            int start = editor.getLineStartOffset(next.line() - 1);
            int end = Math.min(editor.getDocument().getLength(), editor.getLineEndOffset(next.line() - 1));
            String line = editor.getText(start, end - start);
            int first = 0, last = line.length();
            while (first < last && Character.isWhitespace(line.charAt(first))) first++;
            while (last > first && Character.isWhitespace(line.charAt(last - 1))) last--;
            if (last > first) mark = editor.getHighlighter().addHighlight(start + first, start + last, new Squiggle());
        } catch (BadLocationException ignored) { }
    }

    static void jump(JTextArea area, int line) {
        if (line < 1 || line > area.getLineCount()) return;
        try {
            int offset = area.getLineStartOffset(line - 1);
            area.setCaretPosition(offset);
            var rectangle = area.modelToView2D(offset);
            if (rectangle != null) area.scrollRectToVisible(rectangle.getBounds());
            area.requestFocusInWindow();
        } catch (BadLocationException ignored) { }
    }

    void close() {
        closed = true;
        delay.stop();
        if (worker != null) worker.cancel(false);
    }

    @Override public void insertUpdate(DocumentEvent event) { changed(); }
    @Override public void removeUpdate(DocumentEvent event) { changed(); }
    @Override public void changedUpdate(DocumentEvent event) {}

    private static final class Squiggle extends LayeredHighlighter.LayerPainter {
        @Override public void paint(Graphics g, int start, int end, Shape bounds, JTextComponent text) {}

        @Override public Shape paintLayer(Graphics g, int start, int end, Shape bounds, JTextComponent text, View view) {
            try {
                Rectangle region = view.modelToView(start, Position.Bias.Forward,
                    end, Position.Bias.Backward, bounds).getBounds();
                g.setColor(Role.ERROR.on(text.getBackground()));
                int y = region.y + region.height - 2;
                int right = region.x + region.width;
                for (int x = region.x; x < right; x += 4) {
                    g.drawLine(x, y, Math.min(x + 2, right), y - 2);
                    g.drawLine(Math.min(x + 2, right), y - 2, Math.min(x + 4, right), y);
                }
                return region;
            } catch (BadLocationException ignored) { return null; }
        }
    }
}
