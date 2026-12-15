import org.steer.core.SteerCore;
import java.util.Arrays;

/** Exercise the real JNI loader and upstream parsers without network access. */
public class HostJniTest {
    public static void main(String[] args) {
        assert SteerCore.nativeRouterSchema() == 2;
        assert SteerCore.nativeProbeSchema() == 1;
        assert SteerCore.nativeRouteSchema() == 1;
        assert Arrays.equals(SteerCore.counters(), new long[3]);
        assert SteerCore.serverHost("hy2://password@node.example:443") == null;
        assert SteerCore.serverHost("socks5://127.0.0.1:8080") == null;
        assert "node.example".equals(SteerCore.serverHost("socks5://node.example:1080"));
        assert "node.example".equals(SteerCore.serverHost(
            "vless://c0e954fc-f38c-448c-afd0-81fe64800328@node.example:443?security=tls&type=tcp&sni=node.example"));
        SteerCore.stopTunnel();
        System.out.println("PASS: SteerCore JNI, schemas, counters, upstream VLESS/SOCKS5 and refusals");
    }
}
