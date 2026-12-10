package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.Arrays;
import kerneln64.Main;
import kerneln64.corruptor.TimeCorruption.SoundMode;
import kerneln64.cpu.Cpu;
import org.luaj.vm2.LuaError;

/** Resolves the SM64 US parser delay slot and bounds the stale command used by its GameShark patch. */
public final class Sm64AudioDriverPatch {
    private static final int ORIGINAL = 0x00802825; // OR A1, A0, ZERO
    private static final int KSEG0 = 0x80000000;
    private static final int KSEG1 = 0xa0000000;
    private static final int LANES = 64;
    private static volatile Sm64AudioDriverPatch active;
    private static ByteBuffer cachedRom;
    private static int cachedSite = -1;

    private final Lane[] history = new Lane[LANES];
    private Cpu cpu;
    private ByteBuffer ram;
    private SoundMode mode;
    private Corruptor.Effect effect;
    private int site;
    private int patchByte;
    private int bankTableAddress;
    private int events;

    private record Lane(int layer, int channel, int player, int sequence, int last, int earlier) {}
    record Patch(long address, int value) {}

    static synchronized Patch install(Sm64AudioDriverPatch owner, SoundMode mode, int seed, int intensity) {
        if (Main.cpu == null || Main.mem == null || Main.mem.RDRAM == null || !supportsRom(Main.mem.rom))
            throw new LuaError("sound sequencer requires the matching SM64 US audio driver");
        if (active != null && active != owner) throw new LuaError("another sound sequencer already owns the audio driver patch");
        ByteBuffer ram = Main.mem.RDRAM;
        int site = findSite(ram, 0x2f0000, 0x360000);
        if (site < 0) throw new LuaError("expected one unmodified SM64 audio parser signature in RDRAM");
        // All three functions consume A0 and ZERO and leave A1 untouched in this emulator.
        // DD reproduces the documented byte, including its ignored shift field.
        int value = switch (mode) {
            case NOTE_SCRAMBLE, ALIEN_MIX -> 0xdd;
            case BROKEN_PHRASES -> 0x18; // MULT
            case TRACK_SWAP -> 0x19; // MULTU
        };
        owner.cpu = Main.cpu;
        owner.ram = ram;
        owner.mode = mode;
        owner.effect = new Corruptor.Effect(seed, intensity, null);
        owner.site = site;
        owner.patchByte = value;
        owner.bankTableAddress = findBankTableAddress(ram, site);
        owner.events = 0;
        Arrays.fill(owner.history, null);
        active = owner;
        return new Patch(Integer.toUnsignedLong(KSEG1 | (site + 3)), value);
    }

    public static synchronized boolean supportsRom(ByteBuffer rom) {
        if (rom != cachedRom) {
            cachedRom = rom;
            cachedSite = rom != null && rom.limit() >= 4 && rom.getInt(0) == 0x80371240
                    ? findSite(rom, 0xc0000, 0x110000) : -1;
        }
        return cachedSite >= 0;
    }

    void close() {
        synchronized (Sm64AudioDriverPatch.class) {
            if (active == this) active = null;
        }
    }

    static boolean ownsSite(Cpu cpu, ByteBuffer ram, int site) {
        Sm64AudioDriverPatch owner = active;
        return owner != null && owner.cpu == cpu && owner.ram == ram && owner.site == site
                && ram.getInt(site) == ((ORIGINAL & 0xffffff00) | owner.patchByte);
    }

    static void beforeInstruction(Cpu cpu, int pc, int instruction, ByteBuffer ram) {
        Sm64AudioDriverPatch owner = active;
        if (owner == null || owner.cpu != cpu || owner.ram != ram
                || (pc != (KSEG0 | owner.site) && pc != (KSEG1 | owner.site))
                || instruction != ((ORIGINAL & 0xffffff00) | owner.patchByte)) return;
        owner.preserveDecoder(cpu);
    }

    private void preserveDecoder(Cpu cpu) {
        int command = (int) cpu.GPR[4];
        long stale = cpu.GPR[5];
        // The raw multiply executes after this hook. Restore the command whenever stale A1
        // would change the format or dispatch a rest/control opcode incorrectly.
        cpu.GPR[5] = command;
        if (command < 0 || command >= 0xc0) return;
        int layer = physical(ram, (int) cpu.GPR[16], 0x80);
        int channel = physical(ram, (int) cpu.GPR[13], 0xc0);
        if (layer < 0 || channel < 0 || ram.getInt(layer + 0x50) != (KSEG0 | channel)
                || !hasPointer(ram, channel + 0x44, 4, KSEG0 | layer)) return;
        int player = physical(ram, ram.getInt(channel + 0x40), 0x140);
        if (player < 0 || !hasPointer(ram, player + 0x2c, 16, KSEG0 | channel)) return;
        int sequence = ram.getInt(player + 0x14);
        if (physical(ram, sequence, 1) < 0 || protectedVoice(player, channel)) return;

        int format = command & 0xc0;
        int note = command & 0x3f;
        int lane = (layer >>> 7) & (LANES - 1);
        Lane prior = history[lane];
        if (prior != null && (prior.layer() != layer || prior.channel() != channel
                || prior.player() != player || prior.sequence() != sequence)) prior = null;
        int earlier = prior == null ? note : prior.last();
        history[lane] = new Lane(layer, channel, player, sequence, note, earlier);
        int roll = effect.roll(ram.getInt(layer + 0x54) ^ layer ^ (++events * 0x9e3779b9));
        if (!effect.includes(roll)) return;

        int nativeNote = stale >= 0 && stale < 0xc0 && ((int) stale & 0xc0) == format ? (int) stale & 0x3f : -1;
        int donor = switch (mode) {
            case NOTE_SCRAMBLE -> nativeNote;
            case BROKEN_PHRASES -> prior == null ? -1 : prior.earlier();
            case TRACK_SWAP -> otherTrack(player, sequence, channel, roll);
            case ALIEN_MIX -> (roll & 1) == 0 ? nativeNote : otherTrack(player, sequence, channel, roll);
        };
        if (!playable(layer, channel, player, note, donor)) donor = earlier;
        if (!playable(layer, channel, player, note, donor)) donor = nativeNote;
        if (playable(layer, channel, player, note, donor)) cpu.GPR[5] = format | donor;
    }

    private int otherTrack(int player, int sequence, int channel, int roll) {
        int start = (roll >>> 12) & (LANES - 1);
        for (int offset = 0; offset < LANES; offset++) {
            Lane lane = history[(start + offset) & (LANES - 1)];
            if (lane != null && lane.player() == player && lane.sequence() == sequence && lane.channel() != channel)
                return lane.last();
        }
        return -1;
    }

    private boolean protectedVoice(int player, int channel) {
        int bank = Byte.toUnsignedInt(ram.get(channel + 5));
        if (bank == 8 || bank == 10) return true;
        if (ram.get(player + 5) != 0) return false; // Sequence 00 runs the SFX banks.
        int pointer = KSEG0 | channel;
        if (ram.getInt(player + 0x2c + 2 * 4) == pointer) return true;
        int id = Byte.toUnsignedInt(ram.get(channel + 0x58));
        return ram.getInt(player + 0x2c + 7 * 4) == pointer
                && (id == 0x14 || id == 0x18 || id == 0x1f || id == 0x23 || id == 0x24);
    }

    private boolean playable(int layer, int channel, int player, int original, int donor) {
        if (donor < 0 || donor >= 64 || donor == original) return false;
        int transposition = ram.getShort(channel + 0x1a) + ram.getShort(layer + 0x1e);
        if (ram.getShort(channel + 0x18) == 0)
            return drumLoaded(Byte.toUnsignedInt(ram.get(channel + 5)), donor + transposition);
        int note = donor + transposition + ram.getShort(player + 0x10);
        if (note < 0 || note >= 128 || ram.get(layer + 4) != 0) return false;
        int instrument = ram.getInt(layer + 0x48);
        if (instrument == 0) instrument = ram.getInt(channel + 0x3c);
        return Sm64SequencerEvents.hasSample(ram, instrument, note);
    }

    private boolean drumLoaded(int bank, int note) {
        if (bankTableAddress < 0 || note < 0 || bank >= 0x26) return false;
        int table = physical(ram, ram.getInt(bankTableAddress), (bank + 1) * 12);
        if (table < 0) return false;
        int entry = table + bank * 12;
        int count = Byte.toUnsignedInt(ram.get(entry + 2));
        if (note >= count) return false;
        int drums = physical(ram, ram.getInt(entry + 8), count * 4);
        if (drums < 0) return false;
        int drum = physical(ram, ram.getInt(drums + note * 4), 16);
        if (drum < 0 || physical(ram, ram.getInt(drum + 4), 20) < 0) return false;
        float tuning = ram.getFloat(drum + 8);
        return tuning > 0 && Float.isFinite(tuning);
    }

    private static int findBankTableAddress(ByteBuffer ram, int site) {
        int high = ram.getInt(site - 0x5c);
        int low = ram.getInt(site - 0x4c);
        if ((high & 0xffff0000) != 0x3c1f0000 || (low & 0xffff0000) != 0x27ff0000) return -1;
        return physical(ram, (high << 16) + (short) low, 4);
    }

    private static int findSite(ByteBuffer bytes, int first, int limit) {
        int match = -1;
        for (int at = first; at + 12 <= Math.min(limit, bytes.limit()); at += 4) {
            if (bytes.getInt(at) != ORIGINAL || bytes.getInt(at - 24) != 0x8e020054
                    || bytes.getInt(at - 20) != 0x244f0001 || bytes.getInt(at - 16) != 0xae0f0054
                    || bytes.getInt(at - 12) != 0x90440000 || bytes.getInt(at - 8) != 0x288100c1
                    || (bytes.getInt(at - 4) & 0xffff0000) != 0x14200000
                    || bytes.getInt(at + 4) != 0x288100cb || (bytes.getInt(at + 8) & 0xffff0000) != 0x14200000)
                continue;
            if (match >= 0) return -1;
            match = at;
        }
        return match;
    }

    private static boolean hasPointer(ByteBuffer ram, int start, int count, int pointer) {
        for (int index = 0; index < count; index++) {
            if (ram.getInt(start + index * 4) == pointer) return true;
        }
        return false;
    }

    private static int physical(ByteBuffer ram, int pointer, int length) {
        int offset = pointer - KSEG0;
        return offset >= 0x1000 && (offset & 3) == 0 && offset <= ram.limit() - length ? offset : -1;
    }
}
