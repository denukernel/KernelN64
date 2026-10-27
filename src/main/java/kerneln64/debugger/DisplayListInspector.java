package kerneln64.debugger;
import javax.swing.*;
import java.awt.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.lang.reflect.*;
import kerneln64.state.GraphicsState;
/** Bounded immutable command snapshots from both HLE decoders (including D3D11). */
public final class DisplayListInspector {
 private record Command(int address,int w0,int w1,int depth,String name,String state,TextureSnapshot texture) {}
 private static boolean requested,truncated;
 private static volatile boolean active;
 public static boolean capturing(){return active;}
 private static long bytes;
 private static int waited;
 private static final ArrayList<Command> pending=new ArrayList<>();
 private static java.util.List<Command> completed=java.util.List.of();
 private static JFrame window;private static JList<String> list;private static JTextArea details;private static JLabel preview,status;
 public static synchronized void cancel(){requested=active=false;pending.clear();completed=java.util.List.of();bytes=0;javax.swing.SwingUtilities.invokeLater(()->{if(list!=null){list.setListData(new String[0]);details.setText("");preview.setIcon(null);status.setText("Capture cancelled");}});}
 public static synchronized void frame(){
  if(active&&(!pending.isEmpty()||++waited>=120)){completed=java.util.List.copyOf(pending);pending.clear();active=false;boolean cut=truncated;var snapshot=completed;SwingUtilities.invokeLater(()->{if(list!=null){list.setListData(snapshot.stream().map(c->String.format("%08X  %08X %08X  %s",c.address,c.w0,c.w1,c.name)).toArray(String[]::new));status.setText(snapshot.size()+" commands"+(cut?" - truncated":""));}});}
  if(requested){requested=false;active=true;waited=0;bytes=0;truncated=false;pending.clear();}
 }
 private static String fields(Object obj,int depth){if(obj==null||depth>1)return "";StringBuilder s=new StringBuilder();for(Field f:obj.getClass().getDeclaredFields()){if(Modifier.isStatic(f.getModifiers()))continue;try{f.setAccessible(true);Object v=f.get(obj);if(f.getType().isPrimitive()||f.getType()==String.class)s.append(f.getName()).append("=").append(v).append(" ");else if(v!=null&&v.getClass().getEnclosingClass()==obj.getClass())s.append(f.getName()).append("{").append(fields(v,depth+1)).append("} ");}catch(ReflectiveOperationException ignored){}}return s.toString();}
 public static synchronized void command(int address,int w0,int w1,int depth,Object handler,Object microcode){
  if(!active||truncated)return;
  String name=handler.getClass().getName();
  Class<?> owner=handler.getClass().getEnclosingClass();if(owner!=null)for(Field f:owner.getDeclaredFields())try{if(Modifier.isStatic(f.getModifiers())){f.setAccessible(true);if(f.get(null)==handler){name=f.getName();break;}}}catch(Exception ignored){}
  String state="Microcode: "+fields(microcode,0)+"\nRenderer: "+(kerneln64.Main.video==null?"None":kerneln64.Main.video.gfxPlugin.getClass().getName())+"\nDecoder: "+name+"\nStack Depth: "+depth+"\n"+fields(GraphicsState.gsp(),0)+"\n"+fields(GraphicsState.gdp(),0);
  TextureSnapshot texture=TextureSnapshot.capture(GraphicsState.cache(),GraphicsState.gdp());
  long size=128+2L*(state.length()+name.length())+(texture==null?0:texture.bytes());if(pending.size()>=100000||bytes+size>32L*1024*1024){truncated=true;return;}
  bytes+=size;pending.add(new Command(address,w0,w1,depth,name,state,texture));
 }
 public static void show(){if(window!=null){window.toFront();return;}window=new JFrame("Display List Inspector");kerneln64.AppInfo.brandToolWindow(window,"Display List Inspector");list=new JList<>();details=new JTextArea();details.setEditable(false);preview=new JLabel("Select a command and tile");status=new JLabel("Capture a frame while emulation runs");
  JComboBox<Integer> tile=new JComboBox<>(new Integer[]{0,1,2,3,4,5,6,7});
  Runnable update=()->{int i=list.getSelectedIndex();Command c; synchronized(DisplayListInspector.class){if(i<0||i>=completed.size()){preview.setIcon(null);return;}c=completed.get(i);}
    details.setText(String.format("Address %08X\nRaw %08X %08X\n%s",c.address,c.w0,c.w1,c.state));preview.setIcon(null);
    if(c.texture==null){preview.setText("No captured texture data");return;}
    int index=(Integer)tile.getSelectedItem();try{var image=c.texture.decode(index);double scale=Math.min(256.0/image.getWidth(),256.0/image.getHeight());
      java.awt.image.BufferedImage background=new java.awt.image.BufferedImage(image.getWidth(),image.getHeight(),java.awt.image.BufferedImage.TYPE_INT_RGB);Graphics2D g=background.createGraphics();try{for(int y=0;y<image.getHeight();y+=8)for(int x=0;x<image.getWidth();x+=8){g.setColor(((x/8+y/8)&1)==0?Color.LIGHT_GRAY:Color.WHITE);g.fillRect(x,y,8,8);}g.drawImage(image,0,0,null);}finally{g.dispose();}
      preview.setIcon(new ImageIcon(background.getScaledInstance(Math.max(1,(int)(image.getWidth()*scale)),Math.max(1,(int)(image.getHeight()*scale)),Image.SCALE_FAST)));preview.setText(c.texture.description(index));
    }catch(IllegalArgumentException error){preview.setText(c.texture.description(index)+": "+error.getMessage());}};
  list.addListSelectionListener(e->update.run());tile.addActionListener(e->update.run());
  JButton capture=new JButton("Capture Next Frame");capture.addActionListener(e->{synchronized(DisplayListInspector.class){requested=true;completed=java.util.List.of();}status.setText("Waiting for next frame boundary");});JPanel top=new JPanel();top.add(capture);top.add(new JLabel("Texture Tile"));top.add(tile);top.add(status);JPanel right=new JPanel(new BorderLayout());right.add(new JScrollPane(details));preview.setHorizontalTextPosition(SwingConstants.CENTER);preview.setVerticalTextPosition(SwingConstants.BOTTOM);right.add(preview,BorderLayout.SOUTH);window.add(top,BorderLayout.NORTH);window.add(new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,new JScrollPane(list),right));window.setSize(1000,650);window.setLocationRelativeTo(null);window.addWindowListener(new java.awt.event.WindowAdapter(){public void windowClosing(java.awt.event.WindowEvent e){cancel();window.dispose();window=null;}});window.setVisible(true);
 }
}
