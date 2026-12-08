package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Exercises rebuilt JNI/SPAKE2 without network access or creating an ADB identity. */
class AnubisPairingNativeSmokeInstrumentation : Instrumentation() {
    private var expectedLibrarySha=""
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); expectedLibrarySha=arguments?.getString("libsha256").orEmpty(); start() }
    override fun onStart() {
        val result=Bundle()
        try {
            check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
            check(targetContext.packageName=="org.mcrf.client.onboardingfixture")
            require(expectedLibrarySha.matches(Regex("[0-9a-f]{64}")))
            check(android.os.Process.is64Bit()&&android.os.Build.SUPPORTED_ABIS.contains("arm64-v8a"))
            val digest=MessageDigest.getInstance("SHA-256")
            ZipFile(targetContext.applicationInfo.sourceDir).use {apk->
                val entry=checkNotNull(apk.getEntry("lib/arm64-v8a/libmcrf_anubis_pairing.so"))
                check(entry.size in 1..16L*1024*1024)
                apk.getInputStream(entry).use {input->val bytes=ByteArray(8192);while(true){val count=input.read(bytes);if(count<0)break;digest.update(bytes,0,count)}}
            }
            check(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==expectedLibrarySha) {"NATIVE_LIBRARY_DIGEST"}
            val owner=AnubisPairingNative
            val savedIdentity=owner.hasSavedKey()
            val type=owner.javaClass
            val load=type.getDeclaredMethod("loadExporter").apply {isAccessible=true}
            check(load.invoke(owner)!=null) {"NATIVE_EXPORTER_LOAD"}
            val pair=type.declaredMethods.single {Modifier.isNative(it.modifiers)&&it.parameterCount==4&&it.returnType==Boolean::class.javaPrimitiveType}.apply {isAccessible=true}
            val frames=pair.parameterTypes[3].getDeclaredConstructor(DataInputStream::class.java,DataOutputStream::class.java).apply {isAccessible=true}
            for(validSpakeHeader in listOf(false,true)) {
                val peer=ByteArrayOutputStream().also {bytes->DataOutputStream(bytes).use {wire->
                    if(validSpakeHeader){wire.writeByte(1);wire.writeByte(0);wire.writeInt(32);wire.write(ByteArray(32))}
                    wire.write(ByteArray(6)) // Reject the first frame or a following unauthenticated peer-info frame.
                }}.toByteArray()
                val written=ByteArrayOutputStream()
                val exchange=frames.newInstance(DataInputStream(ByteArrayInputStream(peer)),DataOutputStream(written))
                val code="123456".toByteArray();val exporter=ByteArray(64){0x42.toByte()}
                try {
                    check(pair.invoke(owner,code,exporter,"synthetic-pairing-client".toByteArray(),exchange)==false) {"MALFORMED_PEER_ACCEPTED"}
                    val sent=written.toByteArray()
                    check(sent.size>=38) {"SPAKE2_NOT_GENERATED"}
                    DataInputStream(ByteArrayInputStream(sent)).use {wire->
                        check(wire.readUnsignedByte()==1&&wire.readUnsignedByte()==0&&wire.readInt()==32) {"SPAKE2_FRAME_SHAPE"}
                        check(ByteArray(32).also(wire::readFully).any {it.toInt()!=0}) {"SPAKE2_EMPTY_MESSAGE"}
                    }
                    sent.fill(0)
                } finally {code.fill(0);exporter.fill(0);peer.fill(0)}
            }
            check(owner.hasSavedKey()==savedIdentity) {"IDENTITY_CHANGED"}
            result.putString("result","ANUBIS_PAIRING_NATIVE_SMOKE_PASS malformedPeerCases=2 spakeGenerated=true identityUnchanged=true network=false")
            finish(Activity.RESULT_OK,result)
        } catch(error:Throwable) {
            result.putString("result","ANUBIS_PAIRING_NATIVE_SMOKE_FAIL type=${error.javaClass.simpleName}")
            finish(Activity.RESULT_CANCELED,result)
        }
    }
}
