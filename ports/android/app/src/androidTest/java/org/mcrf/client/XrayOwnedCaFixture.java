package org.mcrf.client;

import java.io.ByteArrayInputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.util.Arrays;
import java.util.Base64;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

/** Per-run trust anchor for the distinct owned-CA fixture. Never changes Android or process defaults. */
final class XrayOwnedCaFixture {
    static final long VERSION_CODE = 2;
    static final String RECEIPT = "0533d9abc13a867fbb6e2d9e592db0d99acbfe3573d5f91af7f8fc498d87663b";
    static final String SOURCE = "0b68ee339d3fc5f2f9bdb0833412b5d3301113056dd962cd1c00d4d8f0ac6f04";
    static final String NATIVE_PROJECTION = "vless-raw-tls-owned-ca-fixture-v1";

    private XrayOwnedCaFixture() {}

    static SSLSocketFactory newSocketFactory(String canonicalDer) throws Exception {
        require(canonicalDer != null && !canonicalDer.isEmpty() && canonicalDer.length() <= 3072);
        byte[] der = Base64.getDecoder().decode(canonicalDer);
        require(Base64.getEncoder().encodeToString(der).equals(canonicalDer));
        X509Certificate root = (X509Certificate) CertificateFactory.getInstance("X.509")
            .generateCertificate(new ByteArrayInputStream(der));
        require(Arrays.equals(der, root.getEncoded()) &&
            root.getBasicConstraints() >= 0 && root.getKeyUsage() != null && root.getKeyUsage().length > 5 &&
            root.getKeyUsage()[5] && root.getPublicKey() instanceof ECPublicKey);
        ECPublicKey key = (ECPublicKey) root.getPublicKey();
        require(key.getParams().getCurve().getField().getFieldSize() >= 256);
        root.checkValidity();
        root.verify(key);

        KeyStore anchors = KeyStore.getInstance("PKCS12");
        anchors.load(null, null);
        anchors.setCertificateEntry("owned-fixture-ca", root);
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(anchors);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("XRAY_OWNED_FIXTURE_CA_REJECTED");
    }
}
