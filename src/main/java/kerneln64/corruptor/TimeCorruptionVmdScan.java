package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.function.ToLongFunction;
import kerneln64.Main;
import kerneln64.cpu.Cpu;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.TwoArgFunction;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.ZeroArgFunction;

/** Discovers guarded ASM edits in the loaded SM64 US extended code. */
final class TimeCorruptionVmdScan {
    private static final int KSEG0 = 0x80000000;
    private static final int MAX_EDITS_PER_PART = 128;
    private static final int MAX_NOPS_PER_PART = 32;
    private static final int LEGACY_SAMPLE_FRAMES = 3;
    private static final int SCENE_SAMPLE_FRAMES = 6;
    private static final long UNSAMPLED_RANK = 1L << 34;
    private static final int[] ANGLE_MASKS = {0xff00, 0xfe00, 0xfc00, 0xf800};
    private static final int[] SCENE_ANGLE_MASKS = {0xfc00, 0xf800, 0xf000, 0xe000, 0xc000};
    private enum ScanMode { OPERANDS, LEGACY_NOP, EXPANDED_NOP, SCENE_NOP, SCENE_OPERANDS, SAMPLED_NOP, COMBINED_NOP }
    private enum NopEffect { CAMERA, MARIO_MOVEMENT, OBJECT_ANIMATION, OBJECT_RENDERING, GODDARD, OTHER }

    // Physical byte ranges from the RTCV VMDs, with exclusive ends. ROM offsets
    // are linear within each mapped segment of the supported cartridge.
    private static final Region[] REGIONS = {
        new Region(0x16f000, 0x1a72f8,  0xb04c0, 0x18e660),
        new Region(0x246000, 0x32b258, -0x245000, 0x246000),
        new Region(0x378800, 0x385f88, -0x283280, 0x383bb0),
    };

    private record Region(int start, int end, int romDelta, int anchor) {
        boolean loaded(ByteBuffer ram, ByteBuffer rom) {
            return end <= ram.limit() && end + romDelta <= rom.limit()
                    && matches(ram, rom, this, anchor, anchor + 24);
        }
    }

    private record Edit(int address, int original, int replacement, long rank, NopEffect effect) {}
    record Plan(int eligible, List<Edit> edits, int observed, int effectMask) {}

    private static volatile List<SceneSample> activeSamples = List.of();

    static void recordExecution(Cpu cpu, int pc, int instruction) {
        List<SceneSample> samples = activeSamples;
        if (samples.isEmpty() || pc >>> 29 < 4 || pc >>> 29 > 5) return;
        int address = pc & 0x1fffffff;
        if (address < REGIONS[0].start() || address >= REGIONS[2].end()) return;
        for (int index = 0; index < samples.size(); index++) {
            SceneSample sample = samples.get(index);
            if (sample.cpu == cpu && !sample.finished()) sample.record(address, instruction);
        }
    }

    private static synchronized void register(SceneSample sample, boolean add) {
        if (!add && !activeSamples.contains(sample)) return;
        List<SceneSample> next = new ArrayList<>(activeSamples);
        if (add) next.add(sample); else next.remove(sample);
        activeSamples = List.copyOf(next);
    }

    static final class SceneSample {
        private final BitSet executed = new BitSet();
        private Cpu cpu;
        private ByteBuffer rom;
        private int domain;
        private int firstFrame;
        private int frames;

        void start(int selection, int frames) {
            clear();
            cpu = Main.cpu;
            rom = Main.mem.rom;
            domain = selection;
            firstFrame = Main.video.currentFrame;
            this.frames = frames;
            register(this, true);
        }

        boolean finished() {
            return cpu != null && Main.video.currentFrame - firstFrame >= frames;
        }

        boolean finish() {
            if (!finished()) return false;
            register(this, false);
            return true;
        }

        void clear() {
            register(this, false);
            executed.clear();
            cpu = null;
            rom = null;
        }

        private void record(int address, int instruction) {
            if (executed.get(address >>> 2)) return;
            for (int index = 0; index < REGIONS.length; index++) {
                if (domain != 0 && domain != index + 1) continue;
                Region region = REGIONS[index];
                if (address >= region.start() && address < region.end()) {
                    int offset = address + region.romDelta();
                    if (offset + 4 <= rom.limit() && rom.getInt(offset) == instruction)
                        executed.set(address >>> 2);
                    return;
                }
            }
        }
    }

    private TimeCorruptionVmdScan() {}

    static void installLua(LuaTable api, ToLongFunction<LuaValue> integer, SceneSample sample) {
        api.set("vmd_ready", new ZeroArgFunction() {
            @Override public LuaValue call() {
                if (!supported()) return LuaValue.ZERO;
                int mask = 0;
                for (int index = 0; index < REGIONS.length; index++) {
                    if (REGIONS[index].loaded(Main.mem.RDRAM, Main.mem.rom)) mask |= 1 << index;
                }
                return LuaValue.valueOf(mask);
            }
        });
        api.set("vmd_scan", scanner(integer, ScanMode.OPERANDS, null));
        api.set("vmd_nop", scanner(integer, ScanMode.LEGACY_NOP, null));
        api.set("vmd_nop_expanded", scanner(integer, ScanMode.EXPANDED_NOP, null));
        api.set("vmd_nop_scene", scanner(integer, ScanMode.SCENE_NOP, sample));
        api.set("vmd_scan_scene", scanner(integer, ScanMode.SCENE_OPERANDS, sample));
        api.set("vmd_nop_sampled", scanner(integer, ScanMode.SAMPLED_NOP, sample));
        api.set("vmd_nop_combined", scanner(integer, ScanMode.COMBINED_NOP, sample));
        api.set("vmd_scene_start", new TwoArgFunction() {
            @Override public LuaValue call(LuaValue value, LuaValue length) {
                long domain = integer.applyAsLong(value);
                long frames = length.isnil() ? LEGACY_SAMPLE_FRAMES : integer.applyAsLong(length);
                if (domain < 0 || domain > REGIONS.length) throw new LuaError("invalid vmd domain");
                if (frames != LEGACY_SAMPLE_FRAMES && frames != SCENE_SAMPLE_FRAMES)
                    throw new LuaError("invalid vmd sample length");
                if (!supported() || Main.cpu == null || Main.video == null) return LuaValue.FALSE;
                sample.start((int) domain, (int) frames);
                return LuaValue.TRUE;
            }
        });
        api.set("vmd_scene_finish", new ZeroArgFunction() {
            @Override public LuaValue call() { return LuaValue.valueOf(sample.finish()); }
        });
        api.set("vmd_scene_clear", new ZeroArgFunction() {
            @Override public LuaValue call() { sample.clear(); return NIL; }
        });
    }

    private static VarArgFunction scanner(ToLongFunction<LuaValue> integer, ScanMode mode, SceneSample sample) {
        return new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                long part = integer.applyAsLong(args.arg(1));
                long seed = integer.applyAsLong(args.arg(2));
                long intensity = integer.applyAsLong(args.arg(3));
                if (part < 1 || part > REGIONS.length) throw new LuaError("invalid vmd part");
                if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE)
                    throw new LuaError("seed must fit a signed 32-bit integer");
                if (intensity < 1 || intensity > 100) throw new LuaError("intensity must be 1–100");
                if (!supported()) return NIL;
                if (sample != null && !sample.finish()) return NIL;
                Plan plan = scan(Main.mem.RDRAM, Main.mem.rom, (int) part, (int) seed, (int) intensity,
                        mode, sample == null ? null : sample.executed);
                if (plan == null) return NIL;
                LuaTable edits = new LuaTable(plan.edits().size(), 0);
                int index = 1;
                for (Edit edit : plan.edits()) {
                    LuaTable row = new LuaTable(3, 0);
                    row.set(1, LuaValue.valueOf(Integer.toUnsignedLong(KSEG0 | edit.address())));
                    row.set(2, LuaValue.valueOf(Integer.toUnsignedLong(edit.original())));
                    row.set(3, LuaValue.valueOf(Integer.toUnsignedLong(edit.replacement())));
                    edits.set(index++, row);
                }
                return LuaValue.varargsOf(new LuaValue[] {edits, LuaValue.valueOf(plan.eligible()),
                        LuaValue.valueOf(plan.observed()), LuaValue.valueOf(plan.effectMask())});
            }
        };
    }

    private static boolean supported() {
        return TimeCorruption.supportsSm64(TimeCorruption.activeRecipeHash())
                && Main.mem != null && Main.mem.RDRAM != null && Main.mem.rom != null;
    }

    private static Plan scan(ByteBuffer ram, ByteBuffer rom, int part, int seed, int intensity, ScanMode mode,
                             BitSet executed) {
        Region region = REGIONS[part - 1];
        if (!region.loaded(ram, rom)) return null;
        boolean sceneOperands = mode == ScanMode.SCENE_OPERANDS;
        boolean combined = mode == ScanMode.COMBINED_NOP;
        boolean nop = mode != ScanMode.OPERANDS && !sceneOperands;
        boolean expanded = mode == ScanMode.EXPANDED_NOP || mode == ScanMode.SCENE_NOP
                || mode == ScanMode.SAMPLED_NOP || combined || sceneOperands;
        List<Edit> candidates = new ArrayList<>();
        int reservedEnd = region.start();
        for (int address = region.start() + 4; address + 12 <= region.end(); address += 4) {
            if (address - 4 < reservedEnd) continue;
            int original = ram.getInt(address);
            int immediate = original & 0xffff;
            int start = address - 4;
            int target = address;
            int end;
            int replacement;
            boolean graphical = false;
            NopEffect effect = NopEffect.OTHER;
            long variation = mix(seed, address, 0x7f4a7c15);
            if (combined && part == 2 && address == 0x2896c0 && address - 16 >= reservedEnd
                    && original == 0x0c0a24d7 && ram.getInt(address - 4) == 0x24840004
                    && ram.getInt(address + 4) == 0x8de50004) {
                // Omit only the Y-axis smoothing call in the helper used by Lakitu position and focus.
                // Its return value is unused. The X and Z calls still run.
                start = address - 16;
                end = address + 12;
                effect = NopEffect.CAMERA;
                replacement = 0;
            } else if (combined && part == 3 && address == 0x37c9c8 && address - 12 >= reservedEnd
                    && original == 0xacb80000 && ram.getInt(address - 12) == 0x10a00003
                    && ram.getInt(address - 4) == 0x8fb80004 && ram.getInt(address + 4) == 0x27b90004) {
                // Omit the per-object animation accumulator write after the loop/clamp checks.
                // The function still returns the computed frame, and never modifies the animation pointer.
                start = address - 12;
                end = address + 12;
                effect = NopEffect.OBJECT_ANIMATION;
                replacement = 0;
            } else if (combined && part == 2 && address == 0x27cf84 && address - 12 >= reservedEnd
                    && original == 0xa549000a && ram.getInt(address - 8) == 0x9529df08
                    && ram.getInt(address - 4) == 0x8faa0020) {
                // Leave the animation timer unchanged so another draw can advance the animation again.
                start = address - 12;
                end = address + 8;
                effect = NopEffect.OBJECT_ANIMATION;
                replacement = 0;
            } else if (nop && original >>> 26 == 0x39) {
                graphical = expanded && address - 20 >= reservedEnd && graphicalHeight(ram, address);
                start = graphical ? address - 20 : floatWriteStart(ram, address, reservedEnd);
                if (start < 0) continue;
                end = graphical ? address + 12 : address + 4;
                replacement = 0;
            } else if (original >>> 16 == 0x3c01) { // LUI $at, high half of an inline float.
                float constant = Float.intBitsToFloat(immediate << 16);
                if (Math.abs(constant) < 0.125f || Math.abs(constant) > 512f
                        || !Float.isFinite(constant)) continue;
                end = floatUseEnd(ram, address, region.end());
                if (end < 0 || controlTransfer(ram.getInt(address - 4))) continue;
                if (nop) {
                    target = end - 4;
                    int literalRegister = rd(ram.getInt(address + 4));
                    if (!canSkipFloat(ram.getInt(target), literalRegister, constant)) continue;
                    replacement = 0;
                } else {
                    boolean fieldOfView = sceneOperands && (ram.getInt(end - 4) & 0xffe0ffff) == 0xe420c5a4;
                    replacement = varyFloat(original, constant, variation, sceneOperands, fieldOfView);
                }
            } else if (immediate == 0xffff && original >>> 26 == 0x0c
                    && address - 8 >= region.start() && address - (expanded ? 4 : 8) >= reservedEnd
                    && graphicalAngle(ram, address)) {
                // The preceding word is a delay-slot guard. In the expanded mode
                // neighboring angle copies can share this guard with a prior edit.
                start = address - 8;
                end = address + 8;
                if (controlTransfer(ram.getInt(start))) continue;
                if (nop) {
                    target = address + 4; // Keep the previous graphical angle by omitting the copy.
                    replacement = 0;
                    graphical = true;
                } else {
                    int[] masks = sceneOperands ? SCENE_ANGLE_MASKS : ANGLE_MASKS;
                    replacement = (original & 0xffff0000) | masks[(int) (variation % masks.length)];
                    graphical = sceneOperands;
                }
            } else {
                continue;
            }
            original = ram.getInt(target);
            if (overlapsAnchor(region, target)
                    || replacement == original || !matches(ram, rom, region, start, end)) continue;
            long rank = mix(seed, target, 0x9e3779b9);
            if (combined) {
                // Prefer purpose-verified sites within their effect. Other scanned sites remain seeded.
                if (effect == NopEffect.OTHER) {
                    effect = nopEffect(part, target, graphical);
                    rank |= 1L << 32;
                }
            } else if (expanded) {
                rank |= (long) nopPriority(part, target, graphical) << 32;
            }
            if (executed != null && !executed.get(target >>> 2)) rank |= UNSAMPLED_RANK;
            candidates.add(new Edit(target, original, replacement, rank, effect));
            // Keep the dataflow of neighboring candidates disjoint.
            reservedEnd = end;
        }
        candidates.sort(Comparator.comparingLong(Edit::rank).thenComparingInt(Edit::address));
        int eligible = candidates.size();
        if (mode == ScanMode.SAMPLED_NOP) candidates = sampleNops(candidates);
        if (combined) candidates = combineNops(candidates);
        int budget = switch (mode) {
            case OPERANDS, SCENE_OPERANDS -> Math.min(MAX_EDITS_PER_PART, candidates.size());
            case LEGACY_NOP -> Math.min(MAX_NOPS_PER_PART, candidates.size());
            case EXPANDED_NOP, SCENE_NOP, SAMPLED_NOP, COMBINED_NOP -> candidates.size();
        };
        int count = (budget * intensity + 99) / 100;
        List<Edit> selected = List.copyOf(candidates.subList(0, count));
        int observed = 0;
        int effectMask = 0;
        if (executed != null) {
            for (Edit edit : selected) {
                if ((edit.rank() & UNSAMPLED_RANK) != 0) break;
                observed++;
                if (combined && edit.effect() != NopEffect.OTHER) effectMask |= 1 << edit.effect().ordinal();
            }
        }
        return new Plan(eligible, selected, observed, effectMask);
    }

    private static List<Edit> combineNops(List<Edit> ranked) {
        EnumMap<NopEffect, List<Edit>> byEffect = new EnumMap<>(NopEffect.class);
        for (Edit edit : ranked) {
            if ((edit.rank() & UNSAMPLED_RANK) != 0) break;
            byEffect.computeIfAbsent(edit.effect(), effect -> new ArrayList<>()).add(edit);
        }
        List<Edit> combined = new ArrayList<>();
        List<Edit> additional = new ArrayList<>();
        for (var entry : byEffect.entrySet()) {
            List<Edit> group = entry.getValue();
            int count = Math.max(1, group.size() * 3 / 4);
            // Reserve a representative for each visible effect before selecting further sites.
            if (entry.getKey() == NopEffect.OTHER) {
                additional.addAll(group.subList(0, count));
            } else {
                combined.add(group.getFirst());
                additional.addAll(group.subList(1, count));
            }
        }
        Comparator<Edit> bySeed = Comparator.comparingLong(Edit::rank).thenComparingInt(Edit::address);
        combined.sort(bySeed);
        additional.sort(bySeed);
        combined.addAll(additional);
        return combined;
    }

    private static NopEffect nopEffect(int part, int address, boolean graphical) {
        if (graphical) return NopEffect.OBJECT_RENDERING;
        if (part == 1) return NopEffect.GODDARD;
        if (part == 2 && address >= 0x27f590 && address < 0x29c770) return NopEffect.CAMERA;
        if (part == 2 && (address >= 0x250940 && address < 0x256e00
                || address >= 0x25dd90 && address < 0x274eb0)) return NopEffect.MARIO_MOVEMENT;
        return NopEffect.OTHER;
    }

    private static int varyFloat(int original, float constant, long variation, boolean scene, boolean fieldOfView) {
        // Change magnitude while preserving the sign and instruction operands other than the literal.
        float gain = (scene ? 0.12f : 0.02f) + (variation % (scene ? 141 : 61)) * 0.001f;
        if ((variation & 0x100) == 0) gain = -gain;
        float changed = constant * (1 + gain);
        if (fieldOfView && constant >= 25 && constant <= 75) changed = Math.clamp(changed, 25, 75);
        int adjusted = Float.floatToRawIntBits(changed);
        return (original & 0xffff0000) | ((adjusted + 0x8000) >>> 16);
    }

    private static List<Edit> sampleNops(List<Edit> ranked) {
        List<Edit> selected = new ArrayList<>(ranked.size());
        // Keep a seeded subset in each group of executed or unexecuted sites with
        // the same visual priority. A crowded group cannot crowd out the others.
        for (int start = 0; start < ranked.size();) {
            long group = ranked.get(start).rank() >>> 32;
            int end = start + 1;
            while (end < ranked.size() && ranked.get(end).rank() >>> 32 == group) end++;
            int size = end - start;
            int count = size < 3 ? size : Math.max(2, size * 3 / 4);
            selected.addAll(ranked.subList(start, start + count));
            start = end;
        }
        // A small part can have several tiny groups. Keep a seed-dependent
        // choice even if every such group fit within its individual allowance.
        if (ranked.size() >= 3 && selected.size() == ranked.size()) {
            boolean hasCold = (ranked.getLast().rank() & UNSAMPLED_RANK) != 0;
            int omit = ranked.size() - 1;
            for (int index = omit - 1; index >= 0; index--) {
                long rank = ranked.get(index).rank();
                if (hasCold && (rank & UNSAMPLED_RANK) == 0) break;
                if (Integer.compareUnsigned((int) rank, (int) ranked.get(omit).rank()) > 0) omit = index;
            }
            selected.remove(omit);
        }
        return selected;
    }

    private static int nopPriority(int part, int address, boolean graphical) {
        if (graphical) return 0;
        // Function areas from the supported US link map. These only affect order.
        // Each candidate still has to independently pass the ROM and dataflow checks.
        if (part == 2 && (address >= 0x27e810 && address < 0x29b9d0    // camera
                || address >= 0x253e60 && address < 0x255ef0         // Mario step and gravity
                || address >= 0x262f70 && address < 0x26f220))       // walking and airborne actions
            return 1;
        if (part == 1 && (address >= 0x17f75c && address < 0x18116c  // animation and camera
                || address >= 0x1819cc && address < 0x182e14        // skin updates
                || address >= 0x192ddc && address < 0x193844))       // bones and nets
            return 1;
        return 2;
    }

    private static boolean graphicalHeight(ByteBuffer ram, int storeAddress) {
        // Match the X/Y/Z graphical position copy in the behavior engine,
        // including the addition of oGraphYOffset to oPosY.
        int storeY = ram.getInt(storeAddress);
        int base = rs(storeY);
        if ((storeY & 0xfc00ffff) != 0xe4000024 || base == 0 || base == 29) return false;
        int add = ram.getInt(storeAddress - 4);
        int loadY = ram.getInt(storeAddress - 8);
        int loadYOffset = ram.getInt(storeAddress - 12);
        int storeX = ram.getInt(storeAddress - 16);
        int loadX = ram.getInt(storeAddress - 20);
        int loadZ = ram.getInt(storeAddress + 4);
        int storeZ = ram.getInt(storeAddress + 8);
        return (loadX & 0xffe0ffff) == (0xc40000a0 | base << 21)
                && storeX == ((loadX & 0x03ff0000) | 0xe4000020)
                && (loadY & 0xffe0ffff) == (0xc40000a4 | base << 21)
                && (loadYOffset & 0xffe0ffff) == (0xc40000dc | base << 21)
                && add == (0x46000000 | rt(loadY) << 16 | rt(loadYOffset) << 11 | rt(storeY) << 6)
                && (loadZ & 0xffe0ffff) == (0xc40000a8 | base << 21)
                && storeZ == ((loadZ & 0x03ff0000) | 0xe4000028);
    }

    private static int floatWriteStart(ByteBuffer ram, int address, int lowerBound) {
        if (address - 12 < lowerBound) return -1;
        int store = ram.getInt(address);
        int base = rs(store);
        if (base == 0 || base == 29) return -1;
        int operation = ram.getInt(address - 4);
        if (operation >>> 21 != 0x230 || (operation & 63) > 2 || (operation >>> 6 & 31) != rt(store))
            return -1;

        // Skip a write back to a float that this same instruction sequence read.
        // The only intervening words allowed are NOPs or other float loads,
        // so the base register and the original destination value stay valid.
        int expectedLoad = (store & 0x03e0ffff) | 0xc4000000;
        int overwritten = 0;
        for (int previous = address - 8; previous >= Math.max(lowerBound + 4, address - 16); previous -= 4) {
            int word = ram.getInt(previous);
            if (word == 0) continue;
            if (word >>> 26 != 0x31) break;
            int input = rt(word);
            int bit = 1 << input;
            if ((word & 0xffe0ffff) == expectedLoad && (overwritten & bit) == 0
                    && (input == rd(operation) || input == rt(operation))
                    && !controlTransfer(ram.getInt(previous - 4)))
                return previous - 4;
            overwritten |= bit;
        }
        return -1;
    }

    private static boolean canSkipFloat(int word, int literalRegister, float literal) {
        if (word >>> 21 != 0x230) return false; // Single precision COP1 arithmetic.
        int left = rd(word);
        int right = rt(word);
        int destination = word >>> 6 & 31;
        if (destination == literalRegister || (left != literalRegister && right != literalRegister))
            return false;
        // The destination must already hold the value to keep when skipping this operation.
        return switch (word & 63) {
            case 0 -> (destination == left || destination == right) && Math.abs(literal) <= 16;
            case 1 -> destination == left && Math.abs(literal) <= 16;
            case 2 -> (destination == left || destination == right) && literal >= 0.5f && literal <= 2;
            default -> false;
        };
    }

    private static boolean matches(ByteBuffer ram, ByteBuffer rom, Region region, int start, int end) {
        for (int address = start; address < end; address += 4) {
            if (ram.getInt(address) != rom.getInt(address + region.romDelta())) return false;
        }
        return true;
    }

    private static boolean overlapsAnchor(Region region, int address) {
        return address >= region.anchor() && address < region.anchor() + 24;
    }

    private static int floatUseEnd(ByteBuffer ram, int address, int end) {
        int move = ram.getInt(address + 4);
        if ((move & 0xffff07ff) != 0x44810000) return -1; // MTC1 $at, fN
        int register = rd(move);
        for (int next = address + 8; next < Math.min(end, address + 24); next += 4) {
            int word = ram.getInt(next);
            if (word >>> 21 == 0x230 && (word & 63) <= 2 && (rt(word) == register || rd(word) == register))
                return next + 4; // ADD.S, SUB.S or MUL.S with this float as an input.
            if (word == 0x3c018034 && next + 4 < end
                    && ram.getInt(next + 4) == (0xe420c5a4 | register << 16))
                return next + 8; // Store directly to the camera field of view.
            if (!independent(word, register)) break;
        }
        return -1;
    }

    private static boolean independent(int word, int register) {
        int opcode = word >>> 26;
        return word == 0
                || (opcode == 0x31 || opcode == 0x39) && rs(word) != 1 && rt(word) != register
                || opcode == 0x23 && rs(word) != 1 && rt(word) != 1
                || opcode == 0x0f && rt(word) != 1
                || (word & 0xffff07ff) == 0x44800000 && rd(word) != register;
    }

    private static boolean graphicalAngle(ByteBuffer ram, int address) {
        int load = ram.getInt(address - 4);
        int mask = ram.getInt(address);
        int store = ram.getInt(address + 4);
        int field = (load & 0xffff) - 0xd0;
        return load >>> 26 == 0x23 && store >>> 26 == 0x29
                && (field == 0 || field == 4 || field == 8) && (store & 0xffff) == 0x1a + field / 2
                && rs(load) == rs(store) && rt(load) != 0 && rt(load) != rs(load)
                && rs(mask) == rt(load) && rt(mask) == rt(store) && rt(mask) != 0 && rt(mask) != rs(load);
    }

    private static boolean controlTransfer(int word) {
        int opcode = word >>> 26;
        int function = word & 63;
        return (opcode >= 1 && opcode <= 7) || (opcode >= 0x14 && opcode <= 0x17)
                || opcode == 0 && (function == 8 || function == 9)
                || (opcode >= 0x10 && opcode <= 0x13) && rs(word) == 8;
    }

    private static int rs(int word) { return word >>> 21 & 31; }
    private static int rt(int word) { return word >>> 16 & 31; }
    private static int rd(int word) { return word >>> 11 & 31; }

    private static long mix(int seed, int address, int salt) {
        int value = seed ^ address ^ salt;
        value = (value ^ (value >>> 16)) * 0x7feb352d;
        value = (value ^ (value >>> 15)) * 0x846ca68b;
        return Integer.toUnsignedLong(value ^ (value >>> 16));
    }

    static String lua(int version) {
        boolean scene = version >= TimeCorruption.SCENE_NOP_VERSION;
        boolean bothModes = version >= TimeCorruption.SCENE_ASM_VERSION;
        boolean combined = version >= TimeCorruption.COMBINED_NOP_VERSION;
        String sceneSetup = scene ? SCENE_LUA.replace("@SCENE_ENABLED@", bothModes ? "true" : "asm_nop")
                .replace("@SAMPLE_FRAMES@", bothModes ? ", " + SCENE_SAMPLE_FRAMES : "") : "";
        String body = LUA.replace("@SCENE_SETUP@", sceneSetup)
                .replace("@SCENE_RESET@", scene ? "reset_vmd_scene()" : "")
                .replace("@SCENE_PREPARE@", scene ? "if not prepare_vmd_scene(ready) then return end" : "")
                .replace("\"@GODDARD_REPORT@\"", combined
                        ? "(asm_nop and \" · goddard absent from the scene sample\" or \" · goddard scans when loaded\")"
                        : "\" · goddard scans when loaded\"")
                .replace("@SCENE_REPORT@", combined ? COMBINED_REPORT : scene
                        ? """
                          if vmd_scene_enabled and loaded > 0 then
                              message = message .. " · " .. observed .. " ran in the scene sample"
                          end
                          """.stripTrailing()
                        : "");
        if (version < TimeCorruption.ASM_MODE_VERSION)
            return body.replace("@SCANNER@", "corruptor.vmd_scan").replace("@MODE_LABEL@", "verified words");
        String nopScanner = combined ? "vmd_nop_combined" : bothModes ? "vmd_nop_sampled" : scene ? "vmd_nop_scene"
                : version >= TimeCorruption.EXPANDED_NOP_VERSION ? "vmd_nop_expanded" : "vmd_nop";
        return """
                local vmd_scanner = corruptor.%s
                if asm_nop then vmd_scanner = corruptor.%s end
                """.formatted(bothModes ? "vmd_scan_scene" : "vmd_scan", nopScanner)
                + body.replace("@SCANNER@", "vmd_scanner")
                .replace("\"@MODE_LABEL@\"", "(asm_nop and \"verified nop sites\" or \"verified words\")");
    }

    private static final String COMBINED_REPORT = """
            if loaded > 0 then
                message = message .. " · " .. observed .. " ran in the scene sample"
                if asm_nop then
                    local names = {"camera", "Mario movement", "object animation", "object rendering", "Goddard"}
                    local active = {}
                    for index, name in ipairs(names) do
                        if bit32.band(effect_mask, 2 ^ (index - 1)) ~= 0 then
                            active[#active + 1] = name
                        end
                    end
                    if #active > 0 then message = message .. " · " .. table.concat(active, ", ") end
                end
            end
            """;

    private static final String SCENE_LUA = """
            local vmd_scene_enabled = @SCENE_ENABLED@
            local vmd_sample_started, vmd_sample_complete
            local function reset_vmd_scene()
                vmd_sample_started, vmd_sample_complete = false, false
                if vmd_scene_enabled and type(corruptor.vmd_scene_clear) == "function" then
                    corruptor.vmd_scene_clear()
                end
            end

            local function prepare_vmd_scene(ready)
                if not vmd_scene_enabled or vmd_sample_complete then return true end
                if not vmd_sample_started then
                    local domain_ready = asm_domain == 0 and ready ~= 0
                        or asm_domain > 0 and math.floor(ready / (2 ^ (asm_domain - 1))) % 2 == 1
                    if not domain_ready then return true end
                    if not corruptor.vmd_scene_start(asm_domain@SAMPLE_FRAMES@) then return false end
                    local neutral = {x=0, y=0, A=false, B=false, Z=false, Start=false,
                        Up=false, Down=false, Left=false, Right=false, L=false, R=false,
                        CUp=false, CDown=false, CLeft=false, CRight=false}
                    for port = 1, 4 do joypad.set(neutral, port) end
                    vmd_sample_started = true
                    print("vmd asm: sampling instructions in the current scene")
                    return false
                end
                if not corruptor.vmd_scene_finish() then return false end
                for port = 1, 4 do joypad.clear(port) end
                vmd_sample_complete = true
                return true
            end
            """;

    private static final String LUA = """
            local vmd_names = {[0]="all three parts", "goddard", "main game", "engine"}
            assert(vmd_names[asm_domain], "choose an asm domain from 0 to 3")

            @SCENE_SETUP@
            local vmd_parts, vmd_report, vmd_ready
            reset_asm = function()
                vmd_parts, vmd_report, vmd_ready = {}, nil, nil
                @SCENE_RESET@
            end
            reset_asm()
            asm_choice = function(flag) return effects.asm and flag == 16 end

            local function apply_extra_asm()
                if type(@SCANNER@) ~= "function" then
                    if not vmd_report then
                        print("vmd asm: this recipe requires a kerneln64 build with the vmd scanner")
                        vmd_report = true
                    end
                    return
                end

                local ready = corruptor.vmd_ready()
                @SCENE_PREPARE@
                if ready == vmd_ready then return end
                vmd_ready = ready
                local applied, eligible, loaded, observed, effect_mask = 0, 0, 0, 0, 0
                for part = 1, 3 do
                    if asm_domain == 0 or part == asm_domain then
                        if math.floor(ready / (2 ^ (part - 1))) % 2 == 1 then
                            if not vmd_parts[part] then
                                local edits, count, sampled, effects_found = @SCANNER@(part, seed, intensity)
                                if edits then
                                    local written = 0
                                    -- Scan and patch run in the same CPU callback with no guest execution between them.
                                    for _, edit in ipairs(edits) do
                                        if read32(edit[1]) == edit[2] then
                                            memory.patch_u32(edit[1], edit[3])
                                            written = written + 1
                                        end
                                    end
                                    vmd_parts[part] = {written, count, sampled or 0, effects_found or 0}
                                end
                            end
                            local result = vmd_parts[part]
                            if result then
                                applied, eligible = applied + result[1], eligible + result[2]
                                loaded = loaded + 1
                                observed = observed + result[3]
                                effect_mask = bit32.bor(effect_mask, result[4])
                            end
                        else
                            vmd_parts[part] = nil
                        end
                    end
                end

                local message = applied .. " of " .. eligible .. " " .. "@MODE_LABEL@" .. " in " .. vmd_names[asm_domain]
                if loaded == 0 then
                    message = asm_domain == 1 and "waiting for the goddard title screen"
                        or "no verified code is loaded in this selection"
                elseif asm_domain == 0 and not vmd_parts[1] then
                    message = message .. "@GODDARD_REPORT@"
                end
                @SCENE_REPORT@
                if message ~= vmd_report then
                    print("vmd asm: " .. message)
                    vmd_report = message
                end
            end
            """;
}
