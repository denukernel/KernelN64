package kernel64gl.engine.rsp;

import kernel64gl.engine.core.Gbi;
import kernel64gl.engine.opengl.OpenGlGdp;
import kernel64gl.engine.rdp.Gdp;
import kerneln64.export.*;

/** Shared export model adapter; no renderer objects leave this thread. */
public final class SceneCapture {
    private SceneCapture() {}
    public static void invalidate(Gsp state) {
        if(state!=null)for(var vertex:state.vertices)vertex.exportVertex.invalidate();
    }
    static void triangle(Gsp state,int a,int b,int c) {
        try {
            OpenGlGdp.prepareSceneExport();
            var combiner=OpenGlGdp.combiners;
            var cache=OpenGlGdp.cache;
            int unit=combiner.usesT0?0:1;
            boolean textured=combiner.usesT0||combiner.usesT1;
            Scene.Texture texture=textured?cache.exportTexture(unit,Gdp.RDP_GETOM_TLUT_TYPE(kernel64gl.engine.core.Rsp.gdp.otherMode)==Gbi.G_TT_IA16):null;
            if(combiner.usesT0&&combiner.usesT1)SceneExport.warn("Two-texture materials use the first texture only.");
            boolean back=(state.geometryMode&Gbi.G_CULL_BACK)!=0;
            boolean front=(state.geometryMode&Gbi.G_CULL_FRONT)!=0;
            if(front&&!back){int temp=b;b=c;c=temp;}
            var v0=state.vertices[a];var v1=state.vertices[b];var v2=state.vertices[c];
            var vertices=new Gsp.SPVertex[]{v0,v1,v2};
            float[][] uv=new float[3][2];float[][] colors=new float[3][];
            for(int i=0;i<3;i++) {
                colors[i]=vertices[i].color;
                if(textured && cache.current[unit]!=null) {
                    uv[i][0]=cache.getTexS(unit,vertices[i].tex[0]);
                    uv[i][1]=cache.getTexT(unit,vertices[i].tex[1]);
                }
            }
            var source=cache.current[unit];
            var mode=kernel64gl.engine.core.Rsp.gdp.otherMode;
            float cutoff=Gdp.RDP_GETOM_ALPHA_COMPARE_EN(mode)==Gbi.G_AC_THRESHOLD
                ?Math.max(0.001f,kernel64gl.engine.core.Rsp.gdp.blendColor[3]):Gdp.RDP_GETOM_CVG_TIMES_ALPHA(mode)!=0?0.5f:0;
            Scene.Material material=new Scene.Material(texture,source==null||source.clampS==0,source==null||source.clampT==0,
                !back&&!front,false,cutoff,combiner.combine.getMux());
            SceneExport.triangle(material,new ExportVertex[]{v0.exportVertex,v1.exportVertex,v2.exportVertex},colors,uv);
        } catch(RuntimeException error) { SceneExport.fail(error); }
    }
}

