package kerneln64.export;

import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;

final class VrmlWriter {
    static void write(Scene scene,Path directory,String name,double scale,BooleanSupplier cancel)throws IOException {
        try(BufferedWriter out=Files.newBufferedWriter(directory.resolve(name+".wrl"))) {
            out.write("#VRML V2.0 utf8\nWorldInfo { title \"KernelN64 scene\" }\n");
            int material=0;
            for(Scene.Mesh mesh:scene.meshes()) {
                ExportFiles.check(cancel); String id="material_"+(++material);
                double alpha=mesh.vertices().stream().mapToDouble(Scene.Vertex::a).average().orElse(1);
                out.write("Shape { appearance Appearance { material Material { diffuseColor 1 1 1 transparency "+(1-alpha)+" }\n");
                if(mesh.material().texture()!=null) {
                    ExportFiles.png(mesh.material().texture(),directory.resolve(id+".png"));
                    out.write("texture ImageTexture { url [\""+id+".png\"] repeatS "+(mesh.material().repeatS()?"TRUE":"FALSE")+" repeatT "+(mesh.material().repeatT()?"TRUE":"FALSE")+" }\n");
                }
                out.write("} geometry IndexedFaceSet { solid "+(mesh.material().doubleSided()?"FALSE":"TRUE")+" ccw TRUE colorPerVertex TRUE\ncoord Coordinate { point [\n");
                for(Scene.Vertex v:mesh.vertices()) {
                    ExportFiles.check(cancel);
                    out.write(ExportFiles.coordinate(v.x(),scale)+" "+ExportFiles.coordinate(v.y(),scale)+" "+ExportFiles.coordinate(v.z(),scale)+",\n");
                }
                out.write("] }\ncolor Color { color [\n");
                for(Scene.Vertex v:mesh.vertices())out.write(v.r()+" "+v.g()+" "+v.b()+",\n");
                out.write("] }\ntexCoord TextureCoordinate { point [\n");
                for(Scene.Vertex v:mesh.vertices())out.write(v.u()+" "+(1-v.v())+",\n");
                out.write("] }\ncoordIndex [\n");
                for(int i=0;i<mesh.vertices().size();i+=3)out.write(i+", "+(i+1)+", "+(i+2)+", -1,\n");
                out.write("] } }\n");
            }
        }
    }
}
