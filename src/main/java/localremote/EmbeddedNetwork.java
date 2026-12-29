package localremote;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** One app-owned netstack. The control pipe is never served on a network port. */
final class EmbeddedNetwork implements AutoCloseable {
    private final Path executable,root,marker;
    private volatile Process child;
    private volatile TailIdentity state=TailIdentity.offline(TailscaleStatus.State.STOPPED);
    private volatile long lastRead;
    private String token="",lastConfig="";
    private long retryAt,interactiveUntil;
    private boolean enabled,closed;
    private static long now(){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());}
    EmbeddedNetwork(Path app,Path storage){
        executable=app.resolve("Network/giantsRemoteNetwork.exe");
        root=storage;
        marker=root.resolve("network-node-v2.txt");
        enabled=Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS);
    }
    boolean enabled(){return enabled;}
    boolean waitingForLogin(){return now()<interactiveUntil;}
    boolean browserRequested(){return browserRequested;}
    private boolean browserRequested;
    String token(){return token;}
    TailIdentity current(){
        var p=child;
        if(p!=null&&p.isAlive()&&now()-lastRead<16000)return state;
        return TailIdentity.offline(enabled?TailscaleStatus.State.UNKNOWN:TailscaleStatus.State.STOPPED);
    }
    static String alias(String ip){
        if(!AccountDevices.tailscale(ip))throw new IllegalArgumentException();
        return "127"+ip.substring(3);
    }
    void tick(boolean interactive)throws IOException{
        if(closed)return;
        if(interactive){enabled=true;interactiveUntil=now()+45000;retryAt=0;browserRequested=false;}
        if(!enabled)return;
        if(child!=null && (!child.isAlive()||now()-lastRead>=16000)){
            stop(false);retryAt=now()+3000;
        }
        if(child==null&&now()>=retryAt){
            retryAt=now()+15000;
            start();
        }
        var latest=current();
        if(!latest.account().isEmpty()){interactiveUntil=0;browserRequested=false;}
        if(!latest.login().isEmpty()&&now()<interactiveUntil){
            interactiveUntil=0;
            if(!TailscaleLink.SystemActions.openLogin(latest.login()))throw new IOException("请允许打开浏览器以完成登录。");
            browserRequested=true;
        }
    }
    private void start()throws IOException{
        if(!Files.isRegularFile(executable,LinkOption.NOFOLLOW_LINKS))throw new IOException("内置网络组件缺失，请重新安装完整版本。");
        if(!Files.exists(marker,LinkOption.NOFOLLOW_LINKS)){
            Files.writeString(marker,UUID.randomUUID().toString(),StandardOpenOption.CREATE_NEW);
            SunshineManagedProfile.secureNew(marker);
        }
        if(!Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS)||Files.size(marker)!=36)throw new IOException("本机网络记录无效。");
        String profile=Files.readString(marker);
        if(!profile.matches("[0-9a-f-]{36}"))throw new IOException("本机网络记录无效。");
        Path dir=root.resolve(profile).resolve("GRTailnet");
        Files.createDirectories(dir);
        if(!dir.toRealPath().startsWith(root.toRealPath()))throw new IOException("本机网络目录无效。");
        SunshineManagedProfile.secureNew(dir);
        var builder=new ProcessBuilder(executable.toString()).directory(executable.getParent().toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().keySet().removeIf(k->k.toUpperCase(Locale.ROOT).startsWith("TS_"));
        // tsnet owns no TUN. Respect Windows destination-specific routes, including
        // split DNS and virtual adapters, without changing the machine's settings.
        builder.environment().put("TS_BIND_TO_INTERFACE_BY_ROUTE","true");
        byte[] secret=new byte[32];new java.security.SecureRandom().nextBytes(secret);
        token=HexFormat.of().formatHex(secret); Arrays.fill(secret,(byte)0);
        lastConfig="";
        var p=builder.start();
        child=p;
        state=TailIdentity.offline(TailscaleStatus.State.STARTING);
        lastRead=now();
        write(p,Json.stringify(Map.of("Dir",dir.toString(),"Token",token)));
        WorkerBridge.daemon("embedded-network-status").newThread(()->{
            try(var input=new BufferedReader(new InputStreamReader(p.getInputStream(),StandardCharsets.UTF_8))){
                for(String line;(line=input.readLine())!=null&&line.length()<=131072;){
                    var next=TailIdentity.parse(line);
                    synchronized(EmbeddedNetwork.this){
                        if(p!=child)break;
                        state=next;lastRead=now();
                    }
                }
            }catch(IOException|RuntimeException ignored){/* No login URLs, addresses or keys in logs. */}
            finally{if(child==p && p.isAlive())p.destroy();}
        }).start();
    }
    private static void write(Process p,String line)throws IOException{
        var out=p.getOutputStream();
        out.write((line+"\n").getBytes(StandardCharsets.UTF_8));out.flush();
    }
    void routes(int api,int host,Map<String,Integer> targets)throws IOException{
        Process p=child;
        if(p==null||!p.isAlive())return;
        String config=Json.stringify(Map.of("API",api,"Host",host,"Targets",targets));
        if(!config.equals(lastConfig)){write(p,config);lastConfig=config;}
    }
    void logout()throws IOException{
        Files.deleteIfExists(marker);
        enabled=false;interactiveUntil=0;browserRequested=false;stop(true);
    }
    private void stop(boolean revoke){
        Process p;
        synchronized(this){p=child;child=null;state=TailIdentity.offline(TailscaleStatus.State.STOPPED);}
        if(p==null)return;
        try{
            if(revoke)write(p,"{\"Logout\":true}");
            p.getOutputStream().close();
        }catch(IOException ignored){}
        try{if(!p.waitFor(revoke?6:2,TimeUnit.SECONDS))p.destroyForcibly();}
        catch(InterruptedException e){p.destroyForcibly();Thread.currentThread().interrupt();}
    }
    @Override public void close(){closed=true;stop(false);}
}
