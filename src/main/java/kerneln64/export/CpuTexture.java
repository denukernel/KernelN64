package kerneln64.export;

import java.nio.*;
import java.util.function.Consumer;
import javax.media.opengl.GL;

/** Reuses the renderer texel decoder without calling the GPU or reading framebuffer pixels. */
public final class CpuTexture {
    private CpuTexture() {}
    @FunctionalInterface public interface Upload {
        void accept(int internalFormat, int width, int height, int type, ByteBuffer pixels);
    }
    public static Scene.Texture decode(Consumer<Upload> upload) {
        Scene.Texture[] result = new Scene.Texture[1];
        Upload sink = (internalFormat,width,height,type,buffer) -> {
                if (width <= 0 || height <= 0 || (long)width * height > 4_194_304)
                    throw new IllegalArgumentException("Texture exceeds export size limit");
                ByteBuffer bytes = buffer.duplicate().order(buffer.order());
                int[] pixels = new int[width * height];
                for (int i = 0; i < width * height; i++) {
                    int r, g, b, a;
                    if (type == GL.GL_UNSIGNED_BYTE) {
                        r=bytes.get(i*4)&255; g=bytes.get(i*4+1)&255; b=bytes.get(i*4+2)&255; a=bytes.get(i*4+3)&255;
                    } else {
                        int v=bytes.getShort(i*2)&65535;
                        if (type == GL.GL_UNSIGNED_SHORT_5_5_5_1) {
                            r=((v>>>11)&31)*255/31; g=((v>>>6)&31)*255/31; b=((v>>>1)&31)*255/31; a=(v&1)*255;
                        } else if (type == GL.GL_UNSIGNED_SHORT_4_4_4_4) {
                            r=((v>>>12)&15)*17; g=((v>>>8)&15)*17; b=((v>>>4)&15)*17; a=(v&15)*17;
                        } else throw new IllegalArgumentException("Unsupported texture upload type: "+type);
                    }
                    pixels[i]=(a<<24)|(r<<16)|(g<<8)|b;
                }
                result[0]=new Scene.Texture(width,height,pixels);
        };
        upload.accept(sink);
        if (result[0] == null) throw new IllegalStateException("Texture decoder produced no pixels");
        return result[0];
    }
}
