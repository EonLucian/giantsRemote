package localremote;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Per-remote, per-process authenticated channels, carried inside the private
 * WireGuard connection. The master never crosses a socket or gets persisted. */
final class TailChannels implements AutoCloseable {
    private final UserAccount master;
    private final Supplier<TailIdentity> identity;
    private final String token;
    private final String local;
    private final Clock clock;
    private final Map<String,Channel> inbound=new ConcurrentHashMap<>(),outbound=new ConcurrentHashMap<>();
    private volatile boolean closed;
    record Channel(String node,UserAccount owner,AccountPeerProtocol rpc,AccountPeerProtocol files) {
        AccountPeerProtocol forAction(boolean file){return file?files:rpc;}
    }
    TailChannels(UserAccount master,String local,String token,Supplier<TailIdentity> identity,Clock clock) {
        if(!master.systemLogin()||!AccountDevices.tailscale(local)||!token.matches("[a-f0-9]{64}"))throw new IllegalArgumentException();
        this.master=master;this.local=local;this.token=token;this.identity=identity;this.clock=clock;
    }
    private TailIdentity require(String ip)throws IOException{
        var current=identity.get();
        if(closed||!master.name().equals(current.account())||!local.equals(current.status().local().address())||
                !current.nodes().containsKey(ip))throw new IOException("需要同一 Tailscale 用户的在线设备。");
        return current;
    }
    String source(HttpExchange e)throws IOException{
        if(!e.getRemoteAddress().getAddress().isLoopbackAddress()||!token.equals(e.getRequestHeaders().getFirst("X-GR-Bridge")))throw new IOException();
        String source=e.getRequestHeaders().getFirst("X-GR-Source");
        if(!AccountDevices.tailscale(source))throw new IOException();
        require(source);
        return source;
    }
    private Channel make(String node,byte[] key)throws IOException{
        try{
            var owner=UserAccount.tailnet(master.name(),key);
            return new Channel(node,owner,new AccountPeerProtocol(owner,clock),new AccountPeerProtocol(owner,clock));
        }finally{Arrays.fill(key,(byte)0);}
    }
    private byte[] derive(String source,String node)throws IOException{
        return master.sign("tail-channel-v1",(source+"\n"+node).getBytes(StandardCharsets.US_ASCII));
    }
    void login(HttpExchange e,String source)throws IOException{
        String nonce=e.getRequestHeaders().getFirst("X-GR-Tailscale");
        if(nonce==null||!nonce.matches("[a-f0-9-]{36}")||e.getRequestBody().read()!=-1){e.sendResponseHeaders(403,-1);return;}
        String node=require(source).nodes().get(source);
        byte[] key=derive(source,node);
        try{
            byte[] data=Json.stringify(Map.of("source",source,"target",local,"nonce",nonce,"name",master.name(),
                    "key",Base64.getEncoder().encodeToString(key))).getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type","application/json");
            e.getResponseHeaders().set("Cache-Control","no-store");
            e.sendResponseHeaders(200,data.length);
            e.getResponseBody().write(data);
            Arrays.fill(data,(byte)0);
        }finally{Arrays.fill(key,(byte)0);}
    }
    synchronized Channel receive(String ip)throws IOException{
        String node=require(ip).nodes().get(ip);
        Channel current=inbound.get(ip);
        if(current!=null && node.equals(current.node()))return current;
        var added=make(node,derive(ip,node));install(inbound,ip,added);return added;
    }
    private synchronized void install(Map<String,Channel> map,String ip,Channel next)throws IOException{
        if(closed||(!map.containsKey(ip)&&map.size()>=256)){next.owner().close();throw new IOException();}
        var previous=map.put(ip,next);
        if(previous!=null && !previous.node().equals(next.node()))previous.owner().close();
    }
    HttpURLConnection connection(String ip,String action)throws IOException{
        int port=require(ip).proxy();
        var c=(HttpURLConnection)new URL("http://127.0.0.1:"+port+"/v1/"+action).openConnection(Proxy.NO_PROXY);
        c.setRequestProperty("X-GR-Target",ip);
        c.setRequestProperty("X-GR-Bridge",token);
        return c;
    }
    Channel send(String ip)throws IOException{
        String node=require(ip).nodes().get(ip);
        Channel current=outbound.get(ip);
        if(current!=null&&node.equals(current.node()))return current;
        var c=connection(ip,"tail-login");
        String nonce=UUID.randomUUID().toString();
        c.setRequestProperty("X-GR-Tailscale",nonce);
        c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(0);
        c.setConnectTimeout(1500);c.setReadTimeout(4500);c.setInstanceFollowRedirects(false);
        try{
            c.getOutputStream().close();
            if(c.getResponseCode()!=200)throw new IOException("对方未确认同一 Tailscale 用户，请检查两端版本。");
            byte[] body;try(var in=c.getInputStream()){body=in.readNBytes(1025);}
            if(body.length>1024)throw new IOException();
            var item=Json.object(new String(body,StandardCharsets.UTF_8));
            if(!local.equals(item.get("source"))||!ip.equals(item.get("target"))||!master.name().equals(item.get("name"))||
                    !nonce.equals(item.get("nonce"))||!(item.get("key") instanceof String encoded)||
                    !node.equals(require(ip).nodes().get(ip)))throw new IOException("设备身份已变化。");
            Channel added=make(node,Base64.getDecoder().decode(encoded));
            install(outbound,ip,added);
            return added;
        }catch(IllegalArgumentException malformed){throw new IOException("无效的网络登录响应。");}
        finally{c.disconnect();}
    }
    void forget(String ip,Channel current){outbound.remove(ip,current);}
    @Override public synchronized void close(){
        closed=true;
        for(var map:List.of(inbound,outbound)){
            map.values().forEach(c->c.owner().close());
            map.clear();
        }
    }
}
