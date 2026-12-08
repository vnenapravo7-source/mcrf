package org.mcrf.engine.protocol.pipe.v1;

import org.mcrf.engine.protocol.v1.PacketBackend;

/** Optional INTERNAL per-server packet role, never a second Android TUN or a
 * stream proxy/netstack. Caller owns rules, DNS, flow pinning and translation.
 * Requires an exact new module capability; presence of this type is not one. */
public interface PacketPipeBackend {
    String METADATA = "org.mcrf.engine.protocol.packet-pipe";
    String CAPABILITY = "owned_unix_dgram_v1";
    void startPacketPipe(Request request, PacketBackend.Host host) throws Exception;

    /** Independent capability for a packet pipe whose encrypted UDP uses an owned first hop. */
    interface Relay {
        String METADATA = "org.mcrf.engine.protocol.packet-relay";
        String CAPABILITY = "owned_socks5_udp_relay_v1";
        void startPacketPipeViaRelay(Request request, RelayEntry entry, PacketBackend.Host host) throws Exception;
    }

    final class RelayEntry {
        public final int port;
        private final String peerAddress, username, password;

        public RelayEntry(String peerAddress, int port, String username, String password) {
            if (peerAddress == null || peerAddress.isEmpty() || peerAddress.length() > 64 ||
                port < 1024 || port > 65535 || !validCredential(username) || !validCredential(password))
                throw new IllegalArgumentException("PACKET_RELAY_INPUT");
            this.peerAddress = peerAddress;
            this.port = port;
            this.username = username;
            this.password = password;
        }

        private static boolean validCredential(String value) {
            if (value == null || value.length() < 16 || value.length() > 255) return false;
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < '!' || c > '~') return false;
            }
            return true;
        }

        public String peerAddress() { return peerAddress; }
        public String username() { return username; }
        public String password() { return password; }
        @Override public String toString() { return "PacketPipeBackend.RelayEntry(redacted)"; }
    }

    final class Request {
        public final long generation;
        public final int borrowedPrivateFd, mtu, peerPid;
        private final String configuration;
        public Request(long generation,int borrowedPrivateFd,int mtu,int peerPid,String configuration) {
            if(generation<=0||borrowedPrivateFd<0||mtu<1280||mtu>9000||peerPid<=0||configuration==null||configuration.isEmpty()||
                configuration.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65536||configuration.indexOf('\0')>=0)
                throw new IllegalArgumentException("PACKET_PIPE_INPUT");
            this.generation=generation;this.borrowedPrivateFd=borrowedPrivateFd;this.mtu=mtu;this.peerPid=peerPid;
            this.configuration=configuration;
        }
        public String secretConfiguration(){return configuration;}
        @Override public String toString(){return "PacketPipeBackend.Request(redacted)";}
    }
}
