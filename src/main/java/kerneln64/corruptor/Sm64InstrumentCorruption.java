package kerneln64.corruptor;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;

/** US extended SM64 instrument banks, as read by the game's CTL/TBL loader. */
public final class Sm64InstrumentCorruption {
    public enum Mode {
        OFF("off"), SHUFFLE("shuffle within each bank"), RANDOM("random instruments from the rom"),
        REPLACE("replace with chosen instrument");

        private final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public record Instrument(int bank, int slot, String name) {
        @Override public String toString() {
            String slotLabel = String.format("bank %02x / slot %02x", bank, slot);
            return name == null ? slotLabel : name + " (" + slotLabel + ")";
        }
    }

    record Patch(int offset, byte[] data) {}
    record Result(List<Patch> patches, int slots, int sequences, int changedBytes) {
        static final Result NONE = new Result(List.of(), 0, 0, 0);
    }
    private record Bank(int id, ByteBuffer data, int sampleBase, int sampleSize) {
        int instruments() { return data.getInt(0); }
        int drums() { return data.getInt(4); }
        int read(int offset) { return data.getInt(16 + offset); }
        byte[] bytes(int offset, int size) {
            byte[] result = new byte[size];
            data.get(16 + offset, result);
            return result;
        }
    }
    private record Program(Bank bank, int slot, int offset, List<Integer> tone) {
        int sample() { return tone.get(3); }
    }
    private record Reference(int bank, int offset) {}

    private static final int CTL = 0x57b720;
    private static final int TBL = 0x593560;
    private static final int BANK_SETS = 0x7cc620;
    private static final int MUSIC_BANK = 0x0b;
    private static final int BANK_COUNT = 0x26;
    private static final int SEQUENCE_COUNT = 35;
    // This region of the fingerprinted 24 MiB image is filled with 01 padding.
    private static final int SCRATCH = 0x11b0000;
    private static final int SCRATCH_LIMIT = 0x11e0000;

    private Sm64InstrumentCorruption() {}

    public static List<Instrument> instruments(ByteBuffer rom) {
        Map<Integer, List<Program>> programs = readPrograms(rom);
        Map<Integer, String> names = new HashMap<>();
        // Label each main sample using known slots in the US banks.
        name(names, programs, 0x0e, 0, "strings");
        name(names, programs, 0x0e, 3, "pizzicato strings");
        name(names, programs, 0x0e, 4, "trombone");
        name(names, programs, 0x0e, 5, "crystal rhodes");
        name(names, programs, 0x13, 6, "sine bass");
        name(names, programs, 0x14, 0, "music box");
        name(names, programs, 0x1d, 0, "bowser organ");
        name(names, programs, 0x1d, 5, "boys choir");
        name(names, programs, 0x22, 0, "brass");
        name(names, programs, 0x22, 6, "slap bass");
        name(names, programs, 0x22, 7, "percussive synth");
        name(names, programs, 0x22, 8, "electric guitar");
        name(names, programs, 0x22, 10, "hi-hat");
        name(names, programs, 0x22, 11, "splash cymbal");
        return programs.values().stream().flatMap(Collection::stream)
                .map(program -> new Instrument(program.bank.id, program.slot, names.get(program.sample())))
                .sorted(Comparator.comparing(Instrument::name, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparingInt(Instrument::bank).thenComparingInt(Instrument::slot))
                .toList();
    }

    private static void name(Map<Integer, String> names, Map<Integer, List<Program>> programs,
                             int bank, int slot, String name) {
        for (Program program : programs.get(bank)) {
            if (program.slot == slot) names.put(program.sample(), name);
        }
    }

    private static Map<Integer, List<Program>> readPrograms(ByteBuffer rom) {
        Map<Integer, List<Program>> banks = new LinkedHashMap<>();
        for (int id = MUSIC_BANK; id < BANK_COUNT; id++) {
            int ctlEntry = tableEntry(CTL, id), tblEntry = tableEntry(TBL, id);
            Bank bank = new Bank(id, rom.slice(CTL + rom.getInt(ctlEntry), rom.getInt(ctlEntry + 4)),
                    TBL + rom.getInt(tblEntry), rom.getInt(tblEntry + 4));
            List<Program> programs = new ArrayList<>();
            for (int slot = 0; slot < bank.instruments(); slot++) {
                int offset = bank.read(4 + slot * 4);
                if (offset == 0) continue;
                List<Integer> tone = new ArrayList<>();
                tone.add(bank.read(offset));
                for (int sound = offset + 8; sound <= offset + 24; sound += 8) {
                    int sample = bank.read(sound);
                    tone.add(sample == 0 ? 0 : sampleAddress(bank, sample));
                    tone.add(bank.read(sound + 4));
                }
                programs.add(new Program(bank, slot, offset, List.copyOf(tone)));
            }
            banks.put(id, List.copyOf(programs));
        }
        return banks;
    }

    private static int sampleAddress(Bank bank, int sample) {
        return bank.sampleBase + bank.read(sample + 4);
    }

    static Result prepare(ByteBuffer rom, Mode mode, Instrument instrument, Set<Integer> sequences,
                          int seed, int intensity) throws IOException {
        if (Short.toUnsignedInt(rom.getShort(CTL + 2)) != BANK_COUNT
                || Short.toUnsignedInt(rom.getShort(TBL + 2)) != BANK_COUNT)
            throw new IOException("Unexpected instrument tables.");
        Map<Integer, List<Program>> programs = readPrograms(rom);
        Map<List<Integer>, Program> distinct = new LinkedHashMap<>();
        for (List<Program> bank : programs.values()) {
            for (Program program : bank) distinct.putIfAbsent(program.tone, program);
        }
        Program chosen = null;
        if (mode == Mode.REPLACE) {
            chosen = programs.getOrDefault(instrument.bank, List.of()).stream()
                    .filter(program -> program.slot == instrument.slot).findFirst()
                    .orElseThrow(() -> new IOException("The selected instrument slot is empty."));
        }

        ByteBuffer sets = ByteBuffer.allocate(0x100).put(rom.slice(BANK_SETS, 0x100));
        Set<Integer> selectedBanks = new TreeSet<>(), sharedBanks = new HashSet<>();
        for (int id = 0; id < SEQUENCE_COUNT; id++) {
            int index = Short.toUnsignedInt(sets.getShort(id * 2));
            int count = Byte.toUnsignedInt(sets.get(index));
            Set<Integer> banks = sequences.contains(id) ? selectedBanks : sharedBanks;
            for (int i = 1; i <= count; i++) banks.add(Byte.toUnsignedInt(sets.get(index + i)));
        }

        int capacity = BANK_COUNT + (int) selectedBanks.stream().filter(sharedBanks::contains).count();
        if (capacity > 64) throw new IOException("Too many instrument banks.");
        int headerSize = align(4 + capacity * 8, 16);
        ByteBuffer ctl = ByteBuffer.allocate(headerSize).put(rom.slice(CTL, headerSize));
        ByteBuffer tbl = ByteBuffer.allocate(headerSize).put(rom.slice(TBL, headerSize));
        List<Patch> patches = new ArrayList<>();
        ByteBuffer scratch = ByteBuffer.allocate(SCRATCH_LIMIT - SCRATCH);
        Map<Integer, Integer> bankIds = new HashMap<>();
        int count = BANK_COUNT, slots = 0;
        for (int bankId : selectedBanks) {
            List<Program> original = programs.get(bankId);
            if (original == null || original.isEmpty()) continue;
            List<Program> replacements = replace(original, mode, chosen, distinct.values(), new Random(seed ^ bankId), intensity);
            int changed = 0;
            for (int i = 0; i < original.size(); i++) {
                if (!original.get(i).tone.equals(replacements.get(i).tone)) changed++;
            }
            if (changed == 0) continue;
            slots += changed;
            Bank bank = original.getFirst().bank;
            byte[] data = mode == Mode.SHUFFLE ? shuffleBank(bank, original, replacements)
                    : new BankWriter(bank).write(original, replacements);
            int target = sharedBanks.contains(bankId) ? count++ : bankId;
            bankIds.put(bankId, target);
            int offset = store(scratch, data);
            putEntry(ctl, target, offset - CTL, data.length);
            putEntry(tbl, target, bank.sampleBase - TBL, bank.sampleSize);
        }
        if (slots == 0) return Result.NONE;
        int affected = 0;
        for (int id : sequences) {
            int index = Short.toUnsignedInt(sets.getShort(id * 2));
            boolean changed = false;
            for (int i = 1; i <= Byte.toUnsignedInt(sets.get(index)); i++) {
                int offset = index + i;
                Integer target = bankIds.get(Byte.toUnsignedInt(sets.get(offset)));
                if (target != null) {
                    sets.put(offset, target.byteValue());
                    changed = true;
                }
            }
            if (changed) affected++;
        }

        int usedHeaderSize = align(4 + count * 8, 16);
        // A larger header can cover the front of bank 00. Move that bank in full.
        moveCoveredBank(rom, ctl, scratch, CTL, usedHeaderSize);
        moveCoveredBank(rom, tbl, scratch, TBL, usedHeaderSize);
        ctl.putShort(2, (short) count);
        tbl.putShort(2, (short) count);
        patches.add(new Patch(CTL, Arrays.copyOf(ctl.array(), usedHeaderSize)));
        patches.add(new Patch(TBL, Arrays.copyOf(tbl.array(), usedHeaderSize)));
        patches.add(new Patch(BANK_SETS, sets.array()));
        patches.add(new Patch(SCRATCH, Arrays.copyOf(scratch.array(), scratch.position())));
        for (int i = SCRATCH; i < SCRATCH + scratch.position(); i++) {
            if (rom.get(i) != 1) throw new IOException("Unexpected data in the instrument bank storage area.");
        }
        int changedBytes = 0;
        for (Patch patch : patches) {
            for (int i = 0; i < patch.data.length; i++) {
                if (patch.data[i] != rom.get(patch.offset + i)) changedBytes++;
            }
        }
        return new Result(List.copyOf(patches), slots, affected, changedBytes);
    }

    private static List<Program> replace(List<Program> original, Mode mode, Program chosen,
                                         Collection<Program> pool, Random random, int intensity) {
        List<Program> result = new ArrayList<>(original);
        List<Integer> eligible = new ArrayList<>();
        for (int i = 0; i < result.size(); i++) {
            if (random.nextInt(100) < intensity) eligible.add(i);
        }
        if (mode == Mode.SHUFFLE) {
            Collections.shuffle(eligible, random);
            for (int i = 0; i < eligible.size(); i++) {
                int first = eligible.get(i);
                for (int j = i + 1; j < eligible.size(); j++) {
                    int second = eligible.get(j);
                    if (original.get(first).tone.equals(original.get(second).tone)) continue;
                    Collections.swap(result, first, second);
                    eligible.set(j, eligible.get(i + 1));
                    i++;
                    break;
                }
            }
        } else {
            for (int index : eligible) {
                Program source = original.get(index);
                if (mode == Mode.REPLACE) result.set(index, chosen);
                else {
                    List<Program> alternatives = pool.stream().filter(program -> !program.tone.equals(source.tone)).toList();
                    result.set(index, alternatives.get(random.nextInt(alternatives.size())));
                }
            }
        }
        return result;
    }

    private static byte[] shuffleBank(Bank bank, List<Program> original, List<Program> replacements) {
        ByteBuffer result = ByteBuffer.wrap(bank.bytes(-16, bank.data.limit()));
        for (int i = 0; i < original.size(); i++) result.putInt(20 + original.get(i).slot * 4, replacements.get(i).offset);
        return result.array();
    }

    private static void moveCoveredBank(ByteBuffer rom, ByteBuffer header, ByteBuffer scratch, int base, int headerSize)
            throws IOException {
        int offset = header.getInt(4);
        if (offset >= headerSize) return;
        int length = header.getInt(8);
        byte[] original = new byte[length];
        rom.get(base + offset, original);
        putEntry(header, 0, store(scratch, original) - base, length);
    }

    private static int store(ByteBuffer scratch, byte[] data) throws IOException {
        int start = align(scratch.position(), 16);
        if (data.length > scratch.limit() - start) throw new IOException("Instrument banks exceed the reserved ROM space.");
        scratch.position(start).put(data);
        return SCRATCH + start;
    }

    private static int tableEntry(int base, int bank) { return base + 4 + bank * 8; }
    private static void putEntry(ByteBuffer header, int bank, int offset, int length) {
        int index = tableEntry(0, bank);
        header.putInt(index, offset).putInt(index + 4, length);
    }
    private static int align(int value, int alignment) { return (value + alignment - 1) & -alignment; }

    /** Copy reachable records and keep the original ADPCM data in place in the sample table. */
    private static final class BankWriter {
        private final Bank target;
        private final ByteBuffer data = ByteBuffer.allocate(0x2000);
        private final Map<Reference, Integer> samples = new HashMap<>();
        private final Map<Reference, Integer> envelopes = new HashMap<>();
        private final Map<Reference, Integer> instruments = new HashMap<>();

        BankWriter(Bank target) { this.target = target; }

        byte[] write(List<Program> original, List<Program> replacements) throws IOException {
            data.put(target.bytes(-16, 16));
            data.position(align(20 + target.instruments() * 4 + target.drums() * 4, 16));
            if (target.drums() > 0) {
                int drumTable = 4 + target.instruments() * 4;
                data.putInt(16, drumTable);
                for (int i = 0; i < target.drums(); i++) {
                    int source = target.read(target.read(0) + i * 4);
                    if (source == 0) continue;
                    int drum = copy(target, source, 16, 4);
                    data.putInt(16 + drumTable + i * 4, drum);
                    data.putInt(16 + drum + 4, sample(target, target.read(source + 4)));
                    data.putInt(16 + drum + 12, envelope(target, target.read(source + 12)));
                }
            }
            for (int i = 0; i < original.size(); i++) {
                Program program = replacements.get(i);
                Reference reference = new Reference(program.bank.id, program.offset);
                Integer offset = instruments.get(reference);
                if (offset == null) {
                    offset = copy(program.bank, program.offset, 32, 4);
                    instruments.put(reference, offset);
                    data.putInt(16 + offset + 4, envelope(program.bank, program.bank.read(program.offset + 4)));
                    for (int sound = 8; sound <= 24; sound += 8) {
                        data.putInt(16 + offset + sound, sample(program.bank, program.bank.read(program.offset + sound)));
                    }
                }
                data.putInt(20 + original.get(i).slot * 4, offset);
            }
            return Arrays.copyOf(data.array(), align(data.position(), 16));
        }

        private int sample(Bank source, int offset) throws IOException {
            if (offset == 0) return 0;
            Reference reference = new Reference(source.id, offset);
            Integer existing = samples.get(reference);
            if (existing != null) return existing;
            int sample = copy(source, offset, 20, 4);
            samples.put(reference, sample);
            int loop = source.read(offset + 8), book = source.read(offset + 12);
            int order = source.read(book), predictors = source.read(book + 4);
            data.putInt(16 + sample + 4, sampleAddress(source, offset) - target.sampleBase);
            data.putInt(16 + sample + 8, copy(source, loop, source.read(loop + 8) == 0 ? 16 : 48, 16));
            data.putInt(16 + sample + 12, copy(source, book, 8 + 16 * order * predictors, 16));
            return sample;
        }

        private int envelope(Bank source, int offset) throws IOException {
            Reference reference = new Reference(source.id, offset);
            Integer existing = envelopes.get(reference);
            if (existing != null) return existing;
            int end = offset;
            while ((short) (source.read(end) >>> 16) > 0) end += 4;
            int copied = copy(source, offset, end - offset + 4, 4);
            envelopes.put(reference, copied);
            return copied;
        }

        private int copy(Bank source, int offset, int length, int alignment) throws IOException {
            int start = align(data.position(), alignment);
            if (length > data.limit() - start) throw new IOException("Instrument data exceeds the audio bank size limit.");
            data.position(start).put(source.bytes(offset, length));
            return start - 16;
        }
    }
}
