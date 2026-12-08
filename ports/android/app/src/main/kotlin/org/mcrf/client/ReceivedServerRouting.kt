package org.mcrf.client

import android.content.Context
import android.content.ContextWrapper
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Optional receipt, never a runtime policy. Per-owner encryption and OS lock avoid catalogue writes. */
internal object ReceivedServerRouting {
    private val idPattern=Regex("[a-f0-9]{64}")
    private val keys=setOf("version","name","mode","is_whitelist","packages","domains","domains_mode","domains_is_whitelist","template_domains","ip_mode","ip_is_whitelist","ips")
    fun tracked(context:Context,id:String):Boolean {
        if(!idPattern.matches(id))return false
        val directory=File(context.filesDir,"received-routing/$id")
        return listOf("owner.lock","received-routing.enc","received-routing.enc.bak").any {File(directory,it).isFile}
    }
    fun fingerprint(entry:ServerImport.Server)=java.security.MessageDigest.getInstance("SHA-256").digest(
        listOf(entry.id,entry.configuration,entry.carrier,entry.outbound,entry.endpoint,entry.profileDns).joinToString("\u0000").toByteArray(Charsets.UTF_8)
    ).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun validate(policy:JSONObject):JSONObject {
        require(policy.toString().toByteArray(Charsets.UTF_8).size<=ServerImport.MAX_BYTES-65536)
        require(policy.keys().asSequence().all {it in keys})
        for(key in listOf("packages","domains","ips"))policy.opt(key)?.let {raw->
            require(raw is org.json.JSONArray&&raw.length()<=4096)
            repeat(raw.length()){val value=raw.get(it);require(value is String&&value.length<=255&&value.none(Char::isISOControl))}
        }
        for(key in listOf("is_whitelist","domains_is_whitelist","ip_is_whitelist","template_domains"))if(policy.has(key))require(policy.get(key) is Boolean)
        for(key in listOf("mode","domains_mode","ip_mode"))if(policy.has(key))require(policy.getString(key) in setOf("whitelist","blacklist"))
        if(policy.has("version"))require(policy.get("version") is Number&&policy.getInt("version") in 1..2)
        if(policy.has("name"))require(policy.get("name") is String&&policy.getString("name").length<=1024)
        return JSONObject(policy.toString())
    }
    private fun <T> locked(context:Context,id:String,block:(ProfileStore)->T):T = synchronized(ProfileStore.storageLock) {
        require(idPattern.matches(id))
        val directory=File(context.filesDir,"received-routing/$id").apply {check(isDirectory||mkdirs())}
        RandomAccessFile(File(directory,"owner.lock"),"rw").use {file->file.channel.lock().use {
            val wrapped=object:ContextWrapper(context.applicationContext){override fun getFilesDir()=directory}
            block(ProfileStore(wrapped,"received-routing.enc"))
        }}
    }
    private fun document(store:ProfileStore)=store.read().takeIf {it.isNotBlank()}?.let(::JSONObject)?:JSONObject().put("epoch",UUID.randomUUID().toString())
    fun owner(context:Context,entry:ServerImport.Server):JSONObject=locked(context,entry.id){store->
        var value=document(store)
        val generation=ProfileStore.generation(context)
        if(value.optString("fingerprint")!=fingerprint(entry)||!value.has("generation")||value.getString("generation")!=generation)
            value=JSONObject().put("epoch",UUID.randomUUID().toString()).put("fingerprint",fingerprint(entry)).put("generation",generation)
        // A new worker lease retires delayed receipts from the preceding session.
        value.put("epoch",UUID.randomUUID().toString())
        store.write(value.toString(),true)
        JSONObject().put("id",entry.id).put("epoch",value.getString("epoch")).put("generation",generation)
    }
    fun invalidate(context:Context,id:String) {if(tracked(context,id))locked(context,id){store->store.write(JSONObject().put("epoch",UUID.randomUUID().toString()).toString())}}
    /** A scoped settings reset preserves received data but never reauthorises an old worker. */
    fun rebindSettingsReset(context:Context,previousGeneration:String,entries:List<ServerImport.Server>) {
        val current=ProfileStore.generation(context)
        if(current==previousGeneration)return
        entries.distinctBy {it.id}.filter {tracked(context,it.id)}.forEach {entry->try {
            locked(context,entry.id){store->
                val value=document(store)
                if(value.has("generation")&&value.getString("generation")==previousGeneration&&value.optString("fingerprint")==fingerprint(entry)) {
                    value.put("generation",current).put("epoch",UUID.randomUUID().toString())
                    store.write(value.toString(),true)
                }
            }
        }catch(_:Exception){android.util.Log.w("MCRF.BsRouting","Received policy receipt could not be retained after settings reset")}}
    }
    fun record(context:Context,owner:JSONObject,policy:JSONObject,revision:Long,now:Long=System.currentTimeMillis()):Boolean {
        val validated=validate(policy);require(revision>=0&&now>0)
        return locked(context,owner.getString("id")){store->
            val value=document(store)
            val generation=ProfileStore.generation(context)
            if(value.getString("epoch")!=owner.getString("epoch")||!value.has("generation")||value.getString("generation")!=generation||owner.getString("generation")!=generation)false else {
                if(validated.length()==0)value.remove("policy")else value.put("policy",validated)
                value.put("updatedAt",now).put("revision",revision)
                store.write(value.toString(),true);true
            }
        }
    }
    fun snapshots(context:Context,entries:List<ServerImport.Server>,subscriptions:List<JSONObject>):List<JSONObject> {
        val trackedEntries=entries.distinctBy {it.id}.filter {tracked(context,it.id)}
        if(trackedEntries.isEmpty())return emptyList()
        val refreshes=mutableMapOf<String,Long>()
        subscriptions.forEach {sub->sub.optJSONArray("servers")?.let {links->repeat(links.length()){index->
            runCatching {ServerImport.read(links.getString(index))}.getOrDefault(emptyList()).forEach {entry->
                refreshes[entry.id]=maxOf(refreshes[entry.id]?:0,sub.optLong("updatedAt"))
            }
        }}}
        return trackedEntries.mapNotNull {entry->try {
        locked(context,entry.id){store->
            val value=document(store);val policy=value.optJSONObject("policy")?:return@locked null
            if(!value.has("generation")||value.getString("generation")!=ProfileStore.generation(context))return@locked null
            validate(policy)
            val updated=value.optLong("updatedAt")
            val refresh=refreshes[entry.id]?:0
            JSONObject().put("id",entry.id).put("title",entry.name).put("policy",JSONObject(policy.toString()))
                .put("updatedAt",updated).put("stale",value.optString("fingerprint")!=fingerprint(entry)||refresh>updated||System.currentTimeMillis()-updated>30L*24*60*60*1000)
        }
        }catch(_:Exception){android.util.Log.w("MCRF.BsRouting","Received policy receipt could not be read");null}}
    }
}
