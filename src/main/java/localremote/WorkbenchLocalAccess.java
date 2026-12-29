package localremote;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Local pipe owned by the workbench. Media and remote authorization stay in the existing backend. */
final class WorkbenchLocalAccess {
    private final WorkbenchReceiver receiver;
    private String message="";
    private TailscaleStatus.Result network;
    private final EmbeddedNetwork engine;
    private String display="";
    private String activeToken="";
    private Map<String,String> paths=Map.of();
    private List<String> candidates=List.of();
    private boolean freshNetwork, explicitDiscovery;
    private long discoveryUntil;
    private String accountScope;
    private final Path accountDirectory;
    private final SunshineSecretStore secrets=SunshineSecretStore.windows();
    private UserAccount account;
    private AccountDevices accountDevices;
    private volatile AccountPeers peers;
    private String controlClient="";
    private FileTransfers transfers;
    private DeviceUpdates updates;
    private String deviceId;
    private boolean starting;
    private Map<String,Object> readyPair=Map.of();
    private long nextNetworkCheck;
    private long nextBindAttempt;

    private WorkbenchLocalAccess() throws IOException {
        Path image = SunshineRecovery.AppImage.locate().launcher().getParent();
        Path application = Files.isDirectory(image.resolve("Sunshine")) ? image : image.getParent();
        String local = System.getenv("LOCALAPPDATA");
        if (local == null || local.isBlank()) throw new IOException("无法读取本机用户数据目录。");
        Path profiles = Path.of(local, "JavaRemote", "workbench-instances");
        Files.createDirectories(profiles);
        accountDirectory=profiles.getParent().resolve("account");
        Files.createDirectories(accountDirectory);SunshineManagedProfile.secureNew(accountDirectory);
        Path identity=accountDirectory.resolve("device-id.txt");
        if(!Files.exists(identity)){
            Files.writeString(identity,UUID.randomUUID().toString(),java.nio.file.StandardOpenOption.CREATE_NEW);
            SunshineManagedProfile.secureNew(identity);
        }
        deviceId=Files.readString(identity).strip();
        try{UUID.fromString(deviceId);}catch(IllegalArgumentException invalid){throw new IOException("本机设备记录无效。");}
        engine=new EmbeddedNetwork(application,accountDirectory);
        receiver=new WorkbenchReceiver(application,profiles,accountDirectory);
    }

    static void run() {
        try {
            new WorkbenchLocalAccess().serve();
        } catch (Exception failure) {
            System.out.println(Json.stringify(Map.of("ok",false,"message","本机访问组件无法启动。")));
        }
    }

    private void serve() throws Exception {
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            try{detectNetwork();}
            catch(IOException unavailable){message="内置网络暂时不可用，请重试。";}
            replyAndStart();
            for (String line; (line = input.readLine()) != null;) {
                if (line.length() > 65536) break;
                try {
                    var request = Json.object(line);
                    if ("transfer".equals(request.get("command"))) {
                        var reply = transfers==null
                                ? Map.of("transfer",true,"jobs",List.of(),"inbox","","error","请先登录。")
                                : transfers.command(request);
                        System.out.println(Json.stringify(reply));
                        System.out.flush();
                        continue;
                    }
                    execute(request);
                    replyAndStart();
                } catch (Exception failure) {
                    message = failure instanceof IOException ? failure.getMessage() : "操作未完成，请检查本机状态。";
                    reply(false);
                }
            }
        } finally {
            try { closeAccount(false); }
            finally { engine.close();receiver.close(); }
        }
    }

    private void closeAccount(boolean logout) {
        paths=Map.of();display="";activeToken="";
        if(updates!=null){updates.close();updates=null;}
        var prior=account;
        var previous=peers;
        var jobs=transfers;
        account=null; accountScope=null; peers=null; transfers=null; accountDevices=null;
        starting=false; nextBindAttempt=0; readyPair=Map.of();
        candidates=List.of();explicitDiscovery=false;discoveryUntil=0;
        nextNetworkCheck=0;
        receiver.detach(logout);
        try {
            if (previous!=null) previous.close();
        } finally {
            try { if (jobs!=null) jobs.close(); }
            finally { if(prior!=null) prior.close(); }
        }
    }

    private void execute(Map<String,Object> request) throws Exception {
        String command = text(request,"command");
        if (request.containsKey("controlClient")) controlClient=text(request,"controlClient");
        switch (command) {
            case "status" -> {
                if(Boolean.TRUE.equals(request.get("refreshNetwork")))refreshNetwork();
                detectNetwork();
                autoOnline();
            }
            case "login","network-connect" -> {
                if(request.containsKey("password")||request.containsKey("username"))throw new IOException("请使用新版 Tailscale 登录。");
                engine.tick(true);
                refreshNetwork();detectNetwork();autoOnline();
            }
            case "logout" -> {
                engine.logout();
                closeAccount(true);
                network=engine.current().status().local();
                message="已退出本机 Tailscale 账号";
            }
            case "account-add" -> {
                requireAccountPeers();peers.add(text(request,"address"));message="已验证并同步设备";
            }
            case "account-remove" -> {
                if(accountDevices==null)throw new IOException("请先登录。");
                accountDevices.forget(text(request,"id"));message="已从账号设备列表移除";
            }
            case "pair-peer" -> {
                requireAccountPeers();readyPair=Map.of();
                String address=text(request,"address"),pin=text(request,"pin");
                var target=peers.preparePair(address,text(request,"certificate"),pin);
                readyPair=Map.of("address",address,"pin",pin,"serverCertificate",target.certificate());
            }
            case "pair-consumed" -> readyPair=Map.of();
            case "detect" -> {refreshNetwork();detectNetwork();autoOnline();}
            case "start" -> {if(account==null)throw new IOException("请先登录账号。");autoOnline();}
            case "check-update" -> {
                if(updates==null)throw new IOException("此版本没有设备更新通道。");
                updates.checkNow();
                refreshNetwork();detectNetwork();autoOnline();
                if(peers!=null){peers.refreshDiscovery();peers.discover(candidates);}
            }
            case "install-update" -> {
                if(updates==null)throw new IOException("此版本没有设备更新通道。");
                var source=peers;
                updates.confirm(text(request,"digest"),(address,digest,position)->{
                    if(source==null)throw new IOException("发布设备不在线。");
                    return source.updateBlock(address,digest,position);
                },(address,digest,position)->{
                    if(source==null)throw new IOException("发布设备不在线。");
                    return source.binaryUpdateBlock(address,digest,position);
                });
            }
            case "screen-on", "screen-off", "screen-driver" ->
                    receiver.screenCommand(command, text(request,"mode"), text(request,"archive"));
            case "stop","approve","decline","revoke","privacy-on","privacy-off" -> {
                receiver.command(command,text(request,"id"),text(request,"pin"));
                message="操作已提交，正在刷新状态。";
            }
            default -> throw new IOException("无法识别本机操作。");
        }
    }

    private void prepareAccount() throws IOException {
        accountScope=account.scope();
        activeToken=engine.token();
        accountDevices=new AccountDevices(accountDirectory,accountScope,deviceId,secrets);
        var folders=new TransferInboxes(Path.of(System.getProperty("user.home"),"Downloads","JavaRemote"),
                accountDirectory,accountScope,secrets);
        updates=DeviceUpdates.load();
        transfers=new FileTransfers(folders,accountScope,()->peers,receiver::capturing);
        starting=true;
        refreshNetwork();
        message="正在检查 Tailscale…";
    }

    private void replyAndStart() throws Exception {
        if (starting) {
            starting=false;
            detectNetwork();
            try {autoOnline();}
            catch (IOException unavailable) {message=unavailable.getMessage();}
        }
        reply(true);
    }

    private void refreshNetwork(){
        nextNetworkCheck=0;
        explicitDiscovery=true;
        discoveryUntil=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
    }

    private void detectNetwork()throws IOException {
        engine.tick(false);
        var current=engine.current();
        var snapshot=current.status();
        var local=snapshot.local();
        if(account!=null && (!account.name().equals(current.account()) || !engine.token().equals(activeToken) ||
                network==null || !java.util.Objects.equals(network.address(),local.address())))closeAccount(false);
        network=local;
        if(current.account().isEmpty()){
            message=switch(local.state()){
                case STOPPED -> "登录后会自动恢复连接，无需安装独立客户端。";
                case LOGIN_REQUIRED -> current.login().isEmpty()
                        ? engine.waitingForLogin() ? "正在获取 Tailscale 授权链接…" : "请检查网络，点击「使用 Tailscale 登录」重试。"
                        : engine.browserRequested() ? "请在浏览器完成 Tailscale 登录，之后返回工作台。"
                        : "点击「使用 Tailscale 登录」，在浏览器中授权这台设备。";
                case APPROVAL_REQUIRED -> "请在 Tailscale 管理页批准这台设备。";
                case STARTING -> "正在启动内置网络…";
                default -> "内置网络暂不可用，请检查网络和账号授权。";
            };
            return;
        }
        if(account==null){
            account=UserAccount.tailnet(current);
            try{prepareAccount();}catch(IOException failed){closeAccount(false);throw failed;}
        }
        display=current.display();
        long now=System.currentTimeMillis();
        if(!candidates.equals(snapshot.peers()) || now>=nextNetworkCheck || nextNetworkCheck-now>10000){
            freshNetwork=true;
            candidates=snapshot.peers();
            nextNetworkCheck=now+9000;
        }
        paths=snapshot.paths();
    }

    private boolean syncing(){
        if(account==null||!explicitDiscovery)return false;
        if(discoveryUntil-System.nanoTime()>0 && (freshNetwork||peers!=null&&peers.syncing()))return true;
        explicitDiscovery=false;
        return false;
    }

    private void requireAccountPeers()throws IOException {
        if(account==null)throw new IOException("请先登录。");
        if(peers==null){detectNetwork();autoOnline();}
        if(peers==null)throw new IOException("正在等待 Tailscale 连接，请稍后重试。");
    }
    private void autoOnline()throws IOException {
        if(account==null || accountDevices==null)return;
        if(updates!=null)updates.refresh();
        long now=System.currentTimeMillis();
        String address=network!=null&&network.state()==TailscaleStatus.State.CONNECTED?network.address():null;
        if(peers!=null && !peers.address().equals(address)) {
            receiver.detach(false);
            var previous=peers;
            peers=null;
            previous.close();
            nextBindAttempt=0;
            readyPair=Map.of();
        }
        if (!AccountDevices.tailscale(address)) {
            freshNetwork=false;
            message=network==null?"正在检测 Tailscale…":"已登录，等待 Tailscale 连接";
            return;
        }
        if (peers==null || (!peers.receiving() && (now>=nextBindAttempt || nextBindAttempt-now>5_000))) {
            freshNetwork=true;
            String name=System.getenv("COMPUTERNAME");
            if(name==null||name.isBlank())name="Windows";
            // The v1 envelope requires a fingerprint even before a host exists.
            // This identity is never used as a streaming certificate.
            String id=UserAccount.hexHash(deviceId.getBytes(StandardCharsets.UTF_8));
            var pending=new AccountDevices.Device(deviceId,name,address,47989,id,now,false,0,false,true);
            try {
                var channels=new TailChannels(account,address,engine.token(),engine::current,java.time.Clock.systemUTC());
                var next=AccountPeers.embedded(account,accountDevices,pending,channels);
                next.attach(transfers);
                var previous=peers;
                peers=next;
                if(previous!=null)previous.close();
            } catch(IOException occupied) {
                if(peers==null)throw new IOException("无法启动本机内置网络接口。");
                nextBindAttempt=now+5_000;
            }
        }
        // Outgoing authentication never depends on the local capture service,
        // the management endpoint, host certificate creation or a free listener.
        peers.updateChannel(updates);
        peers.controlClient(controlClient);
        peers.paths(paths);
        if(freshNetwork){
            freshNetwork=false;
            peers.refreshDiscovery();
            peers.discover(candidates);
        }
        if (!peers.receiving()) {
            message="本机接收端口暂不可用，仍可连接其他设备。请检查是否重复打开了工作台。";
            return;
        }
        receiver.refresh(accountScope,peers,transfers);
        message=receiver.view().message();
    }

    private void reply(boolean ok) throws Exception {
        var state = new LinkedHashMap<String,Object>();
        var snapshot = receiver.view();
        state.put("ok",ok);
        state.put("loggedIn",account!=null);
        state.put("username",display);
        state.put("embedded",true);
        List<Map<String,Object>> rows=peers!=null?peers.view():accountDevices==null?List.of():accountDevices.view(System.currentTimeMillis());
        if(peers!=null){
            var targets=new java.util.TreeMap<String,Integer>();
            for(var row:rows){
                String ip=text(row,"address");
                if(paths.containsKey(ip) && Boolean.TRUE.equals(row.get("online")) && !Boolean.FALSE.equals(row.get("host")) &&
                        row.get("port") instanceof Number port && accountDevices.authenticated(text(row,"id"),ip,System.currentTimeMillis()))
                    targets.put(ip,port.intValue());
            }
            engine.routes(peers.listeningPort(),peers.mediaPort(),targets);
        }
        state.put("accountDevices",rows);
        var routes=new LinkedHashMap<String,String>();
        if(peers!=null)for(var row:rows){
            String peerAddress=text(row,"address");
            String path=paths.getOrDefault(peerAddress,"");
            if(!path.isEmpty() && accountDevices.authenticated(text(row,"id"),peerAddress,System.currentTimeMillis()))
                routes.put(peerAddress,path);
        }
        state.put("paths",routes);
        state.put("networkAuto",engine.enabled());
        state.put("networkBusy",network!=null&&network.state()==TailscaleStatus.State.STARTING);
        state.put("networkNote",account==null?message:"仅限同一 Tailscale 账号的设备");
        state.put("networkState",network==null?"":network.state().name());
        state.put("readyPair",readyPair);
        state.put("starting",account!=null && (network==null || snapshot.starting()));
        state.put("syncing",syncing());
        state.put("outgoing",account!=null && peers!=null);
        state.put("fileReady",peers!=null && peers.receiving());
        if(peers!=null && peers.receiving())state.put("fileChallenges",peers.fileChallenges());
        state.put("online",peers!=null && peers.receiving() && snapshot.online());
        state.put("running",snapshot.running());
        state.put("update",updates==null?Map.of("message","请使用带设备更新签名的便携版。"):updates.view());
        state.put("receivingStream",receiver.receivingStream());
        state.put("superScreen", receiver.screenView());
        state.put("message",message);
        state.put("network",network == null ? "正在检测…" : network.label());
        state.put("suggestedAddress",network == null || network.address() == null ? "" : network.address());
        state.put("address",peers == null ? "" : peers.address());
        state.put("port",snapshot.port());
        var privacy=receiver.privacyView();
        state.put("privacy",privacy.message());
        state.put("privacyAuthorized",privacy.canRevoke());
        state.put("pending",snapshot.pending());
        state.put("paired",snapshot.paired());
        System.out.println(Json.stringify(state));
        System.out.flush();
    }

    private static String text(Map<String,Object> request,String key) {
        return request.get(key) instanceof String value ? value.strip() : "";
    }
}
