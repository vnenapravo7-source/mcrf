package org.mcrf.client;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;

/** Separate signed QA UID: exact namespace DNS and pinned ephemeral certificate HTTPS204; hostname verification retained. */
public final class TeamsOwnedHttpsProbeActivity extends Activity {
    static final String RECEIVER = "teams_owned_probe_receiver";
    static final String VPN_HANDLE = "teams_owned_probe_vpn_handle";
    static final String CERTIFICATE = "teams_owned_probe_certificate";
    private static final String CALLER = "org.mcrf.client.onboardingfixture";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null || !admittedCaller()) {
            finish();
            return;
        }
        ResultReceiver receiver = getIntent().getParcelableExtra(RECEIVER);
        long handle = getIntent().getLongExtra(VPN_HANDLE, -1);
        String certificate = getIntent().getStringExtra(CERTIFICATE);
        if (receiver == null || handle < 0 || certificate == null || certificate.length() < 100 || certificate.length() > 8192) {
            finish();
            return;
        }
        worker.execute(() -> {
            Bundle report = checkHttps(handle, certificate);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    receiver.send(RESULT_OK, report);
                    finish();
                }
            });
        });
    }

    private boolean admittedCaller() {
        if (!(CALLER + ".test").equals(getPackageName()) || !CALLER.equals(getCallingPackage())) return false;
        try {
            ApplicationInfo caller = getPackageManager().getApplicationInfo(CALLER, 0);
            return (caller.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                    && caller.uid != Process.myUid()
                    && getPackageManager().checkSignatures(Process.myUid(), caller.uid) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException error) {
            return false;
        }
    }

    private Network ownedVpn(long handle) {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        Network network = manager.getActiveNetwork();
        if (network == null || network.getNetworkHandle() != handle) return null;
        NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ? network : null;
    }

    private Bundle checkHttps(long handle, String certificate) {
        Bundle report = new Bundle();
        report.putString("phase", "vpn");
        try {
            Network network = ownedVpn(handle);
            if (network == null) return report;
            report.putLong("networkHandle", network.getNetworkHandle());
            report.putString("phase", "dns");
            InetAddress[] addresses = network.getAllByName("owned-csqtt.test");
            if (addresses.length != 1 || !"192.0.2.80".equals(addresses[0].getHostAddress())) return report;
            report.putBoolean("dnsVerified", true);
            report.putString("phase", "https");
            HttpsURLConnection request = (HttpsURLConnection) network.openConnection(
                    new URL("https://192.0.2.80/generate_204"), Proxy.NO_PROXY);
            try {
                java.security.KeyStore store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
                store.load(null, null);
                byte[] der = android.util.Base64.decode(certificate, android.util.Base64.DEFAULT);
                java.security.cert.Certificate trusted = java.security.cert.CertificateFactory.getInstance("X.509")
                        .generateCertificate(new java.io.ByteArrayInputStream(der));
                store.setCertificateEntry("owned-peer", trusted);
                javax.net.ssl.TrustManagerFactory trust = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
                trust.init(store);
                javax.net.ssl.SSLContext tls = javax.net.ssl.SSLContext.getInstance("TLS");
                tls.init(null, trust.getTrustManagers(), null);
                request.setSSLSocketFactory(tls.getSocketFactory());
                request.setConnectTimeout(12_000);
                request.setReadTimeout(12_000);
                request.setInstanceFollowRedirects(false);
                int status = request.getResponseCode();
                report.putInt("httpStatus", status);
                if (status != 204 || ownedVpn(handle) == null) return report;
                report.putLong("httpsReadyElapsedMs", SystemClock.elapsedRealtime());
                report.putString("phase", "complete");
            } finally {
                request.disconnect();
            }
        } catch (Exception error) {
            report.putString("failureClass", error.getClass().getSimpleName());
        }
        return report;
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
