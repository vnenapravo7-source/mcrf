package org.mcrf.client

import org.json.JSONObject

/** Presentation membership only: selection, probes, edits and persisted catalogue remain unchanged. */
object SubscriptionGrouping {
    data class Group(val id:String?, val title:String, val subscription:JSONObject?, val entries:List<ServerImport.Server>)
    fun title(sub:JSONObject):String {
        val address=SubscriptionClient.address(sub.getString("url"))
        val selected=sub.optString("title").takeIf {it.isNotBlank()&&it.length<=256&&it.none(Char::isISOControl)}
        ?:sub.optJSONObject("metadata")?.optString("title")?.takeIf {it.isNotBlank()&&it.length<=256&&it.none(Char::isISOControl)}
        ?:address.host
        return if(selected==address.host&&address.host==InviteCodeSync.endpoint.host&&
            address.scheme==InviteCodeSync.endpoint.scheme&&(address.port==-1||address.port==443)&&
            (address.path.startsWith("/wd/sub/")||address.path.startsWith("/wdtt/sub/")))"Invite"else selected
    }
    /** Preserve the existing first-owner grouping; hiding never removes catalogue data. */
    fun hiddenEntryIds(entries:List<ServerImport.Server>,subscriptions:List<JSONObject>)=
        groups(entries,subscriptions).filter {it.subscription?.optBoolean("hidden")==true}.flatMap {it.entries}.mapTo(hashSetOf()){it.id}
    /** Shared servers appear under the first subscription in catalogue order, once; others stay manual. */
    fun groups(orderedEntries:List<ServerImport.Server>, subscriptions:List<JSONObject>,inviteEntries:List<ServerImport.Server> = emptyList()):List<Group> {
        val unique=orderedEntries.distinctBy {it.id}
        val claimed=hashSetOf<String>()
        val groups=mutableListOf<Group>()
        subscriptions.distinctBy {it.getString("id")}.forEach {source ->
            val sub=JSONObject(source.toString())
            val links=sub.getJSONArray("servers")
            val membership=(0 until links.length()).flatMap {ServerImport.read(links.getString(it))}.mapTo(hashSetOf()) {it.id}
            val entries=unique.filter {it.id in membership && claimed.add(it.id)}
            val title=title(sub)
            // Empty/shared groups retain their header and URL edit/share/refresh actions.
            groups.add(Group(sub.getString("id"),title,sub,entries))
        }
        val inviteIds=inviteEntries.mapTo(hashSetOf()){it.id}
        val invite=unique.filter {it.id !in claimed&&it.id in inviteIds}
        val manual=unique.filter {it.id !in claimed&&it.id !in inviteIds}
        return (if(manual.isEmpty()) emptyList() else listOf(Group(null,"Подключения",null,manual)))+
            (if(invite.isEmpty())emptyList()else listOf(Group("invite","Invite",null,invite)))+groups
    }
}
