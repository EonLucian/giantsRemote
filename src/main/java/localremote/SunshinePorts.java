package localremote;
import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;

final class SunshinePorts {
    private static final int[] TCP={-5,0,1,21}, UDP={9,10,11,13};
    private static final int[] CANDIDATES={47989,48089,48189,48289,48389};
    private SunshinePorts() {}

    static int select(String address,int preferred) throws IOException {
        if (available(address,preferred)) return preferred;
        for (int port:CANDIDATES) if (port!=preferred && available(address,port)) return port;
        throw new IOException("没有可用的 Sunshine 端口组。未停止其他 Sunshine 实例。");
    }

    static boolean available(String address,int base) {
        if (base<1029 || base>65514) return false;
        var probes=new ArrayList<Closeable>();
        try {
            for (int offset:TCP) {
                var socket=new ServerSocket();
                probes.add(socket);
                socket.setReuseAddress(false);
                String bind=offset==1 ? "127.0.0.1" : address;
                socket.bind(new InetSocketAddress(bind,base+offset));
            }
            for (int offset:UDP) {
                var socket=new DatagramSocket(null);
                probes.add(socket);
                socket.setReuseAddress(false);
                socket.bind(new InetSocketAddress(address,base+offset));
            }
            return true;
        } catch(IOException unavailable) {
            return false;
        } finally {
            for (var socket:probes) try { socket.close(); } catch(IOException ignored) {}
        }
    }
}
