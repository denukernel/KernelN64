package kerneln64.export;

import java.util.List;

/** Immutable CPU-owned data; no renderer objects or guest memory escape into writers. */
public record Scene(List<Mesh> meshes, List<String> warnings) {
    public Scene { meshes = List.copyOf(meshes); warnings = List.copyOf(warnings); }
    public int triangles() { return meshes.stream().mapToInt(m -> m.vertices().size() / 3).sum(); }
    public record Vertex(float x, float y, float z, float u, float v, float r, float g, float b, float a) {}
    public static final class Texture {
        private final int width, height, hash;
        private final int[] pixels;
        public Texture(int width, int height, int[] pixels) {
            if(width<=0||height<=0||(long)width*height!=pixels.length)throw new IllegalArgumentException("Invalid texture dimensions");
            this.width=width;this.height=height;this.pixels=pixels.clone();
            hash=31*(31*width+height)+java.util.Arrays.hashCode(pixels);
        }
        public int width(){return width;}
        public int height(){return height;}
        public int[] pixels(){return pixels.clone();}
        public boolean transparent(){for(int p:pixels)if((p>>>24)<255)return true;return false;}
        @Override public int hashCode(){return hash;}
        @Override public boolean equals(Object other){return this==other||other instanceof Texture t&&width==t.width&&height==t.height&&java.util.Arrays.equals(pixels,t.pixels);}
    }
    public record Material(Texture texture, boolean repeatS, boolean repeatT, boolean doubleSided,
                           boolean transparent, float alphaCutoff, long combiner) {}
    public record Mesh(Material material, List<Vertex> vertices) {
        public Mesh { vertices = List.copyOf(vertices); }
    }
}
