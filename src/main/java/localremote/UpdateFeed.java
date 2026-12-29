package localremote;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** Signed Windows release catalogue. The publisher signs byte identities, never server-supplied URLs. */
final class UpdateFeed {
    static final String FILE="giantsRemote-update.json", EXE="giantsRemote-Windows-x64.exe",
            PATCH="giantsRemote-Windows-x64.zst";
    static final String DOMAIN="giantsRemote-web-v1\n";
    static final int LIMIT=768*1024;
    static final URI GITHUB=URI.create("https://github.com/EonLucian/giantsRemote/releases/download/");
    static final URI API=URI.create("https://api.github.com/repos/EonLucian/giantsRemote/releases?per_page=5");
    private static final Set<String> CDN=Set.of("release-assets.githubusercontent.com","objects.githubusercontent.com");
    record Asset(long length,String digest,List<UpdateBlocks.Part> parts) {}
    record Entry(String tag,DeviceUpdates.Release release,Asset full,String base,Asset patch) {}
    record Origin(String label,URI root,URI catalogue) {
        URI asset(String tag,String file){return root.resolve(tag+"/"+file);}
    }
    private final List<Origin> origins;
    private final PublicKey key;
    final boolean shareInstalled;
    UpdateFeed(PublicKey key,List<Origin> sources) {this(key,sources,false);}
    private UpdateFeed(PublicKey key,List<Origin> sources,boolean shareInstalled) {
        this.key=key;origins=List.copyOf(sources);this.shareInstalled=shareInstalled;
    }
    List<UpdateTransfer.Source> sources(Entry entry,String name,long length){
        // A signed catalogue from any origin pins the bytes and the tag for all of them.
        // An unavailable API or a lagging mirror index need not disable a working data URL.
        return origins.stream().map(s->UpdateTransfer.web(s.label(),s.asset(entry.tag(),name),length)).toList();
    }

    static URI mirror(String url) {
        var uri=URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getRawUserInfo()!=null
                || uri.getRawQuery()!=null || uri.getRawFragment()!=null || !uri.normalize().equals(uri)
                || !uri.getRawPath().matches("[A-Za-z0-9/._~-]*") || url.length()>512
                || Arrays.asList(uri.getRawPath().split("/")).contains("..") || uri.getPort()>65535 || uri.getPort()==0)
            throw new IllegalArgumentException("Invalid mirror root");
        return url.endsWith("/")?uri:URI.create(url+"/");
    }
    static UpdateFeed configured(PublicKey key, Path settings, Object defaults) {
        var sources=new ArrayList<Origin>();
        sources.add(new Origin("GitHub",GITHUB,API));
        Object values=defaults;
        boolean share=false;
        try {
            if (Files.isRegularFile(settings,LinkOption.NOFOLLOW_LINKS) && Files.size(settings)<=4096
                    && settings.toRealPath().equals(settings)){
                var config=Json.object(Files.readString(settings));
                if(config.containsKey("mirrors"))values=config.get("mirrors");
                // Sharing must be enabled on this particular device. A build or
                // a remote manifest can never turn it on for the user.
                share=Boolean.TRUE.equals(config.get("shareInstalled"));
            }
        } catch (IOException|IllegalArgumentException ignored) {}
        if(values instanceof List<?> list) for(Object item:list) {
            if(sources.size()>=4)break;
            if(item instanceof String url)try{
                URI root=mirror(url);
                if(sources.stream().noneMatch(s->s.root().equals(root)))
                    sources.add(new Origin("镜像 "+sources.size(),root,root.resolve(FILE)));
            }catch(IllegalArgumentException invalid){ /* Ignore individual invalid mirrors. */ }
        }
        return new UpdateFeed(key,sources,share);
    }
    static boolean validTag(String name) {
        return name!=null && name.matches("v[0-9][a-zA-Z0-9._-]{0,62}");
    }
    static Entry verify(byte[] encoded,PublicKey key)throws IOException {
        if(encoded.length>LIMIT)throw new IOException("Large update metadata");
        try{
            var envelope=Json.object(new String(encoded,StandardCharsets.UTF_8));
            byte[] data=Base64.getDecoder().decode((String)envelope.get("data"));
            var sig=Signature.getInstance("SHA256withRSA");
            sig.initVerify(key);
            sig.update(DOMAIN.getBytes(StandardCharsets.US_ASCII));
            sig.update(data);
            if(!sig.verify(Base64.getDecoder().decode((String)envelope.get("signature"))))
                throw new IOException("Invalid catalogue signature");
            var body=Json.object(new String(data,StandardCharsets.UTF_8));
            var tag=(String)body.get("tag");
            var release=DeviceUpdates.Release.verify(body,key);
            if(!validTag(tag)||release==null)throw new IOException("Invalid release");
            var full=new Asset(release.length(),release.digest(),blocks(body,release.length()));
            Asset patch=null;
            String base=null;
            if(body.get("patch") instanceof Map<?,?> p){
                long size=(Long)p.get("length");
                String digest=(String)p.get("digest");
                base=(String)p.get("from");
                if(size<=0 || size>=release.length() || size>64L*1024*1024
                        || !base.matches("[a-f0-9]{64}") || !digest.matches("[a-f0-9]{64}"))
                    throw new IOException("Invalid patch metadata");
                patch=new Asset(size,digest,blocks(p,size));
            }
            return new Entry(tag,release,full,base,patch);
        }catch(GeneralSecurityException|RuntimeException e){throw new IOException("Invalid update metadata",e);}
    }
    private static List<UpdateBlocks.Part> blocks(Map<?,?> input,long length)throws IOException {
        return UpdateBlocks.parse(Base64.getDecoder().decode((String)input.get("blocks")),length);
    }

    /** Requests are anonymous. Only GitHub may redirect across hosts, to its release CDN. */
    static HttpURLConnection request(URI uri,String range,int readTimeout)throws IOException {
        URI origin=uri;
        boolean github="github.com".equals(uri.getHost());
        for(int i=0;i<4;i++){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            var conn=(HttpURLConnection)uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(readTimeout);
            conn.setRequestProperty("User-Agent","giantsRemote-update/1");
            conn.setRequestProperty("Accept-Encoding","identity");
            if(range!=null)conn.setRequestProperty("Range",range);
            try{
                int status=conn.getResponseCode();
                if(status==200 || status==206){
                    String encoding=conn.getContentEncoding();
                    if(encoding!=null && !"identity".equalsIgnoreCase(encoding))throw new IOException();
                    return conn;
                }
                String location=conn.getHeaderField("Location");
                if(status==404 || status==410)throw new FileNotFoundException("Missing update asset");
                if(!List.of(301,302,303,307,308).contains(status)||location==null)
                    throw new IOException("Update server HTTP "+status);
                URI next=uri.resolve(location);
                if(!"https".equalsIgnoreCase(next.getScheme())||next.getHost()==null||next.getUserInfo()!=null
                        || !(origin.getRawAuthority().equalsIgnoreCase(next.getRawAuthority())
                        || github && CDN.contains(next.getHost()) && (next.getPort()==-1||next.getPort()==443)))
                    throw new IOException("Unexpected update redirect");
                uri=next;
            }catch(FileNotFoundException missing){conn.disconnect();throw missing;}
            catch(IOException|RuntimeException e){conn.disconnect();throw new IOException("Update request failed",e);}
            conn.disconnect();
        }
        throw new IOException("Too many redirects");
    }
    private static byte[] get(URI url)throws IOException{
        var c=request(url,null,5000);
        try(var in=c.getInputStream()){
            if(c.getResponseCode()!=200 || c.getContentLengthLong()>LIMIT)throw new IOException();
            byte[] data=in.readNBytes(LIMIT+1);
            if(data.length>LIMIT)throw new IOException();
            return data;
        }finally{c.disconnect();}
    }
    private Entry locate(Origin endpoint)throws IOException{
        byte[] raw=get(endpoint.catalogue());
        if (!endpoint.catalogue().equals(API))return verify(raw,key);
        // /releases/latest omits preview releases. Never trust download URLs from the API.
        if(Json.parse(new String(raw,StandardCharsets.UTF_8)) instanceof List<?> releases) {
            for(Object value:releases){
                if(!(value instanceof Map<?,?> info) || Boolean.TRUE.equals(info.get("draft"))
                        || !(info.get("tag_name") instanceof String tag) || !validTag(tag)
                        || !(info.get("assets") instanceof List<?> assets)
                        || assets.stream().noneMatch(a->a instanceof Map<?,?> f&&FILE.equals(f.get("name"))))continue;
                Entry entry=verify(get(endpoint.asset(tag,FILE)),key);
                if(!tag.equals(entry.tag()))throw new IOException("Stale catalogue");
                return entry;
            }
        }
        return null;
    }
    record Search(List<Entry> entries,boolean reached) {}
    Search discover() {
        var pool=Executors.newFixedThreadPool(origins.size(),WorkerBridge.daemon("release-check"));
        var results=new ExecutorCompletionService<Entry>(pool);
        try{
            for(var s:origins)results.submit(()->locate(s));
            var found=new ArrayList<Entry>();
            boolean reached=false;
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(16);
            for(int i=0;i<origins.size();i++){
                try{
                    var f=results.poll(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
                    if(f==null)break;
                    Entry result=f.get();
                    reached=true;
                    if(result!=null)found.add(result);
                } catch(ExecutionException unavailable){ /* Unreachable, stale or untrusted source. */ }
            }
            found.sort(Comparator.comparing((Entry s)->s.release().version()).reversed());
            return new Search(List.copyOf(found),reached);
        }catch(InterruptedException stop){Thread.currentThread().interrupt();return new Search(List.of(),false);}
        finally{pool.shutdownNow();}
    }
}
