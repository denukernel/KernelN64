package kerneln64.bridge;

import kerneln64.Main;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;

/** Local editor bridge. All RAM access executes atomically on the CPU thread. */
public final class LiveEditing {
    public static void start() {
        Thread thread = new Thread(() -> {
            try (ServerSocket server = new ServerSocket(64640, 1, InetAddress.getByName("127.0.0.1"))) {
                while (true) try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    DataInputStream in = new DataInputStream(socket.getInputStream());
                    DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                    try {
                        if (in.readInt() != 0x524D3634 || in.readInt() != 3) throw new IOException("unsupported bridge protocol");
                        String hash = in.readUTF();
                        int[] request = new int[24];
                        for (int i=0;i<request.length;i++) request[i]=in.readInt();
                        var cpu = Main.cpu;
                        if (cpu==null || !cpu.running) throw new IOException("open the matching rom first");
                        // A timed out command must never write after the client has given up.
                        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                        cpu.submitCommand(() -> {
                            if (System.nanoTime()>deadline) throw new IllegalStateException("bridge request expired");
                            if (cpu!=Main.cpu || !hash.equalsIgnoreCase(Main.currentRomHash)) throw new IllegalStateException("running rom does not match the selected build");
                            apply(Main.mem.RDRAM,request);
                        }).get(3,TimeUnit.SECONDS);
                        out.writeUTF("ok");
                    } catch (Exception error) {
                        Throwable cause=error; while(cause.getCause()!=null) cause=cause.getCause();
                        String message=cause.getMessage(); out.writeUTF(message==null?"bridge request failed":message.substring(0,Math.min(500,message.length())));
                    }
                    out.flush();
                } catch (IOException ignored) { }
            } catch (IOException error) { System.err.println("Live editing bridge: "+error.getMessage()); }
        },"Randm64 live editing");
        thread.setDaemon(true); thread.start();
    }
    private static int ram(ByteBuffer b,int address,int size) {
        int p=address&0x1fffffff;
        if ((address>>>29)!=4 || p<0 || p>b.capacity()-size) throw new IllegalArgumentException("invalid build address");
        return p;
    }
    private static void require(boolean condition,String message) { if(!condition)throw new IllegalStateException(message); }
    static void apply(ByteBuffer b,int[] r) {
        int pool=ram(b,r[0],240*0x260),level=ram(b,r[1],2),area=ram(b,r[2],2);
        require(b.getShort(level)==r[3] && b.getShort(area)==r[4],"enter the selected level and area first");
        require(r[19]>=0 && r[19]<=2,"unsupported object source type");
        int match=-1;
        for(int i=0;i<240;i++) {
            int o=pool+i*0x260;
            if(b.getShort(o+0x74)==0)continue;
            if(r[19]==2) {
                if(b.getShort(o+0x1f6)!=0 || b.getInt(o+0x68)!=r[6] || b.get(o+0x18)!=r[4] || b.get(o+0x19)!=r[4])continue;
                require(r[21]>=0 && r[21]<256,"invalid special model ID");
                int models=ram(b,r[20],256*4),graph=b.getInt(models+r[21]*4);
                if(graph==0 || b.getInt(o+0x14)!=graph || b.getInt(o+0x188)!=r[23])continue;
                int segment=r[5]>>>24;require(segment<32,"invalid special behavior segment");
                int segments=ram(b,r[22],32*4);
                int behavior=(b.getInt(segments+segment*4)+(r[5]&0xffffff))|0x80000000;
                ram(b,behavior,4);
                if(b.getInt(o+0x20c)!=behavior)continue;
                boolean same=true;
                for(int j=0;j<3;j++)if(b.getFloat(o+0xa0+j*4)!=(float)r[7+j] || (short)b.getInt(o+0xd0+j*4)!=(short)r[10+j])same=false;
                if(!same)continue;
            } else if(r[19]==1) {
                if(b.getShort(o+0x1f6)!=2 || b.get(o+0x18)!=r[4] || b.get(o+0x19)!=r[4])continue;
                int raw=b.getInt(o+0x25c)-8;
                if((raw>>>29)!=4)continue;
                int s=raw&0x1fffffff;
                if(s<0 || s>b.capacity()-10)continue;
                if((b.getShort(s)&65535)!=r[20] || (b.getShort(s+8)&65535)!=r[21])continue;
                boolean same=true;
                for(int j=0;j<3;j++)if(b.getShort(s+2+j*2)!=(short)r[7+j])same=false;
                if(!same || b.getInt(o+0x188)!=r[23])continue;
                int segment=r[5]>>>24;
                require(segment<32,"invalid behavior segment");
                int table=ram(b,r[22],32*4);
                int behavior=(b.getInt(table+segment*4)+(r[5]&0xffffff))|0x80000000;
                ram(b,behavior,4);
                if(b.getInt(o+0x20c)!=behavior)continue;
            } else {
                if(b.getShort(o+0x1f6)!=1)continue;
                int raw=b.getInt(o+0x25c)-0x10;
                if((raw>>>29)!=4)continue;
                int s=raw&0x1fffffff;
                if(s<0 || s>b.capacity()-0x20)continue;
                if(b.get(s+0xc)!=r[4] || b.getInt(s+0x14)!=r[5] || b.getInt(s+0x10)!=r[6])continue;
                boolean same=true;
                for(int j=0;j<6;j++)if(b.getShort(s+j*2)!=(short)r[7+j])same=false;
                if(!same)continue;
            }
            require(match<0,"ambiguous source object: multiple runtime matches"); match=o;
        }
        require(match>=0,"source object is absent, changed, or does not match its spawn record");
        if(r[19]!=0)require(r[16]==0 && r[18]==0,"macro and special objects support position and supported yaw only");
        // Validate the whole transform before making any writes.
        for(int j=0;j<3;j++)require(r[13+j]>=-32768 && r[13+j]<=32767,"position exceeds source coordinate range");
        for(int j=0;j<3;j++) {
            int value=Float.floatToRawIntBits(r[13+j]);
            b.putInt(match+0xa0+j*4,value);
            b.putInt(match+0x164+j*4,value);
            int angle=(short)r[16+j];
            b.putInt(match+0xc4+j*4,angle); b.putInt(match+0xd0+j*4,angle);
        }
    }
    private LiveEditing() { }
}
