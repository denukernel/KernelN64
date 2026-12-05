package kerneln64.scripting;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import kerneln64.ui.CodeTextArea.Span;
import kerneln64.ui.ToolColors.Role;

/** Lexes Lua source for display, including Lua long strings and long comments. */
final class LuaSyntaxColors {
    private static final Set<String> KEYWORDS = Set.of("and", "break", "do", "else", "elseif", "end", "for",
        "function", "goto", "if", "in", "local", "not", "or", "repeat", "return", "then", "until", "while");
    private static final Set<String> LITERALS = Set.of("false", "nil", "true");
    private static final Pattern NUMBER = Pattern.compile(
        "0[xX](?:[0-9a-fA-F]+(?:\\.(?!\\.)[0-9a-fA-F]*)?|\\.[0-9a-fA-F]+)(?:[pP][+-]?\\d+)?"
        + "|(?:\\d+(?:\\.(?!\\.)\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");

    private LuaSyntaxColors() {}

    static List<Span> spans(String source) {
        var spans = new ArrayList<Span>();
        var number = NUMBER.matcher(source);
        int i = 0;
        while (i < source.length()) {
            int start = i;
            char ch = source.charAt(i++);
            Role role = null;
            if (ch == '-' && source.startsWith("-", i)) {
                int opening = longOpening(source, i + 1);
                i = opening < 0 ? endOfLine(source, i + 1) : longEnd(source, i + 1, opening);
                role = Role.MUTED;
            } else if (ch == '\'' || ch == '"') {
                i = quotedEnd(source, i, ch);
                role = Role.STRING;
            } else if (ch == '[' && longOpening(source, start) >= 0) {
                i = longEnd(source, start, longOpening(source, start));
                role = Role.STRING;
            } else if (identifierStart(ch)) {
                while (i < source.length() && identifierPart(source.charAt(i))) i++;
                String word = source.substring(start, i);
                if (KEYWORDS.contains(word)) role = Role.KEYWORD;
                else if (LITERALS.contains(word)) role = Role.NUMBER;
                else if (callFollows(source, i)) role = Role.FUNCTION;
            } else if ((Character.isDigit(ch) || ch == '.') && number.region(start, source.length()).lookingAt()) {
                i = number.end();
                role = Role.NUMBER;
            } else if (ch == '.' && source.startsWith(".", i)) {
                i += source.startsWith("..", i) ? 2 : 1;
            }
            if (role != null) spans.add(new Span(start, i, role));
        }
        return spans;
    }

    private static boolean identifierStart(char ch) { return ch == '_' || Character.isLetter(ch); }

    private static boolean identifierPart(char ch) { return identifierStart(ch) || Character.isDigit(ch); }

    private static boolean callFollows(String source, int offset) {
        while (offset < source.length() && Character.isWhitespace(source.charAt(offset))) offset++;
        return offset < source.length() && source.charAt(offset) == '(';
    }

    private static int endOfLine(String source, int offset) {
        while (offset < source.length() && source.charAt(offset) != '\n' && source.charAt(offset) != '\r') offset++;
        return offset;
    }

    private static int quotedEnd(String source, int offset, char quote) {
        while (offset < source.length()) {
            char ch = source.charAt(offset++);
            if (ch == quote) return offset;
            if (ch == '\n' || ch == '\r') return offset - 1;
            if (ch == '\\' && offset < source.length()) {
                char escape = source.charAt(offset++);
                if (escape == '\r' && source.startsWith("\n", offset)) offset++;
                if (escape == 'z')
                    while (offset < source.length() && Character.isWhitespace(source.charAt(offset))) offset++;
            }
        }
        return offset;
    }

    private static int longOpening(String source, int start) {
        if (start >= source.length() || source.charAt(start) != '[') return -1;
        int index = start + 1;
        while (index < source.length() && source.charAt(index) == '=') index++;
        return index < source.length() && source.charAt(index) == '[' ? index : -1;
    }

    private static int longEnd(String source, int start, int opening) {
        String delimiter = "]" + source.substring(start + 1, opening) + "]";
        int close = source.indexOf(delimiter, opening + 1);
        return close < 0 ? source.length() : close + delimiter.length();
    }
}
