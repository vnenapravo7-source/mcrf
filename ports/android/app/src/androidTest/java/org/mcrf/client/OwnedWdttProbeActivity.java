package org.mcrf.client;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.util.Base64;

import java.io.ByteArrayInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Separate test APK UID. No main APK or Kotlin runtime dependencies in this process. */
public final class OwnedWdttProbeActivity extends Activity {
    private static final String ISOLATED_CALLER = "org.mcrf.client.onboardingfixture";
    private static final String BOUND_SESSION_CALLER = "org.mcrf.client";
    static final String RECEIVER = "probe_receiver";
    static final String CERTIFICATE = "probe_certificate";
    static final String VPN_HANDLE = "probe_vpn_handle";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null || !admittedCaller()) {
            finish();
            return;
        }
        ResultReceiver receiver = getIntent().getParcelableExtra(RECEIVER);
        String certificate = getIntent().getStringExtra(CERTIFICATE);
        long expectedHandle = getIntent().getLongExtra(VPN_HANDLE, -1);
        if (receiver == null || certificate == null || certificate.length() < 32
                || certificate.length() > 4096 || expectedHandle < 0) {
            finish();
            return;
        }
        worker.execute(() -> {
            Bundle report = probe(certificate, expectedHandle);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    receiver.send(RESULT_OK, report);
                    finish();
                }
            });
        });
    }

    private boolean admittedCaller() {
        String caller = getCallingPackage();
        if ((!ISOLATED_CALLER.equals(caller) && !BOUND_SESSION_CALLER.equals(caller))
                || !(caller + ".test").equals(getPackageName())) return false;
        PackageManager manager = getPackageManager();
        try {
            android.content.pm.ApplicationInfo app = manager.getApplicationInfo(caller, 0);
            return (app.flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                    && app.uid != Process.myUid()
                    && manager.checkSignatures(Process.myUid(), app.uid) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    private Bundle probe(String encoded, long expectedHandle) {
        Bundle report = new Bundle();
        report.putString("probeState", "certificate");
        try {
            SSLContext tls = ownedTls(encoded);
            report.putString("probeState", "network");
            ConnectivityManager manager = getSystemService(ConnectivityManager.class);
            Network network = null;
            long deadline = SystemClock.elapsedRealtime() + 4_000;
            while (network == null && !Thread.currentThread().isInterrupted()
                    && SystemClock.elapsedRealtime() < deadline) {
                network = ownedDefaultVpn(manager, expectedHandle);
                if (network == null) SystemClock.sleep(80);
            }
            if (network == null) return report;
            report.putLong("networkHandle", network.getNetworkHandle());

            long start = SystemClock.elapsedRealtime();
            try {
                int status = httpsStatus(network, tls);
                report.putInt("httpStatus", status);
                if (status == 204) report.putLong("httpsReadyElapsedMs", SystemClock.elapsedRealtime());
            } catch (Exception error) {
                report.putString("httpsFailure1", error.getClass().getSimpleName());
            }
            report.putLong("httpsMs", SystemClock.elapsedRealtime() - start);
            if (Thread.currentThread().isInterrupted() || ownedDefaultVpn(manager, expectedHandle) == null) return report;

            start = SystemClock.elapsedRealtime();
            try {
                report.putBoolean("dnsVerified", verifyDns(network));
            } catch (Exception ignored) {
                report.putBoolean("dnsVerified", false);
            }
            report.putLong("dnsMs", SystemClock.elapsedRealtime() - start);
            if (ownedDefaultVpn(manager, expectedHandle) != null) report.putString("probeState", "complete");
        } catch (Exception ignored) {
            // Return fixed diagnostic fields only. Certificate data and exception text stay private.
        }
        return report;
    }

    private static Network ownedDefaultVpn(ConnectivityManager manager, long handle) {
        Network active = manager.getActiveNetwork();
        if (active == null || active.getNetworkHandle() != handle) return null;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(active);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                ? active : null;
    }

    private static SSLContext ownedTls(String encoded) throws Exception {
        byte[] der = Base64.decode(encoded, Base64.NO_WRAP);
        ByteArrayInputStream input = new ByteArrayInputStream(der);
        Certificate certificate = CertificateFactory.getInstance("X.509").generateCertificate(input);
        if (input.available() != 0 || !Arrays.equals(der, certificate.getEncoded())) {
            throw new IllegalArgumentException("Expected one exact DER certificate");
        }
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        store.setCertificateEntry("owned-wdtt-target", certificate);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, trust.getTrustManagers(), null);
        return tls;
    }

    private static boolean verifyDns(Network network) throws Exception {
        byte[] query = {0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0,
                11, 'o', 'w', 'n', 'e', 'd', '-', 'c', 's', 'q', 't', 't', 4, 't', 'e', 's', 't', 0, 0, 1, 0, 1};
        byte[] id = new byte[2];
        new SecureRandom().nextBytes(id);
        System.arraycopy(id, 0, query, 0, id.length);
        byte[] answer = {(byte) 0xc0, 0x0c, 0, 1, 0, 1, 0, 0, 0, 0, 0, 4, (byte) 192, 0, 2, 80};
        byte[] expected = Arrays.copyOf(query, query.length + answer.length);
        expected[2] = (byte) 0x81;
        expected[3] = (byte) 0x80;
        expected[7] = 1;
        System.arraycopy(answer, 0, expected, query.length, answer.length);
        InetAddress address = InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 53});
        try (DatagramSocket socket = new DatagramSocket()) {
            network.bindSocket(socket);
            socket.connect(new InetSocketAddress(address, 53));
            socket.setSoTimeout(5_000);
            socket.send(new DatagramPacket(query, query.length));
            DatagramPacket response = new DatagramPacket(new byte[513], 513);
            socket.receive(response);
            return Arrays.equals(expected, Arrays.copyOf(response.getData(), response.getLength()));
        }
    }

    private static int httpsStatus(Network network, SSLContext tls) throws Exception {
        HttpsURLConnection request = (HttpsURLConnection) network.openConnection(
                new URL("https://192.0.2.80/generate_204"), Proxy.NO_PROXY);
        try {
            request.setSSLSocketFactory(tls.getSocketFactory());
            request.setConnectTimeout(5_000);
            request.setReadTimeout(5_000);
            request.setInstanceFollowRedirects(false);
            return request.getResponseCode();
        } finally {
            request.disconnect();
        }
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
