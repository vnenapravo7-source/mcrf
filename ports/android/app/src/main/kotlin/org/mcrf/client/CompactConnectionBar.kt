package org.mcrf.client

import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout

/** A compact view of the existing session; never owns a service, connection, timer or preference. */
internal class CompactConnectionBar(activity:MainActivity,action:()->Unit):LinearLayout(activity) {
    val toggle=ToggleConnectionButton(activity,action,native=true).apply {tag="mini-connection-toggle"}
    private val caption=activity.text("Отключено",12,Loft.INK).apply {
        tag="mini-connection-status";setSingleLine();ellipsize=TextUtils.TruncateAt.END
        gravity=Gravity.CENTER_VERTICAL;accessibilityLiveRegion=ACCESSIBILITY_LIVE_REGION_POLITE
    }
    init {
        tag="mini-connection-bar";orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
        minimumHeight=activity.dp(48);setPadding(activity.dp(16),0,activity.dp(16),0)
        val stops=SurfacePalette.stops(Loft.mix(Loft.SURFACE,Loft.ACCENT,.18f),Loft.ACCENT,HomeUiTheme.palette(Loft.dark).glow,Loft.dark)
        background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(stops.start,stops.middle,stops.end)).apply {cornerRadius=0f}
        addView(toggle,LayoutParams(activity.dp(ToggleConnectionButton.COMPACT_WIDTH_DP),activity.dp(48)).apply {marginEnd=activity.dp(10)})
        addView(caption,LayoutParams(0,-1,1f))
    }
    fun state(connected:Boolean,pending:Boolean,enabled:Boolean,running:Boolean,failed:Boolean,status:String,streams:Int?) {
        toggle.state(connected,pending,enabled,running,failed)
        val text=CompactConnectionText.caption(connected,pending,status,streams)
        if(caption.text.toString()!=text)caption.text=text
    }
}

internal object CompactConnectionText {
    fun caption(connected:Boolean,pending:Boolean,status:String,streams:Int?):String {
        if(connected&&!pending)return "Подключено"+(streams?.takeIf {it>=0}?.let {" · $it ${streamWord(it)}"}?:"")
        return status.lineSequence().firstOrNull()?.takeIf {it.isNotBlank()} ?: if(pending)"Подключение…"else"Отключено"
    }
    private fun streamWord(count:Int)=when {
        count%100 in 11..14->"потоков"
        count%10==1->"поток"
        count%10 in 2..4->"потока"
        else->"потоков"
    }
}
