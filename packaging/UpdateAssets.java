package localremote;

import java.io.*;
import java.nio.file.*;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Build tool only. Use exactly the same indexer, codecs and verifier as the packaged client. */
public final class UpdateAssets {
    public static void main(String[] args)throws Exception {
        Path input=Path.of(args[1]),output=Path.of(args[2]);
        switch(args[0]){
            case "expand" -> {
                try(var out=Files.newOutputStream(output,StandardOpenOption.CREATE_NEW)){
                    PortableDelta.expand(input,out);
                }
            }
            case "index" -> Files.writeString(output,Base64.getEncoder().encodeToString(
                    UpdateBlocks.encode(UpdateBlocks.scan(input))),StandardOpenOption.CREATE_NEW);
            case "restore" -> {
                var codec=PortableDelta.bundled();
                if(codec==null)throw new IOException("Missing bundled update codecs");
                codec.apply(input,Path.of(args[3]),Files.createFile(output));
                if(Files.mismatch(output,Path.of(args[4]))!=-1)throw new IOException("Inexact patch");
            }
            case "verify" -> {
                var key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Files.readAllBytes(output)));
                var entry=UpdateFeed.verify(Files.readAllBytes(input),key);
                verify(entry.full(),input.resolveSibling(UpdateFeed.EXE));
                if(entry.patch()!=null)verify(entry.patch(),input.resolveSibling(UpdateFeed.PATCH));
            }
            default -> throw new IllegalArgumentException();
        }
    }
    private static void verify(UpdateFeed.Asset asset,Path path)throws IOException{
        if(!asset.digest().equals(SunshineManagedProfile.digest(path.toRealPath()))
                ||!asset.parts().equals(UpdateBlocks.scan(path)))throw new IOException("Published bytes changed");
    }
}
