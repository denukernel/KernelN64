package kerneln64.corruptor;

import java.nio.ByteBuffer;
import kerneln64.corruptor.Corruptor.Effect;
import kerneln64.cpu.Cpu;

/** Changes scene matrices and selected random results at verified SM64 US call sites. */
final class Sm64SceneEffects {
    private static final int VIEW_MATRIX_READY = 0x8027c020;
    private static final int PERSPECTIVE_ENTRY = 0x80325010;
    private static final int GOOMBA_IDLE_ROLL = 0x802ff7e0;
    private static final int GOOMBA_WANDER_DELAY = 0x802ff80c;
    private static final int SPAWNED_COIN_YAW = 0x802ab810;

    private Sm64SceneEffects() {}

    static boolean handles(int pc) {
        return switch (pc) {
            case VIEW_MATRIX_READY, PERSPECTIVE_ENTRY, GOOMBA_IDLE_ROLL, GOOMBA_WANDER_DELAY, SPAWNED_COIN_YAW -> true;
            default -> false;
        };
    }

    static void apply(Cpu cpu, int pc, int word, ByteBuffer ram, Effect effect) {
        switch (pc) {
            case VIEW_MATRIX_READY -> {
                if (word == 0x3c198034 && ram.getInt(0x27c018) == 0x0c0de3e1
                        && ram.getInt(0x27c044) == 0x27a50028) viewMatrix(cpu, ram, effect);
            }
            case PERSPECTIVE_ENTRY -> {
                if (effect.selects(8) && word == 0x27bdff98 && (int) cpu.GPR[31] == 0x8027bd48
                        && ram.getInt(0x27bd40) == 0x0c0c9404
                        && ram.getInt(0x325018) == 0x44877000) worldProjection(cpu, ram, effect);
            }
            case GOOMBA_IDLE_ROLL -> {
                if (effect.selects(256) && word == 0x30580003 && ram.getInt(0x2ff7d8) == 0x0c0e0eec) goombaIdle(cpu, ram, effect);
            }
            case GOOMBA_WANDER_DELAY -> {
                if (effect.selects(256) && word == 0x3c198036 && ram.getInt(0x2ff800) == 0x24040064
                        && ram.getInt(0x2ff804) == 0x0c0bea59 && ram.getInt(0x2ff808) == 0x24050064) {
                    int delay = (int) cpu.GPR[2];
                    if (delay >= 100 && delay <= 199) {
                        int roll = outcome(ram, effect, GOOMBA_WANDER_DELAY, delay);
                        if (effect.includes(roll)) cpu.GPR[2] = 100 + Integer.remainderUnsigned(roll >>> 8, 100);
                    }
                }
            }
            case SPAWNED_COIN_YAW -> {
                if (effect.selects(256) && word == 0x3c188036 && ram.getInt(0x2ab808) == 0x0c0e0eec
                        && ram.getInt(0x2ab818) == 0xaf0200c8) {
                    int yaw = (int) cpu.GPR[2];
                    if (yaw >= 0 && yaw <= 0xffff) {
                        int roll = outcome(ram, effect, SPAWNED_COIN_YAW, yaw);
                        if (effect.includes(roll)) cpu.GPR[2] = roll >>> 16;
                    }
                }
            }
            default -> { }
        }
    }

    private static void viewMatrix(Cpu cpu, ByteBuffer ram, Effect effect) {
        int stack = physical((int) cpu.GPR[29], 0x6c, ram);
        if (stack < 0) return;
        int node = physical(ram.getInt(stack + 0x68), 0x3c, ram);
        if (node < 0 || ram.getShort(node) != 0x114 || ram.getInt(node + 0x14) != 0x80287d30) return;
        int camera = physical(ram.getInt(node + 0x18), 0x6c, ram);
        if (camera < 0) return;
        int cutscene = ram.get(camera + 0x30) & 0xff;
        if (!effect.selects(cutscene == 0 ? 2 : 4)) return;

        // geo_process_camera just built a fresh Lakitu view matrix on the stack.
        // Keep the camera controller and cutscene state intact.
        int matrix = stack + 0x28;
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 3; column++) {
                float value = ram.getFloat(matrix + row * 16 + column * 4);
                if (!Float.isFinite(value) || Math.abs(value) > (row == 3 ? 30_000f : 2f)) return;
            }
        }

        double amount = amount(effect);
        double tick = (ram.getInt(0x32d5d4) & 0xffff) * (cutscene == 0 ? 0.035 : 0.021);
        int shot = cutscene == 0 ? 103 : 9109 + cutscene * 37;
        double sweep = Math.sin(tick + signed(effect, shot + 7) * Math.PI);
        double yaw = amount * signed(effect, shot + 1) * (cutscene == 0 ? 0.21 : 0.36)
                + amount * sweep * 0.075;
        double pitch = amount * signed(effect, shot + 2) * (cutscene == 0 ? 0.11 : 0.19);
        double roll = amount * signed(effect, shot + 3) * (cutscene == 0 ? 0.23 : 0.34);
        double sinYaw = Math.sin(yaw), cosYaw = Math.cos(yaw);
        double sinPitch = Math.sin(pitch), cosPitch = Math.cos(pitch);
        double sinRoll = Math.sin(roll), cosRoll = Math.cos(roll);
        for (int row = 0; row < 4; row++) {
            int at = matrix + row * 16;
            double x = ram.getFloat(at), y = ram.getFloat(at + 4), z = ram.getFloat(at + 8);
            double horizontal = x * cosYaw + z * sinYaw;
            double depth = z * cosYaw - x * sinYaw;
            double vertical = y * cosPitch - depth * sinPitch;
            double viewX = horizontal * cosRoll - vertical * sinRoll;
            double viewY = horizontal * sinRoll + vertical * cosRoll;
            double viewZ = y * sinPitch + depth * cosPitch;
            if (row == 3) viewZ -= amount * signed(effect, shot + 4) * (cutscene == 0 ? 110 : 160);
            ram.putFloat(at, matrixCoordinate(viewX));
            ram.putFloat(at + 4, matrixCoordinate(viewY));
            ram.putFloat(at + 8, matrixCoordinate(viewZ));
        }
    }

    private static void worldProjection(Cpu cpu, ByteBuffer ram, Effect effect) {
        float fov = Float.intBitsToFloat((int) cpu.GPR[6]);
        float aspect = Float.intBitsToFloat((int) cpu.GPR[7]);
        if (!(fov >= 20 && fov <= 100 && aspect >= 0.65f && aspect <= 3f)) return;
        float amount = amount(effect);
        float lens = clamp(fov + direction(effect, 1013) * (18 + 13 * unit(effect, 1019)) * amount, 23, 92);
        float shape = clamp(aspect * (1 + direction(effect, 1021) * 0.30f * amount), 0.70f, 3.20f);
        cpu.GPR[6] = Float.floatToRawIntBits(lens);
        cpu.GPR[7] = Float.floatToRawIntBits(shape);

        int stack = physical((int) cpu.GPR[29], 0x1c, ram);
        if (stack < 0 || direction(effect, 1031) > 0) return;
        float near = ram.getFloat(stack + 0x10);
        float far = ram.getFloat(stack + 0x14);
        if (near >= 1 && near <= 250 && far >= 1_000 && far <= 32_000 && far >= near * 12) {
            ram.putFloat(stack + 0x14, Math.max(near * 12, far * (1 - 0.25f * amount)));
        }
    }

    private static void goombaIdle(Cpu cpu, ByteBuffer ram, Effect effect) {
        int original = (int) cpu.GPR[2];
        if (original < 0 || original > 0xffff) return;
        int roll = outcome(ram, effect, GOOMBA_IDLE_ROLL, original);
        if (!effect.includes(roll)) return;
        // Zero makes the existing goomba code hop. Other values take its normal wander path.
        int hopOdds = direction(effect, 2131) > 0 ? 6 : 1;
        int path = (roll >>> 24) % 8 < hopOdds ? 0 : 1 + ((roll >>> 16) % 3);
        cpu.GPR[2] = (original & ~3) | path;
    }

    private static int outcome(ByteBuffer ram, Effect effect, int site, int original) {
        // The guest RNG already advanced. These call sites consume a bounded, seed-mixed result.
        return effect.roll(site ^ Integer.rotateLeft(ram.getInt(0x361160), 9) ^ original);
    }

    private static float amount(Effect effect) { return effect.strength() / 100f; }
    private static float unit(Effect effect, int key) { return (effect.roll(key) >>> 8) / 16_777_215f; }
    private static float signed(Effect effect, int key) { return 2 * unit(effect, key) - 1; }
    private static int direction(Effect effect, int key) { return (effect.roll(key) & 1) == 0 ? 1 : -1; }
    private static float clamp(float value, float low, float high) { return Math.max(low, Math.min(high, value)); }
    private static float matrixCoordinate(double value) { return (float) Math.max(-32_000, Math.min(32_000, value)); }

    private static int physical(int address, int bytes, ByteBuffer ram) {
        int offset = address & 0x1fffffff;
        return (address >>> 29) == 4 && offset >= 0x1000 && offset <= ram.limit() - bytes
                && (offset & 3) == 0 ? offset : -1;
    }
}
