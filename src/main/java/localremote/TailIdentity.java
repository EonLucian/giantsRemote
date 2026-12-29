package localremote;

import java.util.*;

/** Only the child engine's private output pipe can provide these properties.
 * It has already filtered the tsnet netmap by authenticated user ID. */
record TailIdentity(String account,String display,int proxy,Map<String,String> nodes,
                    TailscaleStatus.Snapshot status,String login) {
    static TailIdentity offline(TailscaleStatus.State state){
        return new TailIdentity("","",0,Map.of(),new TailscaleStatus.Snapshot(new TailscaleStatus.Result(state,null)),"");
    }
    static TailIdentity parse(String json){
        var data=Json.object(json);
        var state=switch (Objects.toString(data.get("State"),"")){
            case "Running" -> TailscaleStatus.State.CONNECTED;
            case "NeedsLogin","NoState","Stopped" -> TailscaleStatus.State.LOGIN_REQUIRED;
            case "NeedsMachineAuth" -> TailscaleStatus.State.APPROVAL_REQUIRED;
            case "Starting" -> TailscaleStatus.State.STARTING;
            default -> TailscaleStatus.State.UNKNOWN;
        };
        if(state!=TailscaleStatus.State.CONNECTED){
            var local=offline(state);
            String url=Objects.toString(data.get("URL"),"");
            return state==TailscaleStatus.State.LOGIN_REQUIRED && url.matches("https://login\\.tailscale\\.com/a/[A-Za-z0-9_-]{6,128}")
                    ?new TailIdentity("","",0,Map.of(),local.status(),url):local;
        }
        if(!(data.get("Owner") instanceof String owner)||!owner.matches("ts-[a-f0-9]{64}")||
            !(data.get("IP") instanceof String ip)||!AccountDevices.tailscale(ip)||
            !(data.get("Proxy") instanceof Long port)||port<1024||port>65535||
            !(data.get("Peers") instanceof Map<?,?> peers)||peers.size()>256)return offline(TailscaleStatus.State.UNKNOWN);
        Map<String,String> nodes=new LinkedHashMap<>(),paths=new LinkedHashMap<>();
        for(var entry:peers.entrySet()){
            if(!(entry.getKey() instanceof String address)||!AccountDevices.tailscale(address)||ip.equals(address)||
                !(entry.getValue() instanceof Map<?,?> peer)||!(peer.get("Node") instanceof String id)||
                !id.matches("[a-zA-Z0-9_-]{1,128}"))continue;
            String path=Objects.toString(peer.get("Path"),"");
            nodes.put(address,id);
            paths.put(address,Set.of("direct","peer","derp").contains(path)?path:"");
        }
        String display=Objects.toString(data.get("Display"),"");
        if(display.isBlank()||display.length()>192||display.codePoints().anyMatch(Character::isISOControl))display="Tailscale";
        var snapshot=new TailscaleStatus.Snapshot(new TailscaleStatus.Result(state,ip),List.copyOf(nodes.keySet()),paths);
        return new TailIdentity(owner,display,port.intValue(),Map.copyOf(nodes),snapshot,"");
    }
}
