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

    public static void onInstruction(Cpu cpu, int pc, int instruction, ByteBuffer ram) {
        if (LuaScripts.running() || !Corruptor.activeEffects().isEmpty()) {
            dispatchInstruction(cpu, pc, instruction, ram);
        }
    }

    private static void dispatchInstruction(Cpu cpu, int pc, int instruction, ByteBuffer ram) {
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
        Effect boing = effects.get(Mode.MARIO_BOING);
        Effect cannon = effects.get(Mode.MARIO_CANNON);
        if ((boing == null && cannon == null) || !hasStockUsLayout(ram)) return sound;
        int replacement = boing != null && boing.includes(boing.roll(sound)) ? GENERAL_BOING3
                : cannon != null && cannon.includes(cannon.roll(sound)) ? CANNON_OPEN : sound;
        if (replacement == sound) return sound;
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

    public void close() {
        callbacks.clear();
        for (int pc : instructions.keySet()) trackInstruction(pc, -1);
        instructions.clear();
        Corruptor.clearScript(this);
    }
}
