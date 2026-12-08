package org.mcrf.engines.xrayprimary;

import android.content.Context;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.mcrf.engine.spi.v1.Engine;

/** Candidate for a separate primary module. The host owns VpnService and the provided TUN. */
public final class XrayEngine implements Engine {
    private final AtomicBoolean used = new AtomicBoolean();
    private final CountDownLatch stop = new CountDownLatch(1);
    private volatile Session activeSession;
    private long activeGeneration;

    public XrayEngine(Context context) {
        Objects.requireNonNull(context, "XRAY_HOST_CONTEXT");
    }

    @Override
    public String capabilitiesJson() {
        requireNativeContract();
        return "{\"schema\":1,\"kind\":\"xray-primary\",\"spi\":1,\"coreApi\":1,"
            + "\"tunPlanMode\":\"provided\",\"oneRunPerProcess\":true,\"profileProjection\":\"vless-raw-tls-v1\"}";
    }

    @Override
    public Validation validate(String profile, String settings) {
        try {
            tunPlanJson(profile, settings);
            return new Validation(true, "", "");
        } catch (LinkageError error) {
            return new Validation(false, "XRAY_NATIVE_UNAVAILABLE", "engine");
        } catch (Exception rejected) {
            if ("XRAY_FINGERPRINT_UNSUPPORTED".equals(rejected.getMessage())) {
                return new Validation(false, "XRAY_FINGERPRINT_UNSUPPORTED", "fingerprint");
            }
            return new Validation(false, "XRAY_PROFILE_UNSUPPORTED", "settings");
        }
    }

    @Override
    public String tunPlanJson(String profile, String settings) {
        requireNativeContract();
        try {
            return Xrayprimary.plan(profile, settings);
        } catch (Exception rejected) {
            String code = "XRAY_FINGERPRINT_UNSUPPORTED".equals(rejected.getMessage())
                    ? "XRAY_FINGERPRINT_UNSUPPORTED" : "XRAY_PROFILE_UNSUPPORTED";
            throw new IllegalArgumentException(code);
        }
    }

    @Override
    public void run(Request request, Host host) throws Exception {
        requireNativeContract();
        if (request.mode != Mode.VPN || request.tunAcquisition != TunAcquisition.PROVIDED
                || request.borrowedTunFd < 3 || !request.dialIpv4.isEmpty() || request.dnsBootstrapIpv4().length != 0) {
            throw new IllegalArgumentException("XRAY_RUN_INPUT_UNSUPPORTED");
        }
        final long generation = request.generation;
        if (host.platform().requiresVpnOwnerIsolation(generation)) {
            throw new IllegalStateException("XRAY_VPN_OWNER_ISOLATION_UNSUPPORTED");
        }
        if (!used.compareAndSet(false, true)) {
            throw new IllegalStateException("XRAY_FRESH_WORKER_REQUIRED");
        }
        if (stopping(host, generation)) return;

        final Session session;
        try {
            session = Xrayprimary.start(request.serverUrl, request.settingsJson, request.borrowedTunFd, fd -> {
                if (fd < 0 || fd > Integer.MAX_VALUE) return false;
                try {
                    return !stopping(host, generation)
                        && host.prepareSocket(generation, (int) fd)
                        && !stopping(host, generation);
                } catch (RuntimeException failure) {
                    return false;
                }
            });
        } catch (Exception failure) {
            throw new IOException("XRAY_START_FAILED");
        }
        if (session == null) throw new IOException("XRAY_START_FAILED");
        activeGeneration = generation;
        activeSession = session;
        try {
            if (!stopping(host, generation)) {
                host.state(generation, "RUNNING", "XRAY_STARTED");
            }
            while (!stopping(host, generation)) {
                final JSONArray output = new JSONArray(session.drainDiagnostics());
                for (int i = 0; i < output.length() && !stopping(host, generation); i++) {
                    host.state(generation, "ENGINE_DIAGNOSTIC_OUTPUT_V1", output.getString(i));
                }
                stop.await(250, TimeUnit.MILLISECONDS);
            }
        } finally {
            activeSession = null;
            session.close();
        }
    }

    public String[] activeConnectionRows(long generation) throws Exception {
        Session current = activeSession;
        if (current == null || generation != activeGeneration || stop.getCount() == 0) return null;
        JSONArray values = new JSONArray(current.activeConnections());
        if (values.length() < 1 || values.length() > 65) return null;
        String[] rows = new String[values.length()];
        for (int index = 0; index < rows.length; index++) {
            rows[index] = values.getString(index);
        }
        return activeSession == current && stop.getCount() != 0 ? rows : null;
    }

    public long exitHealth(long generation, int site, String address, int timeoutMs) {
        Session current = activeSession;
        if (current == null || generation != activeGeneration || stop.getCount() == 0) return -1;
        long result = current.exitHealth(site, address, timeoutMs);
        return activeSession == current && stop.getCount() != 0 ? result : -1;
    }

    @Override public void requestStop() { stop.countDown(); }
    @Override public Counters counters() { return Counters.unavailable(); }

    private boolean stopping(Host host, long generation) {
        return stop.getCount() == 0 || host.stopping(generation);
    }

    private static void requireNativeContract() {
        if (Xrayprimary.contract() != 1) throw new LinkageError("XRAY_NATIVE_CONTRACT");
        if (!"MCRF_XRAY_PRIMARY_FULL_PROFILE_V2".equals(Xrayprimary.fullProfileContract())) throw new LinkageError("XRAY_FULL_PROFILE_CONTRACT");
    }
}
