package org.mcrf.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.Closeable;
import java.lang.reflect.*;
import java.security.KeyStore;
import java.util.*;
import java.net.*;
import java.io.*;
import java.nio.*;
import java.security.*;
import java.security.cert.X509Certificate;
import javax.net.ssl.*;

/** Self-contained SDK-only harness: release R8 may remove/rename the Kotlin runtime. */
public final class ProductionAnubisDiagnostics extends Instrumentation {
    private int port;
    private boolean shellVariants;
    private boolean onlyWait;
    private Provider tlsProvider;
    @Override public void onCreate(Bundle args){super.onCreate(args);port=Integer.parseInt(args.getString("port","0"));shellVariants="true".equals(args.getString("shellVariants"));onlyWait="true".equals(args.getString("onlyWait"));start();}
    @Override public void onStart(){
        Bundle result=new Bundle();Closeable session=null;Object attempt=null;Class<?> attemptClass=null;int code=Activity.RESULT_OK;
        try{
            Context context=getTargetContext();
            if(!"org.mcrf.client".equals(context.getPackageName())||port<1||port>65535)throw new IllegalStateException("SCOPE");
            KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
            result.putBoolean("savedIdentity",store.containsAlias("mcrf.anubis.wireless.v1"));
            Class<?> type=Class.forName("org.mcrf.client.AnubisPairingNative",true,context.getClassLoader());
            Method reconnect=null;
            for(Method method:type.getDeclaredMethods()){
                Class<?>[] params=method.getParameterTypes();
                if(params.length==3&&params[0]==Context.class&&params[1]==int.class&&Closeable.class.isAssignableFrom(method.getReturnType()))reconnect=method;
            }
            if(reconnect==null)throw new IllegalStateException("RECONNECT_METHOD_OPTIMIZED");
            attemptClass=reconnect.getParameterTypes()[2];Object owner=null;
            for(Field field:type.getDeclaredFields())if(field.getType()==type&&Modifier.isStatic(field.getModifiers())){field.setAccessible(true);owner=field.get(null);break;}
            if(owner==null){Constructor<?> constructor=type.getDeclaredConstructor();constructor.setAccessible(true);owner=constructor.newInstance();}
            if(shellVariants){
                synchronized(owner){shellVariants(context,result);}
                finish(Activity.RESULT_OK,result);return;
            }
            Constructor<?> constructor=attemptClass.getDeclaredConstructor();constructor.setAccessible(true);attempt=constructor.newInstance();
            reconnect.setAccessible(true);long started=SystemClock.elapsedRealtime();
            try{
                session=(Closeable)reconnect.invoke(owner,context,port,attempt);
                result.putString("anubis","PASS_RELEASE_RECONNECT_AND_HELPER");
            }catch(InvocationTargetException error){
                Set<String> fixed=new HashSet<>(Arrays.asList("ADB pairing support failed to load","No saved ADB identity","ADB TLS upgrade required","ADB TLS connection rejected","ADB helper did not attach","ADB helper startup expired","ADB helper stream rejected","Unexpected ADB certificate","Unexpected ADB certificate chain"));
                String stage="NO_FIXED_STAGE";StringBuilder classes=new StringBuilder();Throwable cause=error.getTargetException();
                for(int index=0;cause!=null&&index<10;index++,cause=cause.getCause()){
                    if(classes.length()>0)classes.append(", ");classes.append(cause.getClass().getSimpleName());
                    if(fixed.contains(cause.getMessage()))stage=cause.getMessage();
                }
                result.putString("anubis","FAIL_RELEASE: "+stage);result.putString("exceptionTypes",classes.toString());
            }
            result.putLong("elapsedMs",SystemClock.elapsedRealtime()-started);
        }catch(Throwable error){
            code=Activity.RESULT_CANCELED;
            result.putString("diagnostic",error.getClass().getSimpleName()+":"+("RECONNECT_METHOD_OPTIMIZED".equals(error.getMessage())?error.getMessage():"SETUP"));
        }finally{
            try{if(session!=null)session.close();result.putBoolean("ownedSessionClosed",true);}catch(Exception error){result.putString("cleanup",error.getClass().getSimpleName());}
            if(attempt!=null&&attemptClass!=null)for(Method method:attemptClass.getDeclaredMethods())if(method.getParameterCount()==0&&method.getReturnType()==void.class){
                try{method.setAccessible(true);method.invoke(attempt);}catch(Exception error){result.putString("cancel",error.getClass().getSimpleName());}break;
            }
        }
        finish(code,result);
    }
    private void shellVariants(Context context,Bundle result)throws Exception {
        if(context.getPackageManager().getPackageInfo(context.getPackageName(),0).getLongVersionCode()!=10268)throw new IllegalStateException("EXACT_RELEASE_REQUIRED");
        Class<?> owner=Class.forName("h1.xz",true,context.getClassLoader());
        Object api=null;
        for(Field field:owner.getDeclaredFields())if(Modifier.isStatic(field.getModifiers())&&!field.getType().isPrimitive()){
            field.setAccessible(true);Object value=field.get(null);if(owner.isInstance(value)){api=value;break;}
        }
        Method begin=null,enabled=null,stop=null;
        for(Method method:owner.getDeclaredMethods()){
            Class<?>[] p=method.getParameterTypes();
            if(p.length==1&&p[0]==Context.class&&!method.getReturnType().isPrimitive()&&method.getReturnType()!=String.class)begin=method;
            if(p.length==0&&method.getReturnType()==boolean.class)enabled=method;
            if(p.length==1&&p[0]==android.os.IBinder.class&&method.getReturnType()==void.class)stop=method;
        }
        if(begin==null||enabled==null||stop==null)throw new IllegalStateException("OWNER_SHAPE");
        begin.setAccessible(true);enabled.setAccessible(true);stop.setAccessible(true);
        result.putString("shellMethods","beginStatic="+Modifier.isStatic(begin.getModifiers())+", enabledStatic="+Modifier.isStatic(enabled.getModifiers()));
        if(Boolean.TRUE.equals(enabled.invoke(api))){result.putString("shell","EXISTING_SESSION_UNTOUCHED");return;}
        int run=0;
        for(boolean wait:(onlyWait?new boolean[]{true,true}:new boolean[]{false,true})){
            result.putString("shellStage","BEGIN");Object ticket=begin.invoke(api,context);String nonce=null,command=null;
            for(Field field:ticket.getClass().getDeclaredFields())if(!Modifier.isStatic(field.getModifiers())){
                field.setAccessible(true);Object value=field.get(ticket);
                if(value instanceof String&&((String)value).matches("[a-f0-9-]{36}"))nonce=(String)value;
            }
            for(Method method:ticket.getClass().getDeclaredMethods())if(method.getParameterCount()==0&&method.getReturnType()==String.class){
                method.setAccessible(true);String value=(String)method.invoke(ticket);
                if(value!=null&&value.startsWith("CLASSPATH="))command=value;
            }
            if(nonce==null||command==null||!command.endsWith(" &"))throw new IllegalStateException("TICKET_SHAPE");
            if(wait)command+=" wait";
            long started=SystemClock.elapsedRealtime();SSLSocket tls=null;boolean attached=false,survived=false;
            try{
                result.putString("shellStage","TLS");tls=connect(context);write(tls.getOutputStream(),0x4e45504f,1,0,("shell:"+command+"\0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                Packet opened=read(tls.getInputStream());if(opened.command!=0x59414b4f||opened.second!=1)throw new IOException("SHELL_OPEN");
                while(SystemClock.elapsedRealtime()-started<12000){
                    if(Boolean.TRUE.equals(enabled.invoke(api))&&owns(owner,nonce)){attached=true;break;}
                    Thread.sleep(50);
                }
                tls.close();tls=null;Thread.sleep(500);
                survived=attached&&Boolean.TRUE.equals(enabled.invoke(api))&&owns(owner,nonce);
                result.putString((wait?"shell_wait":"shell_original")+(onlyWait?"_"+(++run):""),"attached="+attached+", survivedTransportClose="+survived+", elapsedMs="+(SystemClock.elapsedRealtime()-started));
                if(onlyWait&&(!attached||!survived))throw new IllegalStateException("WAIT_HANDOFF_FAILED");
            }finally{
                if(tls!=null)tls.close();
                if(owns(owner,nonce))for(Field field:owner.getDeclaredFields())if(Modifier.isStatic(field.getModifiers())&&field.getType()==android.os.IBinder.class){
                    field.setAccessible(true);android.os.IBinder binder=(android.os.IBinder)field.get(null);if(binder!=null)try{stop.invoke(api,binder);}catch(InvocationTargetException ignored){}
                }
                // Cancel only this run's unconsumed nonce; never change another activation or a key.
                for(Field outer:owner.getDeclaredFields())if(Modifier.isStatic(outer.getModifiers())&&!outer.getType().isPrimitive()&&outer.getType()!=String.class&&!android.os.IBinder.class.isAssignableFrom(outer.getType())){
                    outer.setAccessible(true);Object gate=outer.get(null);if(gate==null)continue;
                    for(Field field:gate.getClass().getDeclaredFields())if(!Modifier.isStatic(field.getModifiers())&&!field.getType().isPrimitive()){
                        field.setAccessible(true);if(nonce.equals(field.get(gate)))field.set(gate,null);
                    }
                }
                for(int i=0;i<20&&Boolean.TRUE.equals(enabled.invoke(api));i++)Thread.sleep(50);
            }
        }
    }
    private static boolean owns(Class<?> owner,String nonce)throws Exception {
        for(Field field:owner.getDeclaredFields())if(Modifier.isStatic(field.getModifiers())&&field.getType()==String.class){field.setAccessible(true);if(nonce.equals(field.get(null)))return true;}
        return false;
    }
    private SSLSocket connect(Context context)throws Exception {
        KeyStore keys=KeyStore.getInstance("AndroidKeyStore");keys.load(null);
        PrivateKey privateKey=(PrivateKey)keys.getKey("mcrf.anubis.wireless.v1",null);
        X509Certificate certificate=(X509Certificate)keys.getCertificate("mcrf.anubis.wireless.v1");
        X509KeyManager manager=new X509KeyManager(){
            public String[] getClientAliases(String type,Principal[] issuers){return "RSA".equals(type)?new String[]{"adb"}:null;}
            public String chooseClientAlias(String[] types,Principal[] issuers,Socket socket){return types!=null&&Arrays.asList(types).contains("RSA")?"adb":null;}
            public String[] getServerAliases(String type,Principal[] issuers){return null;}
            public String chooseServerAlias(String type,Principal[] issuers,Socket socket){return null;}
            public X509Certificate[] getCertificateChain(String alias){return "adb".equals(alias)?new X509Certificate[]{certificate}:null;}
            public PrivateKey getPrivateKey(String alias){return "adb".equals(alias)?privateKey:null;}
        };
        X509TrustManager trust=new X509TrustManager(){
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] chain,String type)throws java.security.cert.CertificateException{throw new java.security.cert.CertificateException("CLIENT_ONLY");}
            public void checkServerTrusted(X509Certificate[] chain,String type)throws java.security.cert.CertificateException{
                try{if(chain==null||chain.length!=1||!(chain[0].getPublicKey() instanceof java.security.interfaces.RSAPublicKey)||((java.security.interfaces.RSAPublicKey)chain[0].getPublicKey()).getModulus().bitLength()!=2048||!chain[0].getSubjectX500Principal().equals(chain[0].getIssuerX500Principal()))throw new java.security.cert.CertificateException("PEER");chain[0].checkValidity();chain[0].verify(chain[0].getPublicKey());}
                catch(java.security.cert.CertificateException error){throw error;}catch(Exception error){throw new java.security.cert.CertificateException("PEER",error);}
            }
        };
        if(tlsProvider==null)tlsProvider=(Provider)Class.forName("org.conscrypt.Conscrypt",true,context.getClassLoader()).getMethod("newProvider").invoke(null);
        Provider provider=tlsProvider;
        SSLContext ssl=SSLContext.getInstance("TLSv1.3",provider);ssl.init(new KeyManager[]{manager},new TrustManager[]{trust},null);
        Socket raw=new Socket();raw.connect(new InetSocketAddress("127.0.0.1",port),3000);raw.setSoTimeout(12000);
        write(raw.getOutputStream(),0x4e584e43,0x01000001,4096,"host::\0".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Packet upgrade=read(raw.getInputStream());if(upgrade.command!=0x534c5453)throw new IOException("TLS_UPGRADE");
        write(raw.getOutputStream(),0x534c5453,0x01000000,0,new byte[0]);
        SSLSocket tls=(SSLSocket)ssl.getSocketFactory().createSocket(raw,"127.0.0.1",port,true);
        tls.setUseClientMode(true);tls.setEnabledProtocols(new String[]{"TLSv1.3"});tls.startHandshake();
        if(read(tls.getInputStream()).command!=0x4e584e43)throw new IOException("TLS_CNXN");return tls;
    }
    private static final class Packet {int command,first,second;}
    private static Packet read(InputStream input)throws Exception {
        DataInputStream in=new DataInputStream(input);byte[] header=new byte[24];in.readFully(header);ByteBuffer bytes=ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        Packet packet=new Packet();packet.command=bytes.getInt();packet.first=bytes.getInt();packet.second=bytes.getInt();int length=bytes.getInt();bytes.getInt();
        if(bytes.getInt()!=~packet.command||length<0||length>4096)throw new IOException("PACKET");byte[] body=new byte[length];in.readFully(body);return packet;
    }
    private static void write(OutputStream out,int command,int first,int second,byte[] body)throws Exception {
        int checksum=0;if(command==0x4e584e43)for(byte b:body)checksum+=b&255;
        ByteBuffer header=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);header.putInt(command).putInt(first).putInt(second).putInt(body.length).putInt(checksum).putInt(~command);
        out.write(header.array());out.write(body);out.flush();
    }
}
