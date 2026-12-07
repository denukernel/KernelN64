package kerneln64.corruptor;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import javax.media.opengl.GL;
import kerneln64.corruptor.Corruptor.Effect;

/** Supplies whole, compatible decoded game images to the regular texture upload path. */
final class TextureReplacements {
    static final int FIRST_VARIANT = 0x40000000;
    private static final int MAX_IMAGES = 256;
    private static final int MAX_BYTES = 12 * 1024 * 1024;
    private static final LinkedHashMap<Source, Entry> observed = new LinkedHashMap<>();
    private static final HashMap<Integer, Entry> uploads = new HashMap<>();
    private static int nextToken;
    private static int bytes;

    private record Source(int crc, int format, int size, int width, int height) {}
    private record Layout(int type, int width, int height) {}
    private record Image(Layout layout, byte[] pixels) {}

    private static final class Entry {
        final Source source;
        final int originalToken;
        int variant;
        Entry donor;
        Image image;

        Entry(Source source) {
            this.source = source;
            originalToken = newToken();
            variant = originalToken;
        }
    }

    private TextureReplacements() {}

    static synchronized int variant(Effect effect, int crc, int format, int size, int width, int height) {
        if (width < 16 || height < 16 || (long) width * height > 65_536) return 0;
        Source key = new Source(crc, format, size, width, height);
        Entry source = observed.get(key);
        if (source == null) {
            if (observed.size() >= MAX_IMAGES) evictOldest();
            source = new Entry(key);
            observed.put(key, source);
            uploads.put(source.originalToken, source);
        }
        // The first upload records the original image. Future binds can use an intact donor.
        if (source.image == null || !effect.includes(effect.roll(crc ^ (width << 16) ^ height))) {
            return source.originalToken;
        }
        if (source.donor == null || observed.get(source.donor.source) != source.donor) {
            Entry donor = null;
            int best = 0;
            for (Entry candidate : observed.values()) {
                if (candidate == source || candidate.image == null || !compatible(source, candidate)) continue;
                int score = effect.roll(crc ^ Integer.rotateLeft(candidate.source.crc(), 11));
                if (donor == null || Integer.compareUnsigned(score, best) < 0) {
                    donor = candidate;
                    best = score;
                }
            }
            if (source.variant != source.originalToken) uploads.remove(source.variant);
            source.donor = donor;
            source.variant = donor == null ? source.originalToken : newToken();
            uploads.put(source.variant, source);
        }
        return source.variant;
    }

    static synchronized void upload(int variant, int type, int width, int height, ByteBuffer pixels) {
        Entry source = uploads.get(variant);
        if (source == null) return;
        Layout layout = new Layout(type, width, height);
        long count = (long) width * height * (type == GL.GL_UNSIGNED_BYTE ? 4 : 2);
        if (count <= 0 || count > 262_144 || count > pixels.limit()) return;
        if (source.image == null && variant == source.originalToken && count <= MAX_BYTES - bytes) {
            var original = new byte[(int) count];
            pixels.get(0, original);
            source.image = new Image(layout, original);
            bytes += original.length;
        }
        if (variant != source.originalToken && source.donor != null && source.donor.image != null
                && source.donor.image.layout().equals(layout)) {
            pixels.put(0, source.donor.image.pixels());
        }
    }

    static synchronized void reset() {
        observed.clear();
        uploads.clear();
        bytes = 0;
    }

    private static boolean compatible(Entry source, Entry donor) {
        return source.source.format() == donor.source.format() && source.source.size() == donor.source.size()
                && source.source.width() == donor.source.width() && source.source.height() == donor.source.height()
                && source.image.layout().equals(donor.image.layout());
    }

    private static void evictOldest() {
        Entry oldest = observed.pollFirstEntry().getValue();
        uploads.remove(oldest.originalToken);
        uploads.remove(oldest.variant);
        if (oldest.image != null) {
            bytes -= oldest.image.pixels().length;
            oldest.image = null;
        }
    }

    // A fresh token keeps existing GL cache entries from masking a new preview or a changed donor.
    private static int newToken() {
        nextToken = (nextToken + 1) & (FIRST_VARIANT - 1);
        return FIRST_VARIANT | nextToken;
    }
}
