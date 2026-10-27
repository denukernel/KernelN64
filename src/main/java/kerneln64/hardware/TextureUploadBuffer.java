package kerneln64.hardware;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Scratch pixels consumed synchronously by glTexImage2D on the rendering thread. */
public final class TextureUploadBuffer {
    private static final ThreadLocal<ByteBuffer> storage = new ThreadLocal<>();

    private TextureUploadBuffer() {}

    public static ByteBuffer acquire(int bytes, ByteOrder order) {
        if (bytes < 0) throw new IllegalArgumentException("Negative texture size");
        ByteBuffer buffer = storage.get();
        if (buffer == null || buffer.capacity() < bytes) {
            buffer = ByteBuffer.allocateDirect(Math.max(4096, bytes));
            storage.set(buffer);
        }
        buffer.clear().limit(bytes);
        return buffer.order(order);
    }
}
