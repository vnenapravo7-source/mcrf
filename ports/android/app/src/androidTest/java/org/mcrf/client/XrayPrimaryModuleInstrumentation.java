package org.mcrf.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import dalvik.system.PathClassLoader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.JSONArray;
import org.json.JSONObject;
import org.mcrf.engine.spi.v1.Engine;

/** Signed candidate load smoke in the isolated host, with no VPN or network. */
public final class XrayPrimaryModuleInstrumentation extends Instrumentation {
    private static final String FIXTURE = "org.mcrf.client.onboardingfixture";
    private static final String PACKAGE = "org.mcrf.engines.xrayprimary";
    private static final String ENTRY = PACKAGE + ".XrayEngine";
    private static final String LIB = "libxray_primary.so";
    private static final String ENGINE = "org.mcrf.engine.spi.v1.Engine";
    private static final String PLATFORM = "org.mcrf.engine.spi.v1.Platform";
    private static final String RECEIPT = "45136205c6b7964c201d027a2582bf76876ed9bcdb1133632641b42628d79119";
    private static final String SOURCE = "d390907d4c3f00b2ba42815f0f8881a3597d93805d7436ce2ab20cf08e02b764";
    private static final String COMMIT = "e662c22ab1096883c4df200a0e8068a89da04df1";
    private static final String PROFILE = "{\"address\":\"192.0.2.1\",\"port\":443,"
        + "\"id\":\"00112233-4455-6677-8899-aabbccddeeff\",\"serverName\":\"owned.example.test\"}";
    private static final String SETTINGS = "{\"schema\":1,\"mode\":\"vpn\",\"mtu\":1400,\"dns\":[\"192.0.2.53\"]}";

    private String apkHash;
    private String abi;
    private String scenario;
    private String fixtureSha256;
    private String fixtureSourceSha256;
    private String fixtureReceiptSha256;
    private String phase = "INPUT";

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        apkHash = arguments == null ? null : arguments.getString("apksha256");
        abi = arguments == null ? null : arguments.getString("abi");
        scenario = arguments == null ? null : arguments.getString("scenario");
        fixtureSha256 = arguments == null ? null : arguments.getString("fixturesha256");
        fixtureSourceSha256 = arguments == null ? null : arguments.getString("fixturesourcesha256");
        fixtureReceiptSha256 = arguments == null ? null : arguments.getString("fixturereceiptsha256");
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            runSmoke();
            String success = "XRAY_PRIMARY_SIGNED_LOAD_AND_REJECTION_PASS";
            if ("tun-ownership".equals(scenario)) success = "XRAY_PRIMARY_SIGNED_TUN_OWNERSHIP_PASS";
            if ("loader-tun-ownership".equals(scenario)) success = "XRAY_PRIMARY_HOST_LOADER_TUN_OWNERSHIP_PASS";
            if (perAbi()) success = "XRAY_PRIMARY_HOST_LOADER_PER_ABI_TUN_PASS";
            if ("loader-owned-traffic".equals(scenario)) success = "XRAY_PRIMARY_HOST_LOADER_OWNED_TCP_DNS_PASS";
            if (ownedCa()) success = "XRAY_PRIMARY_HOST_LOADER_OWNED_CA_TCP_DNS_PASS";
            if (fakeDns()) success = "XRAY_PRIMARY_OWNED_FAKEDNS_IPV4_IPV6_TCP_PASS";
            if (addressRules()) success = "XRAY_PRIMARY_SIGNED_ADDRESS_RULES_AND_FAKEDNS_TUN_PASS";
            result.putString("result", success);
            result.putString("abi", abi);
            finish(Activity.RESULT_OK, result);
        } catch (Exception | LinkageError failure) {
            result.putString("result", "XRAY_PRIMARY_SMOKE_FAILED");
            result.putString("phase", phase);
            result.putString("errorType", failure.getClass().getSimpleName());
            if (failure instanceof XrayPrimaryTunOwnershipChecks.Failure ||
                    failure instanceof XrayPrimaryOwnedTrafficChecks.Failure) {
                result.putString("reason", failure.getMessage());
            }
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void runSmoke() throws Exception {
        Context context = getTargetContext();
        check(FIXTURE.equals(context.getPackageName()) && (FIXTURE + ".test").equals(getContext().getPackageName()));
        check(apkHash != null && apkHash.matches("[a-fA-F0-9]{64}"));
        if (fakeDns() || addressRules()) check(fixtureSourceSha256 != null && fixtureSourceSha256.matches("[a-f0-9]{64}") &&
            fixtureReceiptSha256 != null && fixtureReceiptSha256.matches("[a-f0-9]{64}"));
        check(scenario == null || "tun-ownership".equals(scenario) || "loader-tun-ownership".equals(scenario) ||
            "loader-owned-traffic".equals(scenario) || ownedCa() || perAbi() || addressRules());
        apkHash = apkHash.toLowerCase(Locale.ROOT);
        boolean arm = "arm64-v8a".equals(abi);
        check(arm || "x86_64".equals(abi));
        String arch = System.getProperty("os.arch", "");
        check(Process.is64Bit() && Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains(abi) &&
            (arm ? Arrays.asList("aarch64", "arm64").contains(arch) : Arrays.asList("x86_64", "amd64").contains(arch)));

        phase = "INSTALLED_IDENTITY";
        PackageManager pm = context.getPackageManager();
        Set<Signature> trusted = signers(inspect(pm, FIXTURE));
        check(trusted.equals(signers(inspect(pm, getContext().getPackageName()))));
        PackageInfo module = verifiedModule(pm, trusted, ownedCa());
        if ("loader-tun-ownership".equals(scenario) || "loader-owned-traffic".equals(scenario) || ownedCa() || perAbi() || addressRules()) {
            runHostLoaderSmoke(context);
            return;
        }
        File apk = new File(module.applicationInfo.sourceDir).getCanonicalFile();
        check(apk.isFile() && apkHash.equals(sha(new FileInputStream(apk))));

        phase = "EXTRACTED_ABI";
        File libraryDir = new File(module.applicationInfo.nativeLibraryDir).getCanonicalFile();
        File library = new File(libraryDir, LIB);
        check(library.getCanonicalFile().getParentFile().equals(libraryDir) && library.isFile());
        try (ZipFile zip = new ZipFile(apk)) {
            Set<String> names = new HashSet<>();
            for (java.util.Enumeration<? extends ZipEntry> rows = zip.entries(); rows.hasMoreElements();) {
                ZipEntry row = rows.nextElement();
                if (!row.isDirectory() && row.getName().startsWith("lib/")) check(names.add(row.getName()));
            }
            check(names.equals(new HashSet<>(Arrays.asList("lib/arm64-v8a/" + LIB, "lib/x86_64/" + LIB))));
            ZipEntry selected = zip.getEntry("lib/" + abi + "/" + LIB);
            check(selected.getSize() == library.length() &&
                sha(zip.getInputStream(selected)).equals(sha(new FileInputStream(library))));
        }
        try (InputStream input = new FileInputStream(library)) {
            byte[] elf = new byte[20];
            new java.io.DataInputStream(input).readFully(elf);
            check(elf[0] == 0x7f && elf[1] == 'E' && elf[2] == 'L' && elf[3] == 'F' &&
                elf[4] == 2 && elf[5] == 1 && (elf[16] & 255) == 3 && elf[17] == 0 &&
                (elf[18] & 255) == (arm ? 183 : 62) && elf[19] == 0);
        }

        phase = "CLASSLOADER";
        ClassLoader parent = context.getClassLoader();
        Class<?> spi = Class.forName(ENGINE, false, parent);
        Class<?> platform = Class.forName(PLATFORM, false, parent);
        check(spi.getClassLoader() == parent && platform.getClassLoader() == parent);
        PathClassLoader loader = new PathClassLoader(apk.getPath(), libraryDir.getPath(), parent);
        for (String name : Arrays.asList(ENTRY, PACKAGE + ".Xrayprimary", PACKAGE + ".SocketOwner",
                PACKAGE + ".Session", "go.Seq")) {
            check(Class.forName(name, false, loader).getClassLoader() == loader);
        }
        Class<?> entry = Class.forName(ENTRY, false, loader);
        check(spi.isAssignableFrom(entry) && Class.forName(ENGINE, false, loader) == spi &&
            Class.forName(PLATFORM, false, loader) == platform);
        PackageInfo after = verifiedModule(pm, trusted, false);
        check(after.getLongVersionCode() == module.getLongVersionCode() && after.lastUpdateTime == module.lastUpdateTime &&
            after.applicationInfo.sourceDir.equals(module.applicationInfo.sourceDir) &&
            after.applicationInfo.nativeLibraryDir.equals(module.applicationInfo.nativeLibraryDir) &&
            apkHash.equals(sha(new FileInputStream(apk))));

        phase = "NATIVE_FACTORY";
        Engine engine = (Engine) entry.getConstructor(Context.class).newInstance(context.getApplicationContext());
        Engine.Validation accepted = verifyNativePreflight(engine);
        if ("tun-ownership".equals(scenario)) {
            phase = "REAL_TUN_OWNERSHIP";
            XrayPrimaryTunOwnershipChecks.verify(context, engine, PROFILE, SETTINGS, accepted);
        } else {
            phase = "NATIVE_PIPE_REJECTION";
            rejectPipe(context, parent, spi, platform, engine, accepted);
        }
    }

    private void runHostLoaderSmoke(Context context) throws Exception {
        ClientXrayPrimaryLoader loader = ClientXrayPrimaryLoader.INSTANCE;
        Set<String> abis = perAbi() ? java.util.Collections.singleton(abi) : new HashSet<>(Arrays.asList("arm64-v8a", "x86_64"));
        long version = expectedVersion(ownedCa());
        String source = expectedSource(ownedCa());
        String wrongHash = (apkHash.charAt(0) == '0' ? "1" : "0") + apkHash.substring(1);
        phase = "HOST_LOADER_WRONG_APK_HASH";
        boolean denied = false;
        try {
            loader.load(context, new ClientXrayPrimaryIdentity.Pin(wrongHash, version, COMMIT, source, abis));
        } catch (IllegalArgumentException rejection) {
            denied = "XRAY_PRIMARY_APK_HASH".equals(rejection.getMessage());
        }
        check(denied);

        phase = "HOST_LOADER_TRUSTED_APK";
        Engine engine = loader.load(context, new ClientXrayPrimaryIdentity.Pin(apkHash, version, COMMIT, source, abis));
        check(ENTRY.equals(engine.getClass().getName()) &&
            engine.getClass().getClassLoader() instanceof PathClassLoader &&
            engine.getClass().getClassLoader().getParent() == context.getClassLoader());
        Engine.Validation accepted = verifyNativePreflight(engine);
        if (addressRules()) {
            phase = "NATIVE_ADDRESS_RULES";
            JSONObject rule = new JSONObject().put("target", "block")
                .put("cidrs", new JSONArray().put("192.0.2.0/24"))
                .put("domains", new JSONArray().put("full:fixture.example.test"));
            JSONObject rulesPlan = new JSONObject(SETTINGS).put("addressRules", new JSONArray().put(rule));
            check(engine.validate(PROFILE, rulesPlan.toString()).supported);
            rule.put("domains", new JSONArray().put("regexp:.*"));
            check(!engine.validate(PROFILE, rulesPlan.toString()).supported);
            phase = "ANDROID_TUN_FAKEDNS";
            rule.put("domains", new JSONArray().put("full:fixture.example.test"));
            rulesPlan.put("fakeIp", true).put("fakeIpv6", true);
            Engine.Validation fakeDns = engine.validate(PROFILE, rulesPlan.toString());
            check(fakeDns.supported);
            XrayPrimaryTunOwnershipChecks.verifyFakeDns(context, engine, PROFILE, rulesPlan.toString(), fakeDns);
            return;
        }
        if ("loader-owned-traffic".equals(scenario) || ownedCa()) {
            phase = "OWNED_TCP_DNS";
            XrayPrimaryOwnedTrafficChecks.verify(context, engine, fixtureSha256, ownedCa(), fakeDns());
        } else {
            phase = "REAL_TUN_OWNERSHIP";
            XrayPrimaryTunOwnershipChecks.verify(context, engine, PROFILE, SETTINGS, accepted);
        }
    }

    private boolean ownedCa() {
        return "loader-owned-ca-traffic".equals(scenario) || fakeDns();
    }

    private boolean fakeDns() {
        return "loader-owned-ca-fakedns".equals(scenario);
    }

    private boolean addressRules() {
        return "loader-address-rules-preflight".equals(scenario);
    }

    private long expectedVersion(boolean ownedCa) {
        return addressRules() ? 3L : ownedCa ? XrayOwnedCaFixture.VERSION_CODE : 1L;
    }

    private String expectedSource(boolean ownedCa) {
        return fakeDns() || addressRules() ? fixtureSourceSha256 : ownedCa ? XrayOwnedCaFixture.SOURCE : SOURCE;
    }

    private String expectedReceipt(boolean ownedCa) {
        return fakeDns() || addressRules() ? fixtureReceiptSha256 : ownedCa ? XrayOwnedCaFixture.RECEIPT : RECEIPT;
    }

    private boolean perAbi() {
        return "loader-per-abi-tun".equals(scenario);
    }

    private Engine.Validation verifyNativePreflight(Engine engine) throws Exception {
        phase = "NATIVE_CAPABILITIES";
        JSONObject caps = new JSONObject(engine.capabilitiesJson());
        check(caps.getInt("schema") == 1 && caps.getInt("spi") == 1 && caps.getInt("coreApi") == 1 &&
            "xray-primary".equals(caps.getString("kind")) && "provided".equals(caps.getString("tunPlanMode")) &&
            caps.getBoolean("oneRunPerProcess") &&
            (ownedCa() ? XrayOwnedCaFixture.NATIVE_PROJECTION : "vless-raw-tls-v1")
                .equals(caps.getString("profileProjection")));
        phase = "NATIVE_VALIDATION";
        Engine.Validation accepted = engine.validate(PROFILE, SETTINGS);
        check(accepted.supported && accepted.mode == Engine.Mode.VPN &&
            accepted.tunAcquisition == Engine.TunAcquisition.PROVIDED);
        phase = "NATIVE_TUN_PLAN";
        JSONObject plan = new JSONObject(engine.tunPlanJson(PROFILE, SETTINGS));
        check(plan.getInt("schema") == 1 && plan.getInt("mtu") == 1400 &&
            exactStrings(plan.getJSONArray("dns"), "192.0.2.53") &&
            exactStrings(plan.getJSONArray("routes"), "0.0.0.0/0", "::/0") &&
            exactStrings(plan.getJSONArray("addresses"), "10.89.0.2/32", "fd00:89::2/128") &&
            plan.getJSONArray("excludedApps").length() == 0);
        phase = "NATIVE_UNSUPPORTED_CONFIG";
        String unsupported = new JSONObject(SETTINGS).put("routes", new JSONArray()).toString();
        Engine.Validation rejected = engine.validate(PROFILE, unsupported);
        check(!rejected.supported && "XRAY_PROFILE_UNSUPPORTED".equals(rejected.code));
        return accepted;
    }

    private static boolean exactStrings(JSONArray actual, String... expected) {
        if (actual.length() != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (!expected[i].equals(actual.opt(i))) return false;
        }
        return true;
    }

    private void rejectPipe(Context context, ClassLoader parent, Class<?> spi, Class<?> platform,
                            Object engine, Object accepted) throws Exception {
        Class<?> requestType = Class.forName(ENGINE + "$Request", false, parent);
        Class<?> hostType = Class.forName(ENGINE + "$Host", false, parent);
        Class<?> mode = Class.forName(ENGINE + "$Mode", false, parent);
        long deadline = SystemClock.elapsedRealtime() + 5000;
        Object callbacks = Proxy.newProxyInstance(parent, new Class<?>[] {platform}, (self, method, args) -> {
            if (method.getName().equals("requiresVpnOwnerIsolation")) return false;
            throw new IllegalStateException("UNEXPECTED_PLATFORM_CALLBACK");
        });
        AtomicInteger sockets = new AtomicInteger();
        AtomicInteger states = new AtomicInteger();
        Object host = Proxy.newProxyInstance(parent, new Class<?>[] {hostType}, (self, method, args) -> {
            switch (method.getName()) {
                case "stopping": return SystemClock.elapsedRealtime() >= deadline;
                case "prepareSocket": sockets.incrementAndGet(); return false;
                case "state": states.incrementAndGet(); return null;
                case "packageName": return context.getPackageName();
                case "platform": return callbacks;
                default: throw new IllegalStateException("UNEXPECTED_HOST_CALLBACK");
            }
        });
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ParcelFileDescriptor read = pipe[0]; ParcelFileDescriptor write = pipe[1]) {
            Object request = requestType.getConstructor(long.class, int.class, String.class, String.class,
                String.class, String.class, long.class, String[].class, mode, accepted.getClass())
                .newInstance(1L, read.getFd(), SETTINGS, PROFILE, "", context.getCacheDir().getPath(), 0L,
                    new String[0], mode.getField("VPN").get(null), accepted);
            boolean denied = false;
            try {
                spi.getMethod("run", requestType, hostType).invoke(engine, request, host);
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause();
                denied = cause instanceof IOException && "XRAY_START_FAILED".equals(cause.getMessage());
            } finally {
                spi.getMethod("requestStop").invoke(engine);
            }
            check(denied && sockets.get() == 0 && states.get() == 0);
            Os.fcntlInt(read.getFileDescriptor(), OsConstants.F_GETFD, 0);
        }
    }

    private PackageInfo verifiedModule(PackageManager pm, Set<Signature> trusted, boolean ownedCa) throws Exception {
        PackageInfo info = inspect(pm, PACKAGE);
        check(PACKAGE.equals(info.packageName) && trusted.equals(signers(info)) && info.applicationInfo != null &&
            info.getLongVersionCode() == expectedVersion(ownedCa));
        Bundle meta = info.applicationInfo.metaData;
        check(info.applicationInfo.enabled && info.applicationInfo.minSdkVersion <= Build.VERSION.SDK_INT &&
            (info.applicationInfo.splitSourceDirs == null || info.applicationInfo.splitSourceDirs.length == 0) &&
            meta != null && "xray-primary".equals(meta.getString("org.mcrf.engines.kind")) &&
            meta.getInt("org.mcrf.engines.primary-core") == 1 && meta.getInt("org.mcrf.engine.spi.version") == 1 &&
            meta.getInt("org.mcrf.engine.core.api") == 1 && meta.getInt("org.mcrf.engines.core-api") == 1 &&
            ENTRY.equals(meta.getString("org.mcrf.engine.entry")) && ENTRY.equals(meta.getString("org.mcrf.engines.entry")) &&
            (perAbi() ? abi : "arm64-v8a,x86_64").equals(meta.getString("org.mcrf.engine.abis")) &&
            "throneproj/xray-core".equals(meta.getString("org.mcrf.engines.source.repository")) &&
            COMMIT.equals(meta.getString("org.mcrf.engines.source.version")) &&
            expectedSource(ownedCa).equals(meta.getString("org.mcrf.engines.source.sha256")) &&
            expectedReceipt(ownedCa)
                .equals(meta.getString("org.mcrf.engines.xray-primary.candidate-receipt")));
        return info;
    }

    private static PackageInfo inspect(PackageManager pm, String name) throws Exception {
        return pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_META_DATA);
    }

    private static Set<Signature> signers(PackageInfo info) {
        check(info.signingInfo != null);
        Signature[] signatures = info.signingInfo.getApkContentsSigners();
        check(signatures != null && signatures.length > 0);
        return new HashSet<>(Arrays.asList(signatures));
    }

    private static String sha(InputStream input) throws Exception {
        try (InputStream source = input) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (int count; (count = source.read(buffer)) != -1;) digest.update(buffer, 0, count);
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) {
                result.append(Character.forDigit((value >>> 4) & 15, 16)).append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        }
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalStateException("XRAY_SMOKE_ASSERTION_FAILED");
    }
}
