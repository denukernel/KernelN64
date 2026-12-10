package kerneln64.corruptor;

import java.util.*;

/** Bounded US sequence decoder. Edits keep command widths, branches and banks intact. */
public final class Sm64M64Corruption {
    public enum Mode {
        OFF, DURATION, POSITION, SHORT_NOTES, NOTE_LENGTH, FULL_REMIX;
        @Override public String toString() { return name().toLowerCase(Locale.ROOT).replace('_', ' '); }
    }
    private record Cursor(int offset, long stack, boolean large) {}
    private record Instruction(int script, int width, boolean large) {}
    private record Beat(int offset, int tick, boolean explicit) {}
    record Jump(int command, boolean large, int firstDestination, int endDestination) {}
    record Remix(byte[] sequence, Map<Integer, Jump> jumps, List<Integer> destinations, boolean supported) {}
    private final byte[] data;
    private final Map<Integer, Instruction> instructions = new TreeMap<>();
    private final Set<Integer> entries = new HashSet<>();
    private final Set<Integer> notes = new TreeSet<>();
    private final byte[] owners;
    private boolean valid = true;
    private int initialLargeMask, setupEnd;

    private Sm64M64Corruption(byte[] data) { this.data = data; owners = new byte[data.length]; }
    private int at(int p) { if (p < 0 || p >= data.length) throw new IllegalArgumentException(); return data[p] & 255; }
    private int word(int p) { return at(p) * 256 + at(p + 1); }
    private int variable(int p) { return at(p) >= 128 ? 2 : 1; }

    public static byte[] edit(byte[] original, Mode mode, int seed, int intensity) {
        return edit(original, Set.of(mode), seed, intensity);
    }

    public static byte[] edit(byte[] original, Set<Mode> modes, int seed, int intensity) {
        return prepare(original, modes, seed, intensity).sequence;
    }

    static Remix prepare(byte[] original, Set<Mode> modes, int seed, int intensity) {
        if (modes.isEmpty() || modes.equals(Set.of(Mode.OFF))) return unchanged(original);
        var decoder = new Sm64M64Corruption(original.clone());
        try {
            decoder.readSetup();
            decoder.trace(0, 0, false);
            if (!decoder.valid || decoder.notes.isEmpty()) return unchanged(original);
            boolean fullRemix = modes.contains(Mode.FULL_REMIX);
            if (fullRemix) decoder.remixRhythm(new Random(seed ^ 0x52485954), intensity);
            for (Mode mode : new Mode[] {Mode.DURATION, Mode.POSITION, Mode.NOTE_LENGTH, Mode.SHORT_NOTES}) {
                if (modes.contains(mode)) decoder.change(mode, new Random(seed), intensity);
            }
            return fullRemix ? decoder.remix() : new Remix(decoder.data, Map.of(), List.of(), false);
        } catch (IllegalArgumentException error) { return unchanged(original); }
    }

    private static Remix unchanged(byte[] original) {
        return new Remix(original.clone(), Map.of(), List.of(), false);
    }

    private void remixRhythm(Random random, int intensity) {
        int nextPair = 0;
        for (var entry : instructions.entrySet()) {
            int first = entry.getKey();
            Instruction ins = entry.getValue();
            if (ins.script != 2 || first < nextPair || !(at(first) == 0xc0 || explicitNote(first, ins.large))) continue;
            int second = first + ins.width;
            if (!explicitNote(second, ins.large) || entries.contains(second)) continue;
            int following = second + instructions.get(second).width;
            // The next explicit note resets the inherited delay. Keep the pair away
            // from any alternate entry to the moved note and preserve the pair's end tick.
            if (!explicitNote(following, ins.large) || random.nextInt(100) >= intensity) continue;
            int left = delayAt(first), right = delayAt(second), total = left + right;
            if (left == 0 || right == 0) continue;
            int firstWidth = variable(first + 1), secondWidth = variable(second + 1);
            int min = Math.max(1, total - (secondWidth == 1 ? 127 : 32767));
            int max = Math.min(total - 1, firstWidth == 1 ? 127 : 32767);
            if (min >= max) continue;
            int replacement = min + random.nextInt(max - min);
            if (replacement >= left) replacement++;
            writeDelay(first, firstWidth, replacement);
            writeDelay(second, secondWidth, total - replacement);
            nextPair = following;
        }
        for (int p : notes) {
            Instruction ins = instructions.get(p);
            if (!ins.large || (at(p) & 0xc0) == 0x40 || random.nextInt(100) >= intensity) continue;
            int gate = p + ins.width - 1;
            int replacement = random.nextInt(255);
            if (replacement >= at(gate)) replacement++;
            data[gate] = (byte) replacement;
        }
    }

    private boolean explicitNote(int offset, boolean large) {
        Instruction ins = instructions.get(offset);
        return ins != null && ins.script == 2 && ins.large == large && hasNoteDelay(at(offset), large);
    }

    private static boolean hasNoteDelay(int op, boolean large) {
        return op < 0x40 || large && op < 0x80;
    }

    private Remix remix() {
        var jumps = new HashMap<Integer, Jump>();
        var destinations = new ArrayList<Integer>();
        var phrase = new ArrayList<Beat>();
        int previousEnd = -1, tick = 0, lastDelay = 0;
        boolean large = false;
        for (var entry : instructions.entrySet()) {
            int offset = entry.getKey(), op = at(offset);
            Instruction ins = entry.getValue();
            boolean timed = ins.script == 2 && op <= 0xc0;
            if (!timed || offset != previousEnd || entries.contains(offset) || ins.large != large) {
                planPhrase(phrase, jumps, destinations);
                phrase.clear();
                tick = lastDelay = 0;
            }
            previousEnd = offset + ins.width;
            large = ins.large;
            if (!timed) continue;
            int format = op & 0xc0;
            boolean explicit = hasNoteDelay(op, large);
            phrase.add(new Beat(offset, tick, explicit));
            if (explicit || op == 0xc0) {
                int delay = delayAt(offset);
                tick += delay;
                if (explicit) lastDelay = delay;
            } else if (format == 0x80) tick += lastDelay;
        }
        planPhrase(phrase, jumps, destinations);
        return new Remix(data, Map.copyOf(jumps), List.copyOf(destinations), true);
    }

    private void planPhrase(List<Beat> phrase, Map<Integer, Jump> jumps, List<Integer> destinations) {
        // Only skip notes and rests within one uninterrupted layer phrase. A destination
        // with explicit timing initializes the delay reused by any following short notes.
        int split = phrase.size() / 2;
        if (split < 4) return;
        int first = destinations.size();
        for (int i = split; i < phrase.size(); i++) {
            Beat beat = phrase.get(i);
            if (beat.explicit && delayAt(beat.offset) != 0) destinations.add(beat.offset);
        }
        int earliest = first;
        int destIndex = split;
        for (int i = 1; i < split; i++) {
            Beat source = phrase.get(i), current = phrase.get(i - 1);
            if (at(current.offset) >= 0xc0) continue;
            while (destIndex < phrase.size()) {
                Beat dest = phrase.get(destIndex);
                if (dest.tick - source.tick >= 96 && dest.offset - source.offset >= 24) break;
                if (earliest < destinations.size() && dest.offset == destinations.get(earliest)) earliest++;
                destIndex++;
            }
            if (earliest == destinations.size()) break;
            jumps.put(source.offset, new Jump(at(current.offset), instructions.get(current.offset).large,
                    earliest, destinations.size()));
        }
    }

    private int delayAt(int offset) {
        return variable(offset + 1) == 1 ? at(offset + 1) : word(offset + 1) & 0x7fff;
    }

    private void writeDelay(int offset, int width, int delay) {
        data[offset + 1] = (byte) (width == 1 ? delay : 0x80 | delay >>> 8);
        if (width == 2) data[offset + 2] = (byte) delay;
    }

    private void readSetup() {
        for (int p = 0; p < data.length;) {
            int op = at(p);
            if (op == 0xfd || op == 0xfe) { setupEnd = p; return; }
            if (op >= 0xf5) return;
            int args = arguments(0, p, op, false);
            if (args < 0 || p + args >= data.length) return;
            if (op >= 0x90 && op <= 0x9f) {
                int bit = 1 << (op & 15);
                initialLargeMask &= ~bit;
                if (at(word(p + 1)) == 0xc4) initialLargeMask |= bit;
            } else if (op == 0xd6 || op == 0xd7) initialLargeMask &= ~word(p + 1);
            p += args + 1;
        }
    }

    private boolean protect(int p, int size) {
        if (p < 0 || p > data.length - size) return false;
        for (int i = p; i < p + size; i++) if (owners[i] == 1) return false;
        Arrays.fill(owners, p, p + size, (byte) 2);
        return true;
    }

    private void trace(int script, int root, boolean initialLarge) {
        // Separate work queues for all script levels prevent Java recursion on guest calls.
        record Work(int script, int root, boolean large) {}
        var roots = new ArrayDeque<Work>();
        var traced = new HashSet<Work>();
        roots.add(new Work(script, root, initialLarge));
        int budget = data.length * 16;
        while (!roots.isEmpty() && valid) {
            Work work = roots.removeFirst();
            if (!traced.add(work)) continue;
            var pending = new ArrayDeque<Cursor>();
            var seen = new HashSet<Cursor>();
            pending.push(new Cursor(work.root, 0, work.large));
            while (!pending.isEmpty() && valid) {
                Cursor cursor = pending.pop();
                if (!seen.add(cursor)) continue;
                if (--budget <= 0) { valid = false; break; }
                int p = cursor.offset, op = at(p), kind = work.script;
                boolean large = cursor.large;
                int width = 1 + arguments(kind, p, op, large);
                if (width <= 0 || p > data.length - width) { valid = false; break; }
                Instruction record = new Instruction(kind, width, large);
                Instruction old = instructions.get(p);
                if (old != null && !old.equals(record)) { valid = false; break; }
                if (old == null) {
                    for (int i = p; i < p + width; i++) if (owners[i] != 0) valid = false;
                    if (!valid) break;
                    Arrays.fill(owners, p, p + width, (byte) 1);
                    instructions.put(p, record);
                }
                if (kind == 0 && op >= 0x90 && op <= 0x9f)
                    roots.add(new Work(1, word(p + 1), (initialLargeMask & (1 << (op & 15))) != 0));
                if (kind == 0 && op == 0xd7 && p > setupEnd && (word(p + 1) & initialLargeMask) != 0) valid = false;
                if (kind == 0 && (op == 0xd1 || op == 0xd2) && !protect(word(p + 1), 16)) valid = false;
                if (kind == 1) {
                    if (op == 0xc3 || op == 0xc4) large = op == 0xc4;
                    if (op >= 0x10 && op <= 0x1f) roots.add(new Work(1, word(p + 1), (initialLargeMask & (1 << (op & 15))) != 0));
                    if (op >= 0x90 && op <= 0x9f) {
                        entries.add(word(p + 1)); roots.add(new Work(2, word(p + 1), large));
                    }
                    if (op == 0xda && !protectEnvelope(word(p + 1))) { valid = false; break; }
                }
                if (kind == 2 && op < 0xc0) notes.add(p);
                int next = p + width;
                long stack = cursor.stack;
                if (op == 0xf3 && kind == 1) continue;
                if (op == 0xff) {
                    if (stack == 0) continue;
                    next = (int) (stack & 0xffff) - 1; stack >>>= 16;
                } else if (op == 0xf6 || op == 0xf7) {
                    if (stack == 0) { valid = false; break; }
                    if (op == 0xf7) pending.push(new Cursor((int) (stack & 0xffff) - 1, stack, large));
                    stack >>>= 16;
                } else if (op == 0xf8 || op == 0xfc) {
                    if ((stack >>> 48) != 0 || next >= 65535) { valid = false; break; }
                    stack = (stack << 16) | (next + 1);
                    if (op == 0xfc) {
                        entries.add(next);
                        next = word(p + 1);
                    }
                } else if (op == 0xf5 || op == 0xf9 || op == 0xfa) {
                    int target = word(p + 1); entries.add(target);
                    pending.push(new Cursor(target, stack, large));
                } else if (op == 0xfb) next = word(p + 1);
                if (op >= 0xf5 && op != 0xfd && op != 0xfe) entries.add(next);
                pending.push(new Cursor(next, stack, large));
            }
        }
    }

    private boolean protectEnvelope(int root) {
        var seen = new HashSet<Integer>();
        int p = root;
        while (seen.add(p)) {
            if (!protect(p, 4)) return false;
            int delay = (short) word(p);
            if (delay == 0 || delay == -1) return true;
            p = delay == -2 ? root + word(p + 2) * 4 : delay == -3 ? root : p + 4;
        }
        return true;
    }

    private int arguments(int script, int p, int op, boolean large) {
        if (op == 0xff || op == 0xf7) return 0;
        if (op == 0xf8) return 1;
        if (op == 0xfb || op == 0xfc) return 2;
        if (script != 2) {
            if (op == 0xf5 || op == 0xf9 || op == 0xfa) return 2;
            if (op == 0xfe || op == 0xf1) return 0;
            if (op == 0xfd) return variable(p + 1);
            if (op == 0xf2) return 1;
        }
        if (script == 0) {
            if (op >= 0x90 && op <= 0x9f || op == 0xd1 || op == 0xd2 || op == 0xd6 || op == 0xd7) return 2;
            if (op == 0xc8 || op == 0xc9 || op == 0xcc || op == 0xd0 || op == 0xd3 || op == 0xd5 || op >= 0xda && op <= 0xdf) return 1;
            if (op <= 0xaf || op == 0xd4 || op == 0xd8 || op == 0xd9) return 0;
        } else if (script == 1) {
            if (op >= 0x10 && op <= 0x1f || op >= 0x90 && op <= 0x9f || op == 0xda || op == 0xde) return 2;
            if (op >= 0x30 && op <= 0x4f || op == 0xc1 || op == 0xc6 || op == 0xc8 || op == 0xc9 || op == 0xca || op == 0xcc
                    || op >= 0xd0 && op <= 0xd4 || op >= 0xd6 && op <= 0xd9 || op >= 0xdb && op <= 0xdd
                    || op == 0xdf || op == 0xe0 || op == 0xe3) return 1;
            if (op == 0xe1 || op == 0xe2) return 3;
            if (op <= 0x0f || op >= 0x20 && op <= 0x2f || op >= 0x50 && op <= 0x8f || op >= 0xa0 && op <= 0xaf
                    || op == 0xc3 || op == 0xc4 || op == 0xf3 || op == 0xf6) return 0;
        } else {
            if (op < 0x40) return variable(p + 1) + (large ? 2 : 0);
            if (op < 0x80) return large ? variable(p + 1) + 1 : 0;
            if (op < 0xc0) return large ? 2 : 0;
            if (op == 0xc0 || op == 0xc3) return variable(p + 1);
            if (op == 0xc1 || op == 0xc2 || op == 0xc6 || op == 0xc9 || op == 0xca) return 1;
            if (op == 0xc4 || op == 0xc5 || op == 0xc8 || op >= 0xd0 && op <= 0xef) return 0;
            if (op == 0xc7) return 2 + (at(p + 1) >= 128 ? 1 : variable(p + 3));
        }
        return -2;
    }

    private void change(Mode mode, Random random, int intensity) {
        if (mode == Mode.OFF) return;
        for (int p : notes) {
            if (random.nextInt(100) >= intensity) continue;
            Instruction instruction = instructions.get(p);
            int format = at(p) & 0xc0;
            if (mode == Mode.POSITION) {
                int next = p + instruction.width;
                // Move note events only between adjacent identical encodings, never branch destinations.
                if (entries.contains(p) || entries.contains(next) || !notes.contains(next)
                        || !instruction.equals(instructions.get(next)) || (at(next) & 0xc0) != format) continue;
                for (int i = 0; i < instruction.width; i++) {
                    byte value = data[p + i]; data[p + i] = data[next + i]; data[next + i] = value;
                }
            } else if (mode == Mode.DURATION && hasNoteDelay(at(p), instruction.large)) {
                int width = variable(p + 1);
                int value = delayAt(p);
                int replacement = Math.clamp(Math.round(value * (0.5 + random.nextDouble())), width == 1 ? 1 : 128, width == 1 ? 127 : 32767);
                writeDelay(p, width, replacement);
            } else if ((mode == Mode.SHORT_NOTES || mode == Mode.NOTE_LENGTH) && instruction.large && format != 0x40) {
                // Gate time removes a fraction of a note, without changing the sequencer clock.
                data[p + instruction.width - 1] = (byte) (mode == Mode.SHORT_NOTES ? 220 + random.nextInt(35) : random.nextInt(255));
            }
        }
    }
}
