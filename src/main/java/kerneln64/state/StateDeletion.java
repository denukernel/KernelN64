package kerneln64.state;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Explicit state-only deletion. Battery saves, ROMs, metadata and directories are retained. */
public final class StateDeletion {
    private static final String PROTECTED="Super_Mario_64__U_____.ext.z64 (MAIN TEST).j64state";
    public record Candidate(Path path,long size,long modified,Object fileKey) {}
    private static boolean safe(Path root,Path file)throws IOException {
        if(!file.startsWith(root)||file.equals(root)||!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))return false;
        for(Path p=file;p!=null&&p.startsWith(root);p=p.getParent())if(Files.isSymbolicLink(p))return false;
        return !file.equals(root.resolve(PROTECTED));
    }
    private static String romHash(Path file){try(var in=new DataInputStream(new GZIPInputStream(Files.newInputStream(file)))){
        if(in.readInt()!=0x4a363453)return null;int version=in.readInt();if(version<1||version>3)return null;String hash=in.readUTF();return hash.matches("[0-9a-fA-F]{64}")?hash:null;
    }catch(IOException e){return null;}}
    public static List<Candidate> find(Path saveRoot,String romHash,Path selected)throws IOException {
        Path root=saveRoot.toAbsolutePath().normalize();if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))return List.of();
        List<Candidate> result=new ArrayList<>();
        try(var paths=Files.walk(root)){for(Path file:paths.toList()){
            if(!file.getFileName().toString().endsWith(".j64state")||!safe(root,file))continue;
            if(selected!=null&&!file.equals(selected.toAbsolutePath().normalize()))continue;
            if(romHash!=null&&!romHash.equalsIgnoreCase(romHash(file)))continue;
            BasicFileAttributes a=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);result.add(new Candidate(file,a.size(),a.lastModifiedTime().toMillis(),a.fileKey()));
        }}return List.copyOf(result);
    }
    public static int delete(Path saveRoot,List<Candidate> candidates)throws IOException {
        Path root=saveRoot.toAbsolutePath().normalize();int deleted=0;
        // Validate the entire confirmed list before deleting any file.
        for(Candidate c:candidates){if(!safe(root,c.path))throw new IOException("State location changed: "+c.path.getFileName());BasicFileAttributes a=Files.readAttributes(c.path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(a.size()!=c.size||a.lastModifiedTime().toMillis()!=c.modified||!Objects.equals(a.fileKey(),c.fileKey))throw new IOException("State changed after confirmation: "+c.path.getFileName());}
        for(Candidate c:candidates){Files.delete(c.path);deleted++;
            for(String suffix:List.of(".preview.png",".preview.properties")){Path side=c.path.resolveSibling(c.path.getFileName()+suffix);if(safe(root,side))Files.deleteIfExists(side);}}
        Rewind.clear();return deleted;
    }
    private StateDeletion() {}
}
