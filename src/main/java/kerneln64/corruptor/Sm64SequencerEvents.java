package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.Map;
import kerneln64.corruptor.Corruptor.Effect;
import kerneln64.corruptor.TimeCorruption.SoundMode;
import kerneln64.cpu.Cpu;
import kerneln64.scripting.Sm64SoundCatalog;

/** Seeded event substitutions in the fingerprinted US audio sequencer. */
final class Sm64SequencerEvents {
    static final int NOTE_EVENT_PC = 0x8031c968;
    static final int LARGE_NOTE_EVENT_PC = 0x8031c8c4;
    static final int SEQUENCE_LOAD_PC = 0x80319388;
    private static final int PLAYER_POOL = 0x222618;
    private static final int CHANNEL_POOL = 0x2229d8;
    private static final int LAYER_POOL = 0x2241d8;
    private static final int KSEG0 = 0x80000000;
    private static final SoundMode[] MODES = SoundMode.values();
    private static final int[] NOTE_SHIFTS = {-19, -12, -7, -4, 3, 7, 12, 19};
    private static final int[] BACKGROUND_TRACKS = {3, 4, 5, 6, 8, 9, 10, 12, 17};
    private static final double[] NOTE_LENGTHS = {0.35, 0.55, 0.75, 1.35, 1.75, 2.40};

    private Sm64SequencerEvents() {}

    static void apply(Cpu cpu, int pc, int word, ByteBuffer ram, Effect effect) {
        SoundMode mode = mode(effect);
        if (mode == null || !supported(ram)) return;
        if (pc == NOTE_EVENT_PC && word == 0x00a91823 && mode != SoundMode.TRACK_SWAP
                && ram.getInt(0x31c964) == 0x01402025 && ram.getInt(0x31c970) == 0xa604003c) {
            note(cpu, ram, effect, mode);
        } else if (pc == SEQUENCE_LOAD_PC && word == 0x27bdffb0
                && (mode == SoundMode.TRACK_SWAP || mode == SoundMode.ALIEN_MIX)
                && ram.getInt(0x319390) == 0x95ef6b5c && ram.getInt(0x3193ac) == 0xafa50054) {
            track(cpu, ram, effect);
        }
    }

    private static boolean supported(ByteBuffer ram) {
        return TimeCorruption.supportsSm64(TimeCorruption.activeRecipeHash()) && ram.limit() >= 0x31e27c
                && ram.getInt(0x31e258) == 0x3c118022 && ram.getInt(0x31e278) == 0x26312618;
    }

    static void remixPlayback(Cpu cpu, int pc, int instruction, ByteBuffer ram,
                               Map<Integer, Sm64M64Corruption.Remix> sequences, Effect effect) {
        if (instruction != 0x00a91823 || ram.limit() < 0x31e27c
                || ram.getInt(0x31e258) != 0x3c118022 || ram.getInt(0x31e278) != 0x26312618) return;
        boolean ramSequencer = Sm64AudioDriverPatch.ownsSite(cpu, ram, 0x31c1ac);
        if (!ramSequencer && ram.getInt(0x31c1ac) != 0x00802825) return;
        boolean large = pc == LARGE_NOTE_EVENT_PC;
        if (large ? ram.getInt(0x31c8c0) != 0x016b0019 || ram.getInt(0x31c8dc) != 0xe6080024
                : pc != NOTE_EVENT_PC || ram.getInt(0x31c964) != 0x01402025
                        || ram.getInt(0x31c970) != 0xa604003c) return;
        int command = (int) cpu.GPR[5];
        if (command < 0 || command >= 0xc0 || (command & 0xc0) != (int) cpu.GPR[9]
                || (int) cpu.GPR[4] <= 0) return;
        int layer = (int) cpu.GPR[16] - KSEG0;
        int channel = (int) cpu.GPR[13] - KSEG0;
        if (!inPool(layer, LAYER_POOL, 0x80, 52) || !inPool(channel, CHANNEL_POOL, 0xc0, 32)
                || ram.getInt(layer + 0x50) != KSEG0 + channel || ram.getShort(channel + 0x18) == 0
                || ram.get(layer + 4) != 0) return; // Let drum and slide phrases run as authored.
        int player = ram.getInt(channel + 0x40) - KSEG0;
        if (!inPool(player, PLAYER_POOL, 0x140, 2) || (ram.get(player) & 0x98) != 0x80) return;
        int sequence = Byte.toUnsignedInt(ram.get(player + 5));
        var remix = sequences.get(sequence);
        if (remix == null) return;
        int base = ram.getInt(player + 0x14) - KSEG0;
        int cursor = ram.getInt(layer + 0x54) - KSEG0 - base;
        if (base < 0x1000 || base > ram.limit() - remix.sequence().length
                || cursor <= 0 || cursor > remix.sequence().length) return;
        int key = cursor ^ sequence * 0x9e3779b9 ^ layer;
        int pitchRoll = effect.roll(key ^ 0x52454d58);
        boolean scatterPitch = !ramSequencer && effect.includes(pitchRoll);
        var jump = remix.jumps().get(cursor);
        int roll = effect.roll(key);
        boolean skipPhrase = jump != null && jump.large() == large && effect.includes(roll)
                && (jump.command() == command || ramSequencer && (jump.command() & 0xc0) == (command & 0xc0));
        if ((!scatterPitch && !skipPhrase) || !Sm64DataCorruption.matches(ram, base, remix.sequence())) return;
        if (scatterPitch) remixPitch(cpu, ram, player, channel, layer, command, effect.roll(pitchRoll));
        if (!skipPhrase) return;
        int index = jump.firstDestination()
                + Integer.remainderUnsigned(effect.roll(roll), jump.endDestination() - jump.firstDestination());
        // The guest has already decoded this note and will consume its normal delay.
        // Change only the next layer PC. Its native call stack and channel setup stay in place.
        ram.putInt(layer + 0x54, KSEG0 + base + remix.destinations().get(index));
    }

    private static void remixPitch(Cpu cpu, ByteBuffer ram, int player, int channel, int layer, int command, int roll) {
        int semitone = command & 63;
        int transpose = ram.getShort(player + 0x10) + ram.getShort(channel + 0x1a) + ram.getShort(layer + 0x1e);
        int original = semitone + transpose;
        int instrument = ram.getInt(layer + 0x48);
        if (instrument == 0) instrument = ram.getInt(channel + 0x3c);
        if (instrument == 0 || original < 0 || original >= 128 || !hasSample(ram, instrument, original)) return;
        int address = instrument - KSEG0;
        int low = Byte.toUnsignedInt(ram.get(address + 1)), high = Byte.toUnsignedInt(ram.get(address + 2));
        if (low > high) return;
        int first = original < low ? 0 : original <= high ? low : high + 1;
        int last = original < low ? low - 1 : original <= high ? high : 127;
        // Scatter the melody within an octave in either direction and keep the same sample.
        first = Math.max(Math.max(0, first - transpose), semitone - 12);
        last = Math.min(Math.min(63, last - transpose), semitone + 12);
        if (first >= last) return;
        int replacement = first + Integer.remainderUnsigned(roll, last - first);
        if (replacement >= semitone) replacement++;
        cpu.GPR[5] = (command & 0xc0) | replacement;
    }

    private static void note(Cpu cpu, ByteBuffer ram, Effect effect, SoundMode mode) {
        // A0 is the decoded length and A1 the note command. The parser has already consumed its operands.
        // T1 holds the command's duration-format bits. S0 is the layer and T5 its channel.
        if (ram.getInt(0x31c1ac) != 0x00802825) return;
        int command = (int) cpu.GPR[5];
        int format = (int) cpu.GPR[9];
        if (command < 0 || command >= 0xc0 || format != (command & 0xc0)) return;
        int layer = (int) cpu.GPR[16] - KSEG0;
        int channel = (int) cpu.GPR[13] - KSEG0;
        if (!inPool(layer, LAYER_POOL, 0x80, 52) || !inPool(channel, CHANNEL_POOL, 0xc0, 32)
                || ram.getInt(layer + 0x50) != KSEG0 + channel) return;
        int player = ram.getInt(channel + 0x40) - KSEG0;
        // The SFX sequence handles commands for the entire game. Its sound requests are routed separately.
        if (!inPool(player, PLAYER_POOL, 0x140, 2)) return;
        int semitone = command & 0x3f;
        int eventKey = ram.getInt(layer + 0x54) ^ (layer * 131) ^ (semitone << 18)
                ^ (Byte.toUnsignedInt(ram.get(player + 5)) << 24) ^ (mode.ordinal() * 0x9e3779b9);
        int roll = effect.roll(eventKey);
        if (!effect.includes(roll)) return;

        if ((mode != SoundMode.BROKEN_PHRASES || (roll & 3) == 0)
                && ram.getShort(channel + 0x18) != 0 && ram.get(layer + 4) == 0) {
            int transpose = ram.getShort(player + 0x10) + ram.getShort(channel + 0x1a) + ram.getShort(layer + 0x1e);
            int instrument = ram.getInt(layer + 0x48);
            if (instrument == 0) instrument = ram.getInt(channel + 0x3c);
            int first = Integer.remainderUnsigned(effect.roll(eventKey ^ 0x43e12ab7), NOTE_SHIFTS.length);
            for (int attempt = 0; attempt < NOTE_SHIFTS.length; attempt++) {
                int candidate = semitone + NOTE_SHIFTS[(first + attempt) % NOTE_SHIFTS.length];
                int pitchedNote = candidate + transpose;
                if (candidate >= 0 && candidate < 64 && pitchedNote >= 0 && pitchedNote < 128
                        && hasSample(ram, instrument, pitchedNote)) {
                    cpu.GPR[5] = format | candidate;
                    break;
                }
            }
        }
        if (mode == SoundMode.BROKEN_PHRASES || mode == SoundMode.ALIEN_MIX) {
            int duration = (int) cpu.GPR[4];
            if (duration >= 3 && duration <= 192) {
                int index = Integer.remainderUnsigned(effect.roll(eventKey ^ 0x177bea31), NOTE_LENGTHS.length);
                double length = 1 + (NOTE_LENGTHS[index] - 1) * effect.strength() / 100.0;
                cpu.GPR[4] = Math.clamp(Math.round(duration * length), 2, 256);
            }
        }
    }

    static boolean hasSample(ByteBuffer ram, int instrument, int note) {
        if (instrument == 0) return true; // Built-in waveform.
        int offset = instrument - KSEG0;
        if (offset < 0x1000 || (offset & 3) != 0 || offset > ram.limit() - 0x20) return false;
        int low = Byte.toUnsignedInt(ram.get(offset + 1));
        int high = Byte.toUnsignedInt(ram.get(offset + 2));
        int slot = offset + (note < low ? 8 : note <= high ? 0x10 : 0x18);
        int sample = ram.getInt(slot) - KSEG0;
        float tuning = ram.getFloat(slot + 4);
        return sample >= 0x1000 && sample <= ram.limit() - 0x14 && tuning > 0 && Float.isFinite(tuning);
    }

    private static void track(Cpu cpu, ByteBuffer ram, Effect effect) {
        // Redirect a normal background-track load. The game still loads its sequence and matching banks.
        if (cpu.GPR[4] != 0) return;
        int original = (int) cpu.GPR[5];
        boolean background = false;
        for (int track : BACKGROUND_TRACKS) background |= track == original;
        if (!background || !effect.includes(effect.roll(original ^ 0x9a72e5f3))) return;
        int limit = Short.toUnsignedInt(ram.getShort(0x226b5c));
        int first = Integer.remainderUnsigned(effect.roll(original ^ 0x635b2391), BACKGROUND_TRACKS.length);
        for (int step = 0; step < BACKGROUND_TRACKS.length; step++) {
            int candidate = BACKGROUND_TRACKS[(first + step) % BACKGROUND_TRACKS.length];
            if (candidate != original && candidate < limit) {
                cpu.GPR[5] = candidate;
                return;
            }
        }
    }

    static int sound(int packed, ByteBuffer ram, Effect effect) {
        SoundMode mode = mode(effect);
        if (mode == null || !supported(ram)) return packed;
        int key = (packed & 0xf0ff0000) ^ (mode.ordinal() * 0x8da6b343);
        return effect.includes(effect.roll(key ^ 0x21bf9239))
                ? Sm64SoundCatalog.replaceOneShot(packed, effect.roll(key ^ 0x75cbe133)) : packed;
    }

    private static SoundMode mode(Effect effect) {
        if (effect == null || effect.selection() < 0 || effect.selection() >= MODES.length) return null;
        return MODES[effect.selection()];
    }

    private static boolean inPool(int address, int start, int stride, int count) {
        return address >= start && address < start + stride * count && (address - start) % stride == 0;
    }
}
