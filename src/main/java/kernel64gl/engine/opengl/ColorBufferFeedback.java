package kernel64gl.engine.opengl;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import javax.media.opengl.GL;
import kernel64gl.engine.HlePlugin;
import kernel64gl.engine.config.RendererSettings;
import kernel64gl.engine.core.Rsp;

/** Experimental same-task RGBA5551 feedback for small offscreen color targets. */
public final class ColorBufferFeedback {
    private record Snapshot(int address, byte[] pixels) {}
    private static final int MAX_WIDTH = 256;
    private static final int MAX_SNAPSHOTS = 4;
    private static final LinkedHashMap<Integer, Snapshot> snapshots = new LinkedHashMap<>();
    private static int framebuffer, color, depth, previous, targetAddress, targetWidth;
    private static boolean task, bound, dirty;

    private ColorBufferFeedback() {}

    static void beginTask() {
        task = RendererSettings.colorBufferFeedback
            && OpenGlGdp.gl.isExtensionAvailable("GL_EXT_framebuffer_object");
    }

    public static void colorImage(int format, int size, int width, int address) {
        if (!task) return;
        if (bound && address == targetAddress && width == targetWidth && format == 0 && size == 2) return;
        OpenGlGdp.OGL_DrawTriangles();
        if (bound) {
            save();
            OpenGlGdp.gl.glBindFramebufferEXT(GL.GL_FRAMEBUFFER_EXT, previous);
            bound = false;
        }
        if (!isOffscreen(format, size, width, address)) return;
        if (framebuffer == 0 && !create()) return;
        GL gl = OpenGlGdp.gl;
        gl.glBindFramebufferEXT(GL.GL_FRAMEBUFFER_EXT, framebuffer);
        targetAddress = address;
        targetWidth = width;
        snapshots.remove(address);
        bound = true;
        dirty = false;
        gl.glPushAttrib(GL.GL_COLOR_BUFFER_BIT | GL.GL_DEPTH_BUFFER_BIT | GL.GL_SCISSOR_BIT);
        try {
            gl.glDisable(GL.GL_SCISSOR_TEST);
            gl.glColorMask(true, true, true, true);
            gl.glDepthMask(true);
            gl.glClearColor(0, 0, 0, 0);
            gl.glClear(GL.GL_COLOR_BUFFER_BIT | GL.GL_DEPTH_BUFFER_BIT);
        } finally {
            gl.glPopAttrib();
        }
    }

    private static boolean isOffscreen(int format, int size, int width, int address) {
        int origin = HlePlugin.REG.VI_Registers[HlePlugin.REG.VI_ORIGIN] & 0x00ff_ffff;
        return format == 0 && size == 2 && width >= 8 && width <= MAX_WIDTH
            && width < OpenGlGdp.screenWidth && address > 0 && address < HlePlugin.RDRAMSize
            && Math.abs((long) address - origin) >= OpenGlGdp.screenWidth * 2L
            && address != Rsp.gdp.depthImageAddress();
    }

    private static boolean create() {
        GL gl = OpenGlGdp.gl;
        int[] value = new int[1];
        gl.glGetIntegerv(GL.GL_FRAMEBUFFER_BINDING_EXT, value, 0);
        previous = value[0];
        gl.glGetIntegerv(GL.GL_RENDERBUFFER_BINDING_EXT, value, 0);
        int oldRenderbuffer = value[0];
        gl.glGenFramebuffersEXT(1, value, 0);
        framebuffer = value[0];
        gl.glBindFramebufferEXT(GL.GL_FRAMEBUFFER_EXT, framebuffer);
        color = attachment(gl, GL.GL_RGBA8, GL.GL_COLOR_ATTACHMENT0_EXT);
        depth = attachment(gl, GL.GL_DEPTH_COMPONENT24, GL.GL_DEPTH_ATTACHMENT_EXT);
        gl.glDrawBuffer(GL.GL_COLOR_ATTACHMENT0_EXT);
        gl.glReadBuffer(GL.GL_COLOR_ATTACHMENT0_EXT);
        boolean complete = gl.glCheckFramebufferStatusEXT(GL.GL_FRAMEBUFFER_EXT) == GL.GL_FRAMEBUFFER_COMPLETE_EXT;
        gl.glBindRenderbufferEXT(GL.GL_RENDERBUFFER_EXT, oldRenderbuffer);
        gl.glBindFramebufferEXT(GL.GL_FRAMEBUFFER_EXT, previous);
        if (!complete) {
            release();
            task = false;
        }
        return complete;
    }

    private static int attachment(GL gl, int format, int attachment) {
        int[] value = new int[1];
        gl.glGenRenderbuffersEXT(1, value, 0);
        gl.glBindRenderbufferEXT(GL.GL_RENDERBUFFER_EXT, value[0]);
        gl.glRenderbufferStorageEXT(GL.GL_RENDERBUFFER_EXT, format, OpenGlGdp.width, OpenGlGdp.height);
        gl.glFramebufferRenderbufferEXT(GL.GL_FRAMEBUFFER_EXT, attachment, GL.GL_RENDERBUFFER_EXT, value[0]);
        return value[0];
    }

    static void drawn() { if (bound) dirty = true; }

    static boolean isBound() { return bound; }

    private static void save() {
        if (!dirty) return;
        int width = targetWidth;
        int height = (int) Math.ceil(Rsp.gdp.scissor.lry);
        height = Math.min(height, Math.min(OpenGlGdp.screenHeight, (HlePlugin.RDRAMSize - targetAddress) / (width * 2)));
        if (height <= 0) return;
        int gpuWidth = Math.min(OpenGlGdp.width, (int) Math.ceil(width * OpenGlGdp.scaleX));
        int gpuHeight = Math.min(OpenGlGdp.height, (int) Math.ceil(height * OpenGlGdp.scaleY));
        if (gpuWidth <= 0 || gpuHeight <= 0) return;
        ByteBuffer image = ByteBuffer.allocateDirect(gpuWidth * gpuHeight * 4);
        OpenGlGdp.gl.glReadPixels(0, OpenGlGdp.height - gpuHeight, gpuWidth, gpuHeight, GL.GL_RGBA, GL.GL_UNSIGNED_BYTE, image);
        byte[] pixels = new byte[width * height * 2];
        for (int y = 0; y < height; y++) {
            int row = gpuHeight - 1 - Math.min(gpuHeight - 1, (int) ((y + 0.5) * OpenGlGdp.scaleY));
            for (int x = 0; x < width; x++) {
                int column = Math.min(gpuWidth - 1, (int) ((x + 0.5) * OpenGlGdp.scaleX));
                int at = (row * gpuWidth + column) * 4;
                int pixel = ((image.get(at) & 0xf8) << 8) | ((image.get(at + 1) & 0xf8) << 3)
                    | ((image.get(at + 2) & 0xf8) >>> 2) | ((image.get(at + 3) & 0xff) >>> 7);
                int dest = (y * width + x) * 2;
                pixels[dest] = (byte) (pixel >>> 8);
                pixels[dest + 1] = (byte) pixel;
            }
        }
        snapshots.put(targetAddress, new Snapshot(targetAddress, pixels));
        if (snapshots.size() > MAX_SNAPSHOTS) snapshots.pollFirstEntry();
        dirty = false;
    }

    public static byte[] source(int format, int size, int imageAddress, int start, int end) {
        if (!task || format != 0 || size != 2) return null;
        if (bound && targetAddress == imageAddress) {
            OpenGlGdp.OGL_DrawTriangles();
            save();
        }
        Snapshot snapshot = snapshots.get(imageAddress);
        if (snapshot == null || start < snapshot.address || end > snapshot.address + snapshot.pixels.length) return null;
        return snapshot.pixels;
    }

    static void endTask() {
        if (task || framebuffer != 0) release();
        snapshots.clear();
        task = bound = dirty = false;
    }

    private static void release() {
        GL gl = OpenGlGdp.gl;
        if (bound) gl.glBindFramebufferEXT(GL.GL_FRAMEBUFFER_EXT, previous);
        if (framebuffer != 0) gl.glDeleteFramebuffersEXT(1, new int[]{framebuffer}, 0);
        if (color != 0 || depth != 0) gl.glDeleteRenderbuffersEXT(2, new int[]{color, depth}, 0);
        framebuffer = color = depth = 0;
    }
}
