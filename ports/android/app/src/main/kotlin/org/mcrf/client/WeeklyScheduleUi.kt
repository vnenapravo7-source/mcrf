package org.mcrf.client

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import java.time.LocalDate
import java.util.WeakHashMap

internal object WeeklyScheduleUi {
    private val days=listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс")
    private val fullDays=listOf("Понедельник","Вторник","Среда","Четверг","Пятница","Суббота","Воскресенье")
    private data class ProfileDrag(val host:View,val id:String)
    private data class Interval(val from:Int,val to:Int)
    private val selectedDays=WeakHashMap<MainActivity,Int>()

    fun selectedDay(activity:MainActivity)=selectedDays[activity]?:LocalDate.now().dayOfWeek.value

    fun view(activity:MainActivity, profiles:List<ConditionProfile>,
             edit:(ConditionProfile)->Unit,toggle:(ConditionProfile,Boolean)->Unit,
             reorder:(String,String,Boolean)->Unit,delete:(ConditionProfile)->Unit)=with(activity) {
        val ordered=ConditionProfiles.ordered(profiles)
        val host=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;tag="weekly-schedule"}
        var day=selectedDay(activity)
        val selector=LinearLayout(activity).apply {gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
        val track=Timeline(activity).apply {tag="weekly-schedule-timeline";importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES}
        val list=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL}
        val corners=HomeUiTheme.concept?.corners?:16
        val fontScale=resources.configuration.fontScale
        val dayButtons=days.mapIndexed {index,label->
            button(label,false).apply {
                minWidth=0; minimumWidth=0; minimumHeight=dp(48); setPadding(0,0,0,0)
                setSingleLine(true)
                setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                contentDescription=fullDays[index]
                tag="weekly-schedule-day-${index+1}"
            }.also {selector.addView(it,LinearLayout.LayoutParams(0,dp(48),1f))}
        }
        fun renderDay() {
            dayButtons.forEachIndexed {index,button->
                val active=index+1==day
                button.isSelected=active
                button.setTextColor(if(active)Loft.onAccent()else Loft.INK)
                button.background=RippleDrawable(
                    ColorStateList.valueOf(Loft.ripple()),
                    flat(if(active)Loft.ACCENT else Color.TRANSPARENT,corners,0),
                    flat(Color.WHITE,corners,0)
                )
                if(!active&&dashboardLayout()) {
                    val shadow=if(Color.luminance(Loft.INK)>.4f)Color.BLACK else Color.WHITE
                    button.setShadowLayer(dp(2).toFloat(),0f,0f,shadow)
                }else button.setShadowLayer(0f,0f,0f,Color.TRANSPARENT)
            }
            val matching=ordered.mapNotNull {profile->
                intervals(profile.windows,day).takeIf {it.isNotEmpty()||profile.windows.isEmpty()}?.let {profile to it}
            }
            val enabled=matching.filter {it.first.enabled}
            val overlaps=enabled.flatMapIndexed {index,(profile,left)->
                enabled.drop(index+1).filter {ConditionProfileSummary.hasConflicts(listOf(profile,it.first))}
                    .flatMap {(_,right)->left.flatMap {a->right.mapNotNull {b->
                        val from=maxOf(a.from,b.from)
                        val to=minOf(a.to,b.to)
                        if(from<to)Interval(from,to)else null
                    }}}
            }
            track.update(enabled.flatMap {it.second},overlaps)
            list.removeAllViews()
            if(matching.isEmpty())list.addView(text("На этот день заданий нет",13,Loft.MUTED).apply {
                adaptWallpaperText(this,currentTextColor)
            },space(12,10))
            matching.forEach {(profile,ranges)->
                list.addView(View(activity).apply {setBackgroundColor(Loft.mix(Loft.SURFACE,Loft.INK,.20f))},
                    LinearLayout.LayoutParams(-1,dp(1)))
                val row=LinearLayout(activity).apply {
                    gravity=Gravity.CENTER_VERTICAL
                    setBackgroundColor(Loft.SURFACE)
                    val labels=LinearLayout(activity).apply {
                        orientation=LinearLayout.VERTICAL;minimumHeight=dp(56);gravity=Gravity.CENTER_VERTICAL
                        setPaddingRelative(dp(8),dp(8),dp(8),dp(8))
                        val hours=if(ranges.isEmpty())ConditionProfileSummary.network(profile)else ranges.joinToString(" · ") {range->"${minute(range.from)}–${minute(range.to)}"}
                        addView(text(profile.name,16,Loft.INK).apply {adaptWallpaperText(this,currentTextColor)})
                        addView(text(hours,13,Loft.MUTED).apply {adaptWallpaperText(this,currentTextColor)},space(3,0))
                        setOnClickListener {edit(profile)}
                        isFocusable=true
                        contentDescription="${profile.name}. $hours. Изменить профиль."
                        tag="weekly-schedule-edit-${profile.id}"
                    }
                    addView(labels,LinearLayout.LayoutParams(0,-2,1f))
                    addView(Switch(activity).apply {
                        tune(this);minimumWidth=dp(48);minimumHeight=dp(48);isChecked=profile.enabled
                        contentDescription="Включить профиль ${profile.name}"
                        tag="weekly-schedule-toggle-${profile.id}"
                        setOnCheckedChangeListener {_,on->isEnabled=false;toggle(profile,on)}
                    })
                }
                val swipe=AndroidDeployDraftSwipeRow(activity,row,profile.id,profile.name,
                    kind="профиль",tagPrefix="weekly-schedule") {delete(profile)}
                val move=View.OnLongClickListener {
                    if(ordered.size<2)false else swipe.startDragAndDrop(null,View.DragShadowBuilder(swipe),ProfileDrag(host,profile.id),0)
                }
                row.setOnLongClickListener(move)
                // The text body owns clicks, so it must also own the same hold gesture.
                (row.getChildAt(0) as? LinearLayout)?.let {labels->
                    labels.setOnLongClickListener(move)
                    val up=View.generateViewId();val down=View.generateViewId();val remove=View.generateViewId()
                    val position=matching.indexOfFirst {it.first.id==profile.id}
                    labels.accessibilityDelegate=object:View.AccessibilityDelegate() {
                        override fun onInitializeAccessibilityNodeInfo(view:View,info:AccessibilityNodeInfo) {
                            super.onInitializeAccessibilityNodeInfo(view,info)
                            if(position>0)info.addAction(AccessibilityNodeInfo.AccessibilityAction(up,"Выше"))
                            if(position<matching.lastIndex)info.addAction(AccessibilityNodeInfo.AccessibilityAction(down,"Ниже"))
                            info.addAction(AccessibilityNodeInfo.AccessibilityAction(remove,"Удалить профиль"))
                        }
                        override fun performAccessibilityAction(view:View,action:Int,args:Bundle?):Boolean=when {
                            action==up&&position>0->{reorder(profile.id,matching[position-1].first.id,false);true}
                            action==down&&position<matching.lastIndex->{reorder(profile.id,matching[position+1].first.id,true);true}
                            action==remove->{delete(profile);true}
                            else->super.performAccessibilityAction(view,action,args)
                        }
                    }
                }
                swipe.setOnDragListener {view,event->
                    val moving=event.localState as? ProfileDrag
                    if(moving==null||moving.host!==host)return@setOnDragListener false
                    when(event.action) {
                        DragEvent.ACTION_DRAG_ENTERED->if(moving.id!=profile.id)view.alpha=.72f
                        DragEvent.ACTION_DRAG_EXITED,DragEvent.ACTION_DRAG_ENDED->view.alpha=1f
                        DragEvent.ACTION_DROP->if(moving.id!=profile.id)reorder(moving.id,profile.id,event.y>=view.height/2f)
                    }
                    true
                }
                list.addView(swipe)
            }
        }
        dayButtons.forEachIndexed {index,button->button.setOnClickListener {
            day=index+1
            selectedDays[activity]=day
            renderDay()
        }}
        host.addView(selector)
        host.addView(track,LinearLayout.LayoutParams(-1,dp(if(fontScale<=1f)74 else 74+((fontScale-1f)*24).toInt())))
        host.addView(list)
        renderDay()
        host
    }

    /** Reordering is global: priority must also survive a different selected day. */
    internal fun reordered(profiles:List<ConditionProfile>,id:String,target:String,after:Boolean):List<ConditionProfile> {
        if(id==target||profiles.none {it.id==id}||profiles.none {it.id==target})return profiles
        val ordered=ConditionProfiles.ordered(profiles).toMutableList()
        val moving=ordered.first {it.id==id};ordered.remove(moving)
        ordered.add(ordered.indexOfFirst {it.id==target}+if(after)1 else 0,moving)
        return ordered.mapIndexed {index,profile->profile.copy(priority=ordered.size-index)}
    }

    private fun intervals(windows:List<ProfileTimeWindow>,day:Int):List<Interval> =
        windows.flatMap {window->
            buildList {
                if(day in window.days) {
                    add(when {
                        window.startMinute==window.endMinute->Interval(0,1440)
                        window.startMinute>window.endMinute->Interval(window.startMinute,1440)
                        else->Interval(window.startMinute,window.endMinute)
                    })
                }
                val previous=if(day==1)7 else day-1
                if(previous in window.days&&window.startMinute>window.endMinute&&window.endMinute>0)
                    add(Interval(0,window.endMinute))
            }
        }.distinct().sortedBy {it.from}

    private fun minute(value:Int)=if(value==1440)"24:00"else NetworkBehaviorPresentation.time(value)

    private class Timeline(private val host:MainActivity):View(host) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)}
        private var ranges=emptyList<Interval>()
        private var intersections=emptyList<Interval>()
        private fun merge(input:List<Interval>) =
            input.sortedBy {it.from}.fold(mutableListOf<Interval>()) {merged,range->
                val previous=merged.lastOrNull()
                if(previous!=null&&range.from<=previous.to)merged[merged.lastIndex]=Interval(previous.from,maxOf(previous.to,range.to))
                else merged.add(range)
                merged
            }
        fun update(next:List<Interval>,overlaps:List<Interval>) {
            ranges=merge(next)
            intersections=merge(overlaps)
            val active=if(next.isEmpty())"Нет включённых интервалов" else
                ranges.joinToString(" · ","Включённые интервалы: ") {"${minute(it.from)}–${minute(it.to)}"}
            contentDescription=active+if(intersections.isEmpty())"" else intersections.joinToString(" · ",". Пересечения: ") {
                "${minute(it.from)}–${minute(it.to)}"
            }
            invalidate()
        }
        override fun onDraw(canvas:Canvas) {
            paint.textSize=android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP,10f,resources.displayMetrics)
            val labelWidth=paint.measureText("24:00")
            val inset=maxOf(host.dp(20).toFloat(),labelWidth/2+host.dp(2))
            if(width<=2*inset)return
            fun x(minutes:Int)=inset+(width-2*inset)*minutes/1440f
            val center=maxOf(host.dp(31).toFloat(),paint.textSize+host.dp(19))
            val radius=host.dp(4).toFloat()
            paint.color=Loft.mix(Loft.SURFACE,Loft.ACCENT,.25f)
            canvas.drawRoundRect(x(0),center-radius,x(1440),center+radius,radius,radius,paint)
            ranges.forEach {range->
                paint.color=Loft.ACCENT
                canvas.drawRoundRect(x(range.from),center-radius,x(range.to),center+radius,radius,radius,paint)
                listOf(range.from,range.to).distinct().forEach {mark->
                    canvas.drawCircle(x(mark),center,host.dp(6).toFloat(),paint)
                    paint.color=Loft.SURFACE
                    canvas.drawCircle(x(mark),center,host.dp(4).toFloat(),paint)
                    paint.color=Loft.ACCENT
                }
            }
            paint.color=Loft.ERROR
            intersections.forEach {span->
                canvas.drawRect(x(span.from),center-radius,x(span.to),center+radius,paint)
            }
            paint.textAlign=Paint.Align.CENTER;paint.color=Loft.MUTED
            val minimumGap=labelWidth+host.dp(6)
            val candidates=listOf(listOf(0,360,540,720,900,1080,1440),listOf(0,360,720,1080,1440),listOf(0,720,1440))
            val ticks=candidates.firstOrNull {row->row.zipWithNext().all {(a,b)->x(b)-x(a)>=minimumGap}}?:listOf(0,1440)
            ticks.forEach {value->
                canvas.drawLine(x(value),center+host.dp(10),x(value),center+host.dp(14),paint)
                canvas.drawText(minute(value),x(value),center+host.dp(17)+paint.textSize,paint)
            }
            ranges.singleOrNull()?.let {range->
                if(x(range.to)-x(range.from)>=minimumGap){
                    paint.color=Loft.INK
                    canvas.drawText(minute(range.from),x(range.from),center-host.dp(14),paint)
                    canvas.drawText(minute(range.to),x(range.to),center-host.dp(14),paint)
                }
            }
        }
    }
}
