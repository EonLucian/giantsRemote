package localremote;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Cache only checked blocks, independent of the server, transfer session and filename. */
final class UpdateCache {
    private final Path cache;
    UpdateCache(Path root,String digest){
        if(!digest.matches("[a-f0-9]{64}"))throw new IllegalArgumentException();
        cache=root.resolve(digest);
    }
    void prepare()throws IOException{
        Files.createDirectories(cache);
        if(!cache.toRealPath().equals(cache)||!Files.isDirectory(cache,LinkOption.NOFOLLOW_LINKS))throw new IOException();
    }
    static void verify(byte[] bytes,UpdateBlocks.Part part)throws IOException{
        try{
            if(bytes.length!=part.length() ||
                    !HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(part.hash()))
                throw new IOException("Invalid release block");
        }catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private Path chunk(UpdateBlocks.Part part){return cache.resolve(part.hash()+".part");}
    byte[] cached(UpdateBlocks.Part part)throws IOException{
        Path p=chunk(part);
        if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) || Files.size(p)!=part.length())return null;
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            byte[] bytes=in.readNBytes(part.length());
            verify(bytes,part);
            return bytes;
        }catch(IOException invalid){return null;}
    }
    void keep(UpdateBlocks.Part part,byte[] bytes)throws IOException{
        var tmp=Files.createTempFile(cache,"new-",".tmp");
        try{
            Files.write(tmp,bytes,StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            Files.move(tmp,chunk(part),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        }finally{Files.deleteIfExists(tmp);}
    }
    void clear(List<UpdateBlocks.Part> parts){
        try{
            if(!Files.isDirectory(cache,LinkOption.NOFOLLOW_LINKS)||!cache.toRealPath().equals(cache))return;
            for(var part:parts)Files.deleteIfExists(chunk(part));
            Files.deleteIfExists(cache);
        }catch(IOException ignored){ /* Another installation may still be using the same cache. */ }
    }
}
