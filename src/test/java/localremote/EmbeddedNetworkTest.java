package localremote;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Isolated account servers with the same loopback boundary as the Go engine. */
public final class EmbeddedNetworkTest {
    static void check(boolean v,String problem){if(!v)throw new AssertionError(problem);}
    static TailIdentity state(String ip,String peer,int proxy){
        return TailIdentity.parse(Json.stringify(Map.of("State","Running","IP",ip,"Owner","ts-"+"a".repeat(64),
                "Proxy",proxy,"Peers",Map.of(peer,Map.of("Node","peer","Path","direct")))));
    }
    public static void main(String[] args)throws Exception{
        String a="100.64.9.1",b="100.64.9.2",token="1".repeat(64);
        check(EmbeddedNetwork.alias(a).equals("127.64.9.1"),"loopback");
        check(TailIdentity.parse("{\"State\":\"NeedsLogin\",\"URL\":\"https://login.tailscale.com.fake/a/12345678\"}").login().isEmpty(),"invalid login URL");
        check(!TailIdentity.parse("{\"State\":\"NeedsLogin\",\"URL\":\"https://login.tailscale.com/a/12345678\"}").login().isEmpty(),"valid login URL");
        check(TailIdentity.parse("{\"State\":\"Running\"}").account().isEmpty(),"incomplete identity");
        var root=Files.createTempDirectory("gr-embedded-test");
        var relay=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var left=state(a,b,relay.getAddress().getPort());
        var right=new AtomicReference<>(state(b,a,39670));
        try(var host=UserAccount.tailnet(right.get());var client=UserAccount.tailnet(left)){
            check(host.scope().equals(client.scope()),"stable directory");
            check(!host.matches(client),"per-process master isolation");
            String idA=UUID.randomUUID().toString(),idB=UUID.randomUUID().toString();
            var roster=new AccountDevices(root,host.scope(),idB,SunshineTestFixture.IDENTITY_STORE);
            var local=new AccountDevices(root,client.scope(),idA,SunshineTestFixture.IDENTITY_STORE);
            var hc=new TailChannels(host,b,token,right::get,Clock.systemUTC());
            var cc=new TailChannels(client,a,"2".repeat(64),()->left,Clock.systemUTC());
            try(var server=AccountPeers.embedded(host,roster,new AccountDevices.Device(idB,"host",b,47989,"b".repeat(64),System.currentTimeMillis()),hc);
                var viewer=AccountPeers.embedded(client,local,new AccountDevices.Device(idA,"client",a,47989,"a".repeat(64),System.currentTimeMillis()),cc)){
                String endpoint="http://127.0.0.1:"+server.listeningPort();
                var spoof=(HttpURLConnection)new URL(endpoint+"/v1/tail-login").openConnection(Proxy.NO_PROXY);
                spoof.setRequestMethod("POST");spoof.setRequestProperty("X-GR-Source",a);
                spoof.setRequestProperty("X-GR-Tailscale",UUID.randomUUID().toString());
                check(spoof.getResponseCode()==403,"direct local request must fail");spoof.disconnect();
                relay.createContext("/v1/",e->{
                    try(e){
                        var c=(HttpURLConnection)new URL(endpoint+e.getRequestURI()).openConnection(Proxy.NO_PROXY);
                        c.setRequestMethod("POST");c.setDoOutput(true);
                        e.getRequestHeaders().forEach((k,v)->{if(k.toLowerCase(Locale.ROOT).startsWith("x-"))c.setRequestProperty(k,v.get(0));});
                        c.setRequestProperty("X-GR-Bridge",token);c.setRequestProperty("X-GR-Source",a);
                        try(var out=c.getOutputStream()){e.getRequestBody().transferTo(out);}
                        int status=c.getResponseCode();
                        if(status!=200){e.sendResponseHeaders(status,-1);return;}
                        byte[] bytes;try(var in=c.getInputStream()){bytes=in.readAllBytes();}
                        String proof=c.getHeaderField("X-JRC-Proof");if(proof!=null)e.getResponseHeaders().add("X-JRC-Proof",proof);
                        e.sendResponseHeaders(status,bytes.length);e.getResponseBody().write(bytes);
                    }
                });
                relay.start();
                viewer.add(b);
                check(local.byAddress(b)!=null&&roster.byAddress(a)!=null,"signed sync");
                check(viewer.preparePair(b,"a".repeat(64),"1234").certificate().equals("b".repeat(64)),"signed pair");
                check(server.pending().size()==1,"one authenticated pairing intent");
                right.set(TailIdentity.offline(TailscaleStatus.State.STOPPED));
                try{viewer.add(b);throw new AssertionError("cached channel survived revocation");}catch(IOException ok){}
            }
        }finally{
            relay.stop(0);
            try(var children=Files.list(root)){for(var file:children.toList())Files.delete(file);}
            Files.delete(root);
        }
        System.out.println("EmbeddedNetworkTest PASS (login, pairing, sync, isolation, revocation)");
    }
}
