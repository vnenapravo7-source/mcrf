package org.mcrf.client

/** Partition the selection; a protected package must not reject unrelated apps. */
internal object AnubisSelectionPolicy {
    data class Split(val eligible:Set<String>,val blocked:Map<String,String>)
    fun split(selected:Set<String>,reason:(String)->String?):Split {
        val eligible=linkedSetOf<String>()
        val blocked=linkedMapOf<String,String>()
        selected.forEach {id->reason(id)?.let {blocked[id]=it}?:eligible.add(id)}
        return Split(eligible,blocked)
    }
}
