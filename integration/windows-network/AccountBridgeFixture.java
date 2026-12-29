package localremote;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.util.UUID;

/** Two real app account endpoints. Only the isolated integration test launches this. */
public final class AccountBridgeFixture {
    private static void check(boolean value) {
        if (!value) throw new AssertionError("Embedded app pairing check failed");
    }

    public static void main(String[] args) throws Exception {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var a = TailIdentity.parse(input.readLine());
        var b = TailIdentity.parse(input.readLine());
        String hostIP = a.status().local().address(), clientIP = b.status().local().address();
        check(a.nodes().containsKey(clientIP) && b.nodes().containsKey(hostIP));
        check(a.account().equals(b.account()));
        var root = Files.createTempDirectory("gr-net-fixture");
        try (var host = UserAccount.tailnet(a); var client = UserAccount.tailnet(b)) {
            String first = UUID.randomUUID().toString(), second = UUID.randomUUID().toString();
            var remote = new AccountDevices(root, host.scope(), first, SunshineTestFixture.IDENTITY_STORE);
            var local = new AccountDevices(root, client.scope(), second, SunshineTestFixture.IDENTITY_STORE);
            var inbound = new TailChannels(host, hostIP, input.readLine(), () -> a, Clock.systemUTC());
            var outbound = new TailChannels(client, clientIP, input.readLine(), () -> b, Clock.systemUTC());
            long now = System.currentTimeMillis();
            var one = new AccountDevices.Device(first, "host", hostIP, 47989, "b".repeat(64), now);
            var two = new AccountDevices.Device(second, "client", clientIP, 47989, "a".repeat(64), now);
            try (var server = AccountPeers.embedded(host, remote, one, inbound);
                 var viewer = AccountPeers.embedded(client, local, two, outbound)) {
                System.out.println(server.listeningPort() + " " + viewer.listeningPort());
                System.out.flush();
                check("start".equals(input.readLine()));
                viewer.add(hostIP);
                check(local.byAddress(hostIP) != null && remote.byAddress(clientIP) != null);
                check(viewer.preparePair(hostIP, two.certificate(), "1234").certificate().equals(one.certificate()));
                check(server.pending().size() == 1);
                server.add(clientIP);
                check(server.preparePair(clientIP, one.certificate(), "5678").certificate().equals(two.certificate()));
                check(viewer.pending().size() == 1);
            }
        } finally {
            try (var files = Files.list(root)) {
                for (var file : files.toList()) Files.delete(file);
            }
            Files.delete(root);
        }
    }
}
