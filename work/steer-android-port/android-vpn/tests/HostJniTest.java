import org.steer.core.SteerCore;
import java.util.Arrays;

/** Exercise the real JNI loader and upstream parsers without network access. */
public class HostJniTest {
    public static void main(String[] args) {
        assert SteerCore.nativeRouterSchema() == 2;
        assert SteerCore.nativeProbeSchema() == 1;
        assert SteerCore.nativeRouteSchema() == 1;
        assert Arrays.equals(SteerCore.counters(), new long[3]);
        assert "2.5.1".equals(SteerCore.PORT_VERSION);
        for (String scheme : new String[]{"hy2", "hysteria2"}) {
            assert "node.example".equals(SteerCore.serverHost(scheme + "://password@node.example:443?sni=tls.example"));
            assert SteerCore.serverHost(scheme + "://password@node.example:443?obfs=salamander") == null;
        }
        for (String scheme : new String[]{"http", "https", "socks4", "socks4a"})
            assert "node.example".equals(SteerCore.serverHost(scheme + "://node.example:8080"));
        assert SteerCore.serverHost("socks5://127.0.0.1:8080") == null;
        assert "node.example".equals(SteerCore.serverHost("socks5://node.example:1080"));
        assert "node.example".equals(SteerCore.serverHost(
            "vless://c0e954fc-f38c-448c-afd0-81fe64800328@node.example:443?security=tls&type=tcp&sni=node.example"));
        SteerCore.stopTunnel();
        System.out.println("PASS: SteerCore JNI, schemas, counters, upstream Hysteria 2/VLESS/SOCKS/HTTP parsers and refusals");
    }
}
