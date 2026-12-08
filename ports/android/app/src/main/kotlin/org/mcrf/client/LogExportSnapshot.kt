package org.mcrf.client

/** Clipboard and file serialize the same snapshot. Age and wall time alone do not change it. */
internal class LogExportSnapshot {
    enum class Destination { CLIPBOARD, TXT }

    private data class Input(val raw:String,val group:LogEntries.Group,val system:String,val settings:String,val engine:String?)
    private var last:Pair<Input,String>?=null
    private var firstDestination:Destination?=null

    @Synchronized fun clearPair() {firstDestination=null}

    @Synchronized fun payload(
        raw:String,group:LogEntries.Group,system:String,settings:String,timestamp:String,destination:Destination?=null,
        engine:String?=null,
    ):String {
        val previous=last
        if(destination!=null && firstDestination!=null && destination!=firstDestination && previous!=null &&
            previous.first.group==group && previous.first.engine==engine) {
            firstDestination=null
            return previous.second
        }
        firstDestination=destination
        val stableSystem=system.lineSequence().filterNot {it.startsWith("Снимок версий движков")}.joinToString("\n")
        val key=Input(raw,group,stableSystem,settings,engine)
        previous?.takeIf {it.first==key}?.let {return it.second}
        if(group==LogEntries.Group.RAW_ENGINE) {
            val entries=LogEntries.read(raw)
            return LogEntries.exportSelection(entries.filter { engine==null ||
                EngineOutputJournal.engineTag(it.source,LogEntries.detailParts(it.details).second)==engine },group,"")
                .also {last=key to it}
        }
        val header="$system\n\nСохранённые настройки на момент экспорта · $timestamp\n$settings\nМогут отличаться от настроек уже запущенного соединения; runtime-снимок приведён в событиях."
        return LogEntries.exportSelection(LogEntries.read(raw),group,header).also {last=key to it}
    }
}
