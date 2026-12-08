package org.mcrf.engines.wg;

import android.content.Context;
import java.util.function.BiConsumer;
import org.mcrf.engine.protocol.v1.OwnedPacketBackend;
import org.mcrf.engine.protocol.v1.PacketBackend;
import org.mcrf.engine.protocol.dns.v1.ManagedDnsPacketBackend;
import org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend;
import org.mcrf.wgbackend.wgbackend.Wgbackend;
import org.mcrf.wgbackend.wgbackend.Session;

/** Optional module entry. No native or Go classes are linked into the base APK. */
public final class WgPacketBackend implements PacketBackend.OwnerBackend, ManagedDnsPacketBackend, PacketPipeBackend, PacketPipeBackend.Relay {
    private final Context context;
    private final org.mcrf.wgbackend.wgbackend.NativeEvents nativeEvents;
    public WgPacketBackend(Context context) { this(context,null); }
    public WgPacketBackend(Context context, BiConsumer<String,String> eventSink) {
        if (context == null) throw new IllegalArgumentException("WG_CONTEXT_REQUIRED");
        this.context=context.getApplicationContext();
        go.Seq.setContext(context.getApplicationContext());
        nativeEvents=eventSink==null?null:new org.mcrf.wgbackend.wgbackend.NativeEvents() {
            @Override public void record(String code) { eventSink.accept(code,""); }
            @Override public void tcpEstablished(String source,int sourcePort,String destination,int destinationPort) {
                eventSink.accept("TCP_ESTABLISHED",source+"\t"+sourcePort+"\t"+destination+"\t"+destinationPort);
            }
        };
    }
    private volatile Config dnsConfig;
    private volatile Session nativeSession;
    private volatile int pipePeerPid;
    private volatile RelayEntry relayEntry;
    private volatile org.mcrf.wgbackend.wgbackend.PacketOwner packetOwner;
    private boolean startClaimed;
    private final OwnedPacketBackend lifecycle = new OwnedPacketBackend(this::openNative);

    private OwnedPacketBackend.NativeSession openNative(int fd, int mtu, String config,
                                                       OwnedPacketBackend.SocketPreparation protector) throws Exception {
        Session session;
        try {
            Config dns=dnsConfig;
            RelayEntry relay=relayEntry;
            org.mcrf.wgbackend.wgbackend.PacketOwner owner=packetOwner;
            if(relay!=null) session=openRelay(fd,mtu,config,relay);
            else if(pipePeerPid>0) session=Wgbackend.startPacketPipe(fd,mtu,config,protector::prepare,pipePeerPid);
            else session=dns==null?Wgbackend.startLogged(fd,mtu,config,protector::prepare,owner,nativeEvents):
                Wgbackend.startManagedLogged(fd,mtu,config,protector::prepare,dns.address4,dns.address6,dns.sourceAddresses,dns.port,owner,nativeEvents);
        }
        catch (Exception error) {
            if ("WG_TUN_REJECTED".equals(error.getMessage())) throw new PacketBackend.InvalidTun();
            throw new IllegalStateException("WG_NATIVE_START_FAILED");
        } finally {
            relayEntry=null;
        }
        if (session == null) throw new IllegalStateException("WG_NATIVE_SESSION_MISSING");
        nativeSession=session;
        return ()->{nativeSession=null;session.close();};
    }

    private Session openRelay(int fd,int mtu,String config,RelayEntry relay)throws Exception {
        // The relay manifest is candidate-only. Older AARs still build the
        // ordinary WG module and never enter this optional native ABI.
        java.lang.reflect.Method method=Wgbackend.class.getMethod("startPacketPipeViaRelay",
            int.class,int.class,String.class,int.class,String.class,int.class,String.class,String.class);
        if(method.getReturnType()!=Session.class) throw new IllegalStateException("WG_PACKET_RELAY_NATIVE_ABI");
        return (Session)method.invoke(null,fd,mtu,config,pipePeerPid,relay.peerAddress(),relay.port,relay.username(),relay.password());
    }

    private synchronized void claim(Config dns,int peerPid,RelayEntry relay,PacketBackend.Request request,Host host){
        if(startClaimed)throw new IllegalStateException("WG_ONE_RUN");
        startClaimed=true;dnsConfig=dns;pipePeerPid=peerPid;relayEntry=relay;
        if(host instanceof PacketBackend.OwnerHost) {
            PacketBackend.OwnerHost ownerHost=(PacketBackend.OwnerHost) host;
            packetOwner=(protocol,source,sourcePort,destination,destinationPort)->
                !ownerHost.stopping(request.generation)&&ownerHost.admitPacketOwner(request.generation,protocol,
                    source,sourcePort,destination,destinationPort)&&!ownerHost.stopping(request.generation);
        }
    }
    @Override public void start(PacketBackend.Request request, Host host) throws Exception { claim(null,0,null,request,host);lifecycle.start(request, host); }
    @Override public void startManaged(PacketBackend.Request request,Host host,Config config)throws Exception {
        if(config==null)throw new IllegalArgumentException("WG_DNS_CONFIG_REQUIRED");claim(config,0,null,request,host);lifecycle.start(request,host);
    }
    @Override public void startPacketPipe(PacketPipeBackend.Request request,Host host)throws Exception {
        startPrivatePipe(request,null,host);
    }
    @Override public void startPacketPipeViaRelay(PacketPipeBackend.Request request,RelayEntry entry,Host host)throws Exception {
        if(entry==null)throw new IllegalArgumentException("WG_PACKET_RELAY_REQUIRED");
        startPrivatePipe(request,entry,host);
    }
    private void startPrivatePipe(PacketPipeBackend.Request request,RelayEntry entry,Host host)throws Exception {
        android.os.Bundle capabilities=context.getPackageManager().getApplicationInfo("org.mcrf.engines.wg",android.content.pm.PackageManager.GET_META_DATA).metaData;
        if(capabilities==null||!PacketPipeBackend.CAPABILITY.equals(capabilities.get(PacketPipeBackend.METADATA))||request==null||host==null)
            throw new IllegalArgumentException("WG_PACKET_PIPE_NOT_ADVERTISED");
        if(entry!=null&&!PacketPipeBackend.Relay.CAPABILITY.equals(capabilities.get(PacketPipeBackend.Relay.METADATA)))
            throw new IllegalArgumentException("WG_PACKET_RELAY_NOT_ADVERTISED");
        PacketBackend.Request owned=new PacketBackend.Request(request.generation,request.borrowedPrivateFd,request.mtu,request.secretConfiguration());
        claim(null,request.peerPid,entry,owned,host);
        // Reuse ONLY the existing ownership/late-STOP lifecycle. Factory above
        // explicitly selects the private-packet role, never the TUN entry.
        try { lifecycle.start(owned,host); }
        finally { relayEntry=null; }
    }
    @Override public Client dnsClient(int protocol,int translatedPort){
        Session session=nativeSession;if(session==null)return null;
        org.mcrf.wgbackend.wgbackend.DnsClient client=session.dnsClient(protocol,translatedPort);
        return client==null?null:new Client(client.getProtocol(),client.getSource(),client.getSourcePort(),client.getDestination());
    }
    public String[] activeConnectionRows(){
        Session session=nativeSession;
        if(session==null)return null;
        String rows=session.liveConnectionRows();
        return rows.isEmpty()||nativeSession!=session?null:rows.split("\n",-1);
    }
    @Override public void close() { lifecycle.close(); }
}
