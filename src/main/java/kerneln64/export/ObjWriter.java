package kerneln64.export;

import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;

final class ObjWriter {
    static void write(Scene scene,Path directory,String name,double scale,BooleanSupplier cancel)throws IOException {
        try(BufferedWriter obj=Files.newBufferedWriter(directory.resolve(name+".obj"));
            BufferedWriter mtl=Files.newBufferedWriter(directory.resolve(name+".mtl"))) {
            obj.write("# KernelN64 camera-relative scene; vertex RGB extension\nmtllib "+name+".mtl\n");
            int index=1,material=0;
            for(Scene.Mesh mesh:scene.meshes()) {
                ExportFiles.check(cancel);
                String id="material_"+(++material);
                mtl.write("newmtl "+id+"\nKa 1 1 1\nKd 1 1 1\nKs 0 0 0\nillum 1\n");
                double alpha=mesh.vertices().stream().mapToDouble(Scene.Vertex::a).average().orElse(1);
                mtl.write("d "+alpha+"\n");
                if(mesh.material().texture()!=null) {
                    ExportFiles.png(mesh.material().texture(),directory.resolve(id+".png"));
                    mtl.write("map_Kd "+id+".png\n");
                    if(ExportFiles.transparent(mesh))mtl.write("map_d "+id+".png\n");
                }
                mtl.write("\n"); obj.write("g "+id+"\nusemtl "+id+"\n");
                for(Scene.Vertex v:mesh.vertices()) {
                    ExportFiles.check(cancel);
                    obj.write("v "+ExportFiles.coordinate(v.x(),scale)+" "+ExportFiles.coordinate(v.y(),scale)+" "+ExportFiles.coordinate(v.z(),scale)+" "+v.r()+" "+v.g()+" "+v.b()+"\n");
                    obj.write("vt "+v.u()+" "+(1-v.v())+"\n");
                }
                for(int i=0;i<mesh.vertices().size();i+=3) {
                    ExportFiles.check(cancel);
                    obj.write("f "+index+"/"+index+" "+(index+1)+"/"+(index+1)+" "+(index+2)+"/"+(index+2)+"\n");
                    index+=3;
                }
            }
        }
    }
}
