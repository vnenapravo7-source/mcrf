package org.mcrf.client

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.LinearLayout

/** Settings rows keep their controls and ripple masks while sharing the outer card shape. */
internal class ExpressiveSettingsGroup(private val activity:MainActivity,groupTag:String):LinearLayout(activity) {
    init {
        orientation=VERTICAL
        tag=groupTag
    }

    fun addRow(row:View,padding:Int=0) {
        if(padding>0)row.setPaddingRelative(activity.dp(padding),activity.dp(padding),activity.dp(padding),activity.dp(padding))
        if(row.background==null)row.background=DashboardUi.cardSurface(activity)
        addView(row,LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT))
    }

    /** Recompute the first and last visible row after filtering the settings search. */
    fun updateRows() {
        val shown=(0 until childCount).map(::getChildAt).filter {it.visibility==VISIBLE}
        visibility=if(shown.isEmpty())GONE else VISIBLE
        shown.forEachIndexed {index,row->
            val top=activity.dp(if(index==0)28 else 4).toFloat()
            val bottom=activity.dp(if(index==shown.lastIndex)28 else 4).toFloat()
            val radii=floatArrayOf(top,top,top,top,bottom,bottom,bottom,bottom)
            when(val background=row.background) {
                is GradientDrawable->background.cornerRadii=radii
                is RippleDrawable->for(layer in 0 until background.numberOfLayers)
                    (background.getDrawable(layer) as? GradientDrawable)?.cornerRadii=radii
            }
            val params=row.layoutParams as LayoutParams
            val gap=if(index==0)0 else activity.dp(2)
            if(params.topMargin!=gap) {params.topMargin=gap;row.layoutParams=params}
        }
    }
}
