package kerneln64.scripting;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import kerneln64.ui.CodeTextArea.Span;
import kerneln64.ui.ToolColors.Role;
import org.luaj.vm2.compiler.LuaC;

/** LuaJ syntax and traceback locations, without loading or executing user code. */
final class LuaDiagnostics {
    record Problem(int line, String message) {}
    record Location(String source, int line) {}
    private static final Pattern LOCATION = Pattern.compile("^\\h*(?:(?:script error|onstop):\\h*)?@?([^\\r\\n]+?):(\\d+)(?=[:\\s]|$)");
    private static final String SYNTAX = "Syntax error";
    private static final int MAX_HOST_FRAMES = 20;
    private static final int MAX_ERROR_CHARS = 16_384;

    private LuaDiagnostics() {}

    static Problem compile(String source) {
        if (source.length() > LuaScripts.MAX_SOURCE) return new Problem(0, "Script is too large to check (maximum 256k characters).");
        try {
            LuaC.instance.compile(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)), "@editor");
            return null;
        } catch (IOException | RuntimeException | StackOverflowError error) {
            String message = message(error);
            var match = LOCATION.matcher(message);
            if (match.find() && match.group(1).equals("editor")) {
                int line = parseLine(match.group(2));
                String rest = message.substring(match.end()).stripLeading();
                if (rest.startsWith(":")) rest = rest.substring(1).stripLeading();
                return new Problem(line, rest);
            }
            return new Problem(0, message);
        }
    }

    static String syntaxText(Problem problem) {
        if (problem == null) return "";
        String line = problem.line > 0 ? ":" + problem.line : "";
        return SYNTAX + line + ": " + problem.message;
    }

    static Location location(String text) {
        var match = LOCATION.matcher(text);
        if (!match.find()) return null;
        int line = parseLine(match.group(2));
        return line > 0 ? new Location(match.group(1), line) : null;
    }

    static Location nestedSyntaxLocation(String text) {
        var parent = LOCATION.matcher(text);
        if (!parent.find() || parent.end() >= text.length() || !Character.isWhitespace(text.charAt(parent.end())))
            return null;
        // LuaJ adds the require call site in front of a module compilation error.
        String detail = text.substring(parent.end()).stripLeading();
        var child = LOCATION.matcher(detail);
        if (!child.find() || child.end() >= detail.length() || detail.charAt(child.end()) != ':') return null;
        int line = parseLine(child.group(2));
        return line > 0 ? new Location(child.group(1), line) : null;
    }

    static boolean isSyntax(Location location) { return location.source.equals(SYNTAX); }

    static List<Span> errorColors(String text) {
        var spans = new ArrayList<Span>();
        for (int start = 0; start < text.length();) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = text.length();
            if (end > start) {
                String row = text.substring(start, end);
                Location link = location(row);
                Role color = row.stripLeading().startsWith(SYNTAX) || !row.startsWith("\t") ? Role.ERROR
                    : link == null ? Role.MUTED : Role.ADDRESS;
                spans.add(new Span(start, end, color));
            }
            start = end + 1;
        }
        return spans;
    }

    static String failure(Throwable error) {
        String message = message(error);
        if (message.contains("\nstack traceback:")) return message;
        Throwable cause = error.getCause();
        if (cause == null && !(error instanceof org.luaj.vm2.LuaError)) cause = error;
        if (cause == null || cause.getStackTrace().length == 0) return message;
        var report = new StringBuilder(message).append("\nHost stack trace:");
        StackTraceElement[] frames = cause.getStackTrace();
        for (int i = 0; i < Math.min(frames.length, MAX_HOST_FRAMES); i++) report.append("\n\tat ").append(frames[i]);
        return report.toString();
    }

    static String limitReport(String report) {
        if (report.length() <= MAX_ERROR_CHARS) return report;
        int trace = report.indexOf("\nstack traceback:");
        if (trace < 0) trace = report.indexOf("\nHost stack trace:");
        if (trace > 2_048) report = report.substring(0, 2_048) + "..." + report.substring(trace);
        return report.length() <= MAX_ERROR_CHARS ? report : report.substring(0, MAX_ERROR_CHARS - 4) + "\n...";
    }

    private static String message(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static int parseLine(String value) {
        try { return Integer.parseInt(value); }
        catch (NumberFormatException tooLarge) { return 0; }
    }
}
