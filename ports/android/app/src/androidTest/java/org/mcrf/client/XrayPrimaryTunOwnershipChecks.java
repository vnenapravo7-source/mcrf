package org.mcrf.client;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.mcrf.engine.spi.v1.Engine;
import org.mcrf.engine.spi.v1.Platform;

/** Ownership-only smoke. The runner must admit the signed Xray candidate before calling this check. */
final class XrayPrimaryTunOwnershipChecks {
    private static final String FIXTURE = "org.mcrf.client.onboardingfixture";
    private static final long GENERATION = 1;
    private static final long TIMEOUT_MILLIS = 5000;

    private XrayPrimaryTunOwnershipChecks() {}

    static final class Failure extends IllegalStateException {
        private Failure(String reason) { super(reason); }
    }

    static void verify(Context fixture, Engine engine, String profile, String settings,
                       Engine.Validation validation) throws Exception {
        verify(fixture, engine, profile, settings, validation, false);
    }

    static void verifyFakeDns(Context fixture, Engine engine, String profile, String settings,
                              Engine.Validation validation) throws Exception {
        verify(fixture, engine, profile, settings, validation, true);
    }

    private static void verify(Context fixture, Engine engine, String profile, String settings,
                               Engine.Validation validation, boolean fakeDns) throws Exception {
        check(FIXTURE.equals(fixture.getPackageName()), "XRAY_TUN_ISOLATED_FIXTURE_REQUIRED");
        ConnectivityManager manager = fixture.getSystemService(ConnectivityManager.class);
        check(manager != null && !hasVpn(manager) && VpnService.prepare(fixture) == null,
            "XRAY_TUN_EXISTING_CONSENT_AND_IDLE_REQUIRED");

        // Reuse the SDK-only declared-service façade used by the owned kernel fixtures.
        // The runner sends no start intent and never enters the production worker selection.
        Class<?> declared = Class.forName("org.mcrf.client.McrfVpnService", false, fixture.getClassLoader());
        VpnService facade = VpnService.class.cast(declared.getConstructor().newInstance());
        Method attach = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
        attach.setAccessible(true);
        attach.invoke(facade, fixture);
        VpnService.Builder builder = facade.new Builder().setSession("MCRF Xray TUN ownership")
            .setBlocking(false).setMtu(1400).addAddress("10.89.0.2", 32).addAddress("fd00:89::2", 128)
            // Capture only fixture traffic to RFC 5737 documentation space. No default route or DNS is changed.
            .addRoute("198.51.100.1", 32).addAllowedApplication(FIXTURE);
        if (fakeDns) builder.addRoute("192.0.2.53", 32).addDnsServer("192.0.2.53");
        check(!hasVpn(manager) && VpnService.prepare(fixture) == null, "XRAY_TUN_CONSENT_CHANGED");
        try (ParcelFileDescriptor tun = builder.establish()) {
            check(tun != null, "XRAY_TUN_ESTABLISH_FAILED");
            awaitVpn(manager, true);
            verifyOwnership(fixture, engine, profile, settings, validation, tun, fakeDns);
            check(hasVpn(manager), "XRAY_TUN_HOST_VPN_DISAPPEARED");
        }
        // If the native duplicate survived Engine.run, closing the host copy cannot retire the VPN.
        awaitVpn(manager, false);
    }

    private static void verifyOwnership(Context fixture, Engine engine, String profile, String settings,
                                        Engine.Validation validation, ParcelFileDescriptor tun, boolean fakeDns) throws Exception {
        AtomicBoolean stopping = new AtomicBoolean();
        AtomicInteger readyCount = new AtomicInteger();
        AtomicInteger socketCount = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch readyOrEnded = new CountDownLatch(1);
        Platform platform = (Platform) Proxy.newProxyInstance(Platform.class.getClassLoader(),
            new Class<?>[]{Platform.class}, (proxy, method, arguments) -> {
                if (method.getName().equals("requiresVpnOwnerIsolation")) return false;
                throw new IllegalStateException("XRAY_TUN_UNEXPECTED_PLATFORM_CALLBACK");
            });
        Engine.Host host = new Engine.Host() {
            @Override public boolean prepareSocket(long generation, int fd) {
                socketCount.incrementAndGet();
                return false;
            }
            @Override public void state(long generation, String state, String reason) {
                if ("ENGINE_DIAGNOSTIC_OUTPUT_V1".equals(state)) {
                    android.util.Log.i("McrfXrayTunFixture", reason);
                    return;
                }
                check(GENERATION == generation && "RUNNING".equals(state) && "XRAY_STARTED".equals(reason),
                    "XRAY_TUN_UNEXPECTED_ENGINE_STATE");
                readyCount.incrementAndGet();
                readyOrEnded.countDown();
            }
            @Override public boolean stopping(long generation) { return generation != GENERATION || stopping.get(); }
            @Override public String packageName() { return fixture.getPackageName(); }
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
        }, "xray-primary-tun-ownership");
        worker.setDaemon(true);
        worker.start();
        try {
            check(readyOrEnded.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS) && readyCount.get() == 1 &&
                failure.get() == null && worker.isAlive(), "XRAY_TUN_NATIVE_START_FAILED");
            if (fakeDns) {
                Network ownedNetwork = null;
                ConnectivityManager manager = fixture.getSystemService(ConnectivityManager.class);
                for (Network network : manager.getAllNetworks()) {
                    NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                    if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        check(ownedNetwork == null, "XRAY_TUN_AMBIGUOUS_VPN");
                        ownedNetwork = network;
                    }
                }
                check(ownedNetwork != null, "XRAY_TUN_VPN_NOT_FOUND");
                verifyFakeAddress(ownedNetwork, 1);
                verifyFakeAddress(ownedNetwork, 28);
            }
        } finally {
            stopping.set(true);
            engine.requestStop();
            worker.join(TIMEOUT_MILLIS);
        }
        check(!worker.isAlive() && failure.get() == null && socketCount.get() == 0,
            "XRAY_TUN_NATIVE_STOP_OR_UNEXPECTED_SOCKET");
        Os.fcntlInt(tun.getFileDescriptor(), OsConstants.F_GETFD, 0);
    }

    private static void verifyFakeAddress(Network network, int type) throws Exception {
        PacketDnsWire wire = PacketDnsWire.INSTANCE;
        byte[] query = wire.query("owned-fakedns.example.test", type, 32001 + type);
        try (DatagramSocket socket = new DatagramSocket(null)) {
            network.bindSocket(socket);
            socket.connect(InetAddress.getByAddress(new byte[]{(byte)192, 0, 2, 53}), 53);
            socket.setSoTimeout((int)TIMEOUT_MILLIS);
            socket.send(new DatagramPacket(query, query.length));
            DatagramPacket packet = new DatagramPacket(new byte[512], 512);
            socket.receive(packet);
            byte[] response = Arrays.copyOf(packet.getData(), packet.getLength());
            List<InetAddress> addresses = wire.addresses(query, response);
            check(addresses.size() == 1, "XRAY_FAKEDNS_ANSWER_COUNT_" + type +
                "_RECORDS_" + wire.u16(response, 6) + "_RCODE_" + (wire.u16(response, 2) & 15));
            byte[] address = addresses.get(0).getAddress();
            boolean inRange = type == 1
                ? address.length == 4 && (address[0] & 255) == 198 && (address[1] & 254) == 18
                : address.length == 16 && Arrays.equals(new byte[]{0x20, 0x01, 0, 2, 0, 0}, Arrays.copyOf(address, 6));
            check(inRange, "XRAY_FAKEDNS_ANSWER_RANGE_" + type);
        }
    }

    private static boolean hasVpn(ConnectivityManager manager) {
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    private static void awaitVpn(ConnectivityManager manager, boolean present) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MILLIS;
        while (hasVpn(manager) != present && SystemClock.elapsedRealtime() < deadline) Thread.sleep(40);
        check(hasVpn(manager) == present, present ? "XRAY_TUN_VPN_NOT_VISIBLE" : "XRAY_TUN_DUPLICATE_NOT_RELEASED");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new Failure(reason);
    }
}
