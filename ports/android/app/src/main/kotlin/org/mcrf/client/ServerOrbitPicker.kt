package org.mcrf.client

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

internal object ServerOrbitPicker {
    private const val MAX_VIEWPORT_RADIUS=12
    private val palettes=arrayOf(
        intArrayOf(0xffefdbff.toInt(),0xff9385ff.toInt(),0xff493084.toInt()),
        intArrayOf(0xffffffe0.toInt(),0xff61dfbd.toInt(),0xff285391.toInt()),
        intArrayOf(0xffffd5e5.toInt(),0xfff07283.toInt(),0xff662662.toInt()),
        intArrayOf(0xffffffff.toInt(),0xffc0c4e4.toInt(),0xff56577c.toInt())
    )
    private val numberColors=intArrayOf(
        0xffc7b5ff.toInt(),0xff91e7cf.toInt(),0xffffafc6.toInt(),0xffffd894.toInt(),
        0xff9ed4ff.toInt(),0xffe6baf2.toInt()
    )
    private fun numberedTitle(index:Int,title:String):CharSequence {
        val prefix="${index+1}."
        return SpannableString("$prefix $title").apply {
            setSpan(ForegroundColorSpan(numberColors[index%numberColors.size]),0,prefix.length,Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    data class Group(val title:String,val entries:List<ServerImport.Server>)
    data class Panel(val view:LinearLayout,val markSelected:(String)->Unit,val refreshDelays:(Map<String,Long?>)->Unit)
    private data class Entry(
        val server:ServerImport.Server,
        val title:String,
        val protocol:String,
        val groupTitle:String,
        val country:String
    )

    private fun showPing(view:TextView,delay:Long?,limit:Long){
        view.text=PingStatus.label(delay)
        view.setTextColor(Loft.pingColor(delay,limit))
        view.contentDescription=PingStatus.description(delay,limit)
    }

    fun controlSurface(host:MainActivity,focused:Boolean=false)=GradientDrawable(
        GradientDrawable.Orientation.TL_BR,intArrayOf(0xff171323.toInt(),0xff07070a.toInt())
    ).apply {
        cornerRadius=host.dp(16).toFloat()
        setStroke(host.dp(if(focused)2 else 1),if(focused)Loft.ACCENT else 0xff333044.toInt())
    }

    data class Subscription(val title:String,val hide:()->Unit,val edit:()->Unit,val remove:()->Unit)
    fun build(
        host:MainActivity,groups:List<Group>,selected:String?,delay:(String)->Long?,
        country:(String)->String,select:(String)->Unit,edit:(ServerImport.Server)->Unit,
        probe:(ServerImport.Server)->Unit,share:(ServerImport.Server)->Unit,remove:(ServerImport.Server)->Unit,
        subscription:(ServerImport.Server)->Subscription?={null},openSubscriptions:((View)->Unit)?=null
    ):Panel=with(host) {
        val view=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="server-orbit-inline"}
        val stage=FrameLayout(this)
        view.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        val entries=groups.flatMap {group->group.entries.map {server->
            val groupTitle=if(server.whitelists)"БС" else group.title
            Entry(server,ServerDisplay.name(server),ServerDisplay.protocol(server),groupTitle,country(server.id))
        }}
        val groupLabel=text("",12,Loft.MUTED).apply {
            tag="server-orbit-group-label";maxLines=2;ellipsize=TextUtils.TruncateAt.END
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            minHeight=dp(48);isFocusable=true
            val outline=android.graphics.drawable.GradientDrawable().apply {
                cornerRadius=dp(16).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1),Loft.ACCENT)
            }
            background=android.graphics.drawable.InsetDrawable(
                android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_pressed),outline)
                    addState(intArrayOf(),android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                },0,dp(4),0,dp(4))
            setPaddingRelative(dp(12),0,dp(12),0)
        }
        val orbit=Orbit(host,entries,entries.indexOfFirst {it.server.id==selected}.coerceAtLeast(0),selected)
        fun updateFocus(entry:Entry){
            val title=subscription(entry.server)?.title?:entry.groupTitle.takeUnless {it.isBlank()||it==entry.title}.orEmpty()
            val visibleTitle=title.ifBlank {"Вручную"}
            if(groupLabel.text!=visibleTitle)groupLabel.text=visibleTitle
            groupLabel.contentDescription="Выбрать группу подключений. Текущая группа: $visibleTitle"
        }
        updateFocus(orbit.focused())
        orbit.focusChanged=::updateFocus
        orbit.toggle={index->host.toggleOrbitServer(entries[index].server.id)}
        stage.addView(orbit,FrameLayout.LayoutParams(-1,-1).apply {if(openSubscriptions!=null)bottomMargin=dp(52)})
        if(openSubscriptions!=null){
            host.attachOrbitFooter(OrbitSubscriptionsUi.footer(this,groupLabel,openSubscriptions))
        }else stage.addView(groupLabel,FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.START).apply {
            leftMargin=dp(14);rightMargin=dp(14);bottomMargin=dp(12)
        })
        var panel:View?=null
        var detailPing:Pair<String,TextView>?=null
        fun closeCard(){
            panel?.let(stage::removeView);panel=null
            detailPing=null
            orbit.showCaption(true)
        }
        groupLabel.setOnClickListener {anchor->
            val visibleGroups=groups.filter {it.entries.isNotEmpty()}
            val focusedId=orbit.focused().server.id
            DropdownPopup.show(this,anchor,"Группы подключений",visibleGroups.map {group->
                DropdownPopup.Item("${group.title.ifBlank {"Вручную"}} · ${group.entries.size}",icon="globe")
            },visibleGroups.indexOfFirst {group->group.entries.any {it.id==focusedId}},
                surface=controlSurface(this)) {index->
                if(!view.isAttachedToWindow)return@show
                closeCard()
                orbit.showServer(visibleGroups[index].entries.first().id)
            }
        }
        orbit.open={index->
            closeCard()
            val display=entries[index]
            val entry=display.server
            orbit.showCaption(false)
            val accent=palettes[index%palettes.size][1]
            val card=LinearLayout(this).apply {
                tag="server-orbit-details";orientation=LinearLayout.VERTICAL;isClickable=true
                setPadding(dp(12),dp(12),dp(12),dp(12))
                background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Loft.mix(0xff21152f.toInt(),accent,.63f),0xff171323.toInt(),0xff09090b.toInt()))
                    .apply {cornerRadius=dp(16).toFloat();setStroke(dp(1),accent)}
                val title=display.title
                val protocol=display.protocol
                addView(text(title,18,Loft.INK).apply {
                    text=numberedTitle(index,title)
                    isAccessibilityHeading=true;maxLines=3;ellipsize=TextUtils.TruncateAt.END
                },space(0,6))
                if(!title.equals(protocol,true))addView(text(protocol,13,Loft.ACCENT),space(0,4))
                addView(text(entry.host,12,Loft.MUTED).apply {
                    tag="orbit-address";maxLines=2;ellipsize=TextUtils.TruncateAt.MIDDLE
                },space(0,3))
                addView(text("",12,Loft.MUTED).apply {
                    tag="orbit-details-ping";showPing(this,delay(entry.id),PingStatus.GOOD_LIMIT_MS)
                    detailPing=entry.id to this
                },space(0,10))
                addView(button("Выбрать",true).apply {
                    tag="server-orbit-confirm";setTextColor(0xff0d0b12.toInt())
                    background=GradientDrawable().apply {cornerRadius=dp(12).toFloat();setColor(accent)}
                    setOnClickListener {
                        if(working()){toast("Дождитесь окончания текущей операции");return@setOnClickListener}
                        select(entry.id)
                        if(host.selected==entry.id&&!host.automatic)closeCard()
                    }
                },space(0,0))
                subscription(entry)?.let {sub->
                    addView(OrbitSubscriptionsUi.row(this@with,"Подписка",false,"orbit-card-subscription",::closeCard,sub.hide,sub.edit,sub.remove),space(4,0))
                }
                addView(LinearLayout(this@with).apply {
                    fun action(icon:String,label:String,run:(ServerImport.Server)->Unit){
                        addView(iconButton(icon,label,20).apply {
                            tag="orbit-action-$icon"
                            setOnClickListener {closeCard();run(entry)}
                        },LinearLayout.LayoutParams(0,dp(48),1f))
                    }
                    action("edit","Редактировать сервер",edit)
                    if(ServerSectionChoice.canMove(entry))addView(iconButton(if(entry.whitelists)"shield"else"bs",
                        if(entry.whitelists)"Отнести сервер к VPN"else"Отнести сервер к БС",20).apply {
                        tag="orbit-server-section";tooltipText=contentDescription
                        setOnClickListener {
                            if(host.working())return@setOnClickListener
                            closeCard()
                            host.run(MainActivity.Operation {
                                ServerEditorCommit.moveToSection(host,entry,!entry.whitelists)
                                "Назначение ${if(entry.whitelists)"VPN"else"БС"} сохранено"
                            },true)
                        }
                    },LinearLayout.LayoutParams(0,dp(48),1f))
                    action("ping","Проверить задержку сервера",probe)
                    action("share","Поделиться сервером",share)
                    action("trash","Удалить сервер",remove)
                },space(4,0))
            }
            val overlay=FrameLayout(this).apply {
                tag="server-orbit-dismiss-area";setOnClickListener {closeCard()}
                addView(card,FrameLayout.LayoutParams(-1,-2,Gravity.CENTER_VERTICAL or Gravity.LEFT).apply {leftMargin=dp(4);rightMargin=dp(4)})
            }
            panel=overlay
            stage.addView(overlay,FrameLayout.LayoutParams(-1,-1))
            AppTypography.applyTree(overlay)
            if(ValueAnimator.areAnimatorsEnabled()) {
                card.alpha=0f;card.scaleX=.94f;card.scaleY=.94f
                card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
        }
        Panel(view,orbit::markSelected){delays->
            val limit=PingStatus.goodLimit(delays.values)
            orbit.refreshDelays(delays,limit)
            detailPing?.let {(id,ping)->showPing(ping,delays[id],limit)}
        }
    }
    private class Orbit(
        private val host:MainActivity,
        private val entries:List<Entry>,
        initial:Int,
        selected:String?
    ):ScrollView(host) {
        private val cycleSize=entries.size
        private val cyclic=cycleSize>1
        // Only the neighbors visible across a wrap need copies, even in a long catalogue.
        private val centerStart=if(cyclic)MAX_VIEWPORT_RADIUS+2 else 0
        private val rowCount=centerStart*2+cycleSize
        private val nominalStep=host.dp(96)
        private var step=nominalStep
        private var resizeAnchor:Int?=null
        private val line=LinearLayout(host).apply {orientation=LinearLayout.VERTICAL}
        private val markers=arrayOfNulls<Marker>(rowCount)
        private val captions=arrayOfNulls<LinearLayout>(rowCount)
        private val pings=arrayOfNulls<TextView>(rowCount)
        private val captionWidths=IntArray(5)
        private var captionStart=0
        private var sizedTrackWidth=0
        private val neighborNames=host.prefs.getBoolean(ConnectionAppearance.AMOLED_NEIGHBOR_NAMES,true)
        private val connectionPath=Path()
        private val connectionPaint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color=0x406e629c;style=Paint.Style.STROKE
            strokeWidth=host.dp(1).toFloat()
            pathEffect=DashPathEffect(floatArrayOf(host.dp(1).toFloat(),host.dp(5).toFloat()),0f)
        }
        private var shownDelays:Map<String,Long?>?=null
        private var shownLimit=PingStatus.GOOD_LIMIT_MS
        private var shownSelection:String?=null
        private var focus=initial+centerStart
        private var touching=false
        private var userScrolling=false
        private var captionVisible=true
        private var focusAnimation:ValueAnimator?=null
        private val inertia=android.widget.OverScroller(host)
        private var lastInertiaY=0
        private val settle=Runnable {
            if(cyclic&&!inertia.isFinished)return@Runnable
            userScrolling=false
            val target=focus*step
            if(abs(scrollY-target)>1){
                if(ValueAnimator.areAnimatorsEnabled())smoothScrollTo(0,target)else scrollTo(0,target)
            }else userScrolling=false
        }
        var open:(Int)->Unit={}
        var toggle:(Int)->Unit={}
        var focusChanged:(Entry)->Unit={}
        private fun serverIndex(row:Int)=if(cyclic)Math.floorMod(row-centerStart,cycleSize) else row
        private fun entryAt(row:Int)=entries[serverIndex(row)]
        fun focused()=entryAt(focus)
        fun showServer(id:String) {
            val index=entries.indexOfFirst {it.server.id==id}
            if(index<0)return
            inertia.forceFinished(true)
            focusAnimation?.cancel();focusAnimation=null
            removeCallbacks(settle)
            touching=false;userScrolling=false
            resizeAnchor=null
            scrollTo(0,(index+centerStart)*step)
            positionMarkers()
        }
        fun refreshDelays(delays:Map<String,Long?>,limit:Long){
            if(shownDelays==delays)return
            shownDelays=delays
            shownLimit=limit
            pings.forEachIndexed {index,ping->if(ping!=null)showPing(ping,delays[entryAt(index).server.id],limit)}
        }
        private fun reveal(index:Int) {
            require(index in 0 until rowCount)
            inertia.forceFinished(true)
            removeCallbacks(settle)
            focusAnimation?.cancel()
            val target=index*step
            if(!ValueAnimator.areAnimatorsEnabled()||scrollY==target){
                scrollTo(0,target);open(serverIndex(index));return
            }
            focusAnimation=ValueAnimator.ofInt(scrollY,target).apply {
                duration=260
                interpolator=DecelerateInterpolator()
                addUpdateListener {scrollTo(0,it.animatedValue as Int)}
                addListener(object:android.animation.AnimatorListenerAdapter(){
                    private var cancelled=false
                    override fun onAnimationCancel(animation:android.animation.Animator){cancelled=true}
                    override fun onAnimationEnd(animation:android.animation.Animator){
                        focusAnimation=null
                        if(!cancelled&&isAttachedToWindow){scrollTo(0,target);open(serverIndex(index))}
                    }
                })
                start()
            }
        }
        fun markSelected(id:String){
            if(shownSelection==id)return
            shownSelection=id
            markers.forEachIndexed {index,marker->
                if(marker!=null)mark(index,marker,id)
            }
        }
        private fun mark(index:Int,marker:Marker,id:String?){
            val entry=entryAt(index).server
            val selected=entry.id==id
            marker.contentDescription=entry.name+(if(entry.whitelists)", БС" else "")+
                (if(selected)", выбран" else "")
            if(marker.isSelected!=selected){marker.isSelected=selected;marker.invalidate()}
        }

        fun showCaption(visible:Boolean) {
            if(captionVisible==visible)return
            captionVisible=visible
            updateCaption(focus)
        }

        private fun updateCaption(index:Int) {
            val caption=captions[index]?:return
            val centered=index==focus
            val visible=if(centered)captionVisible else neighborNames
            caption.visibility=if(visible)View.VISIBLE else View.INVISIBLE
            caption.alpha=if(centered)1f else .72f
            (caption.getChildAt(0) as TextView).textSize=if(centered)15f else 13f
            for(child in 1 until caption.childCount)caption.getChildAt(child).visibility=if(centered)View.VISIBLE else View.GONE
        }

        private fun setCaptionWidth(index:Int) {
            val caption=captions[index]?:return
            val desired=captionWidths[abs(index-focus).coerceAtMost(captionWidths.lastIndex)]
            val params=caption.layoutParams as FrameLayout.LayoutParams
            if(params.width!=desired||params.marginStart!=captionStart){
                params.width=desired;params.marginStart=captionStart;caption.layoutParams=params
            }
        }

        private fun sizeCaptions(trackWidth:Int){
            if(trackWidth<=0||sizedTrackWidth==trackWidth)return
            sizedTrackWidth=trackWidth
            captionStart=(centerX(trackWidth)+host.dp(42)).roundToInt()
            val available=(trackWidth-captionStart-host.dp(8)).coerceAtLeast(1)
            captionWidths[0]=-1
            for(distance in 1..captionWidths.lastIndex){
                val shift=trackWidth*.22f*(1f-cos(distance*.5f))
                captionWidths[distance]=(available-shift.roundToInt()).coerceIn(1,available)
            }
            captions.indices.forEach(::setCaptionWidth)
        }

        private fun sizeFocusCaptions(center:Int){
            if(sizedTrackWidth==0)return
            val radius=captionWidths.lastIndex-1
            for(index in (center-radius).coerceAtLeast(0)..(center+radius).coerceAtMost(captions.lastIndex))setCaptionWidth(index)
        }

        init {
            tag="server-orbit-track"
            isVerticalScrollBarEnabled=false
            overScrollMode=View.OVER_SCROLL_NEVER
            addView(line,LayoutParams(-1,-2))
            repeat(rowCount) {index->
                line.addView(FrameLayout(host),LinearLayout.LayoutParams(-1,step))
            }
            markSelected(selected.orEmpty())
            val radius=MAX_VIEWPORT_RADIUS+2
            for(index in (focus-radius).coerceAtLeast(0)..(focus+radius).coerceAtMost(rowCount-1))ensureRow(index)
        }

        private fun ensureRow(index:Int){
            if(markers[index]!=null)return
            val display=entryAt(index)
            val entry=display.server
            val centered=index==focus
            val row=line.getChildAt(index) as FrameLayout
            val marker=Marker(host,entry,display.country).apply {
                tag="server-orbit-marker-${entry.id}"
                isFocusable=true
                setOnClickListener {if(index==focus&&focusAnimation==null)toggle(serverIndex(index))else reveal(index)}
                setOnLongClickListener {reveal(index);true}
            }
            row.addView(marker,FrameLayout.LayoutParams(host.dp(104),-1,Gravity.START))
            markers[index]=marker
            mark(index,marker,shownSelection)
            val caption=LinearLayout(host).apply {
                orientation=LinearLayout.VERTICAL
                gravity=Gravity.CENTER_VERTICAL
                isBaselineAligned=false
                visibility=if(centered||neighborNames)View.VISIBLE else View.INVISIBLE
                alpha=if(centered)1f else .72f
                addView(host.text(display.title,if(centered)15 else 13,Color.WHITE).apply {
                    text=numberedTitle(serverIndex(index),display.title)
                    tag="orbit-server-title"
                    maxLines=2;ellipsize=TextUtils.TruncateAt.END
                    setOnLongClickListener {reveal(index);true}
                })
                if(!display.protocol.equals(display.title,ignoreCase=true)){
                    addView(host.text(display.protocol,12,Loft.MUTED).apply {
                        maxLines=2;ellipsize=TextUtils.TruncateAt.END
                        visibility=if(centered)View.VISIBLE else View.GONE
                    })
                }
                if(entry.whitelists){
                    addView(host.text(entry.host,11,Loft.MUTED).apply {
                        setSingleLine(true);ellipsize=TextUtils.TruncateAt.MIDDLE
                        visibility=if(centered)View.VISIBLE else View.GONE
                    })
                }
            }
            row.addView(caption,FrameLayout.LayoutParams(-1,-1).apply {marginEnd=host.dp(8)})
            val ping=host.text("",10,Loft.MUTED).apply {
                tag="orbit-ping-${entry.id}"
                gravity=Gravity.END or Gravity.CENTER_VERTICAL
                maxLines=2
                setAutoSizeTextTypeUniformWithConfiguration(8,10,1,android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            pings[index]=ping
            showPing(ping,shownDelays?.get(entry.id),shownLimit)
            row.addView(ping,FrameLayout.LayoutParams(host.dp(40),-1,Gravity.START))
            captions[index]=caption
            if(sizedTrackWidth>0)setCaptionWidth(index)
            if(row.isAttachedToWindow){AppTypography.applyTree(row);MathTextMotion.bindTree(row)}
        }

        override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
            val viewport=MeasureSpec.getSize(heightMeasureSpec)
            if(viewport>0&&cyclic){
                val span=(viewport-2*host.dp(30)).coerceAtLeast(0)
                val radius=(span.toFloat()/(2*nominalStep)).roundToInt().coerceIn(1,MAX_VIEWPORT_RADIUS)
                val measuredStep=(span/(2*radius)).coerceAtLeast(1)
                if(step!=measuredStep){
                    resizeAnchor=focus
                    focusAnimation?.cancel()
                    inertia.forceFinished(true)
                    removeCallbacks(settle)
                    step=measuredStep
                    for(i in 0 until line.childCount){
                        line.getChildAt(i).apply {
                            layoutParams.height=step
                            forceLayout()
                        }
                    }
                    line.forceLayout()
                }
            }
            val available=(viewport-step).coerceAtLeast(0)
            val top=available/2
            if(line.paddingTop!=top||line.paddingBottom!=available-top)line.setPadding(0,top,0,available-top)
            val trackWidth=MeasureSpec.getSize(widthMeasureSpec)
            sizeCaptions(trackWidth)
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
        }

        override fun onLayout(changed:Boolean,left:Int,top:Int,right:Int,bottom:Int) {
            val anchor=resizeAnchor?:focus.takeIf {changed}
            resizeAnchor=anchor
            super.onLayout(changed,left,top,right,bottom)
            if(anchor!=null){
                scrollTo(0,anchor*step)
                resizeAnchor=null
                positionMarkers()
            }
        }

        override fun dispatchTouchEvent(event:MotionEvent):Boolean {
            if(event.actionMasked==MotionEvent.ACTION_DOWN){
                focusAnimation?.cancel()
                inertia.forceFinished(true)
                touching=true
                userScrolling=true
                removeCallbacks(settle)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            val handled=super.dispatchTouchEvent(event)
            if(event.actionMasked==MotionEvent.ACTION_UP||event.actionMasked==MotionEvent.ACTION_CANCEL){
                touching=false
                parent?.requestDisallowInterceptTouchEvent(false)
                postDelayed(settle,100)
            }
            return handled
        }

        override fun fling(velocityY:Int) {
            if(!cyclic){super.fling(velocityY);return}
            // Apply frame deltas so moving the viewport by a full cycle preserves momentum.
            lastInertiaY=0
            inertia.fling(0,0,0,velocityY,0,0,Int.MIN_VALUE,Int.MAX_VALUE)
            postInvalidateOnAnimation()
        }

        override fun computeScroll() {
            super.computeScroll()
            if(!inertia.computeScrollOffset())return
            val y=inertia.currY
            val delta=y-lastInertiaY
            lastInertiaY=y
            scrollTo(0,wrappedY(scrollY+delta))
            if(inertia.isFinished)postDelayed(settle,100)else postInvalidateOnAnimation()
        }

        private fun wrappedY(y:Int):Int {
            val start=centerStart*step
            return start+Math.floorMod(y-start,cycleSize*step)
        }

        override fun onScrollChanged(l:Int,t:Int,oldl:Int,oldt:Int) {
            super.onScrollChanged(l,t,oldl,oldt)
            if(cyclic&&touching) {
                val wrapped=wrappedY(t)
                if(wrapped!=t){scrollTo(0,wrapped);return}
            }
            if(resizeAnchor!=null)return
            positionMarkers()
            removeCallbacks(settle)
            if(!touching&&focusAnimation==null)postDelayed(settle,100)
        }

        private fun positionMarkers(){
            val trackWidth=width
            if(trackWidth==0||height==0)return
            val offset=scrollY.toFloat()/step
            val previous=focus
            focus=offset.roundToInt().coerceIn(0,rowCount-1)
            if(previous!=focus){
                updateCaption(previous)
                updateCaption(focus)
                sizeFocusCaptions(previous)
                sizeFocusCaptions(focus)
            }
            if(serverIndex(previous)!=serverIndex(focus)){
                if(userScrolling)performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                focusChanged(focused())
            }
            val radius=height/step/2+2
            for(index in (focus-radius).coerceAtLeast(0)..(focus+radius).coerceAtMost(rowCount-1)){
                ensureRow(index)
                val distance=index-offset
                checkNotNull(markers[index]).apply {
                    translationX=curveX(distance)-host.dp(52)
                    emphasis=(1f-abs(distance)).coerceIn(0f,1f)
                }
                checkNotNull(captions[index]).translationX=curveX(distance)-centerX(trackWidth)
                val ping=checkNotNull(pings[index])
                ping.translationX=(curveX(distance)-host.dp(84)).coerceAtLeast(0f)
            }
            invalidate()
        }

        private fun curveX(distance:Float):Float {
            val curve=1f-cos(distance.coerceIn(-4f,4f)*.5f)
            return centerX(width)+width*.22f*curve
        }

        private fun centerX(trackWidth:Int)=(trackWidth*.32f).coerceAtLeast(host.dp(78).toFloat())
            .coerceAtMost(trackWidth*.44f)

        override fun dispatchDraw(canvas:Canvas){
            val offset=scrollY.toFloat()/step
            val first=(offset.toInt()-height/step/2-1).coerceAtLeast(0)
            val last=(offset.toInt()+height/step/2+1).coerceAtMost(rowCount-1)
            val gap=host.dp(22).toFloat()
            connectionPath.reset()
            for(index in first until last){
                val x=curveX(index-offset)
                val next=curveX(index+1-offset)
                val y=line.paddingTop+index*step+step/2f
                connectionPath.moveTo(x,y+gap)
                connectionPath.cubicTo(x,y+step*.5f,next,y+step*.5f,next,y+step-gap)
            }
            canvas.drawPath(connectionPath,connectionPaint)
            super.dispatchDraw(canvas)
        }

        override fun onDetachedFromWindow() {
            focusAnimation?.cancel()
            inertia.forceFinished(true)
            removeCallbacks(settle)
            super.onDetachedFromWindow()
        }
    }

    private class Marker(host:MainActivity,entry:ServerImport.Server,country:String):View(host) {
        private val density=resources.displayMetrics.density
        private val flag=country.takeIf {it.length==2&&it.all {c->c in 'A'..'Z'}}
            ?.map {Character.toChars(0x1f1e6+(it-'A')).concatToString()}?.joinToString("")
        private val glyph by lazy(LazyThreadSafetyMode.NONE) {if(flag!=null)null else OrbitConnectionGlyph(entry.id)}
        private val trail=Paint(Paint.ANTI_ALIAS_FLAG)
        private val label=Paint(Paint.ANTI_ALIAS_FLAG).apply {textAlign=Paint.Align.CENTER;typeface=Typeface.DEFAULT; color=Color.WHITE}
        private val bs=entry.whitelists
        private val badge=Paint(Paint.ANTI_ALIAS_FLAG).apply {textAlign=Paint.Align.CENTER;typeface=Typeface.DEFAULT_BOLD}
        private val selectionBadge=Paint(Paint.ANTI_ALIAS_FLAG)
        private val selectionTick=Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style=Paint.Style.STROKE
            strokeCap=Paint.Cap.ROUND
            strokeWidth=1.5f*density
        }
        var emphasis=0f
            set(value){field=value;invalidate()}

        override fun onDraw(canvas:Canvas) {
            val x=width/2f
            val y=height/2f
            val size=(25f+15f*emphasis)*density
            trail.color=Loft.ACCENT
            for(dot in 0..8){
                trail.alpha=96-dot*10
                val dx=size*.56f+dot*3.5f*density
                val dy=size*.21f+(dot*1.4f+dot*dot*.09f)*density
                canvas.drawCircle(x-dx,y+dy,(.9f-dot*.07f)*density,trail)
            }
            if(flag!=null){
                label.textSize=size
                canvas.drawText(flag,x,y-(label.ascent()+label.descent())/2f,label)
            }else{
                glyph?.draw(canvas,x,y,size,Loft.ACCENT,(170+85*emphasis).roundToInt())
            }
            if(bs){
                badge.typeface=AppTypography.active?:Typeface.DEFAULT_BOLD
                val left=x+size*.28f
                val top=y-size*.58f
                val right=left+21*density
                val bottom=top+13*density
                badge.color=Loft.FIELD
                canvas.drawRoundRect(left,top,right,bottom,5*density,5*density,badge)
                badge.color=Loft.ACCENT
                badge.textSize=9*density
                canvas.drawText("БС",(left+right)/2,(top+bottom-badge.ascent()-badge.descent())/2,badge)
            }
            if(isSelected){
                val badgeX=x+size*.54f
                val badgeY=y+size*.32f
                selectionBadge.color=Loft.ACCENT
                selectionTick.color=Loft.FIELD
                canvas.drawCircle(badgeX,badgeY,7*density,selectionBadge)
                canvas.drawLine(badgeX-3*density,badgeY,badgeX-density,badgeY+2*density,selectionTick)
                canvas.drawLine(badgeX-density,badgeY+2*density,badgeX+3*density,badgeY-2*density,selectionTick)
            }
        }
    }
}
