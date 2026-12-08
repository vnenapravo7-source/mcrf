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

/** Separate signed QA UID using platform TLS against one fixed public HTTPS origin. */
public final class DionPublicHttpsProbeActivity extends Activity {
    static final String RECEIVER = "dion_probe_receiver";
    static final String VPN_HANDLE = "dion_probe_vpn_handle";
    static final String EGRESS = "dion_probe_egress";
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
        String egress = getIntent().getStringExtra(EGRESS);
        if (receiver == null || handle < 0 || egress == null || !egress.matches("[0-9.]{7,15}")) {
            finish();
            return;
        }
        worker.execute(() -> {
            Bundle report = checkHttps(handle, egress);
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

    private Bundle checkHttps(long handle, String expectedEgress) {
        Bundle report = new Bundle();
        report.putString("phase", "vpn");
        try {
            Network network = ownedVpn(handle);
            if (network == null) return report;
            report.putLong("networkHandle", network.getNetworkHandle());
            report.putString("phase", "dns");
            InetAddress[] addresses = network.getAllByName("www.cloudflare.com");
            if (addresses.length == 0) return report;
            for (InetAddress address : addresses) {
                if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isMulticastAddress()) return report;
            }
            report.putBoolean("dnsVerified", true);
            report.putString("phase", "https");
            HttpsURLConnection request = (HttpsURLConnection) network.openConnection(
                    new URL("https://www.cloudflare.com/cdn-cgi/trace"), Proxy.NO_PROXY);
            try {
                request.setConnectTimeout(12_000);
                request.setReadTimeout(12_000);
                request.setInstanceFollowRedirects(false);
                int status = request.getResponseCode();
                report.putInt("httpStatus", status);
                if (status != 200) return report;
                String actualEgress = null;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                        request.getInputStream(), StandardCharsets.US_ASCII))) {
                    for (int line = 0; line < 40; line++) {
                        String value = reader.readLine();
                        if (value == null) break;
                        if (value.startsWith("ip=")) actualEgress = value.substring(3);
                    }
                }
                if (!expectedEgress.equals(actualEgress) || ownedVpn(handle) == null) return report;
                report.putBoolean("egressVerified", true);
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
