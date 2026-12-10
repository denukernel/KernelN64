package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import javax.media.opengl.GL;

/** Seeded effects on decoded graphics. Guest display lists and texture bytes are untouched. */
public final class Corruptor {
    public enum Mode {
        DISPLAY_LIST, TILE_SHIFT, TEXTURE, FONT, WORLD_SQUEEZE, MARIO_CANNON, MARIO_BOING,
        TEXTURE_SHUFFLE, GODDARD_MESH, SM64_SOUND_SHUFFLE, SM64_ASM_VARIATION, SM64_SCENE_VARIATION, SM64_ASM_PROFILE,
        SM64_SOUND_SEQUENCER, SM64_BIRD_PITCH, SM64_AMBIENT_PITCH, SM64_BIRD_SWAP, SM64_AMBIENT_SWAP
    }

    record Effect(int seed, int strength, CorruptorHooks.Projection projection, int selection) {
        Effect(int seed, int strength, CorruptorHooks.Projection projection) {
            this(seed, strength, projection, -1);
        }

        int roll(int key) {
            int value = key ^ seed;
            value = (value ^ (value >>> 16)) * 0x7feb352d;
            value = (value ^ (value >>> 15)) * 0x846ca68b;
            return value ^ (value >>> 16);
        }

        boolean includes(int roll) {
            return Integer.remainderUnsigned(roll, 100) < strength;
        }

        boolean selects(int flag) {
            return (selection & flag) != 0;
        }
    }

    private static final EnumMap<Mode, Effect> manual = new EnumMap<>(Mode.class);
    private static final Map<Object, EnumMap<Mode, Effect>> scripts = new LinkedHashMap<>();
    private static volatile Map<Mode, Effect> active = Map.of();

    private Corruptor() {}

    public static synchronized void setManual(Set<Mode> modes, int seed, int strength) {
        Effect effect = checkedEffect(seed, strength);
        manual.clear();
        if (strength > 0) modes.forEach(mode -> manual.put(mode, effect));
        publish();
    }

    public static synchronized void setScript(Object owner, Mode mode, int seed, int strength) {
        setScript(owner, mode, checkedEffect(seed, strength));
    }

    static synchronized void setAsmProfile(Object owner, int seed, int strength, int selection) {
        setScript(owner, Mode.SM64_ASM_PROFILE, new Effect(seed, strength, null, selection));
    }

    static synchronized void setSoundSequencer(Object owner, int seed, int strength, TimeCorruption.SoundMode mode) {
        setScript(owner, Mode.SM64_SOUND_SEQUENCER, new Effect(seed, strength, null, mode.ordinal()));
    }

    static synchronized void setProjection(Object owner, int seed, CorruptorHooks.Projection projection) {
        setScript(owner, Mode.WORLD_SQUEEZE, new Effect(seed, projection == null ? 0 : 100, projection));
    }

    private static void setScript(Object owner, Mode mode, Effect effect) {
        if (effect.strength() == 0) {
            EnumMap<Mode, Effect> effects = scripts.get(owner);
            if (effects != null) {
                effects.remove(mode);
                if (effects.isEmpty()) scripts.remove(owner);
            }
        } else {
            scripts.computeIfAbsent(owner, ignored -> new EnumMap<>(Mode.class)).put(mode, effect);
        }
        publish();
    }

    public static synchronized void clearScript(Object owner) {
        if (scripts.remove(owner) != null) publish();
    }

    public static synchronized void reset() {
        manual.clear();
        scripts.clear();
        active = Map.of();
        TextureReplacements.reset();
    }

    private static Effect checkedEffect(int seed, int strength) {
        if (strength < 0 || strength > 100) throw new IllegalArgumentException("strength must be 0–100");
        return new Effect(seed, strength, null);
    }

    private static void publish() {
        EnumMap<Mode, Effect> merged = new EnumMap<>(manual);
        scripts.values().forEach(merged::putAll);
        if (!Objects.equals(active.get(Mode.TEXTURE_SHUFFLE), merged.get(Mode.TEXTURE_SHUFFLE))) {
            TextureReplacements.reset();
        }
        active = Map.copyOf(merged);
    }

    public static void stateRestored() {
        TextureReplacements.reset();
    }

    static Map<Mode, Effect> activeEffects() {
        return active;
    }

    public static int command(int address, int opcode, int word) {
        Mode mode = switch (opcode) {
            case 0xf8, 0xf9, 0xfa, 0xfb -> Mode.DISPLAY_LIST; // RDP RGBA operands.
            case 0xf5 -> Mode.TILE_SHIFT;                   // RDP SetTile.
            default -> null;
        };
        if (mode == null) return word;
        Effect effect = active.get(mode);
        if (effect == null) return word;
        int roll = effect.roll(address ^ (opcode << 24) ^ word);
        if (!effect.includes(roll)) return word;
        if (mode == Mode.DISPLAY_LIST) return (word & 0xff) | (roll & 0xffffff00);

        // Only change the render tile shifts. Keep load tile 7 and both masks intact.
        if (((word >>> 24) & 7) == 7) return word;
        return (word & ~0x00003c0f) | ((1 + ((roll >>> 12) & 3)) << 10) | (1 + (roll & 3));
    }

    /** A cache variant that distinguishes the chosen whole image or pixel effect. */
    public static int textureVariant(int crc, int format, int size, int width, int height, boolean rectangle) {
        Map<Mode, Effect> effects = active;
        if (effects.isEmpty()) return 0;
        boolean glyph = (format == 3 && (size == 1 || size == 2) && width == 8 && (height == 8 || height == 16))
                || (rectangle && format == 0 && size == 2 && width == height && (width == 8 || width == 16));
        Effect shuffle = effects.get(Mode.TEXTURE_SHUFFLE);
        if (!rectangle && !glyph && shuffle != null) {
            int replacement = TextureReplacements.variant(shuffle, crc, format, size, width, height);
            if (replacement != 0) return replacement;
        }
        Mode mode = glyph ? Mode.FONT : Mode.TEXTURE;
        Effect effect = effects.get(mode);
        if (effect == null) return 0;
        int roll = effect.roll(crc ^ (width << 16) ^ height ^ (mode.ordinal() << 24));
        if (!effect.includes(roll)) return 0;
        return glyph ? -(1 + ((roll >>> 8) % (width == height ? 4 : 3))) : (roll & 0xffffff) | 1;
    }

    public static void transformPixels(int variant, int type, int width, int height, ByteBuffer pixels) {
        if (variant == 0) return;
        int pixelBytes = type == GL.GL_UNSIGNED_BYTE ? 4 : 2;
        if (variant >= TextureReplacements.FIRST_VARIANT) {
            TextureReplacements.upload(variant, type, width, height, pixels);
        } else if (variant < 0) {
            // Reflect or transpose whole glyphs, including the alpha channel.
            boolean transpose = variant == -4 && width == height;
            boolean flipX = !transpose && (-variant & 1) != 0;
            boolean flipY = !transpose && (-variant & 2) != 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int to = y * width + x;
                    int from = transpose ? x * width + y
                            : (flipY ? height - y - 1 : y) * width + (flipX ? width - x - 1 : x);
                    if (from <= to) continue;
                    for (int channel = 0; channel < pixelBytes; channel++) {
                        int first = from * pixelBytes + channel;
                        int second = to * pixelBytes + channel;
                        byte value = pixels.get(first);
                        pixels.put(first, pixels.get(second));
                        pixels.put(second, value);
                    }
                }
            }
        } else if (pixelBytes == 4) {
            for (int i = 0; i < width * height * 4; i += 4) {
                pixels.put(i, (byte) (pixels.get(i) ^ (variant >>> 16)));
                pixels.put(i + 1, (byte) (pixels.get(i + 1) ^ (variant >>> 8)));
                pixels.put(i + 2, (byte) (pixels.get(i + 2) ^ variant));
            }
        } else {
            int mask = type == GL.GL_UNSIGNED_SHORT_5_5_5_1
                    ? ((variant >>> 8) & 0xf800) | ((variant >>> 5) & 0x07c0) | ((variant >>> 2) & 0x003e)
                    : ((variant >>> 8) & 0xf000) | ((variant >>> 4) & 0x0f00) | (variant & 0x00f0);
            // Ensure a visible change even when the mask quantizes down to zero.
            if (mask == 0) mask = 0x8000;
            for (int i = 0; i < width * height * 2; i += 2) {
                pixels.putShort(i, (short) (pixels.getShort(i) ^ mask));
            }
        }
    }

}
