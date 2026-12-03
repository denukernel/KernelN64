package kernel64gl.engine.opengl;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import javax.media.opengl.GL;
import javax.media.opengl.GLAutoDrawable;
import kerneln64.ui.Screenshots;

/** Inserts a motion-compensated midpoint on the idle VI between two rendered frames. */
public final class FrameInterpolation {
    private static final int SCALE = 6;
    private static final int BLOCK = 8;
    private static final int SEARCH = 3;
    private static final int COLOR_TOLERANCE = 18;
    private static final int MAX_PIXELS = 1920 * 1080;
    private BufferedImage older, latest;
    private ByteBuffer pixels;
    private int lastDrawVi;
    private boolean delayed, pendingMidpoint;

    public void reset() {
        older = latest = null;
        pixels = null;
        delayed = pendingMidpoint = false;
    }

    /** True if this VI was handled without the normal buffer swap. */
    public boolean present(GLAutoDrawable drawable, boolean enabled, boolean drawn, int vi) {
        if (drawable == null) {
            reset();
            return false;
        }
        int width = drawable.getWidth(), height = drawable.getHeight();
        if (latest != null && (latest.getWidth() != width || latest.getHeight() != height)) reset();
        if (!enabled || width < SCALE * BLOCK || height < SCALE * BLOCK
                || (long) width * height > MAX_PIXELS) {
            if (delayed && !drawn) show(drawable, latest);
            reset();
            return false;
        }

        if (drawn) {
            boolean alternating = latest != null && vi - lastDrawVi == 2;
            older = latest;
            if (pixels == null) pixels = ByteBuffer.allocateDirect(width * height * 4);
            latest = Screenshots.readDrawable(drawable, GL.GL_BACK, pixels);
            lastDrawVi = vi;
            delayed = pendingMidpoint = alternating;
            if (alternating) show(drawable, older);
            return alternating;
        }
        if (pendingMidpoint) {
            show(drawable, midpoint(older, latest));
            pendingMidpoint = false;
        } else if (delayed) {
            show(drawable, latest);
            delayed = false;
        }
        return false;
    }

    private void show(GLAutoDrawable drawable, BufferedImage image) {
        // Keep generated pixels out of the back buffer used by guest display lists.
        Screenshots.presentDrawable(drawable, image, GL.GL_FRONT, pixels);
    }

    static BufferedImage midpoint(BufferedImage older, BufferedImage latest) {
        int width = latest.getWidth(), height = latest.getHeight();
        int[] first = ((DataBufferInt) older.getRaster().getDataBuffer()).getData();
        int[] second = ((DataBufferInt) latest.getRaster().getDataBuffer()).getData();
        int smallWidth = (width + SCALE - 1) / SCALE, smallHeight = (height + SCALE - 1) / SCALE;
        int[] a = luma(first, width, height, smallWidth, smallHeight);
        int[] b = luma(second, width, height, smallWidth, smallHeight);
        int columns = (smallWidth + BLOCK - 1) / BLOCK, rows = (smallHeight + BLOCK - 1) / BLOCK;
        int[] dx = new int[columns * rows], dy = new int[dx.length];
        int unmatched = 0;
        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < columns; col++) {
                int x = col * BLOCK, y = row * BLOCK;
                int blockWidth = Math.min(BLOCK, smallWidth - x);
                int blockHeight = Math.min(BLOCK, smallHeight - y);
                int index = row * columns + col;
                int best = Integer.MAX_VALUE, bestError = 0;
                for (int sy = -SEARCH; sy <= SEARCH; sy++) {
                    for (int sx = -SEARCH; sx <= SEARCH; sx++) {
                        int error = 0;
                        for (int by = y; by < y + blockHeight; by++) {
                            int otherRow = clamp(by + sy, smallHeight) * smallWidth;
                            for (int bx = x; bx < x + blockWidth; bx++) {
                                error += Math.abs(a[by * smallWidth + bx]
                                    - b[otherRow + clamp(bx + sx, smallWidth)]);
                            }
                        }
                        int score = error + (Math.abs(sx) + Math.abs(sy)) * blockWidth * blockHeight;
                        if (score < best) {
                            best = score;
                            bestError = error;
                            dx[index] = sx * SCALE / 2;
                            dy[index] = sy * SCALE / 2;
                        }
                    }
                }
                if (bestError > 24 * blockWidth * blockHeight) {
                    dx[index] = dy[index] = 0;
                    unmatched++;
                }
            }
        }
        if (unmatched * 2 > dx.length) return latest;

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] result = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        int tileSize = BLOCK * SCALE;
        for (int y = 0; y < height; y++) {
            int tile = (y / tileSize) * columns;
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int index = tile + x / tileSize;
                int horizontal = dx[index], vertical = dy[index];
                int pixel = second[row + x];
                if ((horizontal | vertical) != 0) {
                    int left = first[clamp(y - vertical, height) * width + clamp(x - horizontal, width)];
                    int right = second[clamp(y + vertical, height) * width + clamp(x + horizontal, width)];
                    // Disagreement at a moving edge means one source may be occluded.
                    // Keep the current frame there so old and new silhouettes never mix.
                    if (colorsAgree(left, right)) pixel = right;
                }
                result[row + x] = pixel;
            }
        }
        return image;
    }

    private static boolean colorsAgree(int first, int second) {
        return Math.abs((first >> 16 & 255) - (second >> 16 & 255)) <= COLOR_TOLERANCE
            && Math.abs((first >> 8 & 255) - (second >> 8 & 255)) <= COLOR_TOLERANCE
            && Math.abs((first & 255) - (second & 255)) <= COLOR_TOLERANCE;
    }

    private static int[] luma(int[] pixels, int width, int height, int smallWidth, int smallHeight) {
        int[] result = new int[smallWidth * smallHeight];
        for (int y = 0; y < smallHeight; y++) {
            int row = Math.min(y * SCALE + SCALE / 2, height - 1) * width;
            for (int x = 0; x < smallWidth; x++) {
                int rgb = pixels[row + Math.min(x * SCALE + SCALE / 2, width - 1)];
                result[y * smallWidth + x] = ((rgb >> 16 & 255) * 3
                    + (rgb >> 8 & 255) * 6 + (rgb & 255)) / 10;
            }
        }
        return result;
    }

    private static int clamp(int value, int size) {
        return Math.max(0, Math.min(value, size - 1));
    }
}
