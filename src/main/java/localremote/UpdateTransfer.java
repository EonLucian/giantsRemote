package localremote;

import java.io.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

/** A signed block list gives HTTP mirrors and account peers a common resumable byte layout. */
final class UpdateTransfer {
    private static final int GROUP=12*1024*1024;
    interface Open { InputStream get(long offset,int length,boolean probe)throws IOException; }
    record Source(String label,boolean peer,Open open) {}
    private record Sample(Source source,byte[] bytes) {}
    private final UpdateCache cache;
    private final UpdateFeed.Asset asset;
    private final List<Source> sources;
    private final BiConsumer<String,Long> progress;
    private final BitSet ready=new BitSet();
    private long completed;

    UpdateTransfer(Path root, UpdateFeed.Asset asset,List<Source> sources,BiConsumer<String,Long> progress){
        this.asset=asset;
        this.sources=new ArrayList<>(sources);
        this.progress=progress;
        this.cache=new UpdateCache(root,asset.digest());
    }
    static Source web(String label,URI url,long total){
        return new Source(label,false,(offset,length,probe)->{
            long last=offset+length-1;
            var c=UpdateFeed.request(url,"bytes="+offset+"-"+last,probe?4500:9000);
            try{
                long size=c.getContentLengthLong();
                if(c.getResponseCode()==206){
                    String expected="bytes "+offset+"-"+last+"/"+total;
                    if(!expected.equalsIgnoreCase(c.getHeaderField("Content-Range")) || (size!=-1&&size!=length))
                        throw new IOException("Unexpected update range");
                }else{
                    // A non-range server is useful only as a last resort. Do not count a
                    // replay from byte zero as a fast response to a resume probe.
                    if(probe || size!=total)throw new IOException("Ranges unavailable");
                }
                var in=c.getInputStream();
                if(c.getResponseCode()==200){
                    in.skipNBytes(offset);
                    return new Whole(in,c);
                }
                return new FilterInputStream(in) {
                    public void close() throws IOException {
                        try{super.close();}finally{c.disconnect();}
                    }
                };
            }catch(IOException failure){c.disconnect();throw failure;}
        });
    }
    private static final class Whole extends FilterInputStream {
        final java.net.HttpURLConnection connection;
        Whole(InputStream in,java.net.HttpURLConnection connection){super(in);this.connection=connection;}
        public void close()throws IOException{try{super.close();}finally{connection.disconnect();}}
    }
    static Source peer(String peer,String digest,UpdateBlocks.Fetch fetch) {
        return new Source("同账号设备",true,(pos,length,probe)->{
            byte[] bytes=fetch.read(peer,digest,pos);
            if(bytes.length!=length)throw new IOException();
            return new ByteArrayInputStream(bytes);
        });
    }
    private static void checkStop()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
    }
    private void store(FileChannel out,int i,byte[] bytes,String label,boolean save)throws IOException{
        checkStop();
        if(ready.get(i))return;
        var part=asset.parts().get(i);
        if(save)cache.keep(part,bytes);
        out.position(part.offset());
        var buffer=ByteBuffer.wrap(bytes);
        while(buffer.hasRemaining())if(out.write(buffer)<=0)throw new IOException();
        completed+=bytes.length;
        ready.set(i);
        progress.accept(label,completed);
    }
    private void reuse(Path base,FileChannel out)throws IOException{
        Map<String,UpdateBlocks.Part> local=new HashMap<>();
        if(base!=null)for(var part:UpdateBlocks.scan(base))local.put(part.hash(),part);
        try(var in=base==null?null:FileChannel.open(base,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            for(int i=0;i<asset.parts().size();i++){
                checkStop();
                var part=asset.parts().get(i);
                var old=local.get(part.hash());
                if(old!=null && old.length()==part.length()){
                    byte[] bytes=new byte[old.length()];
                    var buf=ByteBuffer.wrap(bytes);
                    in.position(old.offset());
                    while(buf.hasRemaining())if(in.read(buf)<=0)throw new IOException();
                    UpdateCache.verify(bytes,part);
                    store(out,i,bytes,"复用本机数据",false);
                }else{
                    var bytes=cache.cached(part);
                    if(bytes!=null)store(out,i,bytes,"恢复已下载数据",false);
                }
            }
        }
    }

    // Race the first missing data block, not DNS, HEAD or a third-party speed test.
    // Only the winning verified response reaches disk. The other sources remain fallbacks.
    private Sample fastest(UpdateBlocks.Part part)throws IOException{
        if(sources.size()<2)return null;
        progress.accept("正在选择下载源",completed);
        var pool=Executors.newFixedThreadPool(Math.min(6,sources.size()),WorkerBridge.daemon("update-probe"));
        var race=new ExecutorCompletionService<Sample>(pool);
        try{
            for(var s:sources)race.submit(()->{
                try(var stream=s.open().get(part.offset(),part.length(),true)){
                    byte[] data=stream.readNBytes(part.length());
                    UpdateCache.verify(data,part);
                    return new Sample(s,data);
                }
            });
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(9);
            for(int i=0;i<sources.size();i++){
                var f=race.poll(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
                if(f==null)break;
                try{return f.get();}catch(ExecutionException failed){ /* Ignore invalid samples. */ }
            }
            return null;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        finally{pool.shutdownNow();}
    }
    private record Block(int index,byte[] bytes) {}
    // Account protocol supports one block per authenticated request. Keep at most
    // four responses in flight and commit checked blocks on the transfer thread.
    private void fromPeer(FileChannel out,Source source,int index)throws IOException{
        var pool=Executors.newFixedThreadPool(4,WorkerBridge.daemon("update-block"));
        var queue=new ExecutorCompletionService<Block>(pool);
        try{
            int pending=0;
            while(index<asset.parts().size() || pending>0){
                checkStop();
                while(index<asset.parts().size() && pending<4){
                    int i=index;
                    var p=asset.parts().get(i);
                    queue.submit(()->{
                        try(var stream=source.open().get(p.offset(),p.length(),false)){
                            byte[] bytes=stream.readNBytes(p.length());
                            UpdateCache.verify(bytes,p);
                            return new Block(i,bytes);
                        }
                    });
                    pending++;
                    index=ready.nextClearBit(i+1);
                }
                var block=queue.take().get();
                pending--;
                store(out,block.index(),block.bytes(),source.label(),true);
            }
        }catch(InterruptedException stopped){
            Thread.currentThread().interrupt();throw new InterruptedIOException();
        }catch(ExecutionException failed){throw new IOException("Peer transfer failed",failed.getCause());}
        finally{pool.shutdownNow();}
    }
    private void fromWeb(FileChannel out,Source source,int index)throws IOException{
        var parts=asset.parts();
        var start=parts.get(index);
        int length=start.length(),end=index+1;
        while(end<parts.size() && !ready.get(end) && length+parts.get(end).length()<=GROUP)
            length+=parts.get(end++).length();
        try(var in=source.open().get(start.offset(),length,false)){
            if(in instanceof Whole)end=parts.size();
            for(int i=index;i<end;i++){
                checkStop();
                var part=parts.get(i);
                byte[] bytes=in.readNBytes(part.length());
                UpdateCache.verify(bytes,part);
                store(out,i,bytes,source.label(),true);
            }
        }
    }
    void download(Path base,Path stage)throws IOException{
        cache.prepare();
        var parts=asset.parts();
        try(var out=FileChannel.open(stage,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS)){
            reuse(base,out);
            int index=ready.nextClearBit(0);
            if(index<parts.size()){
                var sample=fastest(parts.get(index));
                if(sample!=null){
                    sources.remove(sample.source());
                    sources.add(0,sample.source());
                    store(out,index,sample.bytes(),sample.source().label(),true);
                }
            }
            int failures=0;
            while((index=ready.nextClearBit(index))<parts.size()){
                checkStop();
                if(sources.isEmpty() || failures>=2*sources.size())throw new IOException("No working download source");
                var source=sources.get(0);
                long before=completed;
                progress.accept(source.label(),completed);
                try{
                    if(source.peer())fromPeer(out,source,index);
                    else fromWeb(out,source,index);
                    failures=0;
                }catch(FileNotFoundException missing){
                    sources.remove(0);
                    if(sources.isEmpty())throw missing;
                    failures=0;
                }catch(IOException failed){
                    checkStop();
                    failures=completed==before?failures+1:0;
                    sources.add(sources.remove(0));
                    if(failures==sources.size())try{Thread.sleep(250);}
                    catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
                }
            }
        }
        if(completed!=asset.length() || !SunshineManagedProfile.digest(stage).equals(asset.digest()))
            throw new IOException("Invalid assembled download");
    }
}
