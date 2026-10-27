package kerneln64.state;
import java.nio.file.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.security.*;
import java.util.*;
import javax.imageio.ImageIO;
import javax.swing.*;
/** Sidecars bind to exact state content; UI work runs on a bounded worker. */
public final class StatePreview {
 private static final java.util.concurrent.ExecutorService worker=new java.util.concurrent.ThreadPoolExecutor(1,1,0,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(32),r->{Thread t=new Thread(r,"state previews");t.setDaemon(true);return t;},new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
 private record Cached(String hash,long modified,ImageIcon icon) {}
 private static final Map<Path,Cached> cache=new LinkedHashMap<>(16,.75f,true){protected boolean removeEldestEntry(Map.Entry<Path,Cached> e){return size()>16;}};
 private static Path side(Path p,String suffix){return p.resolveSibling(p.getFileName()+suffix);}
 private static String hash(Path p)throws Exception{MessageDigest d=MessageDigest.getInstance("SHA-256");try(var in=Files.newInputStream(p)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return HexFormat.of().formatHex(d.digest());}
 public static void write(Path state,BufferedImage frame){try{
  Files.deleteIfExists(side(state,".preview.properties"));Files.deleteIfExists(side(state,".preview.png"));if(frame==null)throw new java.io.IOException("no completed framebuffer");
  double scale=Math.min(1,Math.min(160.0/frame.getWidth(),120.0/frame.getHeight()));BufferedImage small=new BufferedImage(Math.max(1,(int)(frame.getWidth()*scale)),Math.max(1,(int)(frame.getHeight()*scale)),BufferedImage.TYPE_INT_RGB);Graphics2D g=small.createGraphics();try{g.drawImage(frame,0,0,small.getWidth(),small.getHeight(),null);}finally{g.dispose();}
  ImageIO.write(small,"png",side(state,".preview.png").toFile());Properties p=new Properties();p.setProperty("sha256",hash(state));try(var out=Files.newOutputStream(side(state,".preview.properties"))){p.store(out,"state preview");}
 }catch(Exception e){System.err.println("state saved, preview unavailable: "+e.getMessage());}}
 public static void decorate(JMenuItem item,Path state){item.setIcon(new ImageIcon(new BufferedImage(80,60,BufferedImage.TYPE_INT_RGB)));worker.execute(()->{String text="preview unavailable";ImageIcon icon=null;try{if(Files.isRegularFile(state))text=java.time.Instant.ofEpochMilli(Files.getLastModifiedTime(state).toMillis()).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));Properties p=new Properties();try(var in=Files.newInputStream(side(state,".preview.properties"))){p.load(in);}if(hash(state).equals(p.getProperty("sha256"))&&Files.size(side(state,".preview.png"))<100000){long modified=Files.getLastModifiedTime(side(state,".preview.png")).toMillis();Cached old=cache.get(state);if(old!=null&&old.hash.equals(p.getProperty("sha256"))&&old.modified==modified)icon=old.icon;else{BufferedImage image=ImageIO.read(side(state,".preview.png").toFile());if(image!=null&&image.getWidth()<=160&&image.getHeight()<=120){icon=new ImageIcon(image);cache.put(state,new Cached(p.getProperty("sha256"),modified,icon));}}}}catch(Exception ignored){}String stamp=text;ImageIcon ready=icon;SwingUtilities.invokeLater(()->{item.setText(item.getText()+" | "+stamp);if(ready!=null)item.setIcon(ready);});});}
}
