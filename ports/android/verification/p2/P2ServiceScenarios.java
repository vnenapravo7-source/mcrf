package org.mcrf.client;

import android.app.Instrumentation;
import android.content.*;
import android.net.*;
import android.os.*;
import android.util.AtomicFile;
import org.json.*;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Final NORMAL-service scenarios. No fixture-mode flags or fake probe results.
 * Only owned authenticated SOCKS peers and the application's normal gstatic
 * HTTPS204 check. Public forwarding is restricted to physically resolved
 * gstatic addresses/443; all other traffic terminates locally or is refused.
 */
final class P2ServiceScenarios {
    interface Check {void pass(boolean ok,String label);}
    interface Condition {boolean get()throws Exception;}
    static void require(boolean ok,String label){if(!ok)throw new IllegalStateException(label);}
    static void await(long ms,Condition condition,String label)throws Exception{long end=SystemClock.elapsedRealtime()+ms;while(!condition.get()){require(SystemClock.elapsedRealtime()<end,label);Thread.sleep(100);}}
    static Object field(Object owner,String name)throws Exception{for(Class<?> c=owner.getClass();c!=null;c=c.getSuperclass())try{Field f=c.getDeclaredField(name);f.setAccessible(true);return f.get(owner);}catch(NoSuchFieldException ignored){}throw new NoSuchFieldException(name);}
    static Object service()throws Exception{Field f=McrfVpnService.class.getDeclaredField("currentService");f.setAccessible(true);return f.get(null);}
    static String selected(Object s)throws Exception{return (String)field(s,"selectedId");}
    static int freePort()throws Exception{try(ServerSocket s=new ServerSocket(0)){return s.getLocalPort();}}
    boolean validTun()throws Exception{Object t=field(owned,"tunnel");return t instanceof ParcelFileDescriptor&&((ParcelFileDescriptor)t).getFileDescriptor().valid();}
    final Instrumentation instrument;final Context app;final Check check;final ConnectivityManager cm;
    Object owned;String sandbox;int port;final Set<Integer> pids=new HashSet<>();
    P2ServiceScenarios(Instrumentation i,Context c,Check check){instrument=i;app=c;this.check=check;cm=c.getSystemService(ConnectivityManager.class);}
    String shell(String command)throws Exception{try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(instrument.getUiAutomation().executeShellCommand(command))){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[1024];int n;while((n=in.read(b))>=0){require(out.size()+n<8192,"Bounded shell result");out.write(b,0,n);}return out.toString("UTF-8").trim();}}
    Network physical(){return DirectAccessCheck.INSTANCE.physical(app);}
    boolean wifi(Network n){NetworkCapabilities caps=n==null?null:cm.getNetworkCapabilities(n);return caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);}
    void start()throws Exception{
        require(service()==null&&!McrfVpnService.cleanupPending(),"No live service/cleanup before owned start; retained error text is not a connection");
        app.startForegroundService(new Intent(app,McrfVpnService.class).setAction(McrfVpnService.START).putExtra("tun",true).putExtra("applyRoutes",true).putExtra("preparedProxyPort",port));
        await(10000,()->service()!=null||McrfVpnService.status.startsWith("Ошибка"),"Normal service creation");owned=service();
        require(owned!=null&&!((Boolean)field(owned,"fixtureMode")),"Actual ordinary service, not DEBUG fixture mode");
        await(65000,()->McrfVpnService.status.startsWith("VPN подключён")||McrfVpnService.status.startsWith("Ошибка"),"Normal service startup");
        require(McrfVpnService.status.startsWith("VPN подключён"),"Normal startup: "+McrfVpnService.status);capture();
    }
    void capture()throws Exception{
        if(owned==null)return;Object parent=field(owned,"core");if(parent instanceof ClientPrimaryWorker)pids.add(((ClientPrimaryWorker)parent).getRemotePid());
        Object routes=field(owned,"nativeRouteSession");if(routes!=null)for(Object o:(List<?>)field(routes,"owned")){Object w=field(o,"worker");if(w instanceof ClientPrimaryWorker)pids.add(((ClientPrimaryWorker)w).getRemotePid());}
    }
    void stop()throws Exception{
        if(owned==null)return;capture();
        if(service()!=null){require(service()==owned&&sandbox.equals(ProfileStore.generation(app)),"Stop only exact owned service/generation");app.startService(new Intent(app,McrfVpnService.class).setAction(McrfVpnService.STOP));}
        await(30000,()->service()==null&&!McrfVpnService.cleanupPending(),"Owned main service retired; error status is not a live process");
        for(int pid:pids)await(5000,()->!new File("/proc/"+pid).exists(),"Exact owned PID retired");owned=null;
    }
    void document(String marker)throws Exception{
        try(Socket s=new Socket("127.0.0.1",port)){
            s.setSoTimeout(5000);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
            out.write(new byte[]{5,1,0});out.flush();require(in.readUnsignedByte()==5&&in.readUnsignedByte()==0,"Normal mixed proxy greeting");
            out.write(new byte[]{5,1,0,1,(byte)198,18,0,2,0,80});out.flush();require(in.readUnsignedByte()==5&&in.readUnsignedByte()==0&&in.readUnsignedByte()==0,"Normal dispatcher route connect");
            int type=in.readUnsignedByte();int len=type==1?4:type==4?16:type==3?in.readUnsignedByte():-1;require(len>=0,"SOCKS bind address");in.skipBytes(len);in.readUnsignedShort();
            out.write("GET /owned HTTP/1.1\r\nHost: owned.test\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));out.flush();
            String header=header(in);require(header.startsWith("HTTP/1.1 200 "),"Owned selected peer HTTP");byte[] body=new byte[marker.length()];in.readFully(body);require(marker.equals(new String(body,StandardCharsets.US_ASCII)),"Actual selected peer marker");
        }
    }
    static String header(InputStream in)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();while(b.size()<8192){int v=in.read();require(v>=0,"Complete owned HTTP header");b.write(v);String s=b.toString("US-ASCII");if(s.endsWith("\r\n\r\n"))return s;}throw new IOException("Bounded HTTP header");}
    void run()throws Exception{
        Network initial=physical();String wifiState=shell("settings get global wifi_on");require(wifi(initial)&&wifiState.matches("[12]"),"Initial connected physical Wi-Fi required for real handover");
        Inet4Address address=null;for(LinkAddress a:cm.getLinkProperties(initial).getLinkAddresses())if(a.getAddress() instanceof Inet4Address)address=(Inet4Address)a.getAddress();require(address!=null,"Owned Wi-Fi address");
        String stay=shell("settings get global stay_on_while_plugged_in");require(stay.matches("[0-7]"),"Known original screen-power setting");
        shell("svc power stayon usb");boolean wifiChanged=false;
        try(Proxy a=new Proxy("A",0);Proxy b=new Proxy("B",1600);Proxy unmarked=new Proxy("UNMARKED",0);CaptureWatch capture=new CaptureWatch();Sandbox files=new Sandbox()){
            port=freePort();String host=address.getHostAddress();
            ServerImport.Server first=ServerImport.read(a.link(host)).get(0),second=ServerImport.read(b.link(host)).get(0),third=ServerImport.read(unmarked.link(host)).get(0);
            files.activate(first,second,third);sandbox=files.generation;
            ClientPrimarySelection.INSTANCE.acceptSteerDnsModel(app);ClientPrimarySelection.INSTANCE.select(app,"steer");
            SharedPreferences prefs=app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE);
            require(prefs.edit().putBoolean("automatic",true).putString("selected",first.id).putBoolean("catalogueProfile",true).putInt("interval",5).putInt("tolerance",50).putBoolean("tun",true).putBoolean("applyRoutes",true).putBoolean("autoDetectBs",false).putInt("port",port).commit(),"Temporary normal selections committed");
            start();check.pass(selected(owned).equals(first.id)&&field(owned,"nativeRouteSession")!=null,"Normal marked-pool startup chooses the genuinely faster marked server with real service-owned route workers");document("A");
            capture.watching.set(true);
            check.pass(unmarked.connections.get()==0,"Faster unmarked server is neither probed nor selected");
            Object tun=field(owned,"tunnel");long generation=((Number)field(owned,"generation")).longValue();Set<Integer> oldPids=new HashSet<>(pids);
            wifiChanged=true;shell("svc wifi disable");
            await(20000,()->!wifi(physical()),"Actual Wi-Fi network departure");
            check.pass(field(owned,"tunnel")!=null&&service()==owned,"Real physical-network departure keeps the same owning VPN service and a capturing TUN");
            Thread.sleep(2000);require("0".equals(shell("settings get global wifi_on")),"Own Wi-Fi-off state still current");
            shell("svc wifi enable");wifiChanged=false;
            await(45000,()->wifi(physical())&&physical().getNetworkHandle()!=initial.getNetworkHandle(),"New physical Wi-Fi network handle");
            await(65000,()->McrfVpnService.status.startsWith("VPN подключён")&&field(owned,"networkRecovery")==null&&((Number)field(owned,"generation")).longValue()>generation,"Normal service recovers on the new physical network");capture();document("A");
            check.pass(field(owned,"tunnel")!=null&&field(owned,"nativeRouteSession")!=null,"Recovered main service owns live fresh route workers and a TUN after real Wi-Fi recreation");
            for(int pid:oldPids)await(5000,()->!new File("/proc/"+pid).exists(),"Pre-handover protocol worker retired");
            check.pass(true,"Old network-generation workers really die before recovered routing is accepted");
            tun=field(owned,"tunnel");a.fail(true);b.delay.set(0);
            await(65000,()->selected(owned).equals(second.id)&&McrfVpnService.status.startsWith("VPN подключён"),"Marked-server automatic failover");capture();document("B");
            check.pass(validTun()&&!capture.gap.get(),"Actual periodic failover reaches the other marked server without losing VPN capture; descriptor replacement is allowed");
            check.pass(unmarked.connections.get()==0,"Failover never probes or falls back to the unmarked server");
            require(prefs.edit().putBoolean("automatic",false).commit(),"Temporary AUTO off");app.startService(new Intent(app,McrfVpnService.class).setAction(McrfVpnService.AUTO_OFF));
            await(8000,()->Boolean.TRUE.equals(field(owned,"autoDisabled")),"Actual AUTO_OFF service command");
            ((ExecutorService)field(owned,"worker")).submit(()->{}).get(20,TimeUnit.SECONDS);
            long frozenGeneration=((Number)field(owned,"generation")).longValue();a.fail(false);b.fail(true);int count=a.connections.get();Thread.sleep(11000);
            check.pass(selected(owned).equals(second.id)&&((Number)field(owned,"generation")).longValue()==frozenGeneration&&a.connections.get()==count,"AUTO_OFF freezes the selected failed server; a healthy marked alternative does not restart or replace it");
            capture.watching.set(false);stop();require(prefs.edit().putBoolean("automatic",true).commit(),"Fresh normal AUTO session");start();document("A");capture.watching.set(true);
            tun=field(owned,"tunnel");a.fail(true);
            await(65000,()->McrfVpnService.status.contains("трафик приостановлен")&&field(owned,"core")==null,"All marked candidates fail closed");
            check.pass(field(owned,"tunnel")==tun&&field(owned,"nativeRouteSession")==null,"When every marked server fails the normal service retains capture and retires the outbound engines instead of Direct fallback");
            check.pass(unmarked.connections.get()==0,"All-failed recovery still refuses a live unmarked server");
            a.fail(false);
            await(65000,()->McrfVpnService.status.startsWith("VPN подключён")&&selected(owned).equals(first.id)&&field(owned,"core")!=null,"Fresh marked candidate recovers the paused session");capture();document("A");
            check.pass(validTun()&&!capture.gap.get(),"Paused all-failed session recovers through a fresh real probe without dropping VPN capture");capture.watching.set(false);stop();
            check.pass(pids.stream().noneMatch(pid->new File("/proc/"+pid).exists()),"Normal STOP retires all service-owned generations and native children");
        }finally{
            try{stop();}finally{
                if(wifiChanged)shell("svc wifi enable");
                require(wifiState.equals(shell("settings get global wifi_on")),"Original Wi-Fi restored");
                require("2".equals(shell("settings get global stay_on_while_plugged_in")),"Temporary screen-power setting still owned");shell("settings put global stay_on_while_plugged_in "+stay);shell("input keyevent KEYCODE_WAKEUP");
            }
        }
        check.pass(true,"Temporary profile generation, DNS consent, main preferences, Wi-Fi and screen-power settings restored");
    }
    final class CaptureWatch implements AutoCloseable {
        final AtomicBoolean watching=new AtomicBoolean(),gap=new AtomicBoolean();final ScheduledExecutorService thread=Executors.newSingleThreadScheduledExecutor();
        CaptureWatch(){thread.scheduleAtFixedRate(()->{if(watching.get())try{if(owned==null||service()!=owned||field(owned,"tunnel")==null)gap.set(true);}catch(Exception error){gap.set(true);}},0,5,TimeUnit.MILLISECONDS);}
        public void close()throws Exception{watching.set(false);thread.shutdownNow();require(thread.awaitTermination(3,TimeUnit.SECONDS),"Capture observer joined");}
    }
    final class Sandbox implements AutoCloseable {
        final File root=app.getFilesDir().getCanonicalFile(),pointer=new File(root,"active-profile.txt"),xml=new File(app.getApplicationInfo().dataDir,"shared_prefs/MainActivity.xml");
        final byte[] oldPointer,oldXml;final Map<String,String> original;final SharedPreferences prefs=app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE);final Map<String,?> values=new HashMap<>(prefs.getAll());
        final Set<String> touched=new HashSet<>(Arrays.asList("primaryCore","primaryTrafficChoiceConfirmed","steerDnsModelV2Accepted","steerIpv4DnsAccepted","selected","automatic","catalogueProfile","interval","tolerance","tun","applyRoutes","autoDetectBs","bsDetectionInterval","bsDetectionSelection","bsLastManualVpn","bsLastManualBs","port","wantedRunning"));String generation;
        final File recovery;
        Sandbox()throws Exception{
            require(!Files.isSymbolicLink(root.toPath())&&!Files.isSymbolicLink(pointer.toPath())&&!new File(pointer+".bak").exists()&&!new File(pointer+".new").exists(),"Unambiguous original generation pointer");
            oldPointer=pointer.exists()?Files.readAllBytes(pointer.toPath()):null;oldXml=Files.readAllBytes(xml.toPath());original=ProfileStore.snapshot(app);
            // Private durable receipts precede ANY test-state mutation. Preserve
            // them on failure so recovery never has to guess original settings.
            File cache=app.getCacheDir().getCanonicalFile();recovery=new File(cache,"p2-recovery-"+UUID.randomUUID());
            require(recovery.getCanonicalFile().getParentFile().equals(cache)&&recovery.mkdir(),"Private exact recovery directory");
            android.system.Os.chmod(recovery.getAbsolutePath(),0700);
            write(new File(recovery,"prefs.xml"),oldXml);
            if(oldPointer!=null)write(new File(recovery,"pointer.bin"),oldPointer);
            recoveryRecord();
        }
        void recoveryRecord()throws Exception{
            JSONObject record=new JSONObject().put("pointerPresent",oldPointer!=null).put("temporaryGeneration",generation==null?JSONObject.NULL:generation);
            write(new File(recovery,"state.json"),record.toString().getBytes(StandardCharsets.UTF_8));
        }
        void activate(ServerImport.Server a,ServerImport.Server b,ServerImport.Server third)throws Exception{
            ConnectionCatalogue catalogue=new ConnectionCatalogue("");for(ServerImport.Server entry:Arrays.asList(a,b,third))catalogue.add(entry.original);catalogue.setAuto(a.id,true);catalogue.setAuto(b.id,true);
            JSONObject dns=DnsConfig.defaults().put("provider","Системный").put("protocol","Системный");
            JSONObject state=RouteRules.defaults().put("globalDns",dns);state.getJSONArray("rules").put(new JSONObject().put("id","owned-extra").put("name","Owned extra server").put("text","198.18.0.3/32").put("mode","addresses").put("target","proxy").put("enabled",true).put("serverId",b.id));
            JSONObject settings=original.get("preferences.enc").isEmpty()?new JSONObject():new JSONObject(original.get("preferences.enc"));
            settings.put("coreTuning",new CoreTuningSettings().json()).put("optionalCores",new OptionalCoreSettings().json()).put("generalOptions",new ClientBehaviorSettings().json()).put("localProxy",LocalProxyConfig.INSTANCE.generate(false)).put("clientTun",new ClientTunSettings().json().put("mixedPort",port));
            Map<String,String> next=new HashMap<>(original);next.put("connections.enc",catalogue.serialize());next.put("routing.enc",state.toString());next.put("preferences.enc",settings.toString());next.put("profile.enc",ServerImport.build(Collections.singletonList(a),a.id,false,5,50,"Системный").toString());generation=ProfileStore.replaceAll(app,next);recoveryRecord();
        }
        public void close()throws Exception{
            stop();if(generation==null)return;
            require(generation.equals(ProfileStore.generation(app)),"Own temporary generation still active, never overwrite a user's restore");
            Map<String,?> now=prefs.getAll();Set<String> keys=new HashSet<>(values.keySet());keys.addAll(now.keySet());for(String key:keys)if(!touched.contains(key))require(Objects.equals(values.get(key),now.get(key)),"Concurrent preference edit outside test scope");
            SharedPreferences.Editor edit=prefs.edit();for(String key:touched){Object v=values.get(key);if(v==null)edit.remove(key);else if(v instanceof String)edit.putString(key,(String)v);else if(v instanceof Boolean)edit.putBoolean(key,(Boolean)v);else if(v instanceof Integer)edit.putInt(key,(Integer)v);else if(v instanceof Long)edit.putLong(key,(Long)v);else throw new IllegalStateException("Unexpected touched preference type");}require(edit.commit()&&values.equals(prefs.getAll()),"Original preference semantics restored");write(xml,oldXml);
            synchronized(ProfileStore.storageLock){require(generation.equals(ProfileStore.generation(app)),"Generation restore ownership");write(pointer,oldPointer);require(ProfileStore.snapshot(app).equals(original),"Original encrypted stores never modified");
                File folder=new File(root,generation);require(folder.getCanonicalFile().getParentFile().equals(root)&&!Files.isSymbolicLink(folder.toPath()),"Exact own generation directory");
                for(String name:Arrays.asList("profile.enc","connections.enc","routing.enc","preferences.enc"))for(String suffix:Arrays.asList("",".bak",".new")){File f=new File(folder,name+suffix);require(!Files.isSymbolicLink(f.toPath()),"No linked test-generation file");if(f.exists())require(f.delete(),"Remove own generation file");}require(folder.delete(),"Own generation directory empty");}
            ClientBehaviorUi.INSTANCE.applyRecents(app);
            for(String name:Arrays.asList("prefs.xml","pointer.bin","state.json")){
                File file=new File(recovery,name);require(!Files.isSymbolicLink(file.toPath()),"No redirected recovery file");if(file.exists())require(file.delete(),"Remove restored exact recovery file");
            }
            require(recovery.delete(),"Restored recovery directory empty");
        }
        void write(File f,byte[] bytes)throws Exception{if(bytes==null){Files.delete(f.toPath());return;}AtomicFile file=new AtomicFile(f);FileOutputStream out=file.startWrite();try{android.system.Os.fchmod(out.getFD(),0600);out.write(bytes);file.finishWrite(out);}catch(Throwable error){file.failWrite(out);throw error;}}
    }
    final class Proxy implements AutoCloseable {
        final String marker,secret=UUID.randomUUID().toString();final ServerSocket listener=new ServerSocket(0,32,InetAddress.getByName("0.0.0.0"));final ExecutorService io=Executors.newCachedThreadPool();final Set<Socket> sockets=ConcurrentHashMap.newKeySet();final AtomicBoolean failed=new AtomicBoolean();final AtomicInteger delay,connections=new AtomicInteger();
        Proxy(String marker,int delay)throws Exception{this.marker=marker;this.delay=new AtomicInteger(delay);io.submit(()->{while(!listener.isClosed())try{Socket s=listener.accept();sockets.add(s);io.submit(()->serve(s));}catch(Exception e){if(!listener.isClosed())throw new RuntimeException(e);}});}
        String link(String host){return "socks://owned:"+secret+"@"+host+":"+listener.getLocalPort()+"#owned-"+marker;}
        void fail(boolean value){failed.set(value);if(value)for(Socket s:sockets)try{s.close();}catch(Exception ignored){}}
        void serve(Socket client){try(Socket s=client){connections.incrementAndGet();s.setSoTimeout(20000);if(failed.get())return;Thread.sleep(delay.get());if(failed.get())return;
            DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());require(in.readUnsignedByte()==5,"Owned SOCKS version");byte[] methods=new byte[in.readUnsignedByte()];in.readFully(methods);require(Arrays.stream(new int[]{2}).anyMatch(x->{for(byte m:methods)if(m==x)return true;return false;}),"Owned auth method");out.write(new byte[]{5,2});out.flush();require(in.readUnsignedByte()==1,"Owned auth version");byte[] user=new byte[in.readUnsignedByte()];in.readFully(user);byte[] password=new byte[in.readUnsignedByte()];in.readFully(password);require("owned".equals(new String(user,StandardCharsets.US_ASCII))&&secret.equals(new String(password,StandardCharsets.US_ASCII)),"Owned exact credentials");out.write(new byte[]{1,0});out.flush();require(in.readUnsignedByte()==5&&in.readUnsignedByte()==1&&in.readUnsignedByte()==0,"Owned TCP command");
            int kind=in.readUnsignedByte();String host;if(kind==3){byte[] b=new byte[in.readUnsignedByte()];in.readFully(b);host=new String(b,StandardCharsets.US_ASCII);}else{require(kind==1||kind==4,"Owned address type");byte[] b=new byte[kind==1?4:16];in.readFully(b);host=InetAddress.getByAddress(b).getHostAddress();}int port=in.readUnsignedShort();
            if(port==80&&host.equals("198.18.0.2")){reply(out);require(header(in).startsWith("GET /owned "),"Owned marker path");out.write(("HTTP/1.1 200 OK\r\nContent-Length: "+marker.length()+"\r\nConnection: close\r\n\r\n"+marker).getBytes(StandardCharsets.US_ASCII));out.flush();return;}
            require(port==443,"Only normal HTTPS204 forwarding");Network physical=physical();require(physical!=null,"Physical network for health only");Set<String> allowed=new HashSet<>();for(InetAddress ip:physical.getAllByName("www.gstatic.com"))allowed.add(ip.getHostAddress());require(host.equals("www.gstatic.com")||allowed.contains(host),"Only the normal gstatic health target");
            try(Socket remote=physical.getSocketFactory().createSocket()){remote.connect(new InetSocketAddress(host,443),6000);remote.setSoTimeout(20000);sockets.add(remote);reply(out);Future<?> upload=io.submit(()->{try{copy(in,remote.getOutputStream());remote.shutdownOutput();}catch(Exception ignored){}});try{copy(remote.getInputStream(),out);}finally{upload.cancel(true);sockets.remove(remote);}}
        }catch(Exception ignored){/* Protocol failure is observed by real native health/HTTP, never fabricated as success. */}finally{sockets.remove(client);}}
        void reply(DataOutputStream out)throws Exception{out.write(new byte[]{5,0,0,1,127,0,0,1,0,1});out.flush();}
        void copy(InputStream in,OutputStream out)throws Exception{byte[] b=new byte[16384];int n;while((n=in.read(b))>=0){out.write(b,0,n);out.flush();}}
        public void close()throws Exception{listener.close();for(Socket s:sockets)try{s.close();}catch(Exception ignored){}io.shutdownNow();require(io.awaitTermination(10,TimeUnit.SECONDS),"Owned real proxy threads joined");}
    }
}
