package org.mcrf.client

import android.content.Context

enum class ExperienceMode(val id:String,val title:String) {
    SIMPLE("simple","Простой"), EXPERT("expert","Экспертный")
}

/** A presentation preference: switching never rewrites connection or engine settings. */
class ExperienceModeStore internal constructor(
    private val read:()->String?, private val write:(String)->Unit, private val configured:()->Boolean,
    private val fixedMode:ExperienceMode?=null
) {
    constructor(context:Context):this(
        {context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getString(KEY,null)},
        {check(context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).edit().putString(KEY,it).commit())},
        {
            val prefs=context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).all
            // Run before first-launch defaults are materialized. Any old durable configuration
            // conservatively retains Expert; a read failure must not hide existing controls.
            prefs[ExperienceFirstLaunch.PENDING]!=true && (prefs.keys.any {it !in ExperienceFirstLaunch.INITIAL_METADATA_KEYS&&it !in setOf(KEY,ExperienceFirstLaunch.PENDING)} ||
                kotlin.runCatching {ProfileStore.snapshot(context).values.any(String::isNotBlank)}.getOrDefault(true))
        },
        if(TvUi.enabled(context))ExperienceMode.SIMPLE else null
    )
    fun load():ExperienceMode {
        fixedMode?.let {return it}
        val stored=read()
        if(stored!=null)return parse(stored)
        return (if(configured())ExperienceMode.EXPERT else ExperienceMode.SIMPLE).also {write(it.id)}
    }
    fun save(mode:ExperienceMode){if(fixedMode==null)write(mode.id)}
    companion object {
        const val KEY="experienceMode"
        const val SAVED_COPY="Скрытые настройки остаются сохранены."
        fun parse(raw:String)=ExperienceMode.entries.firstOrNull {it.id==raw}?:ExperienceMode.EXPERT
    }
}
