package kerneln64.ui;

import java.awt.Graphics2D;
import java.util.List;
import java.util.function.Function;
import javax.swing.JTextArea;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.BasicTextAreaUI;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.PlainView;
import javax.swing.text.Utilities;
import javax.swing.text.View;

/** Paints token colors while keeping the standard text document, selection, and clipboard. */
public final class CodeTextArea extends JTextArea {
    public record Span(int start, int end, ToolColors.Role role) {}
    private final Function<String, List<Span>> tokenize;
    private final Timer update;
    // Swing installs the UI before the constructor initializes the first token list.
    private List<Span> spans = List.of();

    public CodeTextArea(int rows, int columns, Function<String, List<Span>> tokenize) {
        super(rows, columns);
        this.tokenize = tokenize;
        update = new Timer(70, event -> refreshColors());
        update.setRepeats(false);
        getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { changed(); }
            @Override public void removeUpdate(DocumentEvent event) { changed(); }
            @Override public void changedUpdate(DocumentEvent event) {}
        });
    }

    private void changed() {
        if (isEditable()) {
            spans = List.of();
            update.restart();
        } else {
            refreshColors();
        }
    }

    private void refreshColors() {
        spans = tokenize.apply(getText());
        repaint();
    }

    @Override public void updateUI() {
        setUI(new BasicTextAreaUI() {
            @Override public View create(Element element) {
                View standard = super.create(element);
                // Preserve Swing's wrapped and bidirectional layouts.
                return standard instanceof PlainView ? new ColorView(element) : standard;
            }
        });
    }

    private final class ColorView extends PlainView {
        ColorView(Element element) { super(element); }

        @Override protected float drawUnselectedText(Graphics2D painter, float x, float y, int start, int end)
                throws BadLocationException {
            List<Span> colors = spans;
            if (!isEnabled() || colors == null || colors.isEmpty())
                return super.drawUnselectedText(painter, x, y, start, end);
            int cursor = start;
            for (int i = firstOverlap(colors, start); i < colors.size(); i++) {
                Span span = colors.get(i);
                if (span.start >= end) break;
                if (cursor < span.start) x = super.drawUnselectedText(painter, x, y, cursor, span.start);
                int from = Math.max(cursor, span.start), to = Math.min(span.end, end);
                getDocument().getText(from, to - from, getLineBuffer());
                painter.setColor(span.role.on(getBackground()));
                x = Utilities.drawTabbedText(getLineBuffer(), x, y, painter, this, from);
                cursor = to;
            }
            return cursor < end ? super.drawUnselectedText(painter, x, y, cursor, end) : x;
        }
    }

    private static int firstOverlap(List<Span> colors, int start) {
        int low = 0, high = colors.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (colors.get(middle).end <= start) low = middle + 1;
            else high = middle;
        }
        return low;
    }
}
