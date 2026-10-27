package kerneln64.ui;

import kerneln64.Main;
import kerneln64.state.*;
import java.awt.Component;
import java.nio.file.*;
import java.util.concurrent.*;
import javax.swing.*;

final class StateDeletionActions {
    static void choose(Component parent,boolean all,boolean selected,Runnable refresh){
        var cpu=Main.cpu;var rom=Main.currentRomFile;String hash=Main.currentRomHash;Path root=Path.of(Main.AUTO_SAVE_DIR).toAbsolutePath().normalize();
        try{
            Path target=selected?StateSlots.current().path(StateSlots.current().selected()):null;
            if(!all&&hash==null)throw new IllegalStateException("Open a ROM first.");
            CompletableFuture.supplyAsync(()->{try{return StateDeletion.find(root,all||selected?null:hash,target);}catch(Exception e){throw new CompletionException(e);}}).whenComplete((files,error)->SwingUtilities.invokeLater(()->{
                if(error!=null){HostMessages.error("Delete Savestates",error);return;}
                if(files.isEmpty()){JOptionPane.showMessageDialog(parent,"No matching savestates were found.");return;}
                String scope=all?"every ROM in the emulator save folder":selected?"the selected slot":"the current ROM";
                int answer=JOptionPane.showConfirmDialog(parent,"Permanently delete "+files.size()+" savestate(s) for "+scope+"?\nTheir thumbnails will also be deleted. This cannot be undone.\nBattery saves and the protected MAIN TEST state are retained.","Warning: Delete Savestates",JOptionPane.YES_NO_OPTION,JOptionPane.WARNING_MESSAGE);
                if(answer!=JOptionPane.YES_OPTION)return;
                CompletableFuture.runAsync(()->{try{
                    Runnable action=()->{try{if(!all&&(Main.cpu!=cpu||!java.util.Objects.equals(hash,Main.currentRomHash)||!java.util.Objects.equals(rom,Main.currentRomFile)))throw new IllegalStateException("The active ROM changed.");StateDeletion.delete(root,files);}catch(Exception e){throw new CompletionException(e);}};
                    if(cpu!=null&&cpu.running)cpu.submitCommand(action).get();else action.run();
                }catch(Exception e){throw new CompletionException(e);}}).whenComplete((unused,failure)->SwingUtilities.invokeLater(()->{if(failure!=null)HostMessages.error("Delete Savestates",failure);else {refresh.run();JOptionPane.showMessageDialog(parent,"Deleted "+files.size()+" savestate(s).");}}));
            }));
        }catch(Exception e){HostMessages.error("Delete Savestates",e);}
    }
}
