package kerneln64;
public final class AppInfo {
 public static final String VERSION="3.0", NAME="KernelN64 " + VERSION;
 /** Tool-window branding requested independently of portable package version. */
 public static void brandToolWindow(javax.swing.JFrame window,String title) {
  window.setTitle("KernelN64 0.30 - " + title);
  java.net.URL icon=AppInfo.class.getResource("/resources/kerneln64-icon.png");
  if(icon!=null)window.setIconImage(new javax.swing.ImageIcon(icon).getImage());
 }
 private AppInfo() {}
}
