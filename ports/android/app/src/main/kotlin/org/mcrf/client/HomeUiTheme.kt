package org.mcrf.client

/** Neutral readable surfaces with restrained purple accents in dark mode. */
object HomeUiTheme {
    const val GRADIENT_KEY="appearanceAmoledGradient"
    const val MODE_KEY="appearanceTheme"
    internal const val LEGACY_LAYOUT_KEY="dashboardLayout"
    internal const val V2_DEFAULTS_APPLIED="appearanceV2DefaultsApplied"

    internal fun applyV2Defaults(prefs:android.content.SharedPreferences) {
        val defaultsApplied=prefs.getBoolean(V2_DEFAULTS_APPLIED,false)
        val legacy=prefs.contains(LEGACY_LAYOUT_KEY)
        if(defaultsApplied&&!legacy)return
        val current=mode(prefs)
        val editor=if(legacy&&current.expressive)editMode(prefs,current) else prefs.edit().remove(LEGACY_LAYOUT_KEY)
        if(!defaultsApplied) {
            if(!current.expressive&&current.family.concept==null)editor.putString(MODE_KEY,Mode.AMOLED_BACKGROUND.key)
                .putString(ConnectionAppearance.STYLE,ConnectionAppearance.SIDE_ONLY)
            editor.putBoolean(V2_DEFAULTS_APPLIED,true)
        }
        editor.apply()
    }
    enum class Family(val title:String,internal val concept:Concept?=null) {
        CLASSIC("Классическая"), ORBIT("AMOLED Орбита"), EXPRESSIVE("Material 3 Expressive"),
        TERMINAL("Terminal",Concept.TERMINAL), BRUTALIST("Brutalist",Concept.BRUTALIST), SWISS("Swiss",Concept.SWISS)
    }
    enum class Mode(val key:String,val label:String,val family:Family,val alternate:Boolean=false) {
        DARK("dark","Тёмная",Family.CLASSIC), LIGHT("light","Светлая",Family.CLASSIC,true),
        AMOLED("amoled","AMOLED",Family.ORBIT), AMOLED_BACKGROUND("amoled-background","AMOLED с фоном",Family.ORBIT,true),
        EXPRESSIVE_DARK("expressive-dark","Material 3 Expressive",Family.EXPRESSIVE),
        EXPRESSIVE_LIGHT("expressive-light","Material 3 Expressive",Family.EXPRESSIVE,true),
        TERMINAL("terminal","Terminal",Family.TERMINAL),
        BRUTALIST("brutalist","Brutalist",Family.BRUTALIST,true),
        SWISS("swiss","Swiss",Family.SWISS,true);
        val orbit get()=family==Family.ORBIT
        val expressive get()=family==Family.EXPRESSIVE
        val light get()=!orbit&&alternate
    }
    internal fun variant(family:Family,alternate:Boolean)=Mode.entries.firstOrNull {it.family==family&&it.alternate==alternate}
        ?: Mode.entries.first {it.family==family}
    internal fun changeFamily(previous:Mode,family:Family):Mode = if(previous.family==family)previous
        else variant(family,if(family==Family.EXPRESSIVE||previous.expressive)previous.light else previous.alternate)
    internal fun resolve(saved:String?,classic:String?,orbit:Boolean,gradient:Boolean,legacyLayout:Boolean):Mode {
        val mode=Mode.entries.firstOrNull {it.key==saved} ?: when {
            orbit -> variant(Family.ORBIT,gradient)
            classic=="dark" -> Mode.DARK
            classic=="light" -> Mode.LIGHT
            else -> Mode.AMOLED
        }
        return if(legacyLayout&&!mode.expressive&&mode.family.concept==null)variant(Family.EXPRESSIVE,mode.light)else mode
    }
    fun mode(prefs:android.content.SharedPreferences):Mode = resolve(prefs.getString(MODE_KEY,null),
        prefs.getString("theme",null),prefs.getBoolean(ConnectionAppearance.SERVER_ORBIT,false),
        prefs.getBoolean(GRADIENT_KEY,false),prefs.getBoolean(LEGACY_LAYOUT_KEY,false))
    internal fun editMode(prefs:android.content.SharedPreferences,mode:Mode)=prefs.edit()
        .putString(MODE_KEY,mode.key).putString("theme",if(mode.light)"light"else"dark").remove(LEGACY_LAYOUT_KEY)
    internal fun gradientColors()=intArrayOf(0xff000000.toInt(),0xff0c0913.toInt(),0xff211633.toInt())
    internal fun gradient()=android.graphics.drawable.GradientDrawable(
        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
        gradientColors())
    data class Palette(val background:Int,val end:Int,val surface:Int,val field:Int,val line:Int,val ink:Int,val muted:Int,val accent:Int,val glow:Int,val selected:Int,val onAccent:Int)
    enum class Concept(val corners:Int,val border:Int,internal val palette:Palette) {
        TERMINAL(2,1,Palette(0xff09100b.toInt(),0xff09100b.toInt(),0xff101c13.toInt(),0xff15281b.toInt(),0xff4b8c5c.toInt(),
            0xffc7ffce.toInt(),0xff93bd98.toInt(),0xff6ff089.toInt(),0xff6ff089.toInt(),0xff244730.toInt(),0xff0a200e.toInt())),
        BRUTALIST(0,2,Palette(0xfff3ecde.toInt(),0xfff3ecde.toInt(),0xfffffaef.toInt(),0xffefe3d0.toInt(),0xff201a18.toInt(),
            0xff201a18.toInt(),0xff574941.toInt(),0xffb91a1a.toInt(),0xffb91a1a.toInt(),0xffffd6c9.toInt(),0xffffffff.toInt())),
        SWISS(2,1,Palette(0xfff3ead8.toInt(),0xfff3ead8.toInt(),0xfff9f1e2.toInt(),0xffe6ddc9.toInt(),0xff827c66.toInt(),
            0xff163a2c.toInt(),0xff4d574b.toInt(),0xff163a2c.toInt(),0xff163a2c.toInt(),0xffe6ddc9.toInt(),0xffffffff.toInt()))
    }
    @Volatile private var customDark:Palette?=null
    @Volatile private var customLight:Palette?=null
    @Volatile var amoled=false
    @Volatile var amoledGradient=false
    @Volatile internal var expressive:Palette?=null
    @Volatile internal var concept:Concept?=null
    private val oled=Palette(0xff000000.toInt(),0xff000000.toInt(),0xff101016.toInt(),0xff191923.toInt(),0xff363547.toInt(),
        0xfff3f1fa.toInt(),0xffbcb8cb.toInt(),0xffac9dff.toInt(),0xff000000.toInt(),0xff29223f.toInt(),0xff171225.toInt())
    fun configure(night:UserThemeColors.Choice?,day:UserThemeColors.Choice?) {
        customDark=night?.let {UserThemeColors.customize(basePalette(true),true,it)}
        customLight=day?.let {UserThemeColors.customize(basePalette(false),false,it)}
    }
    fun palette(dark:Boolean)=if(amoled)oled else expressive?:concept?.palette?:((if(dark)customDark else customLight)?:basePalette(dark))
    internal fun paletteForMode(mode:Mode,custom:UserThemeColors.Choice?):Palette {
        if(mode.orbit)return oled
        mode.family.concept?.let {return it.palette}
        val dark=!mode.light
        val base=if(mode.expressive)DashboardUi.palette(null,dark)else basePalette(dark)
        return custom?.let {UserThemeColors.customize(base,dark,it)}?:base
    }
    private fun basePalette(dark:Boolean)=if(dark) Palette(
        0xff12131b.toInt(),0xff373040.toInt(),0xff212129.toInt(),0xff2d2d36.toInt(),0xff46434e.toInt(),
        0xfff1f1f5.toInt(),0xffbfbcc9.toInt(),0xffb8a3d2.toInt(),0xffa181c0.toInt(),0xff34303f.toInt(),0xff23212b.toInt()
    ) else Palette(
        0xfff3eadc.toInt(),0xffcfe5dd.toInt(),0xfffffbf2.toInt(),0xffe9dfcf.toInt(),0xffc9bead.toInt(),
        0xff2e2823.toInt(),0xff665b50.toInt(),0xff006467.toInt(),0xff32ddd0.toInt(),0xffd3ebe2.toInt(),0xfffffbf2.toInt()
    )
    internal fun glowAlpha(dark:Boolean,secondary:Boolean=false)=if(dark) {
        if(secondary)14 else 24
    } else if(secondary)24 else 40
    internal fun glassEdge(dark:Boolean):Int {
        if((if(dark)customDark else customLight)!=null)
            return (if(dark)0x60000000 else 0x99000000.toInt()) or (palette(dark).line and 0xffffff)
        return if(dark)0x204e475b else 0x99fffaf0.toInt()
    }
    internal fun ripple(dark:Boolean):Int {
        expressive?.let {return 0x24000000 or (it.ink and 0xffffff)}
        if((if(dark)customDark else customLight)!=null)return 0x24000000 or (palette(dark).accent and 0xffffff)
        return if(dark)0x24b8a3d2 else 0x24006f70
    }
}
