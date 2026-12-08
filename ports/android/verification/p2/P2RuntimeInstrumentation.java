package org.mcrf.client;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.AtomicFile;
import kotlin.Unit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.mcrf.engine.spi.v1.Engine;
import org.mcrf.engine.spi.v1.Platform;
import java.io.*;
import java.lang.reflect.Field;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Owned P2 wire acceptance against the EXACT installed common app/modules.
 * No saved-server import. WARP alone permits explicitly authorized temporary
 * consent, restored byte-exact with concurrent-edit protection; no registration.
 * Its private DEBUG VPN input is the existing app fixture contract, not a hook.
 * SOCKS and HTTP-CONNECT peers only answer documentation addresses themselves.
 */
public final class P2RuntimeInstrumentation extends Instrumentation {
    private final StringBuilder report=new StringBuilder();
    private int passed;
    private boolean cleanupPending;
    private Context app;
    private ConnectivityManager cm;
    private Network physical;
    private Inet4Address local;
    private String phase="all";
    private boolean temporaryWarpConsent;
    private boolean allowWarpRegistration;
    private boolean allowServiceScenarios;
    private String pendingRegistration,authorizedPreferencesHash;
    private final List<Integer> pids=new ArrayList<>();
    private static final byte[] V4A={(byte)198,18,0,2},V4B={(byte)198,18,0,3};
    @Override public void onCreate(Bundle input){super.onCreate(input);phase=input==null?"all":input.getString("phase","all");temporaryWarpConsent=input!=null&&"true".equals(input.getString("temporaryWarpConsent"));allowWarpRegistration=input!=null&&"true".equals(input.getString("allowWarpRegistration"));allowServiceScenarios=input!=null&&"true".equals(input.getString("allowServiceScenarios"));start();}
    @Override public void onStart(){
        int code=Activity.RESULT_OK;Map<String,String> before=null;
        try {
            app=getTargetContext();cm=app.getSystemService(ConnectivityManager.class);
            require("org.mcrf.client".equals(app.getPackageName())&&BuildConfig.DEBUG,"Exact DEBUG target");
            require(VpnService.prepare(app)==null,"Existing VPN consent required, never automated");
            require("Отключено".equals(McrfVpnService.status)&&!McrfVpnService.cleanupPending(),"Main service idle");
            for(Network n:cm.getAllNetworks()){
                NetworkCapabilities c=cm.getNetworkCapabilities(n);
                require(c==null||!c.hasTransport(NetworkCapabilities.TRANSPORT_VPN),"No user VPN may be running");
                if(c!=null&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)&&c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)){
                    android.net.LinkProperties l=cm.getLinkProperties(n);
                    if(l!=null)for(android.net.LinkAddress a:l.getLinkAddresses())if(a.getAddress() instanceof Inet4Address&&!a.getAddress().isLoopbackAddress()){
                        physical=n;local=(Inet4Address)a.getAddress();break;
                    }
                }
            }
            require(physical!=null&&local!=null,"Assigned physical network");
            before=protectedFiles();
            require(Arrays.asList("all","bootstrap","proxy","tun","failover","warp","optional","optional_tls","service","restore_ui").contains(phase),"Known owned phase");
            if(phase.equals("all")||phase.equals("bootstrap"))bootstrap();
            if(phase.equals("restore_ui")){require(allowServiceScenarios,"Completed service restoration scope required");ClientBehaviorUi.INSTANCE.applyRecents(app);check(true,"Original recents visibility reapplied after encrypted settings restoration; no service or scenario started");}
            else if(phase.equals("service")){require(allowServiceScenarios,"Explicit remaining service/network/consent grant required");new P2ServiceScenarios(this,app,this::check).run();}
            else if(phase.equals("warp"))warp();
            else if(!phase.equals("bootstrap"))routes(phase.equals("all")||phase.equals("proxy")||phase.startsWith("optional"),!phase.equals("proxy")&&!phase.startsWith("optional"),phase.equals("failover"));
        }catch(Throwable e){code=Activity.RESULT_CANCELED;report.append("FAIL ").append(e.getClass().getSimpleName()).append(": ").append(ClientEvents.redact(e.getMessage())).append('\n');
            for(StackTraceElement frame:e.getStackTrace())report.append("  ").append(frame).append('\n');
        }finally{
            try {
                require(!McrfVpnService.cleanupPending()&&"Отключено".equals(McrfVpnService.status),"Owned VPN retired");
                for(int pid:pids)require(!new File("/proc/"+pid).exists(),"Actual owned worker PID disappeared");
                if(before!=null){
                    if(authorizedPreferencesHash!=null)before.put("files/preferences.enc",authorizedPreferencesHash);
                    check(before.equals(protectedFiles()),authorizedPreferencesHash==null?"All protected encrypted stores and preference files byte-identical":"Only explicitly authorized new WARP account persisted; all other protected files byte-identical");
                }
            }catch(Throwable e){cleanupPending=true;code=Activity.RESULT_CANCELED;report.append("FAIL cleanup: ").append(ClientEvents.redact(e.getMessage())).append('\n');}
            Bundle result=new Bundle();result.putInt("passed",passed);result.putBoolean("cleanupPending",cleanupPending);
            if(authorizedPreferencesHash!=null)result.putString("authorizedPreferencesHash",authorizedPreferencesHash);
            result.putString("stream",report.toString()+passed+" checks passed\n");finish(code,result);
        }
    }
    private void check(boolean ok,String message){require(ok,message);passed++;report.append("PASS ").append(message).append('\n');}
    private static void require(boolean ok,String message){if(!ok)throw new IllegalStateException(message);}
    private interface Condition {boolean get() throws Exception;}
    private static void await(long millis,Condition c,String label)throws Exception{
        long until=SystemClock.elapsedRealtime()+millis;
        while(!c.get()){require(SystemClock.elapsedRealtime()<until,label);Thread.sleep(25);}
    }
    private Map<String,String> protectedFiles()throws Exception{
        Map<String,String> result=new TreeMap<>();File data=new File(app.getApplicationInfo().dataDir);
        // Same direct stores as the read-only guardian, plus every preference.
        for(String n:new String[]{"profile.enc","connections.enc","routing.enc","preferences.enc"}){
            File f=new File(app.getFilesDir(),n);hash(result,data,f);
        }
        File prefs=new File(data,"shared_prefs");File[] files=prefs.listFiles();
        if(files!=null)for(File f:files)hash(result,data,f);
        return result;
    }
    private static void hash(Map<String,String> out,File root,File f)throws Exception{
        require(!Files.isSymbolicLink(f.toPath()),"No linked protected path");
        String key=root.toPath().relativize(f.toPath()).toString();
        out.put(key,f.exists()?hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f.toPath()))):"absent");
    }
    private static String hex(byte[] bytes){StringBuilder b=new StringBuilder();for(byte v:bytes)b.append(String.format(Locale.ROOT,"%02x",v&255));return b.toString();}
    private static final class Host extends ClientPrimaryHostPlatform implements AutoCloseable {
        final AtomicInteger tunCalls=new AtomicInteger();
        Host(Context c){attachBaseContext(c);onCreate();}
        Platform platform(long generation){return forRun(generation,()->false,p->{tunCalls.incrementAndGet();throw new IllegalStateException("Protocol host cannot create TUN");},(a,b)->Unit.INSTANCE,true);}
        public void close(){closePlatform(false);onDestroy();}
    }
    private JSONObject dnsState(String custom,boolean nativeJson)throws Exception{
        JSONObject advanced=AdvancedDnsConfig.INSTANCE.defaults().put("enabled",true);
        if(nativeJson)advanced.put("custom",custom);
        else advanced.put("local",new JSONObject().put("provider","Свой").put("protocol","UDP").put("custom",custom));
        return RouteRules.defaults().put("advancedDns",advanced);
    }
    private void bootstrap()throws Exception{
        long generation=System.nanoTime();
        try(Host host=new Host(app);DnsPeer dns=new DnsPeer()){
            Platform platform=host.platform(generation);AtomicLong network=new AtomicLong(physical.getNetworkHandle());
            ServerBootstrapPolicy policy=ServerBootstrapPolicy.Companion.capture(dnsState("udp://"+local.getHostAddress()+":"+dns.socket.getLocalPort(),false));
            try(ServerBootstrapResolver resolver=new ServerBootstrapResolver(app,policy,platform,generation,network::get,()->false)){
                check("192.0.2.77".equals(resolver.ipv4("server.owned.test")),"Server bootstrap uses the selected owned UDP resolver");
                boolean rejected=false;try{resolver.ipv4("missing.owned.test");}catch(IllegalArgumentException e){rejected=true;}
                check(rejected&&dns.received.get()==2,"NXDOMAIN is refused without a system-DNS fallback");
                network.incrementAndGet();rejected=false;
                try{resolver.ipv4("stale.owned.test");}catch(Exception e){require(e instanceof IOException,"Expected network retirement refusal");rejected=true;}
                check(rejected&&dns.received.get()==2,"Captured physical-network change rejects a stale bootstrap before IO");
            }
            network.set(physical.getNetworkHandle());
            try(ServerBootstrapResolver resolver=new ServerBootstrapResolver(app,policy,platform,generation,network::get,()->false)){
                ExecutorService task=Executors.newSingleThreadExecutor();
                try {
                    Future<?> pending=task.submit(()->{try{resolver.ipv4("blocked.owned.test");throw new AssertionError("Blocked resolver returned");}catch(Exception expected){require(expected instanceof IOException||expected instanceof IllegalArgumentException,"Expected stopped DNS transport refusal");}});
                    require(dns.blocked.await(4,TimeUnit.SECONDS),"Actual blocked UDP query reached owned peer");
                    resolver.requestStop();pending.get(3,TimeUnit.SECONDS);
                    check(dns.received.get()==3,"STOP cancels an actual blocked DNS exchange without fallback");
                }finally{task.shutdownNow();require(task.awaitTermination(3,TimeUnit.SECONDS),"DNS caller joined");}
            }
            JSONObject nativeDns=new JSONObject().put("servers",new JSONArray().put(new JSONObject().put("type","hosts").put("tag","owned")
                .put("predefined",new JSONObject().put("native.owned.test",new JSONArray().put("192.0.2.88")))))
                .put("final","owned");
            try(ServerBootstrapResolver resolver=new ServerBootstrapResolver(app,ServerBootstrapPolicy.Companion.capture(dnsState(nativeDns.toString(),true)),
                    platform,generation,network::get,()->false)){
                check("192.0.2.88".equals(resolver.ipv4("native.owned.test")),"Custom DNS JSON traverses the installed native DNS-only worker and authenticated ingress");
                capturePids();
            }
            check(host.tunCalls.get()==0,"Bootstrap workers never request a TUN");
        }
    }
    private void routes(boolean proxyChecks,boolean tunChecks,boolean failureChecks)throws Exception{
        boolean optionalMix=phase.startsWith("optional"),tlsMix=phase.equals("optional_tls");
        String nonce=UUID.randomUUID().toString().replace("-","");long generation=System.nanoTime();
        Host routeHost=new Host(app);NativeRoutePlatforms children=null;NativeRouteWorkers routes=null;
        ClientPrimaryWorker dispatcher=null;Host proxyHost=null;OptionalCoreSession optional=null;List<Process> optionalChildren=new ArrayList<>();
        try(Peer socks=new Peer(false,nonce);Peer http=new Peer(true,nonce,optionalMix&&!tlsMix,tlsMix);Health health=new Health()){
            ServerImport.Server main=ServerImport.read("socks://owned:"+nonce+"@"+local.getHostAddress()+":"+socks.server.getLocalPort()).get(0);
            ServerImport.Server second=ServerImport.read(tlsMix?"https://owned:"+nonce+"@"+local.getHostAddress()+":"+http.server.getLocalPort()+"?sni=owned.test&allowInsecure=1":optionalMix?"vless://"+Peer.VLESS_ID+"@"+local.getHostAddress()+":"+http.server.getLocalPort()+"?security=none":"http://owned:"+nonce+"@"+local.getHostAddress()+":"+http.server.getLocalPort()).get(0);
            JSONObject rule=new JSONObject().put("id","owned-rule").put("target","proxy").put("enabled",true).put("serverId",second.id);
            RouteServerPlan extras=new RouteServerPlan(new JSONObject().put("rules",new JSONArray().put(rule)),Arrays.asList(main,second));
            OptionalCoreSettings optionalSettings=new OptionalCoreSettings(optionalMix&&!tlsMix,false,8,false,"10-100","2-5",tlsMix);
            NativeRouteDispatchPlan plan=NativeRouteDispatchPlan.Companion.forSteer(main,extras,optionalSettings,null);
            JSONObject source=new JSONObject().put("outbounds",new JSONArray().put(new JSONObject(main.outbound.toString()).put("tag",ServerImport.tag(main)))
                .put(new JSONObject().put("type","direct").put("tag","owned-health")));
            source=extras.append(source);
            JSONObject predefined=new JSONObject();JSONArray rules=new JSONArray();
            for(String which:new String[]{"a4","a6","b4","b6"}){
                String address=which.equals("a4")?"198.18.0.2":which.equals("a6")?"fd89::2":which.equals("b4")?"198.18.0.3":"fd89::3";
                predefined.put(which+".owned.test",new JSONArray().put(address));
                rules.put(new JSONObject().put("domain",new JSONArray().put(which+".owned.test")).put("action","route")
                    .put("outbound",which.startsWith("a")?ServerImport.tag(main):RouteServerPlan.Companion.tag(second.id)));
                rules.put(new JSONObject().put("ip_cidr",new JSONArray().put(address+(which.endsWith("4")?"/32":"/128"))).put("action","route")
                    .put("outbound",which.startsWith("a")?ServerImport.tag(main):RouteServerPlan.Companion.tag(second.id)));
            }
            rules.put(new JSONObject().put("ip_cidr",new JSONArray().put(local.getHostAddress()+"/32")).put("port",health.server.getLocalPort())
                .put("action","route").put("outbound","owned-health"));
            rules.put(new JSONObject().put("action","reject"));
            source.put("dns",new JSONObject().put("servers",new JSONArray().put(new JSONObject().put("type","hosts").put("tag","owned")
                .put("predefined",predefined))).put("final","owned"));
            source.put("route",new JSONObject().put("rules",rules).put("final",ServerImport.tag(main)));
            int port=freePort();source.put("inbounds",new JSONArray().put(new JSONObject().put("type","mixed").put("tag","owned-in")
                .put("listen","127.0.0.1").put("listen_port",port)));
            Platform parent=routeHost.platform(generation);children=new NativeRoutePlatforms(parent,generation,()->false);
            NativeRoutePlatforms factory=children;
            routes=NativeRouteWorkers.Companion.start(app,source,plan,generation,NativeRouteWorkers.Companion.modulePin(app),()->false,factory::child,h->{require(h.equals(local.getHostAddress()),"Only owned server address");return h;});
            routes.requireListening();capturePids();
            JSONObject dispatchConfig=routes.getConfig();
            if(optionalMix){
                OptionalCorePlan optionalPlan=new OptionalCorePlan(dispatchConfig,optionalSettings,null);
                optional=OptionalCoreSession.Companion.start(app,optionalPlan,()->false,false,false);
                for(Object child:((Map<?,?>)field(optional,"byTag")).values())optionalChildren.add((Process)field(child,"process"));
                dispatchConfig=optional.getConfig();
                check(optional.isAlive()&&plan.getBindings().size()==1,"Actual separate Steer SOCKS and signed "+(tlsMix?"TLS Core HTTPS":"Xray VLESS")+" workers preserve the two selected server tags");
            }else{require(plan.getBindings().size()==2,"Two independent protocol workers");if(!failureChecks)check(true,"Two different protocol servers run as independent authenticated Steer workers");}
            boolean denied=false;try{children.child(7).openTun(generation,null);}catch(Exception expected){denied=true;}
            require(denied&&routeHost.tunCalls.get()==0,"Protocol workers cannot create TUN");
            if(!failureChecks)check(true,"Protocol-worker platform refuses a second TUN");
            if(proxyChecks){
            proxyHost=new Host(app);Platform proxy=proxyHost.platform(generation+1);
            dispatcher=ClientPrimaryWorker.connect(app,"singbox",generation+1,proxy);
            pids.add(dispatcher.getRemotePid());String config=ClientPrimarySelection.INSTANCE.envelope(dispatchConfig,false,false);
            check(dispatcher.validate("",config,Engine.Mode.PROXY).supported,"Installed dispatcher validates the exact numeric private-bridge configuration");
            dispatcher.start("",config,Engine.Mode.PROXY);
            for(String which:new String[]{"a4","a6","b4","b6"}){
                try{exchangeProxy(port,which+".owned.test",which.startsWith("a")?"SOCKS":"HTTP");}
                catch(Exception error){report.append("Owned peer assertions: ").append(socks.errors).append(http.errors).append('\n');throw error;}
                check(true,(optionalMix?"Different-engine per-server ":"Dispatcher DNS and per-server ")+which+" reaches the expected actual protocol peer");
            }
            check(socks.requests.get()==2&&http.requests.get()==2,"No cross-server dispatch or duplicate backend requests");
            for(JSONObject node:objects(routes.getConfig().getJSONArray("outbounds")))if(node.optString("type").equals(NativeRouteDispatchPlan.TYPE)){
                try(Socket bad=new Socket("127.0.0.1",node.getInt("server_port"))){bad.setSoTimeout(2000);DataOutputStream out=new DataOutputStream(bad.getOutputStream());DataInputStream in=new DataInputStream(bad.getInputStream());
                    out.write(new byte[]{5,1,2});out.flush();require(in.readUnsignedByte()==5&&in.readUnsignedByte()==2,"Owned bridge requires auth");
                    out.write(new byte[]{1,1,'x',1,'x'});out.flush();require(in.readUnsignedByte()==1&&in.readUnsignedByte()!=0,"Wrong private credentials refused");}
            }
            check(socks.requests.get()==2&&http.requests.get()==2,"Wrong private credentials cannot reach either server");
            dispatcher.close();dispatcher=null;proxyHost.close();proxyHost=null;
            }
            if(tunChecks)tun(routes.getConfig(),health,failureChecks?routes:null,second.id,socks,http);
            require(socks.errors.isEmpty()&&http.errors.isEmpty(),"Owned protocol peer assertions: "+socks.errors+http.errors);
            if(!failureChecks)check(true,optionalMix?"Actual Steer SOCKS and optional core preserve independent protocol-valid numeric/FQDN destinations":"Actual SOCKS and HTTP CONNECT preserve numeric IPv4/IPv6 destinations");
        }finally{
            closeAll(dispatcher,proxyHost,optional,routes,children,routeHost);
            for(Process child:optionalChildren)require(!child.isAlive(),"Actual owned optional native process retired");
            for(int pid:pids)await(4000,()->!new File("/proc/"+pid).exists(),"Worker retirement");
        }
        check(true,"STOP joins dispatcher and all protocol workers before releasing ownership");
    }
    private static void closeAll(AutoCloseable... owners)throws Exception{
        Exception failure=null;for(AutoCloseable owner:owners)if(owner!=null)try{owner.close();}catch(Exception e){if(failure==null)failure=e;else failure.addSuppressed(e);}
        if(failure!=null)throw failure;
    }
    private void tun(JSONObject config,Health health,NativeRouteWorkers failureOwner,String secondId,Peer socks,Peer http)throws Exception{
        File dir=new File(app.getCacheDir(),"mcrf-test-"+UUID.randomUUID()),input=new File(dir,"service-fixture.json");
        require(dir.mkdir(),"Fresh private VPN fixture");android.system.Os.chmod(dir.getPath(),0700);
        Object owned=null;
        try{
            JSONObject source=new JSONObject(config.toString());source.remove("inbounds");
            JSONObject fixture=new JSONObject().put("source",source).put("timeout",3000)
                .put("url","http://"+local.getHostAddress()+":"+health.server.getLocalPort()+"/health");
            require(input.createNewFile(),"Fresh fixture file");android.system.Os.chmod(input.getPath(),0600);
            Files.write(input.toPath(),fixture.toString().getBytes(StandardCharsets.UTF_8));
            require("Отключено".equals(McrfVpnService.status),"No concurrent main VPN");
            app.startForegroundService(new Intent(app,McrfVpnService.class).setAction(McrfVpnService.START)
                .putExtra("tun",true).putExtra("applyRoutes",false).putExtra("port",freePort()).putExtra("test_fixture",input.getPath()));
            await(25000,()->McrfVpnService.status.startsWith("VPN подключён")||McrfVpnService.status.startsWith("Ошибка"),"Owned VPN ready deadline");
            owned=currentService();require(owned!=null&&field(owned,"fixtureMode").equals(true),"Exact owned DEBUG service");capturePids();
            require(McrfVpnService.status.startsWith("VPN подключён"),"Owned VPN startup: "+McrfVpnService.status);
            Network vpn=null;int count=0;
            for(Network n:cm.getAllNetworks()){NetworkCapabilities caps=cm.getNetworkCapabilities(n);if(caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&caps.getOwnerUid()==android.os.Process.myUid()){vpn=n;count++;}}
            require(vpn!=null&&count==1,"Exactly one owned VPN network");
            if(failureOwner==null)check(true,"One real main VPN captures the original application UID; protocol workers own no TUN");
            for(String which:failureOwner==null?new String[]{"a4","a6","b4","b6"}:new String[]{"b6"}){
                String ip=which.equals("a4")?"198.18.0.2":which.equals("a6")?"fd89::2":which.equals("b4")?"198.18.0.3":"fd89::3";
                try(Socket s=new Socket()){vpn.bindSocket(s);s.connect(new InetSocketAddress(InetAddress.getByName(ip),80),3000);readHttp(s,which.startsWith("a")?"SOCKS":"HTTP");}
                if(failureOwner==null)check(true,"Original UID TUN "+which+" routes through its separately selected protocol server");
            }
            if(failureOwner!=null){
                Object list=field(failureOwner,"owned");ClientPrimaryWorker victim=null;
                for(Object owner:(List<?>)list){Object binding=field(owner,"binding");
                    if(secondId.equals(((NativeRouteDispatchPlan.Binding)binding).getId()))victim=(ClientPrimaryWorker)field(owner,"worker");}
                require(victim!=null,"Exact owned second protocol worker");int stoppedPid=victim.getRemotePid();
                victim.requestStop();victim.close();
                check(!new File("/proc/"+stoppedPid).exists(),"Fault injection retires only the exact second protocol worker through its owned API");
                List<String> failures=new ArrayList<>();failureOwner.reportFailures(tag->{failures.add(tag);return Unit.INSTANCE;});
                check(failures.equals(Collections.singletonList(RouteServerPlan.Companion.tag(secondId))),"Only the failed server's route tag is reported");
                failureOwner.reportFailures(tag->{failures.add(tag);return Unit.INSTANCE;});
                check(failures.size()==1,"A dead server produces one failure notification, not repeated polling spam");
                int firstBefore=socks.requests.get(),secondBefore=http.requests.get();boolean refused=false;
                try(Socket s=new Socket()){
                    vpn.bindSocket(s);s.setSoTimeout(4000);s.connect(new InetSocketAddress(InetAddress.getByName("fd89::3"),80),3000);
                    s.getOutputStream().write("GET /owned HTTP/1.1\r\nHost: owned.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII));s.getOutputStream().flush();
                    refused=s.getInputStream().read()==-1;
                }catch(SocketTimeoutException e){throw new IllegalStateException("Timeout is not explicit connection refusal",e);}catch(SocketException e){refused=true;}
                check(refused&&socks.requests.get()==firstBefore&&http.requests.get()==secondBefore,"Failed route is explicitly refused without fallback to the other server or Direct");
                try(Socket s=new Socket()){vpn.bindSocket(s);s.connect(new InetSocketAddress(InetAddress.getByName("fd89::2"),80),3000);readHttp(s,"SOCKS");}
                check(socks.requests.get()==firstBefore+1,"The unaffected protocol worker keeps carrying original-UID traffic");
                require(cm.getNetworkCapabilities(vpn)!=null&&McrfVpnService.status.startsWith("VPN подключён"),"Same captured VPN network remains alive");
                check(true,"The single TUN is retained across a failed route worker");
            }
        }finally{
            Object current=currentService();
            if(current!=null){
                require((owned==null||current==owned)&&field(current,"fixtureMode").equals(true),"Never stop another service run");
                app.startService(new Intent(app,McrfVpnService.class).setAction(McrfVpnService.STOP));
            }
            await(15000,()->currentService()==null&&!McrfVpnService.cleanupPending()&&"Отключено".equals(McrfVpnService.status),"Owned VPN stop/join");
            require(input.delete()||!input.exists(),"Delete only own fixture input");require(dir.delete(),"Empty own fixture directory");
        }
    }
    private void warp()throws Exception{
        try(WarpConsent consent=new WarpConsent()) { warpAccepted(); }
    }
    private final class WarpConsent implements AutoCloseable {
        private File target;
        private byte[] original,owned;
        private String generation,originalPlain;
        WarpConsent()throws Exception {
            synchronized(ProfileStore.storageLock){
                WarpSettings previous=WarpSettingsStore.INSTANCE.load(app);
                if(previous.getTermsAccepted())return;
                require(temporaryWarpConsent,"WARP terms not accepted; explicit temporary permission required");
                generation=ProfileStore.generation(app);
                File root=app.getFilesDir().getCanonicalFile();
                File directory=generation.isEmpty()?root:new File(root,generation);
                require(!Files.isSymbolicLink(directory.toPath())&&directory.isDirectory(),"Ordinary active store directory");
                File file=new File(directory,"preferences.enc");
                require(file.getCanonicalFile().getParentFile().equals(directory.getCanonicalFile())&&!Files.isSymbolicLink(file.toPath()),"Exact preferences path");
                require(!new File(file+".bak").exists()&&!new File(file+".new").exists(),"No pending preferences transaction");
                original=file.exists()?Files.readAllBytes(file.toPath()):null;
                originalPlain=new ProfileStore(app,"preferences.enc").read();
                WarpSettingsStore.INSTANCE.save(app,new WarpSettings(previous.getProtocol(),previous.getCountry(),previous.getExcludeDme(),previous.getExtended(),true));
                owned=Files.readAllBytes(file.toPath());target=file;
                check(WarpSettingsStore.INSTANCE.load(app).getTermsAccepted(),"Explicit temporary WARP consent applied; existing account only");
            }
        }
        public void close()throws Exception {
            if(target==null)return;
            synchronized(ProfileStore.storageLock){
                require(generation.equals(ProfileStore.generation(app))&&!Files.isSymbolicLink(target.toPath())&&Arrays.equals(owned,Files.readAllBytes(target.toPath())),"Temporary consent still owned; never overwrite concurrent edits");
                require(!new File(target+".bak").exists()&&!new File(target+".new").exists(),"No concurrent preferences transaction");
                if(original==null)Files.delete(target.toPath());
                else {
                    AtomicFile atomic=new AtomicFile(target);FileOutputStream output=atomic.startWrite();
                    try{output.write(original);atomic.finishWrite(output);}catch(Throwable error){atomic.failWrite(output);throw error;}
                }
                check(!WarpSettingsStore.INSTANCE.load(app).getTermsAccepted(),"Original WARP consent restored with exact encrypted preferences bytes");
                if(pendingRegistration!=null){
                    require(allowWarpRegistration&&generation.isEmpty(),"Explicit account authority and direct store layout required");
                    JSONObject expected=originalPlain.isEmpty()?new JSONObject():new JSONObject(originalPlain);
                    require(!expected.has("warpPendingRegistration"),"Never replace existing account");
                    expected.put("warpPendingRegistration",new JSONObject().put("account",pendingRegistration));
                    WarpRegistrationStore.INSTANCE.save(app,pendingRegistration);
                    require(expected.toString().equals(new ProfileStore(app,"preferences.enc").read()),"Only account section added; all original preferences preserved");
                    authorizedPreferencesHash=hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(target.toPath())));
                    check(pendingRegistration.equals(WarpRegistrationStore.INSTANCE.load(app)),"New authorized WARP account saved encrypted, without adding an unverified server");
                }
            }
        }
    }
    private void warpAccepted()throws Exception{
        require(WarpSettingsStore.INSTANCE.load(app).getTermsAccepted(),"WARP terms not accepted; no native request performed");
        String account=WarpRegistrationStore.INSTANCE.load(app);
        if(account==null){Connections catalogue=new Connections(app);catalogue.load();for(ServerImport.Server server:catalogue.entries())if(WarpProfile.INSTANCE.isWarp(server)){account=catalogue.warpAccount(server.id);if(account!=null)break;}}
        if(account==null&&allowWarpRegistration){
            require(ProfileStore.generation(app).isEmpty(),"Account persistence requires verified direct store layout");
            long deadline=SystemClock.elapsedRealtime()+90000;
            WarpScanner registration=new WarpScanner(app,()->SystemClock.elapsedRealtime()>=deadline,(event,done,total)->Unit.INSTANCE);
            account=WarpOperations.INSTANCE.register(registration,new WarpOperations.Options("auto","foreign",true,false),()->SystemClock.elapsedRealtime()>=deadline);
            pendingRegistration=account;
            check(true,"One explicitly authorized registration completed through installed WARP module; no automatic registration retries");
        }
        require(account!=null,"No existing WARP account; registration is not authorized or attempted");
        Set<String> before=warpFiles();AtomicBoolean cancel=new AtomicBoolean(),progressSeen=new AtomicBoolean();
        long until=SystemClock.elapsedRealtime()+12000;
        WarpScanner scanner=new WarpScanner(app,()->cancel.get()||SystemClock.elapsedRealtime()>=until,(event,done,total)->{progressSeen.set(true);cancel.set(true);return Unit.INSTANCE;});
        boolean cancelled=false;
        try{scanner.execute(WarpProfile.INSTANCE.request("scan",account,"auto","RU",true,false));}
        catch(CancellationException expected){cancelled=true;}
        check(cancelled&&progressSeen.get(),"Actual installed WARP scanner starts with the existing account/RU/DME exclusion and observes cancellation after native progress");
        check(before.equals(warpFiles()),"WARP cancellation removes only its own request/result directory");
        require(Thread.getAllStackTraces().keySet().stream().noneMatch(t->t.isAlive()&&t.getName().equals("mcrf-warp-progress")),"Actual WARP reader joined");
        check(true,"WARP native child and progress reader retire before returning; no profile/account commit");
    }
    private Set<String> warpFiles(){Set<String> files=new TreeSet<>();File[] found=app.getCacheDir().listFiles();if(found!=null)for(File f:found)if(f.getName().startsWith("mcrf-warp-"))files.add(f.getName());return files;}
    private static Object field(Object owner,String name)throws Exception{for(Class<?> t=owner.getClass();t!=null;t=t.getSuperclass())try{Field f=t.getDeclaredField(name);f.setAccessible(true);return f.get(owner);}catch(NoSuchFieldException ignored){}throw new NoSuchFieldException(name);}
    private static Object currentService()throws Exception{Field f=McrfVpnService.class.getDeclaredField("currentService");f.setAccessible(true);return f.get(null);}
    private void capturePids(){for(ActivityManager.RunningAppProcessInfo p:app.getSystemService(ActivityManager.class).getRunningAppProcesses())if(p.processName.startsWith(app.getPackageName()+":primary")&&!pids.contains(p.pid))pids.add(p.pid);}
    private static List<JSONObject> objects(JSONArray a)throws Exception{List<JSONObject> l=new ArrayList<>();for(int i=0;i<a.length();i++)l.add(a.getJSONObject(i));return l;}
    private static int freePort()throws Exception{try(ServerSocket s=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){return s.getLocalPort();}}
    private static void exchangeProxy(int port,String domain,String marker)throws Exception{
        try(Socket socket=new Socket("127.0.0.1",port)){
            socket.setSoTimeout(4000);DataOutputStream out=new DataOutputStream(socket.getOutputStream());DataInputStream in=new DataInputStream(socket.getInputStream());
            out.write(new byte[]{5,1,0});out.flush();require(in.readUnsignedByte()==5&&in.readUnsignedByte()==0,"Dispatcher SOCKS greeting");
            byte[] name=domain.getBytes(StandardCharsets.US_ASCII);out.write(new byte[]{5,1,0,3});out.writeByte(name.length);out.write(name);out.writeShort(80);out.flush();
            require(in.readUnsignedByte()==5&&in.readUnsignedByte()==0&&in.readUnsignedByte()==0,"Dispatcher CONNECT");skipAddress(in,in.readUnsignedByte());in.readUnsignedShort();readHttp(socket,marker);
        }
    }
    private static void skipAddress(DataInputStream in,int kind)throws Exception{int size=kind==1?4:kind==4?16:kind==3?in.readUnsignedByte():-1;require(size>0&&size<=253,"SOCKS address");in.readFully(new byte[size]);}
    private static void readHttp(Socket s,String marker)throws Exception{
        s.setSoTimeout(4000);s.getOutputStream().write("GET /owned HTTP/1.1\r\nHost: owned.test\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));s.getOutputStream().flush();
        String header=header(s.getInputStream());require(header.startsWith("HTTP/1.1 200 "),"Actual HTTP success");
        byte[] bytes=new byte[marker.length()];new DataInputStream(s.getInputStream()).readFully(bytes);require(marker.equals(new String(bytes,StandardCharsets.US_ASCII)),"Exact selected peer marker");
    }
    private static String header(InputStream in)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();while(b.size()<8192){int c=in.read();require(c>=0,"Complete HTTP header");b.write(c);String s=b.toString("US-ASCII");if(s.endsWith("\r\n\r\n"))return s;}throw new IOException("Bounded HTTP header");}
    private abstract class Listener implements AutoCloseable {
        final ServerSocket server;final ExecutorService tasks=Executors.newSingleThreadExecutor();final List<String> errors=Collections.synchronizedList(new ArrayList<>());
        Listener()throws Exception{this(false);}
        Listener(boolean tls)throws Exception{
            if(!tls)server=new ServerSocket(0,8,local);
            else{
                java.security.KeyStore keys=java.security.KeyStore.getInstance("PKCS12");char[] password="owned-fixture".toCharArray();
                try(InputStream input=getContext().getAssets().open("owned-peer.p12")){keys.load(input,password);}
                javax.net.ssl.KeyManagerFactory managers=javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());managers.init(keys,password);
                javax.net.ssl.SSLContext context=javax.net.ssl.SSLContext.getInstance("TLS");context.init(managers.getKeyManagers(),null,null);
                server=context.getServerSocketFactory().createServerSocket(0,8,local);
            }
        }
        void start(){tasks.execute(()->{while(!server.isClosed())try(Socket s=server.accept()){s.setSoTimeout(5000);serve(s);}catch(Exception e){if(!server.isClosed())errors.add(e.getClass().getSimpleName()+":"+e.getMessage());}});}
        abstract void serve(Socket s)throws Exception;
        public void close()throws Exception{server.close();tasks.shutdownNow();require(tasks.awaitTermination(6,TimeUnit.SECONDS),"Owned reference peer joined");}
    }
    private final class Peer extends Listener {
        static final String VLESS_ID="1c8e3f75-294b-4e19-89a8-cbfa3672ee74";
        final boolean http,vless;final String nonce;final AtomicInteger requests=new AtomicInteger();
        Peer(boolean http,String nonce)throws Exception{this(http,nonce,false);}
        Peer(boolean http,String nonce,boolean vless)throws Exception{this(http,nonce,vless,false);}
        Peer(boolean http,String nonce,boolean vless,boolean tls)throws Exception{super(tls);this.http=http;this.nonce=nonce;this.vless=vless;start();}
        void serve(Socket s)throws Exception{
            InputStream raw=s.getInputStream();DataInputStream in=new DataInputStream(raw);DataOutputStream out=new DataOutputStream(s.getOutputStream());
            if(vless){
                require(in.readUnsignedByte()==0,"VLESS version");byte[] id=new byte[16];in.readFully(id);UUID expected=UUID.fromString(VLESS_ID);
                java.nio.ByteBuffer buffer=java.nio.ByteBuffer.wrap(id);require(buffer.getLong()==expected.getMostSignificantBits()&&buffer.getLong()==expected.getLeastSignificantBits(),"VLESS exact client identity");
                byte[] addons=new byte[in.readUnsignedByte()];in.readFully(addons);require(in.readUnsignedByte()==1&&in.readUnsignedShort()==80,"VLESS owned TCP command/port");
                int kind=in.readUnsignedByte();require(kind>=1&&kind<=3,"VLESS address type");
                if(kind==2){byte[] name=new byte[in.readUnsignedByte()];in.readFully(name);String domain=new String(name,StandardCharsets.US_ASCII);require(domain.equals("b4.owned.test")||domain.equals("b6.owned.test"),"VLESS exact owned domain, never public DNS/forwarding");}
                else{byte[] ip=new byte[kind==1?4:16];in.readFully(ip);require(Arrays.equals(ip,kind==1?V4B:InetAddress.getByName("fd89::3").getAddress()),"VLESS exact IPv4/IPv6 target");}
                out.write(new byte[]{0,0});out.flush();
            }else if(http){String connect=header(raw);require(connect.startsWith("CONNECT "),"Actual HTTP CONNECT");String target=connect.substring(8,connect.indexOf(' ',8));
                require(target.equals("198.18.0.3:80")||target.equals("[fd89::3]:80")||target.equals("b4.owned.test:80")||target.equals("b6.owned.test:80"),"HTTP peer exact owned target; no public forwarding");
                String auth=Base64.getEncoder().encodeToString(("owned:"+nonce).getBytes(StandardCharsets.US_ASCII));
                boolean exact=false;for(String line:connect.split("\r\n"))if(line.regionMatches(true,0,"Proxy-Authorization:",0,20))exact=line.substring(20).trim().equals("Basic "+auth);
                require(exact,"HTTP peer exact authentication");
                out.write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));out.flush();
            }else{
                require(in.readUnsignedByte()==5,"SOCKS version");int n=in.readUnsignedByte();byte[] methods=new byte[n];in.readFully(methods);boolean auth=false;for(byte b:methods)if(b==2)auth=true;require(auth,"SOCKS requires auth");out.write(new byte[]{5,2});out.flush();
                require(in.readUnsignedByte()==1,"SOCKS auth version");byte[] user=new byte[in.readUnsignedByte()];in.readFully(user);byte[] pass=new byte[in.readUnsignedByte()];in.readFully(pass);
                require(Arrays.equals(user,"owned".getBytes(StandardCharsets.US_ASCII))&&Arrays.equals(pass,nonce.getBytes(StandardCharsets.US_ASCII)),"SOCKS exact authentication");out.write(new byte[]{1,0});out.flush();
                require(in.readUnsignedByte()==5&&in.readUnsignedByte()==1&&in.readUnsignedByte()==0,"Actual SOCKS CONNECT");int kind=in.readUnsignedByte();require(kind==1||kind==4,"Numeric SOCKS target only");byte[] ip=new byte[kind==1?4:16];in.readFully(ip);require(in.readUnsignedShort()==80,"Owned target port");
                require(Arrays.equals(ip,kind==1?V4A:InetAddress.getByName("fd89::2").getAddress()),"SOCKS peer exact IPv4/IPv6 target");out.write(new byte[]{5,0,0,1,127,0,0,1,0,1});out.flush();
            }
            require(header(raw).startsWith("GET /owned HTTP/1.1\r\n"),"Owned HTTP request");requests.incrementAndGet();String body=http?"HTTP":"SOCKS";
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: "+body.length()+"\r\nConnection: close\r\n\r\n"+body).getBytes(StandardCharsets.US_ASCII));out.flush();
        }
    }
    private final class Health extends Listener {
        Health()throws Exception{start();}
        void serve(Socket s)throws Exception{require(header(s.getInputStream()).startsWith("GET /health "),"Owned health path");s.getOutputStream().write("HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));s.getOutputStream().flush();}
    }
    private final class DnsPeer implements AutoCloseable {
        final DatagramSocket socket=new DatagramSocket(new InetSocketAddress(local,0));final ExecutorService worker=Executors.newSingleThreadExecutor();
        final AtomicInteger received=new AtomicInteger();final CountDownLatch blocked=new CountDownLatch(1);final List<String> errors=Collections.synchronizedList(new ArrayList<>());
        DnsPeer()throws Exception{worker.execute(()->{while(!socket.isClosed())try{byte[] buffer=new byte[4096];DatagramPacket p=new DatagramPacket(buffer,buffer.length);socket.receive(p);received.incrementAndGet();byte[] q=Arrays.copyOf(buffer,p.getLength());String name=PacketDnsWire.INSTANCE.question(q,false).getName();
            if(name.equals("blocked.owned.test")){blocked.countDown();continue;}
            boolean missing=name.equals("missing.owned.test");require(missing||name.equals("server.owned.test"),"Only owned DNS names");
            byte[] a=PacketDnsWire.INSTANCE.reply(q,missing?3:0,missing?Collections.emptyList():Collections.singletonList(InetAddress.getByAddress(new byte[]{(byte)192,0,2,77})),false);
            socket.send(new DatagramPacket(a,a.length,p.getSocketAddress()));
        }catch(Exception e){if(!socket.isClosed())errors.add(e.toString());}});}
        public void close()throws Exception{socket.close();worker.shutdownNow();require(worker.awaitTermination(3,TimeUnit.SECONDS),"Owned DNS peer joined");require(errors.isEmpty(),"Owned DNS peer: "+errors);}
    }
}
