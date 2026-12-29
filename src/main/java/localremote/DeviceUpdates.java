package localremote;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Local releases, authenticated peers and an opt-in check of signed public releases.
 * Discovery never installs a file. Only an explicit confirmation starts a transfer. */
final class DeviceUpdates implements AutoCloseable {
    static final int BLOCK=256*1024;
    record Release(String version,long length,String digest,String signature) {
        byte[] body() {
            return ("giantsRemote-windows-x64-v1|"+version+"|"+length+"|"+digest).getBytes(StandardCharsets.US_ASCII);
        }
        Map<String,Object> json(){return Map.of("version",version,"length",length,"digest",digest,"signature",signature);}
        String label(){return version.substring(0,4)+"."+version.substring(4,6)+"."+version.substring(6,8)+" · "
                +version.substring(8,10)+":"+version.substring(10,12)+":"+version.substring(12)+" UTC";}
        static Release verify(Object raw,PublicKey key) {
            if (!(raw instanceof Map<?,?> map) || !(map.get("version") instanceof String version)
                    || !version.matches("[0-9]{14}") || !(map.get("length") instanceof Long length)
                    || length<1 || length>512L*1024*1024 || !(map.get("digest") instanceof String hash)
                    || !hash.matches("[a-f0-9]{64}") || !(map.get("signature") instanceof String sig) || sig.length()>1024) return null;
            try {
                var release=new Release(version,length,hash,sig);
                var verifier=Signature.getInstance("SHA256withRSA");
                verifier.initVerify(key);
                verifier.update(release.body());
                return verifier.verify(Base64.getDecoder().decode(sig))?release:null;
            } catch(GeneralSecurityException|IllegalArgumentException invalid){return null;}
        }
    }
    private record Offer(Release release,String remote,long seen,boolean delta) {}
    private final Path portable, publication;
    private final String original,current;
    private final PublicKey key;
    private final UpdateFeed web;
    private final Map<String,Offer> peers=new LinkedHashMap<>();
    private List<UpdateFeed.Entry> online=List.of();
    private long checkedAt;
    private boolean checkingWeb, reachedWeb;
    private volatile String transfer="";
    private final java.util.concurrent.ExecutorService discovery=
            java.util.concurrent.Executors.newSingleThreadExecutor(WorkerBridge.daemon("public-updates"));
    private Offer offer;
    private long nextPoll;
    private record Package(Release release,Path path,List<UpdateBlocks.Part> parts) {
        static Package inspect(Release release,Path path) throws IOException {
            return new Package(release,path,UpdateBlocks.scan(path));
        }
    }
    private volatile Package published;
    private long checkingUntil;
    private boolean refreshing;
    private boolean invalidPublication;
    private volatile boolean closed,installed;
    private boolean downloading;
    private volatile int percent;
    private String message="";
    private final java.util.concurrent.ExecutorService worker=
            java.util.concurrent.Executors.newSingleThreadExecutor(WorkerBridge.daemon("device-update"));

    DeviceUpdates(Path portable,Path publication,String original,String current,PublicKey key) {
        this(portable,publication,original,current,key,null);
    }
    DeviceUpdates(Path portable,Path publication,String original,String current,PublicKey key,UpdateFeed web) {
        this.portable=portable;this.publication=publication;this.original=original;this.current=current;this.key=key;
        this.web=web;
    }
    static DeviceUpdates load() {
        try(var config=DeviceUpdates.class.getResourceAsStream("/windows-update.json")) {
            if(config==null)return null;
            var metadata=Json.object(new String(config.readAllBytes(),StandardCharsets.UTF_8));
            String version=(String)metadata.get("version");
            var key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(
                    Base64.getDecoder().decode((String)metadata.get("key"))));
            var path=Path.of(System.getenv("GIANTSREMOTE_PORTABLE"));
            String hash=System.getenv("GIANTSREMOTE_ORIGINAL");
            if(!version.matches("[0-9]{14}")||!hash.matches("[a-f0-9]{64}")||!path.isAbsolute()
                    ||path.toString().startsWith("\\\\")||!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe")
                    ||!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||!path.toRealPath().equals(path))return null;
            Path root=Path.of(System.getenv("LOCALAPPDATA"),"JavaRemote","updates");
            return new DeviceUpdates(path,root.resolve("windows.json"),hash,version,key,
                    UpdateFeed.configured(key,root.resolve("mirrors.json"),metadata.get("mirrors")));
        } catch(Exception unavailable){return null;}
    }
    private Release readManifest(Path path)throws IOException {
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)>4096)return null;
        return Release.verify(Json.object(Files.readString(path)),key);
    }
    private static boolean matches(Path path,Release entry)throws IOException {
        return Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&path.toRealPath().equals(path)
                &&Files.size(path)==entry.length()&&SunshineManagedProfile.digest(path).equals(entry.digest());
    }
    synchronized void checkNow(){
        if(closed || downloading || installed || checkingWeb)return;
        checkingUntil=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
        nextPoll=0;
        message="";
        refresh();
        if(web!=null){
            checkingWeb=true;
            discovery.execute(()->{
                var result=web.discover();
                synchronized(this){
                    checkingWeb=false;
                    if(closed || installed)return;
                    reachedWeb=result.reached();
                    if(reachedWeb || checkedAt==0){
                        online=result.entries();
                        checkedAt=System.nanoTime();
                    }
                }
            });
        }
    }
    synchronized void refresh() {
        long now=System.nanoTime();
        if(closed||refreshing||downloading||now-nextPoll<0&&nextPoll!=0)return;
        nextPoll=now+TimeUnit.SECONDS.toNanos(10);
        refreshing=true;
        worker.execute(()->{
            Package found=null;
            boolean present=Files.exists(publication,LinkOption.NOFOLLOW_LINKS);
            try {
                var entry=readManifest(publication);
                var last=published;
                if(!present && web!=null && web.shareInstalled && !installed){
                    // Relay only this running, previously installed and verified release.
                    // Never offer a manually copied file or require a signing key on a relay.
                    var receipt=readManifest(receipt());
                    if(receipt!=null && current.equals(receipt.version()) && original.equals(receipt.digest())){
                        if(last!=null && last.release().equals(receipt) && last.path().equals(portable))found=last;
                        else if(matches(portable,receipt))found=Package.inspect(receipt,portable);
                    }
                }else if(entry!=null){
                    // The publisher may have started another copy of the portable
                    // app. A build stages its signed bytes independently of that copy.
                    var cache=publication.resolveSibling("windows.payload");
                    if(last!=null && last.release().equals(entry) && Files.isRegularFile(last.path(),LinkOption.NOFOLLOW_LINKS)
                            && Files.size(last.path())==entry.length())found=last;
                    else if(matches(cache,entry))found=Package.inspect(entry,cache);
                    else if(matches(portable,entry))found=Package.inspect(entry,portable);
                }
            }catch(Exception unavailable){ /* A malformed manifest is never a source. */ }
            synchronized(this){
                refreshing=false;
                if(closed)return;
                published=found;
                invalidPublication=present&&found==null;
                if(offer!=null && offer.remote()==null && found==null)offer=null;
                if(found!=null && !installed)consider(null,found.release(),false);
            }
        });
    }
    void advertise(Map<String,Object> envelope) {
        var source=published;
        if(!closed && source!=null) {
            envelope.put("windowsRelease",source.release().json());
            // Outside the signed v1 descriptor, inside the authenticated peer envelope.
            envelope.put("windowsDelta",1);
        }
    }
    void observe(String remote,Object raw) { observe(remote,raw,false); }
    synchronized void observe(String remote,Object raw,boolean delta) {
        if(closed||installed||raw==null||remote==null||remote.isBlank())return;
        var release=Release.verify(raw,key);
        if(release==null)return;
        if(delta && release.version().compareTo(current)>0){
            if(peers.size()>=8&&!peers.containsKey(remote))peers.remove(peers.keySet().iterator().next());
            peers.put(remote,new Offer(release,remote,System.nanoTime(),true));
        }else peers.remove(remote);
        consider(remote,release,delta);
    }
    private void consider(String remote,Release release,boolean delta){
        long now=System.nanoTime();
        if(remote!=null && offer!=null && offer.remote()==null && offer.release().equals(release))return;
        if(release!=null && release.version().compareTo(current)>0 && (offer==null
                ||now-offer.seen()>TimeUnit.SECONDS.toNanos(30)||release.version().compareTo(offer.release().version())>=0)){
            if(offer==null||!release.equals(offer.release()))message="";
            offer=new Offer(release,remote,now,delta);
        }
    }
    byte[] binaryBlock(Map<String,Object> request)throws IOException {
        var source=published;
        if(closed||source==null||!source.release().digest().equals(request.get("digest"))||
                !(request.get("offset") instanceof Long offset))throw new IOException("更新已失效。");
        if(offset==-1)return UpdateBlocks.encode(source.parts());
        return UpdateBlocks.read(source.path(),source.release().length(),source.parts(),offset);
    }
    Map<String,Object> chunk(Map<String,Object> request)throws IOException{
        var source=published;
        if(source==null)return Map.of();
        var release=source.release();
        if(closed||!release.digest().equals(request.get("digest"))||
                !(request.get("offset") instanceof Long pos)||pos<0||pos>=release.length()||pos%BLOCK!=0)return Map.of();
        byte[] data=new byte[(int)Math.min(BLOCK,release.length()-pos)];
        try(var input=FileChannel.open(source.path(),StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            if(input.size()!=release.length())return Map.of();
            input.position(pos);
            ByteBuffer block=ByteBuffer.wrap(data);
            while(block.hasRemaining())if(input.read(block)<0)return Map.of();
        }
        return Map.of("block",Base64.getEncoder().encodeToString(data));
    }
    private Offer bestOffer(){
        long now=System.nanoTime();
        if(offer!=null && now-offer.seen()>TimeUnit.SECONDS.toNanos(30))offer=null;
        peers.values().removeIf(p->now-p.seen()>TimeUnit.SECONDS.toNanos(30));
        if(online.isEmpty() || now-checkedAt>TimeUnit.MINUTES.toNanos(30))return offer;
        var newest=online.get(0).release();
        if(newest.version().compareTo(current)<=0 ||
                offer!=null && newest.version().compareTo(offer.release().version())<=0)return offer;
        // Empty address identifies a web-only offer and is never sent to a peer.
        return new Offer(newest,"",checkedAt,true);
    }
    private UpdateFeed.Entry catalogue(Release release){
        if(System.nanoTime()-checkedAt>TimeUnit.MINUTES.toNanos(30))return null;
        return online.stream().filter(s->s.release().equals(release))
                .min(Comparator.comparing(s->!original.equals(s.base()))).orElse(null);
    }
    private String summary(Offer item){
        var entry=catalogue(item.release());
        if(entry!=null && original.equals(entry.base()) && item.remote()!=null)
            return String.format(Locale.ROOT,"签名已验证 · 差分包 %.2f MB，完整包 %.2f MB",
                    entry.patch().length()/1e6,item.release().length()/1e6);
        return String.format(Locale.ROOT,"签名已验证 · 完整包 %.2f MB",item.release().length()/1e6);
    }
    synchronized Map<String,Object> view() {
        var offer=bestOffer();
        var state=new HashMap<String,Object>();
        state.put("current",new Release(current,0,"","").label());
        state.put("busy",downloading);state.put("installed",installed);state.put("percent",percent);
        boolean checking=!installed&&!downloading&&offer==null&&(checkingWeb||System.nanoTime()-checkingUntil<0);
        state.put("checking",checking);
        state.put("local",offer!=null && offer.remote()==null);
        state.put("delta",offer!=null && offer.delta());
        if(offer!=null&&!installed) {
            state.put("digest",offer.release().digest());state.put("version",offer.release().label());
        }
        state.put("message",downloading?transfer+" · "+percent+"%":!message.isEmpty()?message:
                checking?"正在检查本机、同账号设备和公开更新源…":
                offer==null&&invalidPublication?"发布包缺失或签名不匹配，请检查发布文件。":
                offer==null&&published!=null&&published.release().version().equals(current)?"已是最新发布版本。本机可向同账号设备提供更新。":
                offer==null&&checkedAt!=0?(reachedWeb?"没有发现可用的新版签名包。":"公开更新源暂不可用，请稍后重试或连接同账号发布设备。"):
                offer==null?"暂未发现更新。请确认发布电脑已打开 giantsRemote 并连接 Tailscale。":
                summary(offer));
        return state;
    }

    interface Fetch { String block(String remote,String digest,long offset)throws IOException; }
    void confirm(String digest,Fetch fetch)throws IOException { confirm(digest,fetch,null); }
    synchronized void confirm(String digest,Fetch fetch,UpdateBlocks.Fetch binary)throws IOException {
        var pending=bestOffer();
        if(closed||installed||downloading||pending==null||!pending.release().digest().equals(digest))
            throw new IOException("更新信息已变化，请重新确认。");
        var entry=catalogue(pending.release());
        var addresses=peers.values().stream().filter(p->p.release().equals(pending.release())).map(Offer::remote).toList();
        downloading=true;percent=0;transfer="正在准备更新";
        worker.execute(()->{
            boolean done=false;
            try {download(pending,fetch,binary,entry,addresses);done=true;}
            catch(Exception ignored){ /* Never send paths or details from the file system to the UI. */ }
            finally { synchronized(this) {
                downloading=false;
                message=done?"新版已就绪，重启后生效。":
                        "更新未完成。请检查网络和文件权限后重试，可复用已校验的数据。";
            }}
        });
    }
    private Path receipt(){return publication.resolveSibling("installed.json");}
    private void saveReceipt(Release release)throws IOException{
        Files.createDirectories(publication.getParent());
        Path temp=Files.createTempFile(publication.getParent(),"receipt-",".tmp");
        try{
            Files.writeString(temp,Json.stringify(release.json()),StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            Files.move(temp,receipt(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        }finally{Files.deleteIfExists(temp);}
    }
    // Only relaunch the original portable path, never a path supplied by a peer.
    Path verifiedRestart()throws IOException{
        var release=readManifest(receipt());
        if(release==null || release.version().compareTo(current)<=0 || !matches(portable,release))
            throw new IOException("更新文件未通过校验，已取消重启。");
        return portable;
    }
    private void download(Offer pending,Fetch fetch,UpdateBlocks.Fetch binary,
                          UpdateFeed.Entry entry,List<String> addresses)throws IOException{
        var release=pending.release();
        // A build may have already replaced the launcher while this version
        // is still running. Confirming it needs no fetch and no second write.
        if(matches(portable,release)){
            synchronized(this){
                if(closed)throw new IOException();
                saveReceipt(release);
                installed=true;percent=100;
            }
            return;
        }
        var source=published;
        boolean local=pending.remote()==null;
        if(local&&(source==null||!source.release().equals(release)))throw new IOException();
        UpdateFeed.Asset full=entry==null?null:entry.full();
        Path stage=Files.createTempFile(portable.getParent(),".giantsRemote-",".part");
        try{
            if(local){
                transfer="正在校验本机文件";
                try(var in=Files.newInputStream(source.path(),LinkOption.NOFOLLOW_LINKS);
                    var out=Files.newOutputStream(stage,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                    if(in.transferTo(out)!=release.length())throw new IOException();
                }
            } else if(entry!=null || pending.delta() && binary!=null) {
                if(entry==null){
                    transfer="正在获取同账号设备的分块信息";
                    full=UpdateBlocks.peerIndex(release,addresses,binary);
                }
                if(entry==null || !tryPatch(stage,entry,!addresses.isEmpty() && binary!=null))
                    downloadBlocks(stage,entry,full,addresses,binary);
            } else try(var out=Files.newOutputStream(stage,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                transfer="同账号设备 · 下载完整包";
                for(long pos=0;pos<release.length();pos+=BLOCK){
                    if(closed||Thread.currentThread().isInterrupted())throw new IOException();
                    var data=Base64.getDecoder().decode(fetch.block(pending.remote(),release.digest(),pos));
                    if(data.length!=Math.min(BLOCK,release.length()-pos))throw new IOException();
                    out.write(data);percent=(int)((pos+data.length)*99/release.length());
                }
            }
            // A scanner or the launcher may briefly hold the EXE without
            // delete sharing. Retry only access-denied atomic replacements,
            // rechecking both versions without blocking the UI during waits.
            for(int attempt=0;;attempt++) {
                if(closed || !matches(stage,release) || !SunshineManagedProfile.digest(portable).equals(original))
                    throw new IOException();
                try {
                    synchronized(this) {
                        if(closed||!portable.toRealPath().equals(portable))throw new IOException();
                        saveReceipt(release);
                        Files.move(stage,portable,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
                        if(published!=null && portable.equals(published.path()))published=null;
                        installed=true;percent=100;
                    }
                    break;
                } catch(AccessDeniedException locked) {
                    if(attempt>=4)throw locked;
                    try {Thread.sleep(80L<<attempt);}
                    catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException();}
                }
            }
            if(full!=null)new UpdateCache(cache(),release.digest()).clear(full.parts());
            if(entry!=null && entry.patch()!=null)
                new UpdateCache(cache(),entry.patch().digest()).clear(entry.patch().parts());
        }finally{Files.deleteIfExists(stage);}
    }
    private Path cache(){return publication.resolveSibling("downloads");}

    private boolean tryPatch(Path stage,UpdateFeed.Entry entry,boolean hasPeer)throws IOException{
        var patch=entry.patch();
        if(patch==null || !original.equals(entry.base()) || !original.equals(SunshineManagedProfile.digest(portable)))
            return false;
        var codec=PortableDelta.bundled();
        if(codec==null)return false;
        var candidates=web.sources(entry,UpdateFeed.PATCH,patch.length());
        var download=new UpdateTransfer(cache(),patch,candidates,(name,n)->{
            transfer=name+" · 增量更新";percent=(int)(n*90/patch.length());
        });
        Path diff=Files.createTempFile(stage.getParent(),".giantsRemote-",".delta");
        try{
            try {
                download.download(null,diff);
            } catch(java.io.FileNotFoundException absent) {
                return false;
            } catch(IOException outage) {
                // Keep partial patches on network loss. A matching peer is an independent fallback.
                if(!hasPeer || closed || Thread.currentThread().isInterrupted())throw outage;
                return false;
            }
            transfer="正在还原并验证新版";
            try {
                codec.apply(portable,diff,stage);
                return matches(stage,entry.release());
            }catch(IOException|LinkageError incompatible){
                if(closed || Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                return false;
            }
        }finally{Files.deleteIfExists(diff);}
    }
    private void downloadBlocks(Path stage,UpdateFeed.Entry entry,UpdateFeed.Asset full,List<String> addresses,
                                UpdateBlocks.Fetch binary)throws IOException{
        if(closed)throw new java.io.InterruptedIOException();
        var candidates=new ArrayList<UpdateTransfer.Source>();
        if(entry!=null)candidates.addAll(web.sources(entry,UpdateFeed.EXE,full.length()));
        if(binary!=null)for(String address:addresses)
            candidates.add(UpdateTransfer.peer(address,full.digest(),binary));
        var download=new UpdateTransfer(cache(),full,candidates,(name,n)->{
            percent=(int)(n*99/full.length());transfer=name+" · 分块更新";
        });
        download.download(portable,stage);
    }
    @Override public synchronized void close(){
        closed=true;offer=null;published=null;worker.shutdownNow();discovery.shutdownNow();
    }
}
