package localremote;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Only the local workbench can start an installed client. No new account,
 * forwarding, exit node, firewall or machine startup settings are created. */
final class TailscaleLink implements AutoCloseable {
    enum Outcome { SENT, NEED_ADMIN, LOGIN, FAILED }
    interface Actions {
        Outcome connect(boolean interactive) throws Exception;
        void warm(String address) throws Exception;
    }
    private final Path preference;
    private final Actions actions;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(WorkerBridge.daemon("workbench-tailnet"));
    private Future<Outcome> connecting;
    private Future<?> warming;
    private long retryAt, warmAt;
    private int failures;
    private boolean keepOnline, closed;
    private String note="",lastPeer="";

    TailscaleLink(Path directory,String scope,Actions actions)throws IOException {
        this.preference=directory.resolve("keep-online-"+UserAccount.hexHash(scope.getBytes(StandardCharsets.UTF_8))+".flag");
        this.actions=actions;
        keepOnline=Files.isRegularFile(preference,LinkOption.NOFOLLOW_LINKS);
    }

    boolean automatic(){return keepOnline;}
    boolean busy(){return connecting!=null;}
    String note(){return note;}

    void setAutomatic(boolean enabled) throws IOException {
        if (enabled==keepOnline) return;
        if (enabled) Files.createFile(preference);
        else Files.deleteIfExists(preference);
        keepOnline=enabled;
        failures=0;
        retryAt=0;
        if(!enabled) {
            if(connecting!=null)connecting.cancel(true);
            connecting=null;
            note="已停止自动连接，现有系统网络保持不变。";
        }
    }

    /** Called from the pipe's one reader. No service, subprocess or network wait on that thread. */
    void tick(TailscaleStatus.State state,long now,boolean interactive) {
        if(closed)return;
        if (connecting!=null && connecting.isDone()) {
            Outcome result;
            try {result=connecting.get();}
            catch(InterruptedException interrupted){ Thread.currentThread().interrupt();return; }
            catch(Exception e){result=Outcome.FAILED;}
            connecting=null;
            note=switch(result) {
                case SENT -> "正在等待 Tailscale 网络就绪…";
                case NEED_ADMIN -> "启动服务需要系统权限，请点「连接」并确认系统提示。";
                case LOGIN -> "请在浏览器中完成 Tailscale 登录。";
                case FAILED -> "连接未完成，请检查服务、网络与登录状态。";
            };
            retryAt=now+(result==Outcome.NEED_ADMIN?300_000L:result==Outcome.LOGIN?90_000L:
                    Math.min(120_000L,5000L<<Math.min(5,failures++)));
        }
        if(state==TailscaleStatus.State.CONNECTED) {
            failures=0; retryAt=0; note=""; return;
        }
        if (connecting!=null || (!interactive && (!keepOnline || now<retryAt)))return;
        if (state!=TailscaleStatus.State.STOPPED && !(interactive &&
                (state==TailscaleStatus.State.LOGIN_REQUIRED || state==TailscaleStatus.State.UNKNOWN)))return;
        note="正在连接 Tailscale…";
        connecting=worker.submit(()->actions.connect(interactive));
    }

    void warm(String address,boolean verified,String path,long now) {
        if (closed || !verified || !AccountDevices.tailscale(address) || "direct".equals(path) ||
                connecting!=null || (warming!=null&&!warming.isDone()) || (address.equals(lastPeer)&&now<warmAt))return;
        lastPeer=address;
        warmAt=now+45_000;
        warming=worker.submit(()->{ try {actions.warm(address);} catch(InterruptedException e){
            Thread.currentThread().interrupt();
        }catch(Exception ignored) { /* Allow the managed NAT traversal to continue. */ } });
    }

    @Override public void close(){
        closed=true;
        worker.shutdownNow();
    }

    private interface Shell extends StdCallLibrary {
        Shell INSTANCE=Native.load(NativeDisplays.systemDll("shell32"),Shell.class);
        Pointer ShellExecuteW(Pointer parent,WString operation,WString file,WString parameters,WString dir,int show);
    }

    static final Pattern LOGIN=Pattern.compile("(?m)^[ \\t]*(https://login\\.tailscale\\.com/a/[A-Za-z0-9_-]{6,128})[ \\t]*\\r?\\n");

    static final class SystemActions implements Actions {
        static boolean openLogin(String url) {
            return url!=null && url.matches("https://login\\.tailscale\\.com/a/[A-Za-z0-9_-]{6,128}") && open("open",url,null);
        }
        private static boolean open(String verb,String file,String arg) {
            // The elevated target and argument are constants, never a path from the environment or network.
            Pointer result=Shell.INSTANCE.ShellExecuteW(null,new WString(verb),new WString(file),
                    arg==null?null:new WString(arg),null,arg==null?1:0);
            return result!=null && Pointer.nativeValue(result)>32;
        }
        @Override public Outcome connect(boolean interactive)throws Exception {
            var cli=TailscaleStatus.registeredClient();
            if(cli==null)return Outcome.FAILED;
            if(TailscaleStatus.serviceStopped()){
                if(!TailscaleStatus.startService()) {
                    if(!interactive)return Outcome.NEED_ADMIN;
                    String sc=Path.of(NativeDisplays.systemDll("kernel32")).resolveSibling("sc.exe").toString();
                    if(!open("runas",sc,"start Tailscale"))return Outcome.NEED_ADMIN;
                }
                for(int n=0;n<24;n++) {
                    Thread.sleep(300);
                    if(!TailscaleStatus.serviceStopped() && TailscaleStatus.detect().state()!=TailscaleStatus.State.STARTING)break;
                }
                if(TailscaleStatus.serviceStopped())return Outcome.FAILED;
            }
            var state=TailscaleStatus.detect().state();
            if(state==TailscaleStatus.State.CONNECTED || state==TailscaleStatus.State.APPROVAL_REQUIRED ||
                    state==TailscaleStatus.State.STARTING)return Outcome.SENT;
            if(!interactive && state!=TailscaleStatus.State.STOPPED)return Outcome.FAILED;
            // A bare "up" preserves existing preferences. Do not pass --reset, auth keys or even
            // timeout flags. Enforce a deadline in this process and discard all private output.
            if(Thread.interrupted())throw new InterruptedException();
            Process child=new ProcessBuilder(cli.toString(),"up").directory(cli.getParent().toFile())
                    .redirectErrorStream(true).start();
            try {
                var output=child.getInputStream();
                StringBuilder prefix=new StringBuilder();
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
                for(;;) {
                    boolean done=child.waitFor(150,TimeUnit.MILLISECONDS);
                    int count=Math.min(8192-prefix.length(),output.available());
                    if(count>0) {
                        prefix.append(new String(output.readNBytes(count),StandardCharsets.UTF_8));
                        var url=LOGIN.matcher(prefix);
                        if(interactive && url.find() && open("open",url.group(1),null))return Outcome.LOGIN;
                    }
                    if(done)return child.exitValue()==0?Outcome.SENT:Outcome.FAILED;
                    if(System.nanoTime()>=end || prefix.length()>=8192)return Outcome.FAILED;
                }
            } finally {
                if(child.isAlive())child.destroyForcibly();
                child.getInputStream().close();
            }
        }

        @Override public void warm(String address)throws Exception {
            if(!AccountDevices.tailscale(address))return;
            var cli=TailscaleStatus.registeredClient();
            if(cli==null)return;
            // Only disco pings to a directly authenticated account peer. Tailscale negotiates
            // the path in parallel with the stream. No routers, public relays or ports are configured.
            Process child=new ProcessBuilder(List.of(cli.toString(),"ping","--c=3","--timeout=1200ms",
                    "--until-direct=true",address)).directory(cli.getParent().toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try {child.waitFor(6,TimeUnit.SECONDS);}
            finally {if(child.isAlive())child.destroyForcibly();}
        }
    }
}
