package org.mcrf.client

import android.content.Context
import android.content.ContextWrapper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Called by the UI fixture runner; no connection or VPN is started. */
internal object ReceivedServerRoutingChecks {
    private fun assertTrue(value:Boolean)=check(value)
    private fun assertFalse(value:Boolean)=check(!value)
    private fun assertEquals(expected:Any?,actual:Any?)=check(expected==actual)
    private fun assertNotEquals(expected:Any?,actual:Any?)=check(expected!=actual)
    fun run(context:Context) {
        val original="vless://00000000-0000-4000-8000-000000000001@received-routing-fixture.invalid:443#Receipt-fixture"
        val entry=ServerImport.read(original).single()
        val directory=File(context.filesDir,"received-routing/${entry.id}")
        check(!directory.exists()){"Receipt fixture collision"}
        try {
            val owner=ReceivedServerRouting.owner(context,entry)
            val policy=JSONObject().put("domains",JSONArray().put("private-receipt-domain.invalid"))
            assertTrue(runCatching {ReceivedServerRouting.validate(JSONObject().put("domains",JSONArray().put(JSONObject())))}.isFailure)
            assertTrue(runCatching {ReceivedServerRouting.validate(JSONObject().put("is_whitelist",1))}.isFailure)
            assertTrue(runCatching {ReceivedServerRouting.validate(JSONObject().put("password","not-policy"))}.isFailure)
            val now=System.currentTimeMillis()
            assertTrue(ReceivedServerRouting.record(context,owner,policy,1,now))
            val encrypted=File(directory,"received-routing.enc").readBytes().toString(Charsets.UTF_8)
            assertFalse(encrypted.contains("private-receipt-domain.invalid"))
            check(File(directory,"received-routing.enc").renameTo(File(directory,"received-routing.enc.bak")))
            assertTrue(ReceivedServerRouting.tracked(context,entry.id))
            assertEquals(1,ReceivedServerRouting.snapshots(context,listOf(entry),emptyList()).size)
            assertTrue(File(directory,"received-routing.enc").isFile)
            assertTrue(ReceivedServerRouting.snapshots(context,emptyList(),emptyList()).isEmpty())
            assertEquals(1,ReceivedServerRouting.snapshots(context,listOf(entry),emptyList()).size)
            assertFalse(ReceivedServerRouting.snapshots(context,listOf(entry),emptyList()).single().getBoolean("stale"))
            val sub=JSONObject().put("servers",JSONArray().put(original)).put("updatedAt",now+2000)
            assertTrue(ReceivedServerRouting.snapshots(context,listOf(entry),listOf(sub)).single().getBoolean("stale"))
            ReceivedServerRouting.invalidate(context,entry.id)
            assertFalse(ReceivedServerRouting.record(context,owner,policy,2))
            assertTrue(ReceivedServerRouting.snapshots(context,listOf(entry),emptyList()).isEmpty())
            val recreated=ReceivedServerRouting.owner(context,entry)
            assertNotEquals(owner.getString("epoch"),recreated.getString("epoch"))
            assertTrue(ReceivedServerRouting.record(context,recreated,policy,1))
            assertEquals(1,ReceivedServerRouting.snapshots(context,listOf(entry),emptyList()).size)
            val differentOwner=JSONObject(recreated.toString()).put("epoch",java.util.UUID.randomUUID().toString())
            assertTrue(ReceivedServerRouting.record(context,recreated,JSONObject(),2))
            assertTrue(ReceivedServerRouting.snapshots(context,listOf(entry),emptyList()).isEmpty())
            assertFalse(ReceivedServerRouting.record(context,differentOwner,policy,1))
        }finally {
            // Only the fixed fixture's own known files; no recursive or catalogue deletion.
            listOf("received-routing.enc","received-routing.enc.bak","received-routing.enc.new","owner.lock").forEach {File(directory,it).delete()}
            directory.delete()
        }
        generationCheck(context,entry)
    }

    private fun generationCheck(context:Context,entry:ServerImport.Server) {
        val root=File(context.filesDir,"received-routing-generation-fixture")
        check(!root.exists()){"Generation fixture collision"};check(root.mkdir())
        val isolated=object:ContextWrapper(context){override fun getFilesDir()=root}
        var generation:String?=null
        try {
            val owner=ReceivedServerRouting.owner(isolated,entry)
            val policy=JSONObject().put("domains",JSONArray().put("generation-receipt.invalid"))
            assertTrue(ReceivedServerRouting.record(isolated,owner,policy,1))
            assertEquals(1,ReceivedServerRouting.snapshots(isolated,listOf(entry),emptyList()).size)
            generation=ProfileStore.withoutHistory {ProfileStore.replaceAll(isolated,listOf("profile.enc","connections.enc","routing.enc","preferences.enc").associateWith {""})}
            assertFalse(ReceivedServerRouting.record(isolated,owner,policy,2))
            assertTrue(ReceivedServerRouting.snapshots(isolated,listOf(entry),emptyList()).isEmpty())
            val current=ReceivedServerRouting.owner(isolated,entry)
            assertNotEquals(owner.getString("generation"),current.getString("generation"))
            assertTrue(ReceivedServerRouting.record(isolated,current,policy,1))
            assertEquals(1,ReceivedServerRouting.snapshots(isolated,listOf(entry),emptyList()).size)
        }finally {
            val receipt=File(root,"received-routing/${entry.id}")
            listOf("received-routing.enc","received-routing.enc.bak","received-routing.enc.new","owner.lock").forEach {File(receipt,it).delete()}
            receipt.delete();File(root,"received-routing").delete()
            val name=generation?:runCatching {ProfileStore.generation(isolated)}.getOrNull()
            if(name!=null&&name.matches(Regex("mcrf-store-[0-9a-f-]{36}"))) {
                val generated=File(root,name)
                check(generated.canonicalFile.parentFile==root.canonicalFile)
                listOf("profile.enc","connections.enc","routing.enc","preferences.enc").forEach {file->listOf(file,"$file.bak","$file.new").forEach {File(generated,it).delete()}}
                generated.delete()
            }
            listOf("active-profile.txt","active-profile.txt.bak","active-profile.txt.new","change-history.enc","change-history.enc.bak","change-history.enc.new").forEach {File(root,it).delete()}
            root.delete()
        }
    }
}
