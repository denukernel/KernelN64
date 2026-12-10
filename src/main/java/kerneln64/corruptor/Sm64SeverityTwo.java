package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Materials and render transforms for the fingerprinted extended US asset layout. */
final class Sm64SeverityTwo {
    // COTMC segment 7 + 0x1800. Its crystal display list uses a 32x32 RGBA16 tile.
    private static final int CAVE_CRYSTAL_TEXTURE = 0x1111a80 + 0x1800;
    @FunctionalInterface
    interface AssetWriter {
        void add(int slot, int start, byte[] original, byte[] edited);
    }

    private Sm64SeverityTwo() {}

    static void editActors(byte[] rom, AssetWriter writer) {
        int start = 0xab2450; // Common actors in segment 3.
        byte[] original = Arrays.copyOfRange(rom, start, 0xae5758);
        byte[] edited = original.clone();
        ByteBuffer bytes = ByteBuffer.wrap(edited);
        for (int tree : new int[] {0x2de28, 0x2ee28, 0x2ff60, 0x31048, 0x32218}) {
            for (int p = tree; p < tree + 0x1000; p += 2) bytes.putShort(p, (short) 0x25c9);
        }
        // The broadleaf billboard already consists of two triangular halves.
        bytes.putShort(0x2fe28, (short) -360);
        bytes.putShort(0x2fe68, (short) 360);
        for (int tree : new int[] {0x30f60, 0x32048, 0x32130, 0x33218}) shapeTreeQuad(bytes, tree);
        tintedCrystalTexture(rom, bytes, 0x2c9c8, 32);
        tintedCrystalTexture(rom, bytes, 0x2d1c8, 32);
        tintedCrystalTexture(rom, bytes, 0x9168, 32);
        // The common door models share geometry but choose different panel and overlay tiles.
        for (int panel : new int[] {0x9d10, 0xad10, 0xbd10, 0xd510, 0xed10, 0x10510}) {
            tintedCrystalTexture(rom, bytes, panel, 64);
        }
        for (int overlay : new int[] {0xcd10, 0xe510, 0xfd10, 0x11510}) {
            tintedCrystalTexture(rom, bytes, overlay, 32);
        }
        writer.add(3, start, original, edited);

        start = 0xa81860; // Bob-omb common group in segment 8.
        original = Arrays.copyOfRange(rom, start, 0xaaa450);
        edited = original.clone();
        bytes = ByteBuffer.wrap(edited);
        collapse(bytes, 0x22a60, 6); // Eyes, open and closed.
        collapse(bytes, 0x22bb8, 4); // Body, left and right halves.
        collapse(bytes, 0x22bf8, 4);
        bytes.putLong(0x1b568, 0xfcfffffffffe793cL); // Head: SHADE, through both face variants.
        tintLight(bytes, 0x1ad30, 0xa241); // Dominant brown in the open-eye head texture.
        replaceGoombaBody(ByteBuffer.wrap(original), bytes);
        writer.add(8, start, original, edited);

        start = 0xa09960; // Chain Chomp actor group in segment 6.
        original = Arrays.copyOfRange(rom, start, 0xa2eae8);
        edited = original.clone();
        bytes = ByteBuffer.wrap(edited);
        collapse(bytes, 0x249e8, 12); // Dedicated eye overlay; jaws and teeth use separate batches.
        writer.add(6, start, original, edited);

        start = 0xa36af0; // Cameraman group in segment 6.
        original = Arrays.copyOfRange(rom, start, 0xa4e968);
        edited = original.clone();
        bytes = ByteBuffer.wrap(edited);
        crystalTexture(rom, bytes, 0x0800, 64);
        crystalTexture(rom, bytes, 0x1800, 64);
        writer.add(6, start, original, edited);
    }

    private static void tintLight(ByteBuffer bytes, int light, int rgb) {
        for (int channel = 0; channel < 3; channel++) {
            int tint = colorChannel(rgb, channel);
            for (int copy = 0; copy < 16; copy += 4) {
                int p = light + copy + channel;
                bytes.put(p, (byte) ((bytes.get(p) & 255) * tint / 31));
            }
        }
    }

    private static void replaceGoombaBody(ByteBuffer original, ByteBuffer bytes) {
        int mesh = 0x19530; // Reuse the former 32x32 body sprite payload.
        int list = mesh + 13 * 16;
        bodyVertex(original, bytes, mesh, 0, 0);
        for (int i = 0; i < 12; i++) {
            double angle = i * Math.PI / 6;
            int x = 0, y = 0;
            for (int radius = 18; radius > 0; radius--) {
                x = (int) Math.round(radius * Math.cos(angle));
                y = (int) Math.round(radius * Math.sin(angle));
                if ((bodyTexel(original, x, y) & 1) != 0) break;
            }
            bodyVertex(original, bytes, mesh + (i + 1) * 16, x, y);
        }
        // Branch into a shade-only fan. The old texture load is unreachable.
        bytes.putLong(0x1b658, 0x0601000008000000L | list);
        bytes.putLong(0x1b698, 0xfcfffffffffe793cL);
        bytes.putLong(0x1b6b0, bytes.getLong(0x1b6d8)); // Use the wrapper's own texture-off command.
        bytes.putLong(list, 0x04c000d008000000L | mesh);
        for (int i = 0; i < 12; i++) {
            long indices = (i + 1) * 10L << 8 | ((i + 1) % 12 + 1) * 10L;
            bytes.putLong(list + 8 + i * 8, 0xbf00000000000000L | indices);
        }
        bytes.putLong(list + 13 * 8, 0xb800000000000000L);
    }

    private static int bodyTexel(ByteBuffer original, int x, int y) {
        int u = (x + 18) * 31 / 36, v = (18 - y) * 31 / 36;
        return Short.toUnsignedInt(original.getShort(0x19530 + (v * 32 + u) * 2));
    }

    private static void bodyVertex(ByteBuffer original, ByteBuffer bytes, int offset, int x, int y) {
        int sample = bodyTexel(original, x, y);
        bytes.putLong(offset, 0);
        bytes.putLong(offset + 8, 0);
        bytes.putShort(offset, (short) x);
        bytes.putShort(offset + 2, (short) y);
        for (int channel = 0; channel < 3; channel++) {
            bytes.put(offset + 12 + channel, (byte) (colorChannel(sample, channel) * 255 / 31));
        }
        bytes.put(offset + 15, (byte) 255);
    }

    static void shadePeach(ByteBuffer ram, int batch, int texture, float[] color) {
        int base = ram.getInt(0x33b414);
        if (base < 0x1000 || base > ram.limit() - 0xa210
                || ram.getLong(base + 0x5c50) != 0xfcfffffffffe7b3dL) return;
        int vertex = batch - base;
        int tint = switch (texture - base) {
            case 0x4028 -> switch (vertex) {
                case 0x61e8, 0x6238, 0x6318, 0x6408, 0x64e8, 0x65e8, 0x66e8,
                        0x6aa8, 0x6ba8, 0x6ca8, 0x6da8, 0x6ea8, 0x7af8, 0x7be8,
                        0x7ec8, 0x7fb8, 0x9980, 0x9a70, 0x9b60, 0x9c60, 0x9d50 -> 0xfe2f;
                default -> 0;
            };
            case 0x2a28 -> vertex == 0x4828 || vertex == 0x4928 || vertex == 0x4a18 ? 0xff41 : 0;
            case 0x2c28 -> vertex == 0x6168 ? 0xff29 : 0;
            case 0xa28, 0x1228, 0x1a28, 0x2228, 0x2e28, 0x3628, 0x3e28 -> switch (vertex) {
                case 0x4aa8, 0x5fb8, 0x8298, 0x8358, 0x87e8, 0x88a8 -> 0xff29;
                default -> 0;
            };
            default -> 0;
        };
        if (tint == 0) return;
        for (int channel = 0; channel < 3; channel++) color[channel] *= colorChannel(tint, channel) / 31f;
    }

    static void editPeach(byte[] rom, AssetWriter writer) {
        // The ending script loads Peach's actor group into segment 5.
        int start = 0x934030;
        byte[] original = Arrays.copyOfRange(rom, start, 0x958230);
        byte[] edited = original.clone();
        ByteBuffer bytes = ByteBuffer.wrap(edited);
        long texturedShade = bytes.getLong(0x5c50);
        long shadeFade = bytes.getLong(0x5cc0);
        if (texturedShade != 0xfc127e24fffffbfdL || shadeFade != 0xfcfffffffffe7b3dL) {
            throw new IllegalArgumentException("Unexpected Peach combiner layout.");
        }
        for (int p : new int[] {0x5c50, 0x60e8, 0x6a20, 0x7238, 0x7290, 0x7ec0,
                0x8290, 0x85c8, 0x8b18, 0xa110, 0xa190}) {
            if (bytes.getLong(p) != texturedShade) throw new IllegalArgumentException("Unexpected Peach material.");
            bytes.putLong(p, shadeFade);
        }
        writer.add(5, start, original, edited);
    }

    private static void collapse(ByteBuffer bytes, int start, int count) {
        for (int i = 1; i < count; i++) {
            for (int axis = 0; axis < 6; axis += 2) {
                bytes.putShort(start + i * 16 + axis, bytes.getShort(start + axis));
            }
        }
    }

    private static void shapeTreeQuad(ByteBuffer bytes, int start) {
        int bottom = Integer.MAX_VALUE;
        int top = Integer.MIN_VALUE;
        for (int i = 0; i < 4; i++) {
            int y = bytes.getShort(start + i * 16 + 2);
            bottom = Math.min(bottom, y);
            top = Math.max(top, y);
        }
        int halfWidth = Math.round((top - bottom) * 0.445f);
        for (int i = 0; i < 4; i++) {
            int p = start + i * 16;
            int x = bytes.getShort(p + 2) > bottom ? 0 : bytes.getShort(p) < 0 ? -halfWidth : halfWidth;
            bytes.putShort(p, (short) x);
        }
    }

    static boolean treeBatch(ByteBuffer ram, int batch) {
        int group = ram.getInt(0x33b40c);
        if (group < 0x1000) return false;
        return switch (batch - group) {
            case 0x2fe28, 0x2fe58, 0x30f60, 0x32048, 0x32130, 0x33218 -> true;
            default -> false;
        };
    }

    private static void crystalTexture(byte[] rom, ByteBuffer bytes, int start, int width) {
        crystalTexture(rom, bytes, start, width, 32);
    }

    private static void crystalTexture(byte[] rom, ByteBuffer bytes, int start, int width, int height) {
        ByteBuffer cave = ByteBuffer.wrap(rom);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = start + (y * width + x) * 2;
                int rgb = cave.getShort(CAVE_CRYSTAL_TEXTURE + ((y & 31) * 32 + (x & 31)) * 2);
                bytes.putShort(p, (short) ((rgb & ~1) | (bytes.getShort(p) & 1)));
            }
        }
    }

    private static void tintedCrystalTexture(byte[] rom, ByteBuffer bytes, int start, int height) {
        int[] sum = new int[3];
        int samples = 0;
        for (int p = start; p < start + 64 * height; p += 2) {
            int rgb = Short.toUnsignedInt(bytes.getShort(p));
            if ((rgb & 1) == 0) continue;
            for (int c = 0; c < 3; c++) sum[c] += colorChannel(rgb, c);
            samples++;
        }
        if (samples == 0) return;
        ByteBuffer cave = ByteBuffer.wrap(rom);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < 32; x++) {
                int p = start + (y * 32 + x) * 2;
                int crystal = Short.toUnsignedInt(cave.getShort(CAVE_CRYSTAL_TEXTURE + ((y & 31) * 32 + x) * 2));
                float brightness = 0.5f + (2 * colorChannel(crystal, 0) + 3 * colorChannel(crystal, 1)
                        + colorChannel(crystal, 2)) / 186f;
                int rgb = bytes.getShort(p) & 1;
                for (int c = 0; c < 3; c++) {
                    int component = Math.min(31, Math.round(brightness * sum[c] / samples));
                    rgb |= component << (11 - c * 5);
                }
                bytes.putShort(p, (short) rgb);
            }
        }
    }

    private static int colorChannel(int rgba16, int channel) {
        return (rgba16 >>> (11 - channel * 5)) & 31;
    }

    static void scrollWater(int tick, float motionU, float motionV, float[] uv) {
        int phase = tick & 255;
        uv[0] += motionU + phase * 0.625f;
        uv[1] += motionV + phase * 0.375f;
    }

    static void sparkleRow(byte[] tmem, int offset, int row, int phase) {
        // Short cross-shaped glints survive minification better than single bright texels.
        for (int point = 0; point < 9; point++) {
            int x = (point * 13 + 3) & 31;
            int y = (point * 7 + 5) & 31;
            int frame = (phase + point * 3) & 7;
            int strength = switch (frame) {
                case 0, 4 -> 12;
                case 1, 3 -> 22;
                case 2 -> 32;
                default -> 0;
            };
            int dy = ((row - y + 16) & 31) - 16;
            if (strength == 0 || Math.abs(dy) > 2) continue;
            int radius = dy == 0 ? 2 : 0;
            for (int dx = -radius; dx <= radius; dx++) {
                int weight = strength >> (Math.abs(dx) + Math.abs(dy));
                if (weight < 3) continue;
                int p = offset + ((x + dx) & 31) * 2;
                int pixel = (tmem[p] & 255) << 8 | tmem[p + 1] & 255;
                int r = blend(pixel >>> 11, 31, weight);
                int g = blend((pixel >>> 6) & 31, 31, weight);
                int b = blend((pixel >>> 1) & 31, 22, weight);
                int result = r << 11 | g << 6 | b << 1 | (pixel & 1);
                tmem[p] = (byte) (result >>> 8);
                tmem[p + 1] = (byte) result;
            }
        }
    }

    private static int blend(int from, int to, int weight) {
        return (from * (32 - weight) + to * weight + 16) >> 5;
    }

    static boolean crystalBatch(ByteBuffer ram, int batch) {
        int group3 = ram.getInt(0x33b40c);
        boolean commonCrystal = group3 >= 0x1000 && switch (batch - group3) {
            case 0x13910, 0x13a10, 0x13a90, 0x13b50, 0x13f20, 0x13fa0,
                    0x14558, 0x14658, 0x146d8, 0x147c8, 0x14df0, 0x14e70 -> true;
            default -> false;
        };
        int group6 = ram.getInt(0x33b418);
        int glasses = batch - group6;
        // The textured eye list calls only 0x4AE8. The adjacent batches are body/hand geometry.
        boolean eyeBatch = cameraman(ram, group6) && glasses == 0x4ae8;
        return commonCrystal || eyeBatch || preservesCrystalShade(ram, batch);
    }

    static boolean preservesCrystalShade(ByteBuffer ram, int batch) {
        int group3 = ram.getInt(0x33b40c);
        return group3 >= 0x1000 && switch (batch - group3) {
            case 0x2c958, 0x2dac0, 0x2dbc0, 0x2dc00, 0x9028, 0x9128 -> true;
            default -> false;
        };
    }

    private static boolean cameraman(ByteBuffer ram, int group6) {
        return group6 >= 0x1000 && group6 <= ram.limit() - 0x4700
                && ram.getLong(group6 + 0x46f8) == 0x0063001e00210000L;
    }

    static void distortActor(ByteBuffer ram, int batch, int tick, float[] uv) {
        int group3 = ram.getInt(0x33b40c);
        int group6 = ram.getInt(0x33b418);
        boolean pipe = group3 >= 0x1000 && switch (batch - group3) {
            case 0x7a00, 0x7af0, 0x7be0, 0x7cd0, 0x7dc0, 0x9028, 0x9128 -> true;
            default -> false;
        };
        boolean shellOrLens = cameraman(ram, group6) && switch (batch - group6) {
            case 0x3a30, 0x3b30, 0x3bd0, 0x4d10 -> true;
            default -> false;
        };
        if (!pipe && !shellOrLens) return;
        double phase = (tick & 127) * (Math.PI / 64);
        float originalU = uv[0];
        uv[0] += 2.75f * (float) Math.sin(phase + uv[1] * 0.11);
        uv[1] += 1.75f * (float) Math.cos(phase + originalU * 0.09);
    }

    static void shadeCrystal(int tick, boolean preserveVertexShade, float[] uv, float[] color) {
        // The cave material uses 0x8000 texture scale.
        uv[0] *= 0.5f;
        uv[1] *= 0.5f;
        float light = (tick & 8) == 0 ? 1f : 0.72f;
        for (int channel = 0; channel < 3; channel++) {
            color[channel] = preserveVertexShade ? color[channel] * light : light;
        }
    }
}
