package org.mcrf.client;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONArray;
import org.json.JSONObject;
import org.mcrf.engine.spi.v1.Engine;
import org.mcrf.engine.spi.v1.Platform;

/** Explicit opt-in to an owned LAN TLS peer and two synthetic destinations inside the test VPN. */
final class XrayPrimaryOwnedTrafficChecks {
    private static final String FIXTURE = "org.mcrf.client.onboardingfixture";
    private static final String TCP_TARGET = "198.51.100.17";
    private static final String DNS_TARGET = "203.0.113.53";
    private static final int TCP_PORT = 18080;
    private static final int TIMEOUT = 5000;
    private static final long GENERATION = 1;

    private XrayPrimaryOwnedTrafficChecks() {}

    static final class Failure extends IllegalStateException {
        private Failure(String reason) { super(reason); }
    }

    static void verify(Context fixture, Engine engine, String fixtureSha256, boolean ownedCa) throws Exception {
        verify(fixture, engine, fixtureSha256, ownedCa, false);
    }

    static void verify(Context fixture, Engine engine, String fixtureSha256, boolean ownedCa, boolean fakeDns) throws Exception {
        check(FIXTURE.equals(fixture.getPackageName()), "XRAY_TRAFFIC_ISOLATED_FIXTURE_REQUIRED");
        JSONObject json = readFixture(fixture, fixtureSha256, ownedCa);
        InetAddress peer = privateIpv4(json.getString("address"));
        int port = json.getInt("port");
        String id = json.getString("id");
        String name = json.getString("serverName");
        String leafSha = json.getString("leafSha256");
        check(port >= 1024 && port <= 65535 && id.matches("[0-9a-fA-F-]{36}") &&
            name.indexOf('.') > 0 && leafSha.matches("[0-9a-f]{64}"), "XRAY_TRAFFIC_INVALID_FIXTURE");
        JSONObject profile = new JSONObject().put("address", peer.getHostAddress()).put("port", port)
            .put("id", id).put("serverName", name);
        SSLSocketFactory factory;
        if (ownedCa) {
            String root = json.getString("privateCaDer");
            factory = XrayOwnedCaFixture.newSocketFactory(root);
            profile.put("privateCaDer", root);
        } else {
            factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        }
        JSONObject settings = new JSONObject().put("schema", 1).put("mode", "vpn").put("mtu", 1400)
            .put("dns", new JSONArray().put(DNS_TARGET));
        if (fakeDns) settings.put("fakeIp", true).put("fakeIpv6", true);
        Engine.Validation validated = engine.validate(profile.toString(), settings.toString());
        check(validated.supported && validated.mode == Engine.Mode.VPN &&
            validated.tunAcquisition == Engine.TunAcquisition.PROVIDED, "XRAY_TRAFFIC_PROFILE_REJECTED");

        ConnectivityManager manager = fixture.getSystemService(ConnectivityManager.class);
        check(manager != null && vpnNetwork(manager) == null && VpnService.prepare(fixture) == null,
            "XRAY_TRAFFIC_IDLE_VPN_CONSENT_REQUIRED");
        Network underlay = manager.getActiveNetwork();
        check(underlay != null && ownedLan(manager, underlay, peer), "XRAY_TRAFFIC_OWNED_ON_LINK_PEER_REQUIRED");
        stage("PEER_TLS", () -> verifyTls(factory, underlay, peer, port, name, leafSha));

        VpnService facade = attachFacade(fixture);
        VpnService.Builder builder = facade.new Builder().setSession("MCRF owned Xray traffic")
            .setBlocking(false).setMtu(1400).addAddress("10.89.0.2", 32).addAddress("fd00:89::2", 128)
            .addAllowedApplication(FIXTURE).addRoute(TCP_TARGET, 32).addRoute(DNS_TARGET, 32).addDnsServer(DNS_TARGET)
            .setUnderlyingNetworks(new Network[]{underlay});
        if (fakeDns) builder.addRoute("198.18.0.0", 15).addRoute("2001:2::", 48);
        check(vpnNetwork(manager) == null && VpnService.prepare(fixture) == null &&
            ownedLan(manager, underlay, peer), "XRAY_TRAFFIC_NETWORK_CHANGED");
        try (ParcelFileDescriptor tun = builder.establish()) {
            check(tun != null, "XRAY_TRAFFIC_TUN_ESTABLISH_FAILED");
            Network vpn = awaitVpn(manager, true);
            runTraffic(fixture, engine, profile.toString(), settings.toString(), validated, facade,
                manager, underlay, peer, vpn, tun, fakeDns);
        } finally {
            awaitVpn(manager, false);
        }
    }

    private static void runTraffic(Context fixture, Engine engine, String profile, String settings,
                                   Engine.Validation validation, VpnService facade, ConnectivityManager manager,
                                   Network underlay, InetAddress peer, Network vpn, ParcelFileDescriptor tun,
                                   boolean fakeDns) throws Exception {
        AtomicBoolean stopping = new AtomicBoolean();
        AtomicInteger readyCount = new AtomicInteger();
        AtomicInteger prepared = new AtomicInteger();
        AtomicInteger refused = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch readyOrEnded = new CountDownLatch(1);
        Platform platform = (Platform) Proxy.newProxyInstance(Platform.class.getClassLoader(),
            new Class<?>[]{Platform.class}, (proxy, method, args) -> {
                if (method.getName().equals("requiresVpnOwnerIsolation")) return false;
                throw new Failure("XRAY_TRAFFIC_UNEXPECTED_PLATFORM_CALLBACK");
            });
        Engine.Host host = new Engine.Host() {
            @Override public boolean prepareSocket(long generation, int fd) {
                if (!stopping(generation) && fd >= 0 && ownedLan(manager, underlay, peer)) {
                    try (ParcelFileDescriptor borrowed = ParcelFileDescriptor.fromFd(fd)) {
                        if (facade.protect(borrowed.getFd())) {
                            underlay.bindSocket(borrowed.getFileDescriptor());
                            if (!stopping(generation)) {
                                prepared.incrementAndGet();
                                return true;
                            }
                        }
                    } catch (Exception ignored) {
                        // Refuse the native dial. No route or bind fallback.
                    }
                }
                refused.incrementAndGet();
                return false;
            }
            @Override public void state(long generation, String state, String reason) {
                check(generation == GENERATION && "RUNNING".equals(state) && "XRAY_STARTED".equals(reason),
                    "XRAY_TRAFFIC_UNEXPECTED_ENGINE_STATE");
                readyCount.incrementAndGet();
                readyOrEnded.countDown();
            }
            @Override public boolean stopping(long generation) { return generation != GENERATION || stopping.get(); }
            @Override public String packageName() { return FIXTURE; }
            @Override public Platform platform() { return platform; }
        };
        Engine.Request request = new Engine.Request(GENERATION, tun.getFd(), settings, profile, "",
            fixture.getCacheDir().getPath(), 0, new String[0], Engine.Mode.VPN, validation);
        Thread worker = new Thread(() -> {
            try {
                engine.run(request, host);
            } catch (Exception | LinkageError error) {
                failure.set(error);
            } finally {
                readyOrEnded.countDown();
            }
        }, "xray-owned-traffic");
        worker.setDaemon(true);
        worker.start();
        try {
            check(readyOrEnded.await(TIMEOUT, TimeUnit.MILLISECONDS) && readyCount.get() == 1 &&
                failure.get() == null && worker.isAlive(), "XRAY_TRAFFIC_NATIVE_START_FAILED");
            String nonce = UUID.randomUUID().toString().replace("-", "");
            awaitDefaultVpn(manager, vpn);
            if (fakeDns) {
                for (int family : new int[]{1, 28}) {
                    String stage = family == 1 ? "FAKE_A" : "FAKE_AAAA";
                    stage(stage, () -> probeTcp(nonce, resolveFake(family)));
                    check(vpn.equals(manager.getActiveNetwork()), "XRAY_TRAFFIC_DEFAULT_VPN_CHANGED");
                }
            } else {
                probeTcp(nonce, InetAddress.getByName(TCP_TARGET));
                check(vpn.equals(manager.getActiveNetwork()), "XRAY_TRAFFIC_DEFAULT_VPN_CHANGED");
                stage("TUN_DNS", () -> probeDns(nonce));
            }
            check(vpn.equals(manager.getActiveNetwork()), "XRAY_TRAFFIC_DEFAULT_VPN_CHANGED");
            check(prepared.get() >= 2 && refused.get() == 0 && failure.get() == null,
                "XRAY_TRAFFIC_UNDERLAY_PROTECTION_UNPROVEN");
        } catch (Failure rejected) {
            throw new Failure(rejected.getMessage() + "_SOCKETS_" + prepared.get() + "_REFUSED_" + refused.get());
        } finally {
            stopping.set(true);
            engine.requestStop();
            worker.join(TIMEOUT);
        }
        check(!worker.isAlive() && failure.get() == null, "XRAY_TRAFFIC_NATIVE_STOP_FAILED");
    }

    private static void awaitDefaultVpn(ConnectivityManager manager, Network vpn) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT;
        while (!vpn.equals(manager.getActiveNetwork()) && SystemClock.elapsedRealtime() < deadline)
            Thread.sleep(40);
        check(vpn.equals(manager.getActiveNetwork()), "XRAY_TRAFFIC_DEFAULT_VPN_NOT_READY");
    }

    @FunctionalInterface private interface FixtureStep { void run() throws Exception; }

    private static void stage(String name, FixtureStep action) throws Exception {
        try {
            action.run();
        } catch (java.io.IOException error) {
            String cause = error.getClass().getSimpleName();
            for (Throwable current = error; current != null; current = current.getCause()) {
                if (current instanceof android.system.ErrnoException) {
                    cause = android.system.OsConstants.errnoName(((android.system.ErrnoException) current).errno);
                    break;
                }
            }
            throw new Failure("XRAY_TRAFFIC_" + name + "_" + cause);
        }
    }

    private static void probeTcp(String nonce, InetAddress address) throws Exception {
        InetSocketAddress destination = new InetSocketAddress(address, TCP_PORT);
        byte[] request = ("MCRF-XRAY-OWNED " + nonce + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] expected = ("MCRF-XRAY-OK " + nonce + "\n").getBytes(StandardCharsets.US_ASCII);
        try (Socket socket = new Socket()) {
            stage("TUN_TCP_CONNECT", () -> socket.connect(destination, TIMEOUT));
            socket.setSoTimeout(TIMEOUT);
            stage("TUN_TCP_WRITE", () -> socket.getOutputStream().write(request));
            byte[] reply = new byte[expected.length];
            stage("TUN_TCP_REPLY", () -> new DataInputStream(socket.getInputStream()).readFully(reply));
            check(Arrays.equals(reply, expected), "XRAY_TRAFFIC_TCP_CHALLENGE");
        }
    }

    private static InetAddress resolveFake(int type) throws Exception {
        PacketDnsWire wire = PacketDnsWire.INSTANCE;
        byte[] query = wire.query("owned-fakedns.fixture.test", type, 32000 + type);
        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.connect(new InetSocketAddress(InetAddress.getByName(DNS_TARGET), 53));
            socket.setSoTimeout(TIMEOUT);
            socket.send(new DatagramPacket(query, query.length));
            DatagramPacket reply = new DatagramPacket(new byte[512], 512);
            socket.receive(reply);
            java.util.List<InetAddress> addresses = wire.addresses(query, Arrays.copyOf(reply.getData(), reply.getLength()));
            check(addresses.size() == 1, "XRAY_FAKE_DNS_COUNT_" + type);
            InetAddress allocated = addresses.get(0);
            byte[] ip = allocated.getAddress();
            boolean expected = type == 1
                ? ip.length == 4 && (ip[0] & 255) == 198 && (ip[1] & 254) == 18
                : ip.length == 16 && Arrays.equals(new byte[]{0x20, 0x01, 0, 2, 0, 0}, Arrays.copyOf(ip, 6));
            check(expected, "XRAY_FAKE_DNS_POOL_" + type);
            return allocated;
        }
    }

    private static void probeDns(String nonce) throws Exception {
        byte[] label = ("xray-" + nonce).getBytes(StandardCharsets.US_ASCII);
        ByteBuffer query = ByteBuffer.allocate(12 + 1 + label.length + 1 + 7 + 1 + 4);
        query.putShort((short) Integer.parseInt(nonce.substring(0, 4), 16)).putShort((short) 0x100)
            .putShort((short) 1).putShort((short) 0).putShort((short) 0).putShort((short) 0)
            .put((byte) label.length).put(label).put((byte) 7).put("invalid".getBytes(StandardCharsets.US_ASCII))
            .put((byte) 0).putShort((short) 1).putShort((short) 1);
        ByteBuffer expected = ByteBuffer.allocate(query.capacity() + 16);
        expected.put(query.array()).putShort((short) 0xc00c).putShort((short) 1).putShort((short) 1)
            .putInt(0).putShort((short) 4).put(new byte[]{(byte) 192, 0, 2, 123});
        expected.putShort(2, (short) 0x8180).putShort(6, (short) 1);
        try (DatagramSocket socket = new DatagramSocket(null)) {
            socket.connect(new InetSocketAddress(InetAddress.getByName(DNS_TARGET), 53));
            socket.setSoTimeout(TIMEOUT);
            socket.send(new DatagramPacket(query.array(), query.capacity()));
            DatagramPacket reply = new DatagramPacket(new byte[512], 512);
            socket.receive(reply);
            check(Arrays.equals(expected.array(), Arrays.copyOf(reply.getData(), reply.getLength())),
                "XRAY_TRAFFIC_DNS_CHALLENGE");
        }
    }

    private static JSONObject readFixture(Context fixture, String pinnedHash, boolean ownedCa) throws Exception {
        check(pinnedHash != null && pinnedHash.matches("[0-9a-f]{64}"), "XRAY_TRAFFIC_FIXTURE_PIN_REQUIRED");
        File cache = fixture.getCacheDir().getCanonicalFile();
        File file = new File(cache, "xray-owned-traffic.json");
        check(file.equals(file.getCanonicalFile()) && file.isFile() && file.length() <= 4096,
            "XRAY_TRAFFIC_FIXTURE_FILE_REQUIRED");
        byte[] bytes = Files.readAllBytes(file.toPath());
        check(bytes.length <= 4096 && digest(bytes).equals(pinnedHash), "XRAY_TRAFFIC_FIXTURE_HASH");
        JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        Set<String> keys = new HashSet<>();
        json.keys().forEachRemaining(keys::add);
        Set<String> expected = new HashSet<>(Arrays.asList("schema", "address", "port", "id", "serverName", "leafSha256"));
        if (ownedCa) expected.add("privateCaDer");
        check(keys.equals(expected) && (!ownedCa || json.opt("privateCaDer") instanceof String) &&
            Integer.valueOf(1).equals(json.opt("schema")) && json.opt("port") instanceof Integer &&
            json.opt("address") instanceof String && json.opt("id") instanceof String &&
            json.opt("serverName") instanceof String && json.opt("leafSha256") instanceof String,
            "XRAY_TRAFFIC_INVALID_FIXTURE");
        return json;
    }

    private static void verifyTls(SSLSocketFactory factory, Network underlay, InetAddress address,
                                  int port, String name, String leaf) throws Exception {
        try (Socket plain = new Socket()) {
            underlay.bindSocket(plain);
            plain.connect(new InetSocketAddress(address, port), TIMEOUT);
            try (SSLSocket tls = (SSLSocket) factory.createSocket(plain, name, port, false)) {
                tls.setSoTimeout(TIMEOUT);
                SSLParameters parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                parameters.setServerNames(Collections.singletonList(new SNIHostName(name)));
                tls.setSSLParameters(parameters);
                tls.startHandshake();
                check(leaf.equals(digest(tls.getSession().getPeerCertificates()[0].getEncoded())),
                    "XRAY_TRAFFIC_PEER_CERTIFICATE_PIN");
            }
        }
    }

    private static VpnService attachFacade(Context fixture) throws Exception {
        Class<?> declared = Class.forName("org.mcrf.client.McrfVpnService", false, fixture.getClassLoader());
        VpnService facade = VpnService.class.cast(declared.getConstructor().newInstance());
        Method attach = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
        attach.setAccessible(true);
        attach.invoke(facade, fixture);
        return facade;
    }

    private static InetAddress privateIpv4(String value) throws Exception {
        check(value.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}"),
            "XRAY_TRAFFIC_NUMERIC_LAN_ADDRESS_REQUIRED");
        byte[] octets = new byte[4];
        String[] parts = value.split("\\.");
        for (int i = 0; i < octets.length; i++) {
            int octet = Integer.parseInt(parts[i]);
            check(octet <= 255, "XRAY_TRAFFIC_NUMERIC_LAN_ADDRESS_REQUIRED");
            octets[i] = (byte) octet;
        }
        int a = octets[0] & 255;
        int b = octets[1] & 255;
        check(a == 10 || a == 172 && b >= 16 && b <= 31 || a == 192 && b == 168,
            "XRAY_TRAFFIC_PRIVATE_LAN_ADDRESS_REQUIRED");
        return InetAddress.getByAddress(octets);
    }

    private static boolean ownedLan(ConnectivityManager manager, Network underlay, InetAddress peer) {
        NetworkCapabilities caps = manager.getNetworkCapabilities(underlay);
        LinkProperties properties = manager.getLinkProperties(underlay);
        if (caps == null || properties == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return false;
        int ip = ByteBuffer.wrap(peer.getAddress()).getInt();
        for (LinkAddress address : properties.getLinkAddresses()) {
            if (!(address.getAddress() instanceof Inet4Address) || address.getPrefixLength() < 1 ||
                address.getPrefixLength() > 30) continue;
            int local = ByteBuffer.wrap(address.getAddress().getAddress()).getInt();
            int mask = -1 << (32 - address.getPrefixLength());
            int hostPart = ip & ~mask;
            if ((local & mask) == (ip & mask) && ip != local && hostPart != 0 && hostPart != ~mask) return true;
        }
        return false;
    }

    private static Network vpnNetwork(ConnectivityManager manager) {
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return network;
        }
        return null;
    }

    private static Network awaitVpn(ConnectivityManager manager, boolean present) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT;
        Network found;
        while (((found = vpnNetwork(manager)) != null) != present && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(40);
        }
        check((found != null) == present, present ? "XRAY_TRAFFIC_VPN_NOT_VISIBLE" : "XRAY_TRAFFIC_VPN_NOT_RELEASED");
        return found;
    }

    private static String digest(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder(64);
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            result.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new Failure(reason);
    }
}
