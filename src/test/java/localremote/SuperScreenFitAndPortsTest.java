package localremote;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

public final class SuperScreenFitAndPortsTest {
    public static void main(String[] args) throws Exception {
        var fit=Win32DisplayTopology.Mode.superScreen("fit-2072x1440");
        if (fit.width()!=2072 || fit.height()!=1440 || fit.hz()!=60) throw new AssertionError("mode");
        Win32DisplayTopology.Mode.superScreen("fit-1440x2072");
        for (String bad:new String[]{"fit-2071x1440","fit-8000x1440","fit-2560x720","fit-1920x1440 foo"}) {
            try { Win32DisplayTopology.Mode.superScreen(bad); throw new AssertionError(bad); }
            catch(IOException expected) {}
        }
        String host="127.0.0.1";
        int base=0;
        for(int p=54000;p<55000 && base==0;p+=32) if(SunshinePorts.available(host,p)) base=p;
        if(base==0) throw new AssertionError("no free isolated test family");
        if(SunshinePorts.select(host,base)!=base) throw new AssertionError("preferred");
        try(var socket=new ServerSocket()) {
            socket.setReuseAddress(false); socket.bind(new InetSocketAddress(host,base+1));
            if(SunshinePorts.select(host,base)==base) throw new AssertionError("TCP admin collision");
        }
        try(var socket=new DatagramSocket(null)) {
            socket.setReuseAddress(false); socket.bind(new InetSocketAddress(host,base+9));
            if(SunshinePorts.select(host,base)==base) throw new AssertionError("UDP video collision");
        }
        if(!SunshinePorts.available(host,base)) throw new AssertionError("probes leaked");
        System.out.println("PASS validated display sizes and complete TCP/UDP port fallback");
    }
}
