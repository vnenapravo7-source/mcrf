package org.mcrf.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.system.Os;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/** Actual private ProbeService on the disposable app, using only SDK entry points. */
final class ProbeRoundDeviceChecks {
    static void run(Instrumentation test, Bundle report) throws Exception {
        Context context = test.getTargetContext();
        check("org.mcrf.client.onboardingfixture".equals(context.getPackageName()), "Disposable fixture required");
        Activity activity = test.startActivitySync(new Intent().setClassName(context, "org.mcrf.client.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("test_no_prompts", true));
        try {
            InetAddress address = physicalAddress(context);
            try (Origin origin = new Origin(address)) {
                report.putLong("firstRound20Ms", measure(context, origin, 20, "first"));
                report.putLong("immediateSecondRoundMs", measure(context, origin, 1, "second"));
                check(origin.responses.get() == 21, "Both rounds must reach the owned HTTP origin");
                report.putString("probe", "PASS: real sing-box ProbeService, 20/20 plus immediate 1/1, complete progress, owned HEAD fixture");
                report.putString("result", "PASS");
            }
        } finally {
            test.runOnMainSync(activity::finish);
        }
    }

    static InetAddress physicalAddress(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        long until = SystemClock.elapsedRealtime() + 5_000;
        do {
            Network[] available = manager.getAllNetworks();
            for (Network network : available) {
                NetworkCapabilities caps = manager.getNetworkCapabilities(network);
                check(caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    "Owned probe requires a physical network with no active VPN");
            }
            Network selected = manager.getActiveNetwork();
            InetAddress primary = ipv4(manager.getLinkProperties(selected));
            if (primary != null) return primary;
            for (Network network : available) {
                NetworkCapabilities caps = manager.getNetworkCapabilities(network);
                if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                InetAddress fallback = ipv4(manager.getLinkProperties(network));
                if (fallback != null) return fallback;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new IllegalStateException("Owned HEAD fixture requires IPv4 on a physical network with internet capability");
    }

    private static InetAddress ipv4(LinkProperties link) {
        if (link != null) for (LinkAddress address : link.getLinkAddresses()) {
            InetAddress ip = address.getAddress();
            if (ip instanceof Inet4Address && !ip.isLinkLocalAddress() && !ip.isLoopbackAddress()) return ip;
        }
        return null;
    }

    private static long measure(Context context, Origin origin, int count, String marker) throws Exception {
        Set<String> ids = new HashSet<>();
        JSONArray servers = new JSONArray();
        JSONArray outbounds = new JSONArray();
        for (int i = 0; i < count; i++) {
            String id = String.format(Locale.ROOT, "%064x", i + 1);
            String tag = "probe-fixture-" + i;
            ids.add(id);
            servers.put(new JSONObject().put("id", id).put("tag", tag));
            outbounds.put(new JSONObject().put("type", "direct").put("tag", tag));
        }
        JSONObject config = new JSONObject().put("outbounds", outbounds)
            .put("route", new JSONObject().put("final", "probe-fixture-0"));
        JSONObject request = new JSONObject().put("backend", "singbox").put("config", config)
            .put("url", origin.url(marker)).put("servers", servers).put("carriers", new JSONArray());
        File file = new File(context.getCacheDir(), "mcrf-probe-input-" + UUID.randomUUID() + ".json");
        Intent service = new Intent().setClassName(context, "org.mcrf.client.ProbeService");
        check(file.createNewFile(), "Probe fixture input collision");
        boolean completed = false;
        try {
            Os.chmod(file.getAbsolutePath(), 0600);
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(request.toString().getBytes(StandardCharsets.UTF_8));
            }
            CountDownLatch result = new CountDownLatch(1);
            Set<String> progress = new HashSet<>();
            Bundle finalResult = new Bundle();
            ResultReceiver receiver = new ResultReceiver(new Handler(Looper.getMainLooper())) {
                @Override protected void onReceiveResult(int code, Bundle data) {
                    if (code == 2) {
                        if (data == null || !progress.add(data.getString("id"))) finalResult.putBoolean("badProgress", true);
                        return;
                    }
                    if (data != null) finalResult.putAll(data);
                    finalResult.putInt("code", code);
                    result.countDown();
                }
            };
            long start = SystemClock.elapsedRealtime();
            Parcel wire = Parcel.obtain();
            ResultReceiver portableReceiver;
            try {
                receiver.writeToParcel(wire, 0);
                wire.setDataPosition(0);
                portableReceiver = ResultReceiver.CREATOR.createFromParcel(wire);
            } finally {
                wire.recycle();
            }
            context.startForegroundService(service.putExtra("input", file.getAbsolutePath()).putExtra("result", portableReceiver));
            check(result.await(45, TimeUnit.SECONDS), "ProbeService did not return a terminal result");
            completed = true;
            check(finalResult.getInt("code", -1) == 0 && "singbox".equals(finalResult.getString("backend")),
                "ProbeService failed: " + finalResult.getString("error", "missing or invalid terminal data"));
            Bundle delays = finalResult.getBundle("delays");
            check(delays != null && delays.keySet().equals(ids), "Incomplete ProbeService results");
            check(progress.equals(ids) && !finalResult.getBoolean("badProgress"), "Missing or repeated progress IDs");
            for (String id : ids) check(delays.getLong(id,-1) >= 60, "Result did not include the controlled HEAD delay");
            return SystemClock.elapsedRealtime() - start;
        } finally {
            if (!completed) context.stopService(service);
            file.delete();
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private static final class Origin implements AutoCloseable {
        final AtomicInteger responses = new AtomicInteger();
        private final ServerSocket socket;
        private final ExecutorService clients = Executors.newFixedThreadPool(16);
        private final Thread accept;

        Origin(InetAddress address) throws IOException {
            socket = new ServerSocket(0, 32, address);
            accept = new Thread(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        clients.execute(() -> respond(client));
                    } catch (IOException closed) { return; }
                }
            }, "owned-probe-fixture");
            accept.start();
        }

        String url(String marker) { return "http://" + socket.getInetAddress().getHostAddress() + ":" + socket.getLocalPort() + "/" + marker; }

        private void respond(Socket client) {
            try (Socket connection = client) {
                connection.setSoTimeout(3000);
                BufferedReader input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                String request = input.readLine();
                if (!"HEAD /first HTTP/1.1".equals(request) && !"HEAD /second HTTP/1.1".equals(request)) return;
                int size = request.length();
                for (String line; (line = input.readLine()) != null && !line.isEmpty();) {
                    size += line.length();
                    if (size > 8192) return;
                }
                SystemClock.sleep(80);
                responses.incrementAndGet();
                connection.getOutputStream().write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                connection.getOutputStream().flush();
            } catch (IOException ignored) { /* Missing requests fail the expected response count. */ }
        }

        @Override public void close() throws Exception {
            socket.close();
            accept.join(5000);
            clients.shutdown();
            check(!accept.isAlive() && clients.awaitTermination(5, TimeUnit.SECONDS), "Owned origin did not stop");
        }
    }
}
