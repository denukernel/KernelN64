package kerneln64.scripting;

import kerneln64.Main;
import kerneln64.state.*;
import org.luaj.vm2.*;
import org.luaj.vm2.lib.VarArgFunction;
import java.awt.Color;
import java.io.*;
import java.util.*;
import plugin.ControllerPlugin.Buttons;

/** Explicit emulator APIs. No device reads or Java/file-system bridge is exposed. */
final class LuaApi {
    @FunctionalInterface private interface Call { Varargs invoke(Varargs args) throws Exception; }
    private static void bind(LuaTable table,String name,Call call){table.set(name,new VarArgFunction(){@Override public Varargs invoke(Varargs args){try{return call.invoke(args);}catch(LuaError error){throw error;}catch(Exception error){throw new LuaError(error);}}});}
    private static final String[] BUTTONS={"A","B","Z","Start","Up","Down","Left","Right","L","R","CUp","CDown","CLeft","CRight"};
    private static final int[] MASKS={Buttons.A_BUTTON,Buttons.B_BUTTON,Buttons.Z_TRIG,Buttons.START_BUTTON,Buttons.U_DPAD,Buttons.D_DPAD,Buttons.L_DPAD,Buttons.R_DPAD,Buttons.L_TRIG,Buttons.R_TRIG,Buttons.U_CBUTTON,Buttons.D_CBUTTON,Buttons.L_CBUTTON,Buttons.R_CBUTTON};
    static void install(LuaScripts.Session s){
        LuaTable memory=new LuaTable(),emu=new LuaTable(),event=new LuaTable(),joypad=new LuaTable(),states=new LuaTable();
        s.globals.set("memory",memory);s.globals.set("emu",emu);s.globals.set("event",event);s.globals.set("joypad",joypad);s.globals.set("savestate",states);
        bind(s.globals,"print",args->{if(s.prints++<64){StringBuilder line=new StringBuilder();for(int i=1;i<=Math.min(args.narg(),32);i++){if(i>1)line.append('\t');String part=args.arg(i).tojstring();line.append(part,0,Math.min(1024,part.length()));if(line.length()>1024)break;}LuaScripts.log(s,line.toString());}return LuaValue.NONE;});
        bind(emu,"framecount",a->LuaValue.valueOf(Main.video.currentFrame));
        bind(emu, "set_frame_interpolation", a -> {
            LuaValue mode = a.arg1();
            s.frameInterpolation = mode.isnil() ? null : mode.checkboolean();
            return LuaValue.valueOf(Main.video.gfxPlugin instanceof kernel64gl.Kernel64GLPlugin);
        });
        bind(emu,"romname",a->LuaValue.valueOf(Main.currentRomFile.getName()));
        bind(emu,"romhash",a->LuaValue.valueOf(Main.currentRomHash));
        bind(emu,"rombasehash",a->{
            String hash = kerneln64.ui.RomLifecycle.originalRomHash();
            return hash == null ? LuaValue.NIL : LuaValue.valueOf(hash);
        });
        bind(emu,"ram_size",a->LuaValue.valueOf(s.memory.RDRAM.capacity()));
        bind(emu,"pause",a->{s.requireOutsideTransform();s.cpu.pauseState.manual(true);kerneln64.ui.EmulationControl.refreshTitle();return LuaValue.NONE;});
        bind(emu,"resume",a->{s.requireOutsideTransform();s.cpu.debugger.resume();kerneln64.ui.EmulationControl.refreshTitle();return LuaValue.NONE;});
        bind(emu,"stop",a->{s.stopRequested=true;return LuaValue.NONE;});
        bind(emu,"getregister",a->{String name=a.checkjstring(1).toLowerCase(Locale.ROOT);int value;
            if(name.equals("pc"))value=s.cpu.pc;else if(name.equals("hi"))value=(int)s.cpu.HI;else if(name.equals("lo"))value=(int)s.cpu.LO;
            else if(name.matches("r([0-9]|[12][0-9]|3[01])"))value=(int)s.cpu.GPR[Integer.parseInt(name.substring(1))];else throw new LuaError("unknown register; use pc, hi, lo or r0-r31");
            return LuaValue.valueOf((double)Integer.toUnsignedLong(value));});
        bind(event,"onframe",a->{s.onFrame=callback(a.arg1());return LuaValue.NONE;});
        bind(event,"onloadstate",a->{s.onLoad=callback(a.arg1());return LuaValue.NONE;});
        bind(event,"onstop",a->{s.onStop=callback(a.arg1());return LuaValue.NONE;});
        installPluginHooks(s);
        s.corruptorHooks.installLua(s.globals, event, LuaApi::integer);
        for(int bytes:new int[]{1,2,4}){
            bind(memory,"read_u"+(bytes*8),a->{int p=address(s,a.arg1(),bytes);coherentRead(p,bytes);long value=bytes==1?s.memory.RDRAM.get(p)&255:bytes==2?s.memory.RDRAM.getShort(p)&65535:Integer.toUnsignedLong(s.memory.RDRAM.getInt(p));return LuaValue.valueOf((double)value);});
            bind(memory,"read_s"+(bytes*8),a->{int p=address(s,a.arg1(),bytes);coherentRead(p,bytes);int value=bytes==1?s.memory.RDRAM.get(p):bytes==2?s.memory.RDRAM.getShort(p):s.memory.RDRAM.getInt(p);return LuaValue.valueOf(value);});
            bind(memory,"write_u"+(bytes*8),a->{int p=address(s,a.arg1(),bytes);long value=integer(a.arg(2));long max=(1L<<(bytes*8))-1,min=-(1L<<(bytes*8-1));if(value<min||value>max)throw new LuaError("value does not fit access width");LuaPatches.write(s,p,bytes,(int)value);return LuaValue.NONE;});
        }
        for(int bytes:new int[]{1,2,4}){
            bind(memory,"patch_u"+(bytes*8),a->{int p=address(s,a.arg1(),bytes);long value=integer(a.arg(2));long max=(1L<<(bytes*8))-1,min=-(1L<<(bytes*8-1));if(value<min||value>max)throw new LuaError("value does not fit access width");LuaPatches.write(s,p,bytes,(int)value);return LuaValue.NONE;});
        }
        bind(memory,"patch_float",a->{int p=address(s,a.arg1(),4);LuaPatches.write(s,p,4,Float.floatToRawIntBits((float)a.checkdouble(2)));return LuaValue.NONE;});
        bind(memory,"read_original_u16",a->{int p=address(s,a.arg1(),2);return LuaValue.valueOf(LuaPatches.original(s,p,2));});
        bind(memory,"read_original_float",a->{int p=address(s,a.arg1(),4);return LuaValue.valueOf(Float.intBitsToFloat(LuaPatches.original(s,p,4)));});
        bind(memory,"read_float",a->{int p=address(s,a.arg1(),4);coherentRead(p,4);return LuaValue.valueOf(Float.intBitsToFloat(s.memory.RDRAM.getInt(p)));});
        bind(memory,"write_float",a->{int p=address(s,a.arg1(),4);LuaPatches.write(s,p,4,Float.floatToRawIntBits((float)a.checkdouble(2)));return LuaValue.NONE;});
        bind(memory,"read_bytes",a->{int count=a.checkint(2);if(count<1||count>4096)throw new LuaError("read_bytes count must be 1-4096");int p=address(s,a.arg1(),count);coherentRead(p,count);LuaTable values=new LuaTable();for(int i=0;i<count;i++)values.set(i+1,LuaValue.valueOf(s.memory.RDRAM.get(p+i)&255));return values;});
        bind(joypad,"set",a->{int port=port(a.arg(2));LuaTable values=a.checktable(1);int mask=0,value=0;for(int i=0;i<BUTTONS.length;i++){LuaValue entry=values.get(BUTTONS[i]);if(!entry.isnil()){mask|=MASKS[i];if(entry.checkboolean())value|=MASKS[i];}}s.inputs[port]=new LuaScripts.Input(mask,value,axis(values.get("x")),axis(values.get("y")));return LuaValue.NONE;});
        bind(joypad,"clear",a->{s.inputs[port(a.arg1())]=null;return LuaValue.NONE;});
        bind(joypad,"get",a->{s.requireOutsideTransform();int port=port(a.arg1());Buttons keys=new Buttons();if(Main.pif.controllerPlugin instanceof basiccontroller.BasicKeyboardPlugin keyboard)keyboard.peekKeys(port,keys);else if(Main.pif.controllerPlugin!=null)Main.pif.controllerPlugin.getKeys(port,keys);LuaScripts.applyInput(port,keys);LuaTable values=new LuaTable();for(int i=0;i<BUTTONS.length;i++)values.set(BUTTONS[i],LuaValue.valueOf((keys.value&MASKS[i])!=0));values.set("x",LuaValue.valueOf(keys.getXAxis()));values.set("y",LuaValue.valueOf(keys.getYAxis()));return values;});
        bind(states,"save",a->{int slot=slot(a.arg1());s.budget.hostIo(()->{try{SaveStates.save(StateSlots.current().path(slot));}catch(IOException error){throw new UncheckedIOException(error);}});return LuaValue.NONE;});
        bind(states,"load",a->{int slot=slot(a.arg1());s.budget.hostIo(()->{try{SaveStates.load(StateSlots.current().path(slot));}catch(IOException error){throw new UncheckedIOException(error);}});return LuaValue.NONE;});
        installWatches(s, memory);
        installOverlay(s);
        installMovies(s);
        bind(states, "capture", a -> LuaValue.valueOf(s.checkpoints.capture(s)));
        bind(states, "restore", a -> { s.checkpoints.restore(s, checkpoint(a.arg1())); return LuaValue.NONE; });
        bind(states, "release", a -> LuaValue.valueOf(s.checkpoints.release(checkpoint(a.arg1()))));
    }
    private static void installPluginHooks(LuaScripts.Session session) {
        LuaTable video = new LuaTable();
        LuaTable audio = new LuaTable();
        session.globals.set("video", video);
        session.globals.set("audio", audio);
        bind(video, "on_task", args -> {
            session.onVideoTask = callback(args.arg1());
            return LuaValue.NONE;
        });
        bind(audio, "on_task", args -> {
            session.onAudioTask = callback(args.arg1());
            return LuaValue.NONE;
        });
        bind(video, "set_vertex_lighting", args -> {
            LuaValue enabled = args.arg1();
            session.vertexLighting = enabled.isnil() ? null : enabled.checkboolean();
            return LuaValue.NONE;
        });
        bind(video, "set_hall_of_mirrors", args -> {
            LuaValue enabled = args.arg1();
            session.hallOfMirrors = enabled.isnil() ? null : enabled.checkboolean();
            return LuaValue.valueOf(Main.video.gfxPlugin instanceof kernel64gl.Kernel64GLPlugin);
        });
        bind(video, "set_color", args -> {
            int opcode = videoOpcode(args.checkjstring(1), false);
            if (args.isnoneornil(2)) {
                session.videoColors.remove(opcode);
            } else {
                long rgb = integer(args.arg(2));
                if (rgb < 0 || rgb > 0xffffff) throw new LuaError("expected an RGB integer from 0x000000 to 0xffffff");
                session.videoColors.put(opcode, (int) rgb);
            }
            return LuaValue.NONE;
        });
        bind(video, "on_command", args -> {
            session.requireOutsideTransform();
            registerCommand(session.videoCommands, videoOpcode(args.checkjstring(1), true), callback(args.arg(2)));
            return LuaValue.NONE;
        });
        bind(video, "set_display_list_mode", args -> {
            int address = address(session, args.arg1(), 8);
            if ((address & 7) != 0) throw new LuaError("display list address must be aligned to eight bytes");
            LuaPluginTransforms.DisplayListMode mode = displayListMode(args.arg(2));
            if (mode == null) session.displayListModes.remove(address);
            else session.displayListModes.put(address, mode);
            return LuaValue.NONE;
        });
        bind(video, "on_display_list", args -> {
            session.requireOutsideTransform();
            session.onDisplayList = callback(args.arg1());
            return LuaValue.NONE;
        });
        bind(video, "on_vertices", args -> {
            session.requireOutsideTransform();
            session.onVertices = callback(args.arg1());
            return LuaValue.NONE;
        });
        bind(video, "on_texture", args -> {
            session.requireOutsideTransform();
            LuaValue next = callback(args.arg1());
            if (next != session.onTexture) {
                session.onTexture = next;
                LuaPluginHooks.invalidateTextures();
            }
            return LuaValue.NONE;
        });
        bind(video, "invalidate_textures", args -> {
            session.requireOutsideTransform();
            if (!session.onTexture.isnil()) LuaPluginHooks.invalidateTextures();
            return LuaValue.NONE;
        });
        bind(audio, "on_command", args -> {
            session.requireOutsideTransform();
            int opcode = switch (args.checkjstring(1)) {
                case "mix" -> 0x0c;
                case "resample" -> 0x05;
                default -> throw new LuaError("expected mix or resample");
            };
            registerCommand(session.audioCommands, opcode, callback(args.arg(2)));
            return LuaValue.NONE;
        });
        bind(audio, "on_samples", args -> {
            session.requireOutsideTransform();
            session.onSamples = callback(args.arg1());
            return LuaValue.NONE;
        });
    }

    private static int videoOpcode(String kind, boolean allowTile) {
        return switch (kind) {
            case "fog" -> 0xf8;
            case "blend" -> 0xf9;
            case "primitive" -> 0xfa;
            case "environment" -> 0xfb;
            case "tile" -> {
                if (!allowTile) throw new LuaError("tile is available through video.on_command");
                yield 0xf5;
            }
            default -> throw new LuaError("expected fog, blend, primitive or environment" + (allowTile ? ", or tile" : ""));
        };
    }

    static LuaPluginTransforms.DisplayListMode displayListMode(LuaValue value) {
        if (value.isnil()) return null;
        return switch (value.checkjstring()) {
            case "hide" -> LuaPluginTransforms.DisplayListMode.HIDE;
            case "exclude" -> LuaPluginTransforms.DisplayListMode.EXCLUDE;
            case "normal" -> LuaPluginTransforms.DisplayListMode.NORMAL;
            default -> throw new LuaError("display list mode must be hide, exclude, normal or nil");
        };
    }

    private static void registerCommand(Map<Integer, LuaValue> commands, int opcode, LuaValue callback) {
        if (callback.isnil()) commands.remove(opcode);
        else commands.put(opcode, callback);
    }

    private static void installWatches(LuaScripts.Session s, LuaTable memory) {
        bind(memory, "watch", a -> {
            String kind = a.checkjstring(3);
            LuaWatches.Type type;
            try {
                type = LuaWatches.Type.valueOf(kind.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new LuaError("watch type must be u8, s8, u16, s16, u32, s32 or float");
            }
            s.watches.register(a.checkjstring(1), address(s, a.arg(2), type.bytes), type, callback(a.arg(4)));
            return LuaValue.NONE;
        });
        bind(memory, "unwatch", a -> { s.watches.remove(a.checkjstring(1)); return LuaValue.NONE; });
    }
    private static void installOverlay(LuaScripts.Session s) {
        LuaTable gui = new LuaTable();
        s.globals.set("gui", gui);
        bind(gui, "text", a -> {
            String label = a.checkjstring(3);
            if (label.length() > 256) throw new LuaError("overlay text must have at most 256 characters");
            s.overlay.add(new LuaOverlay.Drawing(coordinate(a.arg1()), coordinate(a.arg(2)),
                    0, 0, color(a.arg(4)), label, false));
            return LuaValue.NONE;
        });
        bind(gui, "line", a -> {
            s.overlay.add(new LuaOverlay.Drawing(coordinate(a.arg1()), coordinate(a.arg(2)),
                    coordinate(a.arg(3)), coordinate(a.arg(4)), color(a.arg(5)), null, true));
            return LuaValue.NONE;
        });
        bind(gui, "rect", a -> {
            int width = coordinate(a.arg(3)), height = coordinate(a.arg(4));
            if (width < 0 || height < 0) throw new LuaError("overlay dimensions must be nonnegative");
            s.overlay.add(new LuaOverlay.Drawing(coordinate(a.arg1()), coordinate(a.arg(2)),
                    width, height, color(a.arg(5)), null, false));
            return LuaValue.NONE;
        });
        bind(gui, "clear", a -> { s.overlay.clear(); return LuaValue.NONE; });
    }
    private static void installMovies(LuaScripts.Session s) {
        LuaTable movie = new LuaTable();
        s.globals.set("movie", movie);
        bind(movie, "record", a -> { s.movies.record(); return LuaValue.NONE; });
        bind(movie, "play", a -> { s.movies.play(); return LuaValue.NONE; });
        bind(movie, "stop", a -> { s.movies.stop(); return LuaValue.NONE; });
        bind(movie, "status", a -> LuaValue.valueOf(s.movies.status()));
        bind(movie, "discard", a -> { s.movies.discard(); return LuaValue.NONE; });
    }
    private static int coordinate(LuaValue value) {
        long point = integer(value);
        if (point < -4096 || point > 4096) throw new LuaError("overlay coordinates must be -4096 to 4096");
        return (int) point;
    }
    private static Color color(LuaValue value) {
        if (value.isnil()) return Color.WHITE;
        long rgb = integer(value);
        if (rgb < 0 || rgb > 0xffffff) throw new LuaError("overlay color must be 0xRRGGBB");
        return new Color((int) rgb);
    }
    private static int checkpoint(LuaValue value) {
        long id = integer(value);
        if (id < 1 || id > Integer.MAX_VALUE) throw new LuaError("invalid checkpoint id");
        return (int) id;
    }
    private static LuaValue callback(LuaValue value){if(!value.isnil())value.checkfunction();return value;}
    static long integer(LuaValue value){double n=value.checkdouble();if(!Double.isFinite(n)||n!=Math.rint(n)||n<Long.MIN_VALUE||n>Long.MAX_VALUE)throw new LuaError("expected a finite integer");return (long)n;}
    static int address(LuaScripts.Session s,LuaValue value,int length){
        s.requireOutsideTransform();
        long number=integer(value);if(number<Integer.MIN_VALUE||number>0xffffffffL)throw new LuaError("address must fit 32 bits");
        int raw=(int)number;int p=(raw&0xE0000000)==0x80000000||(raw&0xE0000000)==0xA0000000?raw&0x1fffffff:raw;
        if(!s.memory.isRam(p,length))throw new LuaError("address is outside RDRAM; device and TLB-mapped accesses are unavailable");
        return p;
    }
    private static void coherentRead(int p,int length){d3d11.framebuffer.D3DFramebuffers.read(p,length);}
    static int read(LuaScripts.Session s,int p,int bytes){
        coherentRead(p,bytes);
        return bytes==1?s.memory.RDRAM.get(p)&255:bytes==2?s.memory.RDRAM.getShort(p)&65535:s.memory.RDRAM.getInt(p);
    }
    static void write(LuaScripts.Session s,int p,int bytes,int value){
        d3d11.framebuffer.D3DFramebuffers.write(p,bytes);
        if(bytes==1)s.memory.RDRAM.put(p,(byte)value);else if(bytes==2)s.memory.RDRAM.putShort(p,(short)value);else s.memory.RDRAM.putInt(p,value);
        for(int at=p&~3;at<(long)p+bytes;at+=4)s.cpu.invalidateCode(at);
    }
    private static int port(LuaValue value){long port=value.isnil()?1:integer(value);if(port<1||port>4)throw new LuaError("controller must be 1-4");return (int)port-1;}
    private static Integer axis(LuaValue value){if(value.isnil())return null;long n=integer(value);if(n< -128||n>127)throw new LuaError("axis must be -128 to 127");return (int)n;}
    private static int slot(LuaValue value){long slot=integer(value);if(slot<1||slot>10)throw new LuaError("save slot must be 1-10");return (int)slot;}
    private LuaApi() {}
}

