package kerneln64.ui;

import kerneln64.Main;
import kerneln64.export.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.*;

/** Modeless host tool: capture on the renderer thread, write on a background worker. */
public final class SceneExporterDialog extends JDialog {
    private static SceneExporterDialog instance;
    private final JComboBox<ExportFiles.Format> format=new JComboBox<>(ExportFiles.Format.values());
    private static final String DESTINATION = "chooser.scene-export";
    private final JTextField destination = new JTextField(
            FileChooserFolders.directory(DESTINATION, Path.of("Exports").toFile()).getPath(), 32);
    private final JTextField filename=new JTextField("scene",24);
    private final JTextField scale=new JTextField("1",10);
    private final JCheckBox textures=new JCheckBox("Include Textures",true);
    private final JButton capture=new JButton("Capture Next Frame"),cancel=new JButton("Cancel"),open=new JButton("Open Output Folder");
    private final JTextArea status=new JTextArea("Export all submitted 3D triangles from one frame. Off-screen geometry is included.\nResume emulation after starting capture if paused.",5,52);
    private final Timer timer;
    private AtomicBoolean cancelled;
    private Path output;
    private boolean busy,writing;

    public static void showExporter() {
        if(instance==null || !instance.isDisplayable())instance=new SceneExporterDialog();
        instance.setVisible(true);instance.toFront();
    }
    private SceneExporterDialog() {
        super(Main.hMainWindow,"3D Exporter",false);
        if(Main.currentRomFile!=null)filename.setText(Main.currentRomFile.getName().replaceAll("\\.[^.]+$","").replaceAll("[^a-zA-Z0-9._ -]","_").replaceAll("^[^a-zA-Z0-9]+","")+"-scene");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        JPanel fields=new JPanel(new GridBagLayout());
        GridBagConstraints g=new GridBagConstraints();g.insets=new Insets(5,6,5,6);g.fill=GridBagConstraints.HORIZONTAL;
        row(fields,g,0,"Format",format);row(fields,g,1,"Destination Folder",destination);row(fields,g,2,"Filename",filename);row(fields,g,3,"Scale",scale);
        JButton browse=new JButton("Browse...");g.gridx=2;g.gridy=1;g.weightx=0;fields.add(browse,g);
        browse.addActionListener(e -> {
            JFileChooser chooser = new NativeFileChooser(new java.io.File(destination.getText()));
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
            destination.setText(chooser.getSelectedFile().getAbsolutePath());
            FileChooserFolders.rememberDirectory(DESTINATION, chooser.getSelectedFile());
        });
        g.gridx=1;g.gridy=4;fields.add(textures,g);
        status.setEditable(false);status.setLineWrap(true);status.setWrapStyleWord(true);status.setBackground(UIManager.getColor("Panel.background"));
        status.setBorder(BorderFactory.createEmptyBorder(8,12,8,12));
        JPanel buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT));buttons.add(capture);buttons.add(cancel);buttons.add(open);
        add(fields,BorderLayout.NORTH);add(new JScrollPane(status),BorderLayout.CENTER);add(buttons,BorderLayout.SOUTH);
        cancel.setEnabled(false);open.setEnabled(false);
        capture.addActionListener(e->start());cancel.addActionListener(e->cancel());
        open.addActionListener(e->{try{if(output!=null)Desktop.getDesktop().open(output.toFile());}catch(Exception error){status.setText(error.getMessage());}});
        timer=new Timer(200,e->{if(busy&&!writing){String message=SceneExport.status();if(!message.isEmpty())status.setText(message);}});timer.start();
        addWindowListener(new WindowAdapter(){@Override public void windowClosed(WindowEvent e){cancel();timer.stop();}});
        pack();setMinimumSize(getSize());setLocationRelativeTo(Main.hMainWindow);
    }
    private static void row(JPanel panel,GridBagConstraints g,int row,String label,Component component) {
        g.gridy=row;g.gridx=0;g.weightx=0;panel.add(new JLabel(label),g);g.gridx=1;g.weightx=1;panel.add(component,g);
    }
    private void start() {
        if(busy)return;
        try {
            if(Main.cpu==null||!Main.cpu.running||Main.video==null)throw new IllegalStateException("Open a ROM first.");
            Object plugin=Main.video.gfxPlugin;
            if(!(plugin instanceof gln64j.GLN64jPlugin) && !(plugin instanceof kernel64gl.Kernel64GLPlugin))throw new IllegalStateException("This graphics plugin does not support 3D export.");
            double factor=Double.parseDouble(scale.getText().trim());
            if(!Double.isFinite(factor)||factor<=0)throw new IllegalArgumentException("Scale must be finite and greater than zero.");
            String name=filename.getText().trim();
            if(!name.matches("[a-zA-Z0-9][a-zA-Z0-9._ -]{0,79}")||name.endsWith("."))throw new IllegalArgumentException("Use a filename of 1 to 80 letters, numbers, spaces, dots, underscores or hyphens, starting with a letter or number.");
            Path folder=Path.of(destination.getText()).toAbsolutePath();
            ExportFiles.Format selected=(ExportFiles.Format)format.getSelectedItem();
            cancelled=new AtomicBoolean();AtomicBoolean token=cancelled;
            long generation=SceneExport.generation();
            CompletableFuture<Scene> request=SceneExport.request(textures.isSelected());
            setBusy(true);writing=false;status.setText(SceneExport.status());
            request.thenApplyAsync(scene->{
                SwingUtilities.invokeLater(()->{writing=true;status.setText("Writing "+scene.triangles()+" triangles...");});
                try {
                    Path result=ExportFiles.write(scene,selected,folder,name,factor,()->token.get()||SceneExport.generation()!=generation);
                    return new Result(result,scene);
                } catch(Exception error){throw new CompletionException(error);}
            }).whenComplete((result,error)->SwingUtilities.invokeLater(()->{
                setBusy(false);writing=false;
                if(error!=null){Throwable cause=error;while(cause.getCause()!=null)cause=cause.getCause();status.setText(cause.getMessage()==null?cause.toString():cause.getMessage());}
                else{FileChooserFolders.rememberDirectory(DESTINATION, folder.toFile());output=result.path();open.setEnabled(true);status.setText("Exported "+result.scene().triangles()+" triangles to:\n"+output+"\n\n"+String.join("\n",result.scene().warnings()));}
            }));
        } catch(Exception error){status.setText(error.getMessage());}
    }
    private void setBusy(boolean value){busy=value;capture.setEnabled(!value);cancel.setEnabled(value);format.setEnabled(!value);textures.setEnabled(!value);}
    private void cancel(){if(!busy)return;cancelled.set(true);SceneExport.cancel("Export cancelled");status.setText("Cancelling export...");}
    private record Result(Path path,Scene scene) {}
}
