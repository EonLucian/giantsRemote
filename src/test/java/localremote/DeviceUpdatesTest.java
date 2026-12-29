package localremote;

import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Isolated fixtures. No application is launched and no installed release is changed. */
public final class DeviceUpdatesTest {
    private static final String OLD="20250101000000", NEXT="20250101000001";
    private static void check(boolean value,String scenario){
        if(!value)throw new AssertionError(scenario);
    }
    private static void waitFor(java.util.function.BooleanSupplier done)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!done.getAsBoolean()&&System.nanoTime()<deadline)Thread.sleep(10);
        check(done.getAsBoolean(),"timed out");
    }
    private static void rejectRestart(DeviceUpdates updates)throws Exception{
        try{updates.verifiedRestart();throw new AssertionError("unexpected restart");}
        catch(IOException expected){}
    }
    private static DeviceUpdates.Release sign(Path file,PrivateKey key)throws Exception{
        var r=new DeviceUpdates.Release(NEXT,Files.size(file),SunshineManagedProfile.digest(file),"");
        var signer=Signature.getInstance("SHA256withRSA");
        signer.initSign(key);signer.update(r.body());
        return new DeviceUpdates.Release(NEXT,r.length(),r.digest(),Base64.getEncoder().encodeToString(signer.sign()));
    }
    static void delta(Path root,KeyPair keys)throws Exception{
        Path original=root.resolve("fixture.exe"),manifest=root.resolve("windows.json"),cache=root.resolve("windows.payload");
        byte[] before=new byte[5*1024*1024+29];
        new Random(42).nextBytes(before);
        byte[] after=new byte[before.length+387];
        System.arraycopy(before,0,after,0,791);
        System.arraycopy(before,791,after,791+387,before.length-791);
        after[after.length-7]^=1;
        Files.write(original,before);
        Files.write(cache,after);
        String base=SunshineManagedProfile.digest(original);
        var release=sign(cache,keys.getPrivate());
        Files.writeString(manifest,Json.stringify(release.json()));
        var index=UpdateBlocks.scan(cache);
        var table=UpdateBlocks.encode(index);
        check(index.equals(UpdateBlocks.parse(table,after.length)),"block index roundtrip");
        check(table.length<AccountPeerProtocol.replyLimit("update"),"index fits");
        for(int len:List.of(-1,0,1,DeviceUpdates.BLOCK+1)){
            byte[] forged=table.clone();
            java.nio.ByteBuffer.wrap(forged).putInt(4,len);
            try{UpdateBlocks.parse(forged,after.length);throw new AssertionError("malformed index");}
            catch(IOException expected){}
        }
        try(var publisher=new DeviceUpdates(cache,manifest,release.digest(),NEXT,keys.getPublic())){
            publisher.checkNow();
            var advertised=new HashMap<String,Object>();
            waitFor(()->{publisher.advertise(advertised);return advertised.containsKey("windowsRelease");});
            check(advertised.get("windowsDelta").equals(1),"delta capability");
            UpdateBlocks.Fetch read=(a,h,p)->publisher.binaryBlock(Map.of("digest",h,"offset",p));
            // A corrupt binary response leaves the original installed and cannot trigger a restart.
            try(var remote=new DeviceUpdates(original,manifest,base,OLD,keys.getPublic())){
                remote.observe("fixture",release.json(),true);
                remote.confirm(release.digest(),null,(a,h,p)->{
                    var bytes=read.read(a,h,p);
                    if(p>=0)bytes[0]^=1;
                    return bytes;
                });
                waitFor(()->Boolean.FALSE.equals(remote.view().get("busy")));
                check(SunshineManagedProfile.digest(original).equals(base),"bad delta replaced original");
                rejectRestart(remote);
            }
            // A validly framed index can still describe the wrong file. Verify the signed whole-file hash.
            var sourceIndex=UpdateBlocks.encode(UpdateBlocks.scan(original));
            try(var remote=new DeviceUpdates(original,manifest,base,OLD,keys.getPublic())){
                var inconsistent=new DeviceUpdates.Release(NEXT,release.length(),base,release.signature());
                remote.observe("fixture",inconsistent.json(),true);
                check(!remote.view().containsKey("digest"),"unsigned offer accepted");
                remote.observe("fixture",release.json(),true);
                remote.confirm(release.digest(),null,(a,h,p)->sourceIndex);
                waitFor(()->Boolean.FALSE.equals(remote.view().get("busy")));
                check(SunshineManagedProfile.digest(original).equals(base),"wrong length changed original");
                rejectRestart(remote);
            }
            var transferred=new java.util.concurrent.atomic.AtomicLong();
            var retry=new java.util.concurrent.atomic.AtomicBoolean();
            try(var remote=new DeviceUpdates(original,manifest,base,OLD,keys.getPublic())){
                remote.observe("fixture",release.json(),true);
                remote.confirm(release.digest(),null,(a,h,p)->{
                    if(p>=0 && retry.compareAndSet(false,true))throw new IOException("temporary network interruption");
                    byte[] data=read.read(a,h,p);
                    transferred.addAndGet(data.length);
                    return data;
                });
                waitFor(()->Boolean.FALSE.equals(remote.view().get("busy")));
                check(remote.verifiedRestart().equals(original),"delta receipt");
                check(retry.get()&&transferred.get()<after.length/3,"content resynchronization after insertion");
                check(SunshineManagedProfile.digest(original).equals(release.digest()),"delta digest");
            }
            Files.write(original,before);
            // Simulate a v1 advertisement. Do not attempt unsupported requests.
            try(var legacy=new DeviceUpdates(original,manifest,base,OLD,keys.getPublic())){
                legacy.observe("fixture",release.json());
                legacy.confirm(release.digest(),(a,h,p)->(String)publisher.chunk(Map.of("digest",h,"offset",p)).get("block"),
                    (a,h,p)->{throw new IOException("v1 has no block index");});
                waitFor(()->Boolean.FALSE.equals(legacy.view().get("busy")));
                check(legacy.verifiedRestart().equals(original),"legacy full transfer");
            }
            System.out.println("PASS delta insertion, corrupt responses, retry, legacy fallback and final digest");
        }
    }
    public static void main(String[] args)throws Exception{
        var keys=KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair=keys.generateKeyPair();
        Path root=Files.createTempDirectory("giants-update-test").toRealPath();
        Path entry=root.resolve("windows.json"), cache=root.resolve("windows.payload"), exe=root.resolve("fixture.exe");
        Path receipt=root.resolve("installed.json");
        try{
            Files.writeString(exe,"old");
            String original=SunshineManagedProfile.digest(exe);
            Files.writeString(cache,"next");
            var release=sign(cache,pair.getPrivate());
            Files.writeString(entry,Json.stringify(release.json()));
            for(boolean replaced:List.of(false,true)){
                Files.deleteIfExists(receipt);
                if(replaced){Files.copy(cache,exe,StandardCopyOption.REPLACE_EXISTING);Files.delete(cache);}
                try(var updates=new DeviceUpdates(exe,entry,original,OLD,pair.getPublic())){
                    updates.checkNow();
                    waitFor(()->updates.view().containsKey("digest"));
                    check(Boolean.TRUE.equals(updates.view().get("local")),"publisher should see its own update");
                    var broadcast=new HashMap<String,Object>();
                    updates.advertise(broadcast);
                    check(release.json().equals(broadcast.get("windowsRelease")),"published");
                    check(Files.readString(exe).equals(replaced?"next":"old"),"changed before consent");
                    rejectRestart(updates);
                    try{updates.confirm("0".repeat(64),null);throw new AssertionError("wrong digest");}
                    catch(IOException expected){}
                    updates.confirm(release.digest(),(address,digest,pos)->{throw new AssertionError("local fetch");});
                    waitFor(()->Boolean.TRUE.equals(updates.view().get("installed")));
                    check(updates.verifiedRestart().equals(exe),"verified restart");
                    Files.writeString(exe,"oops");
                    rejectRestart(updates);
                    Files.writeString(exe,"next");
                    Files.writeString(receipt,"{}");
                    rejectRestart(updates);
                }
            }
            try(var current=new DeviceUpdates(exe,entry,release.digest(),NEXT,pair.getPublic())){
                current.checkNow();
                waitFor(()->{var data=new HashMap<String,Object>();current.advertise(data);return !data.isEmpty();});
                check(!current.view().containsKey("digest"),"no repeat of installed release");
            }
            Files.writeString(exe,"old");
            try(var remote=new DeviceUpdates(exe,entry,original,OLD,pair.getPublic())){
                remote.observe("fixture",release.json());
                remote.confirm(release.digest(),(address,digest,pos)->Base64.getEncoder().encodeToString(new byte[4]));
                waitFor(()->Boolean.FALSE.equals(remote.view().get("busy")));
                check(Files.readString(exe).equals("old")&&!Boolean.TRUE.equals(remote.view().get("installed")),"bad bytes");
                rejectRestart(remote);
            }
            delta(root,pair);
            System.out.println("PASS signed publisher updates, alternate EXE, in-place replacement, consent and restart checks");
        }finally{
            for(Path path:List.of(entry,cache,receipt,exe,root.resolve("downloads"),root))Files.deleteIfExists(path);
        }
    }
}
