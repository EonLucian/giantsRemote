package localremote;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public final class TailscaleLinkTest {
    private static void check(boolean yes) { if(!yes)throw new AssertionError(); }
    private static void waitFor(BooleanSupplier result)throws Exception {
        long deadline=System.nanoTime()+2_000_000_000L;
        while(!result.getAsBoolean() && System.nanoTime()<deadline)Thread.sleep(5);
        check(result.getAsBoolean());
    }
    public static void main(String[] args)throws Exception{
        String me="100.64.9.2",peer="100.64.9.3";
        var active=Map.of("Online",true,"Active",true,"TailscaleIPs",List.of(peer),"Relay","hidden-region",
                "PeerRelay","hidden-addr","CurAddr","private-endpoint");
        var status=TailscaleStatus.parseSnapshot(Json.stringify(Map.of("BackendState","Running",
                "TailscaleIPs",List.of(me),"Peer",Map.of("key",active))),me);
        check(status.paths().equals(Map.of(peer,"direct")));
        check(!status.toString().contains("hidden")&&!status.toString().contains("private-endpoint"));
        check(TailscaleStatus.route(Map.of("Online",true,"Active",true,"Relay","z","PeerRelay","y")).equals("peer"));
        check(TailscaleStatus.route(Map.of("Online",true,"Active",true,"Relay","z")).equals("derp"));
        check(TailscaleStatus.route(Map.of("Online",true,"Active",false,"Relay","z")).isEmpty());
        check(TailscaleStatus.route(Map.of("Online",false,"Active",true,"CurAddr","x")).isEmpty());
        check(TailscaleStatus.route(Map.of("Online",true,"Relay","z")).isEmpty());
        check(TailscaleLink.LOGIN.matcher("Go to\n\thttps://login.tailscale.com/a/0123456789\r\n").find());
        check(!TailscaleLink.LOGIN.matcher("https://login.tailscale.com.evil.example/a/0123456789\n").find());
        check(!TailscaleLink.LOGIN.matcher("https://login.tailscale.com/a/0123456789").find());
        var directory=Files.createTempDirectory("giants-connection-fixture-");
        var attempts=new AtomicInteger();var pings=new AtomicInteger();
        var actions=new TailscaleLink.Actions(){
            public TailscaleLink.Outcome connect(boolean interactive) {
                attempts.incrementAndGet();
                return interactive?TailscaleLink.Outcome.SENT:TailscaleLink.Outcome.NEED_ADMIN;
            }
            public void warm(String address){check(address.equals(peer));pings.incrementAndGet();}
        };
        var stopped=TailscaleStatus.State.STOPPED;
        try {
            try(var link=new TailscaleLink(directory,"a",actions)){
                link.tick(stopped,1000,false);
                check(!link.busy() && attempts.get()==0);
                link.setAutomatic(true);
                link.tick(TailscaleStatus.State.LOGIN_REQUIRED,1200,false);
                check(!link.busy());
                link.tick(stopped,2000,false);
                waitFor(()->{link.tick(stopped,2100,false);return !link.busy();});
                check(attempts.get()==1 && link.note().contains("权限"));
                link.tick(stopped,2200,false);
                check(!link.busy());
                link.tick(stopped,2300,true);
                waitFor(()->{link.tick(TailscaleStatus.State.CONNECTED,2400,false);return !link.busy();});
                check(attempts.get()==2 && link.note().isEmpty());
                link.warm("192.0.2.7",true,"peer",3000);
                link.warm(peer,false,"derp",3100);
                link.warm(peer,true,"direct",3150);
                check(pings.get()==0);
                link.warm(peer,true,"derp",3200);
                waitFor(()->pings.get()==1);
                link.warm(peer,true,"derp",3201);
                check(pings.get()==1);
            }
            try(var previous=new TailscaleLink(directory,"a",actions);
                var different=new TailscaleLink(directory,"b",actions)){
                check(previous.automatic()&&!different.automatic());
                previous.setAutomatic(false); previous.tick(stopped,990000,false);
                check(!previous.busy()&&attempts.get()==2);
            }
        } finally {
            try(var paths=Files.list(directory)){
                for(var file:paths.toList())Files.deleteIfExists(file);
            }
            Files.delete(directory);
        }
        System.out.println("PASS Windows opt-in service startup, identity isolation, route privacy, backoff and direct warm-up");
    }
}
