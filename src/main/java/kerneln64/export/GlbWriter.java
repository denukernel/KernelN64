package kerneln64.export;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;

final class GlbWriter {
    static void write(Scene scene,Path path,double scale,BooleanSupplier cancel)throws IOException {
        ByteArrayOutputStream bin=new ByteArrayOutputStream();
        List<String> views=new ArrayList<>(),accessors=new ArrayList<>(),materials=new ArrayList<>(),primitives=new ArrayList<>();
        List<String> images=new ArrayList<>(),textures=new ArrayList<>(),samplers=new ArrayList<>();
        for(Scene.Mesh mesh:scene.meshes()) {
            ExportFiles.check(cancel);
            int count=mesh.vertices().size(),view=views.size(),base=accessors.size();
            int offset=bin.size();
            float[] min={Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY};
            float[] max={Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY};
            ByteBuffer vertex=ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN);
            for(Scene.Vertex v:mesh.vertices()) {
                ExportFiles.check(cancel);vertex.clear();
                float[] xyz={ExportFiles.coordinate(v.x(),scale),ExportFiles.coordinate(v.y(),scale),ExportFiles.coordinate(v.z(),scale)};
                for(int i=0;i<3;i++){min[i]=Math.min(min[i],xyz[i]);max[i]=Math.max(max[i],xyz[i]);vertex.putFloat(xyz[i]);}
                vertex.putFloat(v.u()).putFloat(v.v()).putFloat(v.r()).putFloat(v.g()).putFloat(v.b()).putFloat(v.a());
                bin.write(vertex.array());
            }
            views.add("{\"buffer\":0,\"byteOffset\":"+offset+",\"byteLength\":"+(count*36)+",\"byteStride\":36,\"target\":34962}");
            accessors.add(accessor(view,0,count,"VEC3",",\"min\":"+array(min)+",\"max\":"+array(max)));
            accessors.add(accessor(view,12,count,"VEC2",""));
            accessors.add(accessor(view,20,count,"VEC4",""));
            Scene.Material m=mesh.material();String texture="";
            if(m.texture()!=null) {
                int image=images.size(); ByteArrayOutputStream png=new ByteArrayOutputStream();
                ImageIO.write(ExportFiles.image(m.texture()),"png",png);
                int imageView=views.size();offset=bin.size();bin.write(png.toByteArray());pad(bin,0);
                views.add("{\"buffer\":0,\"byteOffset\":"+offset+",\"byteLength\":"+png.size()+"}");
                images.add("{\"bufferView\":"+imageView+",\"mimeType\":\"image/png\"}");
                samplers.add("{\"magFilter\":9728,\"minFilter\":9728,\"wrapS\":"+(m.repeatS()?10497:33071)+",\"wrapT\":"+(m.repeatT()?10497:33071)+"}");
                textures.add("{\"sampler\":"+image+",\"source\":"+image+"}");
                texture=",\"baseColorTexture\":{\"index\":"+image+"}";
            }
            String alpha=m.alphaCutoff()>0?",\"alphaMode\":\"MASK\",\"alphaCutoff\":"+m.alphaCutoff():ExportFiles.transparent(mesh)?",\"alphaMode\":\"BLEND\"":"";
            materials.add("{\"name\":\"material_"+materials.size()+"\",\"pbrMetallicRoughness\":{\"baseColorFactor\":[1,1,1,1],\"metallicFactor\":0,\"roughnessFactor\":1"+texture+"},\"doubleSided\":"+m.doubleSided()+alpha+",\"extensions\":{\"KHR_materials_unlit\":{}}}");
            primitives.add("{\"attributes\":{\"POSITION\":"+base+",\"TEXCOORD_0\":"+(base+1)+",\"COLOR_0\":"+(base+2)+"},\"material\":"+(materials.size()-1)+",\"mode\":4}");
        }
        pad(bin,0);
        String imageData=images.isEmpty()?"":",\"images\":["+String.join(",",images)+"],\"textures\":["+String.join(",",textures)+"],\"samplers\":["+String.join(",",samplers)+"]";
        String json="{\"asset\":{\"version\":\"2.0\",\"generator\":\"KernelN64\"},\"extensionsUsed\":[\"KHR_materials_unlit\"],\"scene\":0,\"scenes\":[{\"nodes\":[0]}],\"nodes\":[{\"mesh\":0}],\"meshes\":[{\"primitives\":["+String.join(",",primitives)+"]}],\"materials\":["+String.join(",",materials)+"],\"accessors\":["+String.join(",",accessors)+"],\"bufferViews\":["+String.join(",",views)+"],\"buffers\":[{\"byteLength\":"+bin.size()+"}]"+imageData+"}";
        ByteArrayOutputStream jsonBytes=new ByteArrayOutputStream();jsonBytes.write(json.getBytes(StandardCharsets.UTF_8));pad(jsonBytes,32);
        ExportFiles.check(cancel);
        try(OutputStream out=Files.newOutputStream(path)) {
            ints(out,0x46546C67,2,12+8+jsonBytes.size()+8+bin.size());
            ints(out,jsonBytes.size(),0x4E4F534A);jsonBytes.writeTo(out);
            ints(out,bin.size(),0x004E4942);bin.writeTo(out);
        }
    }
    private static String accessor(int view,int offset,int count,String type,String extra) {
        return "{\"bufferView\":"+view+",\"byteOffset\":"+offset+",\"componentType\":5126,\"count\":"+count+",\"type\":\""+type+"\""+extra+"}";
    }
    private static String array(float[] values){return "["+values[0]+","+values[1]+","+values[2]+"]";}
    private static void pad(ByteArrayOutputStream out,int value){while(out.size()%4!=0)out.write(value);}
    private static void ints(OutputStream out,int... values)throws IOException {for(int v:values){out.write(v);out.write(v>>>8);out.write(v>>>16);out.write(v>>>24);}}
}
