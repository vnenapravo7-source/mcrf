package org.mcrf.client

import android.app.Instrumentation
import org.json.JSONObject
import java.io.File

internal object WdttEnvelopeDeviceChecks {
    fun run(test:Instrumentation,name:String):String {
        val context=test.targetContext
        check(BuildConfig.DEBUG&&context.packageName=="org.mcrf.client.onboardingfixture")
        require(name.matches(Regex("mcrf-profile-input-[0-9a-f-]{36}\\.json")))
        val file=File(context.cacheDir,name)
        require(file.canonicalFile.parentFile==context.cacheDir.canonicalFile&&!java.nio.file.Files.isSymbolicLink(file.toPath())&&file.length() in 1..16384)
        val link=try{JSONObject(file.readText()).getString("url")}finally{check(file.delete())}
        require(link.startsWith("wdtt://"))
        val envelope=JSONObject(CompatibilityImportFormats.decodeBase64(link.substringAfter("://")))
        val entry=ServerImport.read(link).single()
        val carrier=checkNotNull(entry.carrier)
        check(entry.protocol=="qwdtt"&&carrier.getString("type")=="qwdtt")
        check(carrier.getString("server")==envelope.getString("ip")&&carrier.getInt("server_port")==envelope.getInt("dtls")&&carrier.getInt("raw_port")==envelope.getInt("raw"))
        check(carrier.getString("password")==envelope.getString("pass")&&carrier.getJSONArray("hashes").getString(0)==envelope.getString("hash"))
        NativeCarrier.requireOptions(context,carrier)
        check(!carrier.has("sub"))
        return "WDTT_ENVELOPE_IMPORT_PASS protocol=qwdtt originalEndpointAndSecretsPreserved=true nativeOptionsAccepted=true subscriptionNotFetched=true"
    }
}
