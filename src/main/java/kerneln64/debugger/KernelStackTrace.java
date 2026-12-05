package kerneln64.debugger;

import java.nio.ByteBuffer;

/** Best-effort unwinding for fixed-size MIPS stack frames with a saved return address. */
final class KernelStackTrace {
    private record Frame(int size, int returnOffset, int width) {}

    static String describe(ByteBuffer ram, KernelRomMap map, int pc, int sp, int ra) {
        if (map == null) return "Select the .map from this ROM build to resolve the stack trace.\n";
        StringBuilder out = new StringBuilder("SYMBOLIZED STACK TRACE (best effort)\n");
        out.append("#0 ").append(map.format(pc)).append('\n');
        var visited = new java.util.HashSet<Long>();
        for (int depth = 1; depth <= 16; depth++) {
            if (!visited.add((Integer.toUnsignedLong(pc) << 32) | Integer.toUnsignedLong(sp))) break;
            var symbol = map.resolve(pc);
            if (symbol == null) break;
            Frame frame = prologue(ram, symbol, pc);
            if (frame == null || (depth > 1 && frame.returnOffset < 0)) break;
            if (frame.returnOffset >= 0) {
                int saved = KernelThreadReader.physical(ram, sp + frame.returnOffset, frame.width);
                if (saved < 0) break;
                ra = frame.width == 8 ? (int) ram.getLong(saved) : ram.getInt(saved);
            }
            int callSite = ra - 8;
            if (!isCall(ram, map, callSite)) break;
            out.append('#').append(depth).append(' ').append(map.format(callSite)).append('\n');
            sp += frame.size;
            pc = callSite;
        }
        out.append("Trace ends where a mapped caller and its frame could no longer be followed, or at 16 callers.\n");
        return out.toString();
    }

    private static Frame prologue(ByteBuffer ram, KernelRomMap.Symbol symbol, int pc) {
        int start = symbol.start();
        int end = Math.min(pc & 0x1FFFFFFF, Math.min(symbol.end(), start + 128));
        if (KernelThreadReader.physical(ram, pc, 4) < 0) return null;
        int size = 0, offset = -1, width = 0;
        for (int p = start; p < end; p += 4) {
            int word = ram.getInt(p), op = word >>> 26;
            int immediate = (short) word;
            if ((word & 0xFFFF0000) == 0x27BD0000 || (word & 0xFFFF0000) == 0x67BD0000) {
                if (size != 0 || immediate >= 0 || (immediate & 7) != 0) return null;
                size = -immediate;
            }
            if ((word & 0xFFFF0000) == 0xAFBF0000 || (word & 0xFFFF0000) == 0xFFBF0000) {
                width = op == 63 ? 8 : 4;
                if (immediate < 0 || immediate > size - width || (immediate & (width - 1)) != 0) return null;
                offset = immediate;
            }
            int function = word & 63;
            if ((op >= 1 && op <= 7) || (op >= 20 && op <= 23)
                || (op == 0 && (function == 8 || function == 9))) break;
        }
        // After a stack pop the saved RA slot belongs to an old frame.
        int previous = (pc & 0x1FFFFFFF) - 4;
        if (previous >= start) {
            int word = ram.getInt(previous);
            if (((word & 0xFFFF0000) == 0x27BD0000 || (word & 0xFFFF0000) == 0x67BD0000)
                && (short) word > 0) return null;
        }
        return new Frame(size, offset, width);
    }

    private static boolean isCall(ByteBuffer ram, KernelRomMap map, int pc) {
        int p = KernelThreadReader.physical(ram, pc, 4);
        if (p < 0 || map.resolve(pc) == null) return false;
        int word = ram.getInt(p);
        return word >>> 26 == 3 || (word & 0xFC1FFFFF) == 0x0000F809;
    }
}
