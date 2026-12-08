package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToLongFunction;
import kerneln64.Main;
import kerneln64.corruptor.Corruptor.Effect;
import kerneln64.corruptor.Corruptor.Mode;
import kerneln64.cpu.Cpu;
import kerneln64.scripting.LuaScripts;
import kerneln64.scripting.Sm64SoundCatalog;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.TwoArgFunction;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.ZeroArgFunction;

/** Hook points and Lua bindings used by the corruption presets. */
public final class CorruptorHooks {
    public enum Sm64Hook { SCENE_BEGIN, OBJECT_POSE, SCENE_END, AUDIO_MIX }
    public record InstructionHook(int instruction, LuaValue callback, int outputRegister) {}
    record Projection(float scaleX, float scaleY, float offsetX, float offsetY, float jitterX, float jitterY) {}

    private static final int MAX_INSTRUCTION_HOOKS = 32;
    private static final Map<Integer, Integer> instructionUsers = new HashMap<>();
    private static volatile int[] instructionAddresses = new int[0];

    private static final int SM64_PLAY_SOUND_PC = 0x8031eb00;
    private static final int SM64_PLAY_SOUND_ENTRY = 0x3c068033;
    private static final int CANNON_OPEN = 0x30478081;
    // SOUND_GENERAL_BOING3 with discrete playback, normal priority and fixed pitch.
    private static final int GENERAL_BOING3 = 0x38728081;

    private final EnumMap<Sm64Hook, LuaValue> callbacks = new EnumMap<>(Sm64Hook.class);
    private final Map<Integer, InstructionHook> instructions = new HashMap<>();
    private final TimeCorruptionVmdScan.SceneSample vmdSample = new TimeCorruptionVmdScan.SceneSample();
    private final Sm64AudioDriverPatch driverPatch = new Sm64AudioDriverPatch();

    public static void onInstruction(Cpu cpu, int pc, int instruction, ByteBuffer ram) {
        Sm64DataCorruption.onInstruction(cpu, pc, instruction);
        TimeCorruptionVmdScan.recordExecution(cpu, pc, instruction);
        if (LuaScripts.running() || !Corruptor.activeEffects().isEmpty()) {
            dispatchInstruction(cpu, pc, instruction, ram);
        }
    }

    private static void dispatchInstruction(Cpu cpu, int pc, int instruction, ByteBuffer ram) {
        Sm64AudioDriverPatch.beforeInstruction(cpu, pc, instruction, ram);
        if (pc == Sm64SequencerEvents.NOTE_EVENT_PC || pc == Sm64SequencerEvents.SEQUENCE_LOAD_PC) {
            Effect sequencer = Corruptor.activeEffects().get(Mode.SM64_SOUND_SEQUENCER);
            if (sequencer != null) Sm64SequencerEvents.apply(cpu, pc, instruction, ram, sequencer);
        }
        if (Sm64SceneEffects.handles(pc)) {
            Map<Mode, Effect> active = Corruptor.activeEffects();
            Effect scene = active.getOrDefault(Mode.SM64_ASM_PROFILE, active.get(Mode.SM64_SCENE_VARIATION));
            if (scene != null && ram.limit() >= 0x394000 && hasStockUsLayout(ram)) {
                Sm64SceneEffects.apply(cpu, pc, instruction, ram, scene);
            }
        }
        if (pc == Sm64AsmEffects.ANIMATION_FRAME_STORE || pc == Sm64AsmEffects.OBJECT_MATRIX_CONVERT
                || pc == Sm64AsmEffects.GRAPH_NODE_ENTRY || pc == Sm64AsmEffects.COLLISION_RADIUS_LOAD) {
            Map<Mode, Effect> active = Corruptor.activeEffects();
            Effect variation = active.getOrDefault(Mode.SM64_ASM_PROFILE, active.get(Mode.SM64_ASM_VARIATION));
            if (variation != null && ram.limit() >= 0x394000 && hasStockUsLayout(ram)) {
                Sm64AsmEffects.apply(cpu, pc, instruction, ram, variation);
            }
        }
        if (pc == 0x8019350c && instruction == 0x8ca50000) {
            deformGoddardVertex(cpu, ram);
        }
        if (pc == SM64_PLAY_SOUND_PC && instruction == SM64_PLAY_SOUND_ENTRY) {
            cpu.GPR[4] = marioSound((int) cpu.GPR[4], (int) cpu.GPR[5], ram);
        }
        Sm64Hook hook = switch (pc) {
            case 0x8027e130 -> instruction == 0x27bdffc8 ? Sm64Hook.SCENE_BEGIN : null;
            case 0x8027d8fc -> instruction == 0x3c0e8034 ? Sm64Hook.OBJECT_POSE : null;
            case 0x8027b408 -> instruction == 0x3c198034 ? Sm64Hook.SCENE_END : null;
            case 0x8031e2bc -> instruction == 0x0c0c666e ? Sm64Hook.AUDIO_MIX : null;
            default -> null;
        };
        if (hook != null && LuaScripts.running() && hasStockUsLayout(ram)) {
            Varargs arguments = hook == Sm64Hook.OBJECT_POSE
                    ? LuaValue.valueOf(Integer.toUnsignedLong((int) cpu.GPR[29] + 0x70)) : LuaValue.NONE;
            LuaScripts.runCorruptorHook(cpu, hook, arguments);
        }
        if (Arrays.binarySearch(instructionAddresses, pc) >= 0) {
            LuaScripts.runInstructionHook(cpu, pc, instruction);
        }
    }

    private static void deformGoddardVertex(Cpu cpu, ByteBuffer ram) {
        Effect effect = Corruptor.activeEffects().get(Mode.GODDARD_MESH);
        int address = (int) cpu.GPR[6];
        int vertex = address & 0x1fffffff;
        // convert_gd_verts_to_Vtx just wrote the three coordinates in the title overlay.
        if (effect == null || !Main.cheatProfile.usLayout() || (address >>> 29) != 4 || (vertex & 1) != 0
                || vertex < 0x1000 || vertex > ram.limit() - 16 || ram.limit() < 0x193510
                || ram.getInt(0x193500) != 0xa4c70000 || ram.getInt(0x193504) != 0xa4c80002
                || ram.getInt(0x193508) != 0xa4c90004 || ram.getInt(0x18e660) != 0x27bdff38
                || ram.getInt(0x18e664) != 0xafbf0034 || ram.getInt(0x18e700) != 0x44819800) return;

        int x = ram.getShort(vertex);
        int y = ram.getShort(vertex + 2);
        int z = ram.getShort(vertex + 4);
        double amount = effect.strength() / 100.0;
        double width = 1 + goddardVariation(effect, 1) * amount * 0.85;
        double height = 1 + goddardVariation(effect, 2) * amount * 0.70;
        double depth = 1 + goddardVariation(effect, 3) * amount * 0.85;
        double twist = y / 135.0 + goddardVariation(effect, 4) * Math.PI;
        double bend = x / 110.0 + goddardVariation(effect, 5) * Math.PI;
        ram.putShort(vertex, meshCoordinate(x * width + Math.sin(twist) * amount * 125));
        ram.putShort(vertex + 2, meshCoordinate(y * height + Math.sin(bend) * amount * 95));
        ram.putShort(vertex + 4, meshCoordinate(z * depth + Math.cos(twist + bend) * amount * 140));
    }

    private static double goddardVariation(Effect effect, int axis) {
        return (effect.roll(axis) >>> 8) / 8388607.5 - 1;
    }

    private static short meshCoordinate(double value) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
    }

    private static boolean hasStockUsLayout(ByteBuffer ram) {
        // Retail extensions can move assets and change the hash without changing these code addresses.
        return Main.cheatProfile.usLayout() && ram.limit() >= 0x31eb08
                && ram.getInt(0x246000) == 0x3c088034
                && ram.getInt(0x246020) == 0x21080008
                && ram.getInt(0x31e258) == 0x3c118022
                && ram.getInt(0x31e278) == 0x26312618
                && ram.getInt(0x31eb00) == SM64_PLAY_SOUND_ENTRY
                && ram.getInt(0x31eb04) == 0x24c62f44;
    }

    private static int marioSound(int sound, int position, ByteBuffer ram) {
        Map<Mode, Effect> effects = Corruptor.activeEffects();
        Effect sequencer = effects.get(Mode.SM64_SOUND_SEQUENCER);
        Effect shuffle = effects.get(Mode.SM64_SOUND_SHUFFLE);
        Effect boing = effects.get(Mode.MARIO_BOING);
        Effect cannon = effects.get(Mode.MARIO_CANNON);
        if ((sequencer == null && shuffle == null && boing == null && cannon == null) || !hasStockUsLayout(ram)) return sound;
        if (sequencer != null) {
            int replacement = Sm64SequencerEvents.sound(sound, ram, sequencer);
            if (replacement != sound) return replacement;
        }
        if (shuffle != null) {
            int key = sound & 0xf0ff0000;
            return shuffle.includes(shuffle.roll(key))
                    ? Sm64SoundCatalog.replaceOneShot(sound, shuffle.roll(key ^ 0x5272ac91)) : sound;
        }
        int replacement = boing != null && boing.includes(boing.roll(sound)) ? GENERAL_BOING3
                : cannon != null && cannon.includes(cannon.roll(sound)) ? CANNON_OPEN : sound;
        if (replacement == sound) return sound;
        replacement = (replacement & ~0xf) | (sound & 0xf);
        int bank = sound >>> 28;
        if (bank == 2) return replacement; // SOUND_BANK_VOICE
        // Discrete action and moving sounds must originate from Mario's render object.
        if (bank > 1 || (sound & 0x80) == 0 || ram.limit() <= 0x33b1fb) return sound;
        int mario = ram.getInt(0x33b1f8);
        if ((mario & 0xe0000000) == 0x80000000 && position == mario + 0x54) return replacement;
        return sound;
    }

    public static void squeezePerspective(float[][] matrix, int address) {
        Effect effect = Corruptor.activeEffects().get(Mode.WORLD_SQUEEZE);
        // The SM64 perspective projection has w = -z. HUD and skybox ortho matrices use w = 1.
        if (effect == null || matrix[2][3] >= -0.0001f || matrix[3][3] != 0f) return;
        Projection projection = effect.projection();
        if (projection != null) {
            float noise = (effect.roll(address) & 255) / 127.5f - 1;
            float offsetX = projection.offsetX() + noise * projection.jitterX();
            float offsetY = projection.offsetY() + noise * projection.jitterY();
            for (int row = 0; row < 4; row++) {
                float w = matrix[row][3];
                matrix[row][0] = matrix[row][0] * projection.scaleX() + w * offsetX;
                matrix[row][1] = matrix[row][1] * projection.scaleY() + w * offsetY;
            }
            return;
        }
        float amount = effect.strength() / 100f;
        float scale = 1 - 0.84f * amount;
        float offset = ((effect.roll(address) & 255) / 127.5f - 1) * 0.09f * amount;
        for (int row = 0; row < 4; row++) {
            matrix[row][0] = matrix[row][0] * scale + matrix[row][3] * offset;
        }
    }

    public void installLua(LuaTable globals, LuaTable event, ToLongFunction<LuaValue> integer) {
        event.set("oninstruction", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                int pc = word(integer.applyAsLong(args.arg(1)));
                int segment = pc >>> 29;
                if ((segment != 4 && segment != 5) || (pc & 3) != 0 || (pc & 0x1fffffff) >= 0x04000000) {
                    throw new LuaError("use an aligned instruction address in directly mapped RDRAM");
                }
                LuaValue callback = args.arg(3);
                if (callback.isnil()) {
                    if (instructions.remove(pc) != null) trackInstruction(pc, -1);
                    return NONE;
                }
                int instruction = word(integer.applyAsLong(args.arg(2)));
                long output = args.arg(4).isnil() ? 0 : integer.applyAsLong(args.arg(4));
                if (output < 0 || output > 31) throw new LuaError("output register must be 0–31");
                if (!instructions.containsKey(pc) && instructions.size() == MAX_INSTRUCTION_HOOKS) {
                    throw new LuaError("at most 32 instruction hooks per script");
                }
                var previous = instructions.put(pc, new InstructionHook(instruction, callback.checkfunction(), (int) output));
                if (previous == null) trackInstruction(pc, 1);
                return NONE;
            }
        });
        event.set("onsm64", new TwoArgFunction() {
            @Override public LuaValue call(LuaValue stage, LuaValue callback) {
                Sm64Hook hook;
                try {
                    hook = Sm64Hook.valueOf(stage.checkjstring().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException error) {
                    throw new LuaError("use scene_begin, object_pose, scene_end or audio_mix");
                }
                if (callback.isnil()) callbacks.remove(hook);
                else callbacks.put(hook, callback.checkfunction());
                return NONE;
            }
        });
        LuaTable api = new LuaTable();
        globals.set("corruptor", api);
        api.set("projection", new TwoArgFunction() {
            @Override public LuaValue call(LuaValue spec, LuaValue seedValue) {
                if (spec.isnil()) {
                    Corruptor.setProjection(CorruptorHooks.this, 0, null);
                    return NONE;
                }
                long seed = seedValue.isnil() ? 0 : integer.applyAsLong(seedValue);
                if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE) throw new LuaError("seed must fit a signed 32-bit integer");
                LuaTable options = spec.checktable();
                Projection projection = new Projection(
                        projectionValue(options, "scale_x", 1), projectionValue(options, "scale_y", 1),
                        projectionValue(options, "offset_x", 0), projectionValue(options, "offset_y", 0),
                        projectionValue(options, "jitter_x", 0), projectionValue(options, "jitter_y", 0));
                Corruptor.setProjection(CorruptorHooks.this, (int) seed, projection);
                return NONE;
            }
        });
        api.set("set", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                Mode mode;
                try {
                    mode = Mode.valueOf(args.checkjstring(1).toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException error) {
                    throw new LuaError(error);
                }
                long seed = integer.applyAsLong(args.arg(2));
                long strength = args.arg(3).isnil() ? 100 : integer.applyAsLong(args.arg(3));
                if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE) throw new LuaError("seed must fit a signed 32-bit integer");
                if (strength < 0 || strength > 100) throw new LuaError("strength must be 0–100");
                Corruptor.setScript(CorruptorHooks.this, mode, (int) seed, (int) strength);
                return NONE;
            }
        });
        api.set("asm_profile", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                long seed = integer.applyAsLong(args.arg(1));
                long strength = integer.applyAsLong(args.arg(2));
                long mask = integer.applyAsLong(args.arg(3));
                if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE) throw new LuaError("seed must fit a signed 32-bit integer");
                if (strength < 0 || strength > 100) throw new LuaError("strength must be 0–100");
                if (mask < 1 || mask > 1023) throw new LuaError("invalid asm family selection");
                Corruptor.setAsmProfile(CorruptorHooks.this, (int) seed, (int) strength, (int) mask);
                return NONE;
            }
        });
        api.set("sound_sequencer", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                TimeCorruption.SoundMode mode = soundMode(args.checkjstring(1));
                long seed = integer.applyAsLong(args.arg(2));
                long intensity = integer.applyAsLong(args.arg(3));
                if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE)
                    throw new LuaError("seed must fit a signed 32-bit integer");
                if (intensity < 0 || intensity > 100) throw new LuaError("intensity must be 0–100");
                Corruptor.setSoundSequencer(CorruptorHooks.this, (int) seed, (int) intensity, mode);
                return NONE;
            }
        });
        api.set("audio_driver_patch", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                TimeCorruption.SoundMode mode = soundMode(args.checkjstring(1));
                long seed = integer.applyAsLong(args.arg(2));
                long intensity = integer.applyAsLong(args.arg(3));
                if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE)
                    throw new LuaError("seed must fit a signed 32-bit integer");
                if (intensity < 1 || intensity > 100) throw new LuaError("intensity must be 1–100");
                var patch = Sm64AudioDriverPatch.install(driverPatch, mode, (int) seed, (int) intensity);
                return LuaValue.varargsOf(LuaValue.valueOf(patch.address()), LuaValue.valueOf(patch.value()));
            }
        });
        TimeCorruptionVmdScan.installLua(api, integer, vmdSample);
        api.set("clear", new ZeroArgFunction() {
            @Override public LuaValue call() {
                Corruptor.clearScript(CorruptorHooks.this);
                return NONE;
            }
        });
    }

    public LuaValue callback(Sm64Hook hook) {
        return callbacks.get(hook);
    }

    public InstructionHook instruction(int pc, int fetched) {
        InstructionHook hook = instructions.get(pc);
        return hook != null && hook.instruction() == fetched ? hook : null;
    }

    private static synchronized void trackInstruction(int pc, int delta) {
        int users = instructionUsers.getOrDefault(pc, 0) + delta;
        if (users == 0) instructionUsers.remove(pc);
        else instructionUsers.put(pc, users);
        if (users == 0 || users == 1 && delta > 0) {
            instructionAddresses = instructionUsers.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();
        }
    }

    public static int word(long value) {
        if (value < Integer.MIN_VALUE || value > 0xffffffffL) throw new LuaError("value must fit a 32-bit word");
        return (int) value;
    }

    private static float projectionValue(LuaTable table, String name, float fallback) {
        double value = table.get(name).optdouble(fallback);
        if (!Double.isFinite(value) || Math.abs(value) > 16) throw new LuaError(name + " must be from -16 to 16");
        return (float) value;
    }

    private static TimeCorruption.SoundMode soundMode(String name) {
        try {
            return TimeCorruption.SoundMode.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new LuaError("invalid sound sequencer mode");
        }
    }

    public void close() {
        driverPatch.close();
        vmdSample.clear();
        callbacks.clear();
        for (int pc : instructions.keySet()) trackInstruction(pc, -1);
        instructions.clear();
        Corruptor.clearScript(this);
    }
}
