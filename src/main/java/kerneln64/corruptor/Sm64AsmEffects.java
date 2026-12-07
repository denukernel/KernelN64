package kerneln64.corruptor;

import java.nio.ByteBuffer;
import kerneln64.corruptor.Corruptor.Effect;
import kerneln64.cpu.Cpu;

/** Changes live values at verified US instruction boundaries without replacing game routines. */
final class Sm64AsmEffects {
    static final int ANIMATION_FRAME_STORE = 0x8027d00c;
    static final int OBJECT_MATRIX_CONVERT = 0x8027d948;
    static final int GRAPH_NODE_ENTRY = 0x8027dea8;
    static final int COLLISION_RADIUS_LOAD = 0x802c9094;
    private static final int OBJECT_POOL = 0x33d488;
    private static final int OBJECT_SIZE = 0x260;
    private static final int OBJECT_COUNT = 240;
    private static final int MATRIX_STACK = 0x33bae8;
    private static final int MARIO = -2;
    private static final int UNRECOGNIZED = -1;
    private static final int[] COIN_MODELS = {0x74, 0x75, 0x76, 0x77, 0xd7, 0xd8};

    private Sm64AsmEffects() {}

    static void apply(Cpu cpu, int pc, int word, ByteBuffer ram, Effect effect) {
        switch (pc) {
            case ANIMATION_FRAME_STORE -> {
                if (effect.selects(64) && word == 0xa42fc37a && ram.getInt(0x27d008) == 0x85cf0008) animationFrame(cpu, ram, effect);
            }
            case OBJECT_MATRIX_CONVERT -> {
                if (effect.selects(128) && word == 0x0c0de90d && ram.getInt(0x27d944) == 0x03292821) objectMatrix(cpu, ram, effect);
            }
            case GRAPH_NODE_ENTRY -> {
                if (effect.selects(128) && word == 0x27bdffd0 && (int) cpu.GPR[31] == 0x8027d9a0
                        && ram.getInt(0x27d99c) == 0x8f240014) coinModel(cpu, ram, effect);
            }
            case COLLISION_RADIUS_LOAD -> {
                if (effect.selects(32) && word == 0xc7b00028 && ram.getInt(0x2c9070) == 0xe7b20028) interactionRadius(cpu, ram, effect);
            }
            default -> { }
        }
    }

    private static void animationFrame(Cpu cpu, ByteBuffer ram, Effect effect) {
        // t6 is the AnimInfo pointer. The engine has already advanced its gameplay animation.
        int info = physical((int) cpu.GPR[14], 0x14, ram);
        if (info < 0) return;
        int object = info - 0x38;
        int behavior = behavior(ram, object);
        if (behavior != MARIO && !ordinaryEnemy(behavior)) return;
        int animation = physical(ram.getInt(info + 4), 0x18, ram);
        if (animation < 0) return;
        int start = ram.getShort(animation + 4);
        int end = ram.getShort(animation + 8);
        int frame = (short) cpu.GPR[15];
        int length = end - start;
        if (start < 0 || length < 3 || end > 1024 || frame < start || frame >= end) return;

        int roll = effect.roll(object ^ (ram.getShort(info) << 16));
        int distance = Math.max(1, Math.round(length * (0.25f + unit(roll) * 0.45f) * intensity(effect)));
        cpu.GPR[15] = start + Math.floorMod(frame - start + ((roll & 1) == 0 ? distance : -distance), length);
    }

    private static void objectMatrix(Cpu cpu, ByteBuffer ram, Effect effect) {
        // This camera-space matrix belongs to one visible object and is rebuilt for each draw.
        int stack = physical((int) cpu.GPR[29], 0x74, ram);
        int matrix = physical((int) cpu.GPR[5], 64, ram);
        if (stack < 0 || matrix < MATRIX_STACK + 64 || matrix >= MATRIX_STACK + 32 * 64
                || (matrix - MATRIX_STACK) % 64 != 0) return;
        int object = physical(ram.getInt(stack + 0x70), OBJECT_SIZE, ram);
        int kind = behavior(ram, object);
        if (kind != MARIO && !ordinaryEnemy(kind) && !coin(kind)) return;
        if (ram.getInt(object + 0x50) != (int) cpu.GPR[5]) return;
        for (int axis = 0; axis < 3; axis++) {
            float scale = gain(effect, object ^ (0x193f + 257 * axis), 0.55f, 0.45f);
            for (int component = 0; component < 3; component++) {
                int at = matrix + axis * 16 + component * 4;
                float value = ram.getFloat(at);
                if (Float.isFinite(value) && Math.abs(value) < 64) ram.putFloat(at, value * scale);
            }
        }
    }

    private static void coinModel(Cpu cpu, ByteBuffer ram, Effect effect) {
        // Replace the draw argument only. The object still owns its original model and collision data.
        int objectAddress = ram.getInt(0x33df00); // gCurGraphNodeObject
        int object = physical(objectAddress, OBJECT_SIZE, ram);
        if (!coin(behavior(ram, object)) || ram.getInt(object + 0x3c) != 0) return;
        int model = (int) cpu.GPR[4];
        if (model != ram.getInt(object + 0x14)) return;
        int table = physical(ram.getInt(0x32ddc4), 0xd9 * 4, ram); // gLoadedGraphNodes
        if (table < 0 || !effect.includes(effect.roll(object ^ 0x80fd))) return;
        for (int i = 0; i < COIN_MODELS.length; i++) {
            if (ram.getInt(table + COIN_MODELS[i] * 4) != model) continue;
            int offset = 1 + (effect.roll(object ^ 0x7139) & 1);
            int replacement = ram.getInt(table + COIN_MODELS[((i / 2 + offset) % 3) * 2 + i % 2] * 4);
            int rootType = (i & 1) == 0 ? 0x28 : 0x0a;
            if (coinGraph(ram, model, rootType, objectAddress) && coinGraph(ram, replacement, rootType, 0)) {
                cpu.GPR[4] = replacement;
            }
            return;
        }
    }

    private static boolean coinGraph(ByteBuffer ram, int address, int rootType, int expectedParent) {
        int node = physical(address, 0x18, ram);
        if (node < 0 || ram.getShort(node) != rootType || ram.getInt(node + 4) != address
                || ram.getInt(node + 8) != address || ram.getInt(node + 0x0c) != expectedParent) return false;
        int child = physical(ram.getInt(node + 0x10), 0x20, ram);
        return child >= 0 && ram.getShort(child) == 0x010c; // coin animation switch
    }

    private static void interactionRadius(Cpu cpu, ByteBuffer ram, Effect effect) {
        // Change the temporary sum used for Mario's overlap check. Both object hitboxes stay intact.
        int stack = physical((int) cpu.GPR[29], 0x48, ram);
        if (stack < 0) return;
        int first = physical(ram.getInt(stack + 0x40), OBJECT_SIZE, ram);
        int second = physical(ram.getInt(stack + 0x44), OBJECT_SIZE, ram);
        int object;
        if (behavior(ram, first) == MARIO) object = second;
        else if (behavior(ram, second) == MARIO) object = first;
        else return;
        int kind = behavior(ram, object);
        if (kind != 0x091c && kind != 0x0940 && kind != 0x3068 && kind != 0x3174 && kind != 0x472c) return;

        float radius = ram.getFloat(object + 0x1f8);
        float combined = ram.getFloat(stack + 0x28);
        if (radius >= 8 && radius <= 200 && combined >= radius && combined <= 400) {
            float variation = Math.max(8, Math.min(240, radius * gain(effect, object ^ 0x9bfd, 0.47f, 0.37f)));
            ram.putFloat(stack + 0x28, combined - radius + variation);
        }
    }

    private static int behavior(ByteBuffer ram, int object) {
        int index = object - OBJECT_POOL;
        if (index < 0 || index >= OBJECT_COUNT * OBJECT_SIZE || index % OBJECT_SIZE != 0
                || object > ram.limit() - OBJECT_SIZE || ram.getShort(object) != 0x18
                || (ram.getShort(object + 0x74) & 1) == 0) return UNRECOGNIZED;
        int mario = physical(ram.getInt(0x361158), OBJECT_SIZE, ram);
        if (mario == object) return MARIO;
        int segment = ram.getInt(0x33b44c);
        int code = physical(ram.getInt(object + 0x20c), 4, ram);
        return segment >= 0x1000 && code >= segment ? code - segment : UNRECOGNIZED;
    }

    private static boolean ordinaryEnemy(int behavior) {
        return switch (behavior) {
            case 0x12b4, 0x2b5c, 0x3174, 0x362c, 0x36c8, 0x46dc, 0x472c, 0x5468 -> true;
            default -> false;
        };
    }

    private static boolean coin(int behavior) {
        return switch (behavior) {
            case 0x0830, 0x091c, 0x0940, 0x3068, 0x30a4, 0x3eac -> true;
            default -> false;
        };
    }

    private static int physical(int address, int bytes, ByteBuffer ram) {
        int offset = address & 0x1fffffff;
        return (address >>> 29) == 4 && offset >= 0x1000 && offset <= ram.limit() - bytes
                && (offset & 3) == 0 ? offset : -1;
    }

    private static float gain(Effect effect, int salt, float base, float spread) {
        int roll = effect.roll(salt);
        return 1 + ((roll & 1) == 0 ? 1 : -1) * (base + spread * unit(roll)) * intensity(effect);
    }

    private static float intensity(Effect effect) {
        return effect.strength() / 100f;
    }

    private static float unit(int roll) {
        return (roll >>> 8) / 16_777_215f;
    }
}
