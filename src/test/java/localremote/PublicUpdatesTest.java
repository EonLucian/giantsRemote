package localremote;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Loopback only. All signing keys are ephemeral. All replacements are in an isolated directory. */
public final class PublicUpdatesTest {
    private static final String TAG="v1-preview.7", CURRENT="20250101000000", NEW="20250101000001";
    private static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    private static void waitFor(BooleanSupplier done)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        while(!done.getAsBoolean()&&System.nanoTime()<deadline)Thread.sleep(15);
        check(done.getAsBoolean(),"timeout");
    }
    private static String base64(byte[] data){return Base64.getEncoder().encodeToString(data);}
    private static byte[] json(Object value){return Json.stringify(value).getBytes(StandardCharsets.UTF_8);}
    private static String sign(PrivateKey key,byte[]... pieces)throws Exception{
        var signer=Signature.getInstance("SHA256withRSA");
        signer.initSign(key);
        for(var part:pieces)signer.update(part);
        return base64(signer.sign());
    }
    private static String hash(Path p)throws IOException{return SunshineManagedProfile.digest(p);}
    private static byte[] manifest(Path exe,Path base,Path patch,PrivateKey key)throws Exception{
        var rel=new DeviceUpdates.Release(NEW,Files.size(exe),hash(exe),"");
        var data=new HashMap<>(rel.json());
        data.put("signature",sign(key,rel.body()));
        data.put("tag",TAG);
        data.put("blocks",base64(UpdateBlocks.encode(UpdateBlocks.scan(exe))));
        if(patch!=null)data.put("patch",Map.of("from",hash(base),"length",Files.size(patch),"digest",hash(patch),
                "blocks",base64(UpdateBlocks.encode(UpdateBlocks.scan(patch)))));
        byte[] signed=json(data);
        return json(Map.of("data",base64(signed),"signature",sign(key,UpdateFeed.DOMAIN.getBytes(StandardCharsets.US_ASCII),signed)));
    }
    private static final class Node implements AutoCloseable {
        final HttpServer server;
        final ExecutorService threads=Executors.newCachedThreadPool(WorkerBridge.daemon("mock-update"));
        final List<Integer> offsets=new CopyOnWriteArrayList<>();
        final AtomicLong sent=new AtomicLong();
        final byte[] catalogue,content;
        final String name;
        volatile int delay,cut=-1;
        volatile boolean corrupt,wrongRange,offline,ignoreRange,noCatalogue,failAfterProbe;
        Node(byte[] catalogue,byte[] content,String name)throws Exception{
            this.catalogue=catalogue;this.content=content;this.name=name;
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.setExecutor(threads);
            server.createContext("/",this::serve);
            server.start();
        }
        UpdateFeed.Origin origin(String label){
            URI root=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/download/");
            return new UpdateFeed.Origin(label,root,root.resolve(UpdateFeed.FILE));
        }
        private void serve(HttpExchange x)throws IOException{
            try(x){
                String path=x.getRequestURI().getPath();
                if(path.equals("/download/"+UpdateFeed.FILE)&&!noCatalogue){
                    x.sendResponseHeaders(200,catalogue.length);x.getResponseBody().write(catalogue);return;
                }
                if(!path.equals("/download/"+TAG+"/"+name)){x.sendResponseHeaders(404,-1);return;}
                String[] parts=x.getRequestHeaders().getFirst("Range").substring(6).split("-");
                int start=Integer.parseInt(parts[0]),end=Integer.parseInt(parts[1]);
                offsets.add(start);
                if(offline||failAfterProbe&&start>0||cut>=0&&start>=cut){x.sendResponseHeaders(503,-1);return;}
                if(delay>0)try{Thread.sleep(delay);}catch(InterruptedException stop){return;}
                if(ignoreRange){
                    x.sendResponseHeaders(200,content.length);
                    x.getResponseBody().write(content);return;
                }
                x.getResponseHeaders().set("Content-Range","bytes "+(wrongRange?start+1:start)+"-"+end+"/"+content.length);
                int length=end-start+1;
                boolean truncated=cut>start&&cut<end;
                if(truncated)length=cut-start;
                x.sendResponseHeaders(206,truncated?0:length);
                if(corrupt)x.getResponseBody().write(new byte[length]);
                else x.getResponseBody().write(content,start,length);
                sent.addAndGet(length);
            }
        }
        public void close(){server.stop(0);threads.shutdownNow();}
    }
    private static DeviceUpdates open(Path dest,PublicKey key,Node... nodes)throws Exception{
        List<UpdateFeed.Origin> sources=new ArrayList<>();
        for(var node:nodes)sources.add(node.origin("test-"+sources.size()));
        var updates=new DeviceUpdates(dest,dest.resolveSibling("windows.json"),hash(dest),CURRENT,key,new UpdateFeed(key,sources));
        updates.checkNow();
        waitFor(()->updates.view().containsKey("digest"));
        return updates;
    }
    private static void install(DeviceUpdates updates,Path dest,Path target)throws Exception{
        updates.confirm(hash(target),null);
        waitFor(()->!Boolean.TRUE.equals(updates.view().get("busy")));
        check(Boolean.TRUE.equals(updates.view().get("installed")),"install: "+updates.view().get("message"));
        check(updates.verifiedRestart().equals(dest)&&Files.mismatch(dest,target)==-1,"exact signed result");
    }
    private static void synthetic(Path root,KeyPair keys)throws Exception{
        for(String bad:List.of("http://example.org/","https://who@example.org/","https://example.org/../",
                "https://example.org/?q=1","file:///tmp","https://example.org/#fragment")){
            try{UpdateFeed.mirror(bad);throw new AssertionError("unsafe root "+bad);}catch(IllegalArgumentException expected){}
        }
        check(UpdateFeed.mirror("https://example.org/releases").getPath().equals("/releases/"),"slash");
        byte[] bytes=new byte[2*1024*1024+371];
        new Random(812).nextBytes(bytes);
        Path exe=Files.write(root.resolve("target.exe"),bytes),dest=root.resolve("old.exe");
        byte[] catalogue=manifest(exe,null,null,keys.getPrivate());
        var entry=UpdateFeed.verify(catalogue,keys.getPublic());
        var parts=entry.full().parts();
        int first=parts.get(0).length(),second=parts.get(1).length();
        var tampered=Json.object(new String(catalogue,StandardCharsets.UTF_8));
        tampered.put("data",base64(json(Map.of("tag","v2"))));
        try{UpdateFeed.verify(json(tampered),keys.getPublic());throw new AssertionError("tamper");}
        catch(IOException expected){}
        var options=root.resolve("mirrors.json");
        Files.write(options,json(Map.of("mirrors",List.of("http://example.org","https://example.org/files",
                "https://example.org/files/","https://example.net/download"))));
        check(UpdateFeed.configured(keys.getPublic(),options,null).sources(entry,UpdateFeed.EXE,bytes.length).size()==3,"config and dedup");
        check(UpdateFeed.configured(keys.getPublic(),root.resolve("none"),null).sources(entry,UpdateFeed.EXE,bytes.length).size()==1,"no mirror required");
        check(!UpdateFeed.configured(keys.getPublic(),options,null).shareInstalled,"relay requires local consent");
        try(var slow=new Node(catalogue,bytes,UpdateFeed.EXE);var fast=new Node(catalogue,bytes,UpdateFeed.EXE)){
            slow.delay=400;fast.noCatalogue=true;
            Files.writeString(dest,"old");
            try(var u=open(dest,keys.getPublic(),slow,fast)){
                check(fast.offsets.isEmpty()&&slow.offsets.isEmpty(),"no download before confirmation");
                try{u.confirm("a".repeat(64),null);throw new AssertionError("wrong confirmation");}catch(IOException expected){}
                install(u,dest,exe);
                check(fast.offsets.equals(List.of(0,first))&&slow.offsets.equals(List.of(0)),"first verified response wins");
            }
            slow.delay=80;fast.failAfterProbe=true;
            slow.offsets.clear();fast.offsets.clear();
            Files.writeString(dest,"old2");
            try(var u=open(dest,keys.getPublic(),slow,fast)){
                install(u,dest,exe);
                check(slow.offsets.contains(first)&&fast.offsets.contains(first),"same-offset failover");
            }
            for(int i=0;i<2;i++){
                fast.failAfterProbe=false;fast.corrupt=i==0;fast.wrongRange=i==1;
                slow.offsets.clear();fast.offsets.clear();
                Files.writeString(dest,"old3");
                try(var u=open(dest,keys.getPublic(),fast,slow)){
                    install(u,dest,exe);
                    check(slow.offsets.contains(first)&&!fast.offsets.contains(first),"reject corrupt data or range");
                }
            }
        }
        try(var node=new Node(catalogue,bytes,UpdateFeed.EXE)){
            node.cut=first+second+71;
            Files.writeString(dest,"original");
            try(var u=open(dest,keys.getPublic(),node)){
                u.confirm(hash(exe),null);
                waitFor(()->!Boolean.TRUE.equals(u.view().get("busy")));
                check(Files.readString(dest).equals("original")&&!Boolean.TRUE.equals(u.view().get("installed")),"partial is never installed");
            }
            Path cache=root.resolve("downloads").resolve(hash(exe));
            check(Files.size(cache.resolve(parts.get(0).hash()+".part"))==first,"persist valid block");
            Files.write(cache.resolve(parts.get(1).hash()+".part"),new byte[second]);
            node.cut=-1;node.offsets.clear();
            try(var u=open(dest,keys.getPublic(),node)){
                install(u,dest,exe);
                check(node.offsets.equals(List.of(first)),"restart skips valid block, refetches damaged block");
                check(!Files.exists(cache),"clear cache after install");
            }
            node.ignoreRange=true;
            Files.writeString(dest,"old");
            try(var u=open(dest,keys.getPublic(),node)){install(u,dest,exe);}
            node.ignoreRange=false;node.offline=true;
            Files.writeString(dest,"old");
            try(var u=open(dest,keys.getPublic(),node)){
                u.observe("peer",entry.release().json(),true);
                var calls=new AtomicInteger();
                u.confirm(hash(exe),null,(addr,digest,offset)->{
                    calls.incrementAndGet();return UpdateBlocks.read(exe,bytes.length,parts,offset);
                });
                waitFor(()->!Boolean.TRUE.equals(u.view().get("busy")));
                check(calls.get()==parts.size()&&Files.mismatch(dest,exe)==-1,"same-account peer when web unavailable");
            }
        }
        Files.writeString(dest,"previous version");
        var unavailable=Files.writeString(root.resolve("missing.zst"),"signed but not hosted");
        var optional=manifest(exe,dest,unavailable,keys.getPrivate());
        try(var node=new Node(optional,bytes,UpdateFeed.EXE);var u=open(dest,keys.getPublic(),node)){
            install(u,dest,exe);
            check(node.offsets.contains(0),"missing optional patch uses signed full index");
        }
        Files.write(options,json(Map.of("shareInstalled",true)));
        var relay=UpdateFeed.configured(keys.getPublic(),options,null);
        try(var u=new DeviceUpdates(dest,root.resolve("windows.json"),hash(dest),NEW,keys.getPublic(),relay)){
            u.refresh();
            var ad=new HashMap<String,Object>();
            waitFor(()->{u.advertise(ad);return ad.containsKey("windowsRelease");});
            check(entry.release().equals(DeviceUpdates.Release.verify(ad.get("windowsRelease"),keys.getPublic())),"verified relay");
            check(Arrays.equals(u.binaryBlock(Map.of("digest",hash(dest),"offset",0L)),Arrays.copyOf(bytes,first)),"relay content");
            Path other=Files.createDirectory(root.resolve("second"));
            Path old=Files.writeString(other.resolve("portable.exe"),"old");
            try(var receiver=new DeviceUpdates(old,other.resolve("windows.json"),hash(old),CURRENT,keys.getPublic())){
                receiver.observe("online",ad.get("windowsRelease"),true);
                receiver.observe("offline",ad.get("windowsRelease"),true);
                receiver.confirm(hash(dest),null,(address,digest,offset)->{
                    if(address.equals("offline"))throw new IOException("offline");
                    return u.binaryBlock(Map.of("digest",digest,"offset",offset));
                });
                waitFor(()->!Boolean.TRUE.equals(receiver.view().get("busy")));
                check(receiver.verifiedRestart().equals(old)&&Files.mismatch(old,exe)==-1,"peer-only relay without web or signer");
            }
        }
        System.out.println("PublicUpdatesTest PASS configuration, signatures, selection, failover, corruption, restart/resume, non-range, peer and opt-in relay");
    }
    private static void real(Path root,KeyPair keys,String[] args)throws Exception{
        check(PortableDelta.bundled()!=null,"bundled codecs required");
        Path base=Path.of(args[0]).toRealPath(),exe=Path.of(args[1]).toRealPath(),patch=Path.of(args[2]).toRealPath();
        Path dest=Files.copy(base,root.resolve("staged.exe"));
        var key=keys.getPublic();
        byte[] data;
        if(args.length==5){
            data=Files.readAllBytes(Path.of(args[3]));
            key=KeyFactory.getInstance("RSA").generatePublic(
                    new java.security.spec.X509EncodedKeySpec(Files.readAllBytes(Path.of(args[4]))));
        }else data=manifest(exe,base,patch,keys.getPrivate());
        try(var node=new Node(data,Files.readAllBytes(patch),UpdateFeed.PATCH)){
            var parts=UpdateFeed.verify(data,key).patch().parts();
            int resume=(int)parts.get(parts.size()/2).offset();
            if(resume>0){
                node.cut=resume;
                try(var u=open(dest,key,node)){
                    u.confirm(hash(exe),null);
                    waitFor(()->!Boolean.TRUE.equals(u.view().get("busy")));
                    check(Files.mismatch(base,dest)==-1 && node.sent.get()==resume,"interrupted patch leaves original");
                }
                node.offsets.clear();node.cut=-1;
            }
            try(var u=open(dest,key,node)){install(u,dest,exe);}
            check(node.offsets.get(0)==resume,"correct patch resume offset");
            check(node.sent.get()==Files.size(patch),"only download patch");
            System.out.println("PASS exact update, resumed at "+resume+": "+node.sent+" bytes -> "+Files.size(dest)+" SHA256 "+hash(dest));
        }
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("web-update-").toRealPath();
        try{
            var generator=KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var keys=generator.generateKeyPair();
            if(args.length==0)synthetic(root,keys);
            else real(root,keys,args);
        }finally{
            try(var paths=Files.walk(root)){
                for(var path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
}
