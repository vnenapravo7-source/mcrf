package org.mcrf.client

import android.content.Context
import org.json.JSONObject

/** Stored with the existing Keystore-encrypted settings and portable encrypted backup. */
object LocalProxySettings {
    fun value(context:Context):JSONObject=read(context).auth

    internal class Snapshot(val settings:JSONObject,val auth:JSONObject)
    internal fun read(context:Context):Snapshot=synchronized(ProfileStore.storageLock){
        val store=ProfileStore(context,"preferences.enc");val raw=store.read();val settings=if(raw.isEmpty())JSONObject()else JSONObject(raw)
        val auth=settings.optJSONObject("localProxy")?.let(LocalProxyConfig::validate)?:LocalProxyConfig.generate().also {
            settings.put("localProxy",it)
            // Initial credentials are generated on demand. A user edit still creates a history entry.
            ProfileStore.withoutHistory {store.write(settings.toString())}
        }
        Snapshot(settings,auth)
    }
    fun save(context:Context,auth:JSONObject)=synchronized(ProfileStore.storageLock){
        val store=ProfileStore(context,"preferences.enc");val raw=store.read();val settings=if(raw.isEmpty())JSONObject()else JSONObject(raw)
        settings.put("localProxy",LocalProxyConfig.validate(auth));store.write(settings.toString())
    }
}
