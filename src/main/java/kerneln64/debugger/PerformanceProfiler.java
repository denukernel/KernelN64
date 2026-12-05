package kerneln64.debugger;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.*;
import kerneln64.ui.ToolColors;
import kerneln64.ui.ToolColors.Role;
/** Host timings, never serialized into guest state. */
public final class PerformanceProfiler {
 private static boolean enabled;
 private static long baseline;
 private static final long[] nanos=new long[5], counts=new long[5], totals=new long[6];
 private static long elapsedTotal;
 private static final ArrayDeque<double[]> history=new ArrayDeque<>();
 private static final String[] names={"CPU/Core (Residual Estimate)","Graphics Lists","Audio Lists","Other RSP","Video Presentation","Frame Pacing"};
 private static JFrame window;
 public static synchronized void add(int category,long elapsed){if(enabled){nanos[category]+=Math.max(0,elapsed);counts[category]++;}}
 public static synchronized void baseline(){baseline=System.nanoTime();Arrays.fill(nanos,0);Arrays.fill(counts,0);}
 public static synchronized void reset(){baseline();Arrays.fill(totals,0);elapsedTotal=0;history.clear();}
 private static synchronized Object[][] sample(){
  long now=System.nanoTime(),elapsed=now-baseline; baseline=now;
  Object[][] rows=new Object[6][5];long used=0;for(long n:nanos)used+=n;
  long[] values={Math.max(0,elapsed-used),nanos[0],nanos[1],nanos[2],nanos[3],nanos[4]};
  if(enabled){elapsedTotal+=elapsed;double[] point=new double[6];for(int i=0;i<6;i++){totals[i]+=values[i];point[i]=100.0*values[i]/Math.max(1,elapsed);}history.add(point);while(history.size()>60)history.removeFirst();}
  for(int i=0;i<6;i++)rows[i]=new Object[]{names[i],String.format(Locale.ROOT,"%.3f",values[i]/1e6),String.format(Locale.ROOT,"%.2f",100.0*values[i]/Math.max(1,elapsed)),String.format(Locale.ROOT,"%.3f",totals[i]/1e6/Math.max(1,elapsedTotal/500000000.0)),i==0?"Estimated":counts[i-1]};
  Arrays.fill(nanos,0);Arrays.fill(counts,0);return rows;
 }
 public static void show(){if(window!=null){window.toFront();return;}window=new JFrame("Performance Profiler - Host Elapsed Time");kerneln64.AppInfo.brandToolWindow(window,"Performance Profiler");
  DefaultTableModel model=new DefaultTableModel(new String[]{"Category","Current ms / 500 ms","Percent","Session Mean ms / 500 ms","Tasks / Interval"},0){public boolean isCellEditable(int r,int c){return false;}};
  JPanel chart=new JPanel(){protected void paintComponent(Graphics g){super.paintComponent(g);synchronized(PerformanceProfiler.class){int x=0;for(double[] p:history){int y=getHeight();for(int i=0;i<6;i++){int h=(int)(p[i]*getHeight()/100);g.setColor(Color.getHSBColor(i/6f,.65f,.8f));g.fillRect(x,y-h,Math.max(1,getWidth()/60),h);y-=h;}x+=Math.max(1,getWidth()/60);}}}};chart.setPreferredSize(new Dimension(700,130));
  JPanel buttons=new JPanel();for(String label:new String[]{"Start","Stop","Reset"}){JButton b=new JButton(label);buttons.add(b);b.addActionListener(e->{synchronized(PerformanceProfiler.class){if(label.equals("Reset"))reset();else {enabled=label.equals("Start");baseline();}}});}
  JTable table = new JTable(model);
  ToolColors.table(table, (row, column, value) -> column == 0 ? Role.FUNCTION : column == 2 ? Role.NUMBER : null);
  window.add(buttons,BorderLayout.NORTH);window.add(new JScrollPane(table));window.add(chart,BorderLayout.SOUTH);
  javax.swing.Timer timer=new javax.swing.Timer(500,e->{synchronized(PerformanceProfiler.class){if(!enabled)return;if(kerneln64.Main.cpu==null||kerneln64.Main.cpu.isPaused()){baseline();return;}model.setRowCount(0);for(Object[] row:sample())model.addRow(row);}chart.repaint();});timer.start();
  window.addWindowListener(new java.awt.event.WindowAdapter(){public void windowClosing(java.awt.event.WindowEvent e){timer.stop();synchronized(PerformanceProfiler.class){enabled=false;}window.dispose();window=null;}});window.pack();window.setLocationRelativeTo(null);window.setVisible(true);
 }
}
