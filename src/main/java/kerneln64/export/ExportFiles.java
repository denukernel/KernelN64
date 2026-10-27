package kerneln64.export;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;

public final class ExportFiles {
    public enum Format { OBJ, GLB, VRML }
    private ExportFiles() {}
    public static Path write(Scene scene, Format format, Path destination, String name, double scale,
                             BooleanSupplier cancelled) throws IOException {
        if(!Double.isFinite(scale)||scale<=0)throw new IllegalArgumentException("Scale must be finite and greater than zero");
        if(name==null || !name.matches("[a-zA-Z0-9][a-zA-Z0-9._ -]{0,79}") || name.endsWith(".") || name.endsWith(" "))
            throw new IllegalArgumentException("Use a filename starting with a letter or number, with no path separators (maximum 80 characters)");
        if(scene.triangles()==0)throw new IllegalArgumentException("No triangles to export");
        check(cancelled);
        Files.createDirectories(destination);
        Path directory=Files.createDirectory(destination.resolve(name+"-"+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))+"-"+UUID.randomUUID().toString().substring(0,8)));
        try {
            switch(format) {
                case OBJ -> ObjWriter.write(scene,directory,name,scale,cancelled);
                case GLB -> GlbWriter.write(scene,directory.resolve(name+".glb"),scale,cancelled);
                case VRML -> VrmlWriter.write(scene,directory,name,scale,cancelled);
            }
            check(cancelled);
            Files.writeString(directory.resolve("export-notes.txt"),"KernelN64 single-frame 3D export\nTriangles: "+scene.triangles()+"\nCoordinates: camera-relative, right-handed, Y up\nScale: "+scale+"\n\n"+String.join("\n",scene.warnings()));
            check(cancelled);
            return directory;
        } catch(IOException | RuntimeException error) {
            // Only our newly created unique output directory is eligible for cleanup.
            try(var paths=Files.walk(directory)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            } catch(IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }
    static void check(BooleanSupplier cancelled) {
        if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())throw new CancellationException("Export cancelled");
    }
    static float coordinate(float value,double scale) {
        float result=(float)(value*scale);
        if(!Float.isFinite(result))throw new IllegalArgumentException("Scale produces invalid coordinates");
        return result;
    }
    static BufferedImage image(Scene.Texture texture) {
        BufferedImage image=new BufferedImage(texture.width(),texture.height(),BufferedImage.TYPE_INT_ARGB);
        int[] pixels=texture.pixels();
        image.setRGB(0,0,texture.width(),texture.height(),pixels,0,texture.width());
        return image;
    }
    static void png(Scene.Texture texture,Path path)throws IOException { ImageIO.write(image(texture),"png",path.toFile()); }
    static boolean transparent(Scene.Mesh mesh) {
        return mesh.material().transparent() || mesh.vertices().stream().anyMatch(v->v.a()<0.999f)
            || mesh.material().texture()!=null && mesh.material().texture().transparent();
    }
}
