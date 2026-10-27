package kerneln64.export;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** One request spans two VI boundaries, never just one display list. */
public final class SceneExport {
    private static Request current;
    private static long generation;
    private static final int MAX_TRIANGLES=250_000;
    private static final long MAX_TEXTURE_PIXELS=16_777_216;
    private SceneExport() {}
    private static final class Request {
        final boolean textures;
        final CompletableFuture<Scene> future=new CompletableFuture<>();
        final LinkedHashMap<Scene.Material,ArrayList<Scene.Vertex>> groups=new LinkedHashMap<>();
        final IdentityHashMap<Object,Scene.Texture> texturesByIdentity=new IdentityHashMap<>();
        final LinkedHashSet<String> warnings=new LinkedHashSet<>();
        boolean recording; int triangles, emptyIntervals; long pixels;
        Request(boolean textures) { this.textures=textures; }
    }
    public static synchronized CompletableFuture<Scene> request(boolean textures) {
        if (current != null) throw new IllegalStateException("An export is already pending");
        current=new Request(textures);
        return current.future;
    }
    public static synchronized boolean active() { return current != null && current.recording; }
    public static synchronized String status() {
        return current == null ? "" : current.recording ? "Capturing frame: "+current.triangles+" triangles" : "Waiting for the next frame; resume emulation if paused";
    }
    public static synchronized void boundary() {
        if (current == null) return;
        Request r=current;
        if (!r.recording) { r.recording=true; return; }
        // A 30 Hz game can produce empty intervals between 60 Hz VI interrupts.
        // Wait for an actual rendered frame without accumulating multiple drawn frames.
        if(r.triangles==0 && ++r.emptyIntervals<120)return;
        current=null;
        if (r.triangles == 0) { r.future.completeExceptionally(new IllegalStateException("No exportable 3D triangles in this frame. Try another frame.")); return; }
        List<Scene.Mesh> meshes=new ArrayList<>();
        r.groups.forEach((m,v)->meshes.add(new Scene.Mesh(m,v)));
        r.warnings.add("N64 combiner, fog, coverage and framebuffer effects are approximated. Geometry is camera-relative; triangle-based HUD elements may remain.");
        r.future.complete(new Scene(meshes,new ArrayList<>(r.warnings)));
    }
    public static synchronized void cancel(String reason) {
        generation++;
        if (current != null) { Request r=current; current=null; r.future.completeExceptionally(new CancellationException(reason)); }
    }
    public static synchronized long generation() { return generation; }
    public static synchronized void warn(String warning) { if(current!=null)current.warnings.add(warning); }
    public static synchronized Scene.Texture texture(Object identity, Supplier<Scene.Texture> decoder) {
        if(current==null || !current.recording || !current.textures)return null;
        Scene.Texture existing=current.texturesByIdentity.get(identity);
        if(existing!=null)return existing;
        Scene.Texture result=decoder.get();
        current.pixels+=(long)result.width()*result.height();
        if(current.pixels>MAX_TEXTURE_PIXELS)throw new IllegalStateException("Export texture memory limit reached");
        current.texturesByIdentity.put(identity,result);
        return result;
    }
    public static synchronized void triangle(Scene.Material material, ExportVertex[] positions, float[][] colors, float[][] uv) {
        if(current==null || !current.recording)return;
        try {
            if(current.triangles>=MAX_TRIANGLES)throw new IllegalStateException("Export triangle limit reached");
            Scene.Vertex[] vertices=new Scene.Vertex[3];
            for(int i=0;i<3;i++) {
                float[] p=positions[i].position();
                if(p==null) { warn("Skipped geometry with missing or unsupported position transforms."); return; }
                for(float t:uv[i])if(!Float.isFinite(t))throw new IllegalArgumentException("Non-finite texture coordinates");
                vertices[i]=new Scene.Vertex(p[0],p[1],p[2],uv[i][0],uv[i][1],clamp(colors[i][0]),clamp(colors[i][1]),clamp(colors[i][2]),clamp(colors[i][3]));
            }
            Collections.addAll(current.groups.computeIfAbsent(material,k->new ArrayList<>()),vertices);
            current.triangles++;
        } catch(RuntimeException error) { fail(error); }
    }
    public static synchronized void fail(Throwable error) {
        if(current!=null) {Request r=current;current=null;r.future.completeExceptionally(error);}
    }
    private static float clamp(float f) { return Float.isFinite(f)?Math.max(0,Math.min(1,f)):1; }
}
