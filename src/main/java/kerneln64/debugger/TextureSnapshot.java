package kerneln64.debugger;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;

/** Immutable copy of decoder TMEM and tile descriptors. Never touches live graphics on the EDT. */
public final class TextureSnapshot {
    public record Tile(int format,int size,int line,int tmem,int palette,int width,int height) {}
    private final byte[] memory;
    private final Tile[] tiles;
    private final boolean iaPalette;
    private TextureSnapshot(byte[] memory,Tile[] tiles,boolean iaPalette){this.memory=memory;this.tiles=tiles;this.iaPalette=iaPalette;}
    private static Object get(Object obj,String name)throws ReflectiveOperationException{Field f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(obj);}
    private static int number(Object o,String n)throws ReflectiveOperationException{return ((Number)get(o,n)).intValue();}
    public static TextureSnapshot capture(Object cache,Object gdp){
        try {
            ByteBuffer source=((ByteBuffer)get(cache,"tmem")).duplicate();source.clear();
            byte[] memory=new byte[Math.min(4096,source.remaining())];source.get(memory);
            Object[] descriptors=(Object[])get(cache,"tiles");Tile[] tiles=new Tile[8];
            for(int i=0;i<8;i++){Object t=descriptors[i];int w=(number(t,"lrs")-number(t,"uls"))+1,h=(number(t,"lrt")-number(t,"ult"))+1;
                tiles[i]=new Tile(number(t,"format"),number(t,"size"),number(t,"line"),number(t,"tmem"),number(t,"palette"),w,h);}
            Object mode=get(gdp,"otherMode");boolean ia=((number(mode,"w0")>>>14)&3)==3;
            return new TextureSnapshot(memory,tiles,ia);
        }catch(ReflectiveOperationException|RuntimeException e){return null;}
    }
    public BufferedImage rawPreview() {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < memory.length; i++) {
            int value = memory[i] & 255;
            image.setRGB(i % 64, i / 64, value * 0x010101);
        }
        return image;
    }
    public long bytes(){return memory.length+8*64+128;}
    public Tile tile(int index){return tiles[index];}
    public String description(int index){Tile t=tiles[index];String[] formats={"RGBA","YUV","CI","IA","I"};return "Tile "+index+": "+(t.format>=0&&t.format<5?formats[t.format]:"Unknown")+" "+(4<<t.size)+" bit, "+t.width+" x "+t.height+", palette "+t.palette;}
    private int u8(int address){if(address<0||address>=memory.length)throw new IllegalArgumentException("Tile exceeds captured TMEM");return memory[address]&255;}
    private int u16(int address){return (u8(address)<<8)|u8(address+1);}
    private static int rgba16(int v){int r=(v>>>11)&31,g=(v>>>6)&31,b=(v>>>1)&31;return ((v&1)*255<<24)|(((r<<3)|(r>>>2))<<16)|(((g<<3)|(g>>>2))<<8)|((b<<3)|(b>>>2));}
    private static int gray(int i,int a){return (a<<24)|(i<<16)|(i<<8)|i;}
    private int palette(int index){int v=u16(2048+index*8);return iaPalette?gray(v>>>8,v&255):rgba16(v);}
    /** Matches the renderer layout: 32-bit loads use contiguous RGBA with QWord interleave. */
    public BufferedImage decode(int index){
        Tile t=tiles[index];if(t.width<1||t.height<1||t.width>512||t.height>512||t.line<=0)throw new IllegalArgumentException("Tile has no valid texture dimensions or stride");
        boolean supported=(t.format==0&&(t.size==2||t.size==3))||(t.format==2&&t.size<=1)||(t.format==3&&t.size<=2)||(t.format==4&&t.size<=1)||(t.format==1&&t.size==2);
        if(!supported)throw new IllegalArgumentException("Unsupported texture format/size combination");
        BufferedImage image=new BufferedImage(t.width,t.height,BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<t.height;y++)for(int x=0;x<t.width;x++){
            int row=(t.tmem+t.line*y*(t.size==3?2:1))*8,swap=(y&1)*(t.size==3?8:4),v,color;
            int address=row+((x*(4<<t.size)/8)^swap);
            if(t.size==0){v=u8(address);v=(x&1)==0?v>>>4:v&15;}else if(t.size==1)v=u8(address);else if(t.size==2)v=u16(address);else v=(u16(address)<<16)|u16(address+2);
            if(t.format==0)color=t.size==2?rgba16(v):(v>>>8)|((v&255)<<24);
            else if(t.format==2)color=palette(t.size==0?t.palette*16+v:v);
            else if(t.format==3)color=t.size==0?gray(((v>>>1)<<5)|((v>>>1)<<2)|((v>>>1)>>>1),(v&1)*255):t.size==1?gray((v>>>4)*17,(v&15)*17):gray(v>>>8,v&255);
            else if(t.format==4){int i=t.size==0?v*17:v;color=gray(i,i);}
            else {int pair=row+(((x&~1)*2)^swap);int u=u8(pair)-128,yy=u8(pair+(x%2==0?1:3)),vv=u8(pair+2)-128;
                int red=Math.max(0,Math.min(255,(int)(yy+1.402*vv))),green=Math.max(0,Math.min(255,(int)(yy-.344136*u-.714136*vv))),blue=Math.max(0,Math.min(255,(int)(yy+1.772*u)));color=0xff000000|(red<<16)|(green<<8)|blue;}
            image.setRGB(x,y,color);
        }return image;
    }
}
