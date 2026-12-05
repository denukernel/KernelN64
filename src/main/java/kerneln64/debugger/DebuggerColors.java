package kerneln64.debugger;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import kerneln64.ui.CodeTextArea.Span;
import kerneln64.ui.ToolColors.Role;

/** Recognizes the existing debugger display formats without changing their text or addresses. */
final class DebuggerColors {
    private static final Pattern TRACE = Pattern.compile("(?m)^([\\dA-F]{8})  ([\\dA-F]{8})  (\\S+)(.*)$");
    private static final Pattern OPERAND = Pattern.compile("\\$[a-zA-Z][\\w]*|0x[\\dA-Fa-f]+|\\b[\\dA-F]{8}\\b|[-+]?\\b\\d+\\b");
    private static final Pattern DIAGNOSIS = Pattern.compile("(?m)"
        + "(?<fault>^\\h*(?:THREAD FAULT:|FAULT EVIDENCE:|SAVED FAULT\\b|Monitor unavailable:).*)"
        + "|(?<warning>^\\h*(?:AUTO-PAUSED:|(?:TH4 )?SUSPECTED[^\\n:]*:|AUDIO HANDSHAKE FREEZE SUSPECTED:"
        + "|STALE\\b|THREAD STOPPED:).*"
        + "|\\b(?:WAITING|STOPPED|EMULATION PAUSED)\\b)"
        + "|(?<heading>^(?:KERNELN64 KERNEL THREAD DIAGNOSTIC MONITOR|ID +ROLE.*|GUEST THREAD HEALTH"
        + "|SYMBOLIZED STACK TRACE.*|STACK MEMORY.*))"
        + "|(?<current>^>|\\b(?:RUNNING|RUNNABLE|LIVE)\\b)"
        + "|(?<address>\\b(?:[\\dA-F]{16}|[\\dA-F]{8})\\b)"
        + "|(?<register>\\b(?:r\\d{1,2}|Status|Cause|BadVAddr|EPC|PC|HI|LO)\\b)");

    private DebuggerColors() {}

    static List<Span> trace(String text) {
        var spans = new ArrayList<Span>();
        var lines = TRACE.matcher(text);
        var operands = OPERAND.matcher(text);
        while (lines.find()) {
            spans.add(new Span(lines.start(1), lines.end(1), Role.ADDRESS));
            spans.add(new Span(lines.start(2), lines.end(2), Role.MUTED));
            spans.add(new Span(lines.start(3), lines.end(3), instruction(lines.group(3))));
            operands.region(lines.start(4), lines.end(4));
            while (operands.find()) {
                String operand = operands.group();
                Role role = operand.startsWith("$") ? Role.STRING : operand.matches("[\\dA-F]{8}") ? Role.ADDRESS : Role.NUMBER;
                spans.add(new Span(operands.start(), operands.end(), role));
            }
        }
        return spans;
    }

    static List<Span> diagnosis(String text) {
        var spans = new ArrayList<Span>();
        var tokens = DIAGNOSIS.matcher(text);
        while (tokens.find()) {
            Role role;
            if (tokens.group("fault") != null) role = Role.ERROR;
            else if (tokens.group("warning") != null) role = Role.WARNING;
            else if (tokens.group("heading") != null) role = Role.KEYWORD;
            else if (tokens.group("current") != null) role = Role.STRING;
            else if (tokens.group("address") != null) role = Role.ADDRESS;
            else role = Role.FUNCTION;
            spans.add(new Span(tokens.start(), tokens.end(), role));
        }
        return spans;
    }

    static Role instruction(String text) {
        int space = text.indexOf(' ');
        String mnemonic = space < 0 ? text : text.substring(0, space);
        return switch (mnemonic) {
            case "Unmapped", "BREAK", "SYSCALL" -> Role.ERROR;
            case "NOP" -> Role.MUTED;
            case "J", "JR", "JAL", "JALR", "BEQ", "BEQL", "BNE", "BNEL", "BGEZ", "BGTZ", "BLEZ", "BLTZ",
                 "BGEZAL", "BLTZAL", "BGEZL", "BGTZL", "BLEZL", "BLTZL", "BGEZALL", "BLTZALL",
                 "BC1F", "BC1T", "BC1FL", "BC1TL", "ERET" -> Role.KEYWORD;
            default -> Role.FUNCTION;
        };
    }
}
