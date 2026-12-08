package org.mcrf.client

import android.os.Bundle
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*
import kotlin.math.abs
import org.mcrf.client.ServerSwipeGesture.Panel

/** Physical rightward: share/section; leftward: ping/delete. Editing uses long press. */
class ServerSwipeRow(private val activity:MainActivity,private val row:View,private val entryId:String,
    private val delete:Runnable,actions:List<ShareAction>,private val ping:Runnable,private val pingEnabled:Boolean=true,private val lastInGroup:Boolean=false,private val subscriptionShare:(()->Unit)?=null,private val editSubscription:(()->Unit)?=null,
    private val expressiveCorners:FloatArray?=null,
    private val subscriptionVisibility:Pair<String,()->Unit>?=null,
    private val longPressEdit:Boolean=true,
    private val subscriptionInfo:(()->Unit)?=null):FrameLayout(activity) {
    data class ShareAction(val icon:String,val label:String,val run:Runnable)
    private val serverRow=row as? ServerRow
    private val sectionAction=serverRow?.let {ServerSectionChoice.actionLabel(it.server)}
    private fun editRow(){if(serverRow!=null)serverRow.edit()else editSubscription?.invoke()}
    private val manageLabel=when {
        subscriptionInfo!=null->"Редактировать, изменить видимость или удалить подписку"
        subscriptionVisibility!=null->"${subscriptionVisibility.first} или удалить подписку"
        subscriptionShare!=null->"Обновить и удалить подписку"
        else->"Пинг и удаление подключения"
    }
    private val shareWidth=if(sectionAction!=null||subscriptionInfo!=null)96 else 48
    private val manageWidth=if(subscriptionInfo!=null)144 else 96
    private val cornerPath=Path()
    private val selection=GradientDrawable()
    fun refreshPresentation() {
        val expressive=expressiveCorners!=null
        selection.setColor(if(row.isSelected){
            if(expressive)Loft.selection()else Loft.translucent(Loft.selection())
        }else if(expressive)Loft.SURFACE else Color.TRANSPARENT)
        contentDescription="${row.contentDescription}. Свайп вправо — поделиться${if(subscriptionInfo!=null)" или посмотреть данные"else""}${sectionAction?.let {" и перенести в $it"}.orEmpty()}; влево — ${manageLabel.lowercase()}."+
            if(longPressEdit)" Удержание — редактировать."else ""
        invalidate()
    }
    private val area=object:FrameLayout(activity) {
        // Clip trays to the revealed interval so controls never bleed through the row.
        override fun drawChild(canvas:Canvas,child:View,time:Long):Boolean {
            val save=canvas.save()
            try {
                if(child===share)canvas.clipRect(0f,0f,row.translationX.coerceAtLeast(0f),height.toFloat())
                if(child===manage)canvas.clipRect((width+row.translationX).coerceAtMost(width.toFloat()),0f,width.toFloat(),height.toFloat())
                return super.drawChild(canvas,child,time)
            }finally{canvas.restoreToCount(save)}
        }
    }.apply {clipChildren=true;clipToPadding=true}
    private val share=LinearLayout(activity).apply {tag="server-share-tray-$entryId";gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
    private val manage=LinearLayout(activity).apply {tag="server-manage-$entryId";gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
    private var panel=Panel.NONE
    private var startPanel=Panel.NONE
    private var downX=0f;private var downY=0f
    private var dragging=false;private var vertical=false;private var closeTap=false
    private val slop=ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val shareAccessibility=View.generateViewId()
    private val manageAccessibility=View.generateViewId()
    private val editAccessibility=View.generateViewId()
    private var traysReady=false
    init {
        // Keep the existing caller signature; the shared popup owns current, safe exports.
        require(actions.size==4||subscriptionShare!=null)
        tag="server-swipe-$entryId";clipChildren=true;clipToPadding=true
        background=selection
        if(subscriptionVisibility==null)row.background=Loft.rowBackground(activity,false)
        refreshPresentation()
        addView(area,LayoutParams(-1,-2))
        area.addView(row,LayoutParams(-1,-2))
        if(longPressEdit)row.setOnLongClickListener {settle(Panel.NONE);editRow();true}
        if(expressiveCorners!=null&&serverRow!=null) {
            fun showActions() {
                settle(Panel.NONE,false)
                val items=mutableListOf<DropdownPopup.Item>()
                val callbacks=mutableListOf<()->Unit>()
                fun item(label:String,icon:String,callback:()->Unit){
                    items.add(DropdownPopup.Item(label,icon=icon,selectable=false))
                    callbacks.add(callback)
                }
                item("Редактировать","edit",::editRow)
                if(pingEnabled)item("Проверить пинг","ping",ping::run)
                item("Поделиться","share"){ServerShareUi.show(activity,entryId)}
                item("Удалить подключение","trash",delete::run)
                ExpressiveContextMenu.show(activity,row,ServerDisplay.name(serverRow.server),items,
                    destructive=setOf(items.lastIndex)) {callbacks[it]()}
            }
            row.setOnLongClickListener {showActions();true}
            row.setOnContextClickListener {showActions();true}
        }
        isFocusable=true
    }
    private fun prepareTrays() {
        if(traysReady)return
        traysReady=true
        share.addView(activity.iconButton("share","Поделиться ${serverRow?.server?.name ?: "подпиской"}").apply {
            tag="server-share-$entryId";setOnClickListener {settle(Panel.NONE);if(subscriptionShare!=null)subscriptionShare.invoke()else ServerShareUi.show(activity,entryId)}
        },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))
        sectionAction?.let {target->share.addView(activity.button(target,false).apply {
            tag="server-section-$entryId";contentDescription="Использовать ${serverRow?.server?.name ?: "подпиской"} только в $target"
            setPadding(0,0,0,0);minimumWidth=0;minWidth=0
            setOnClickListener {
                settle(Panel.NONE)
                if(activity.working())return@setOnClickListener
                activity.run(MainActivity.Operation {ServerEditorCommit.moveToSection(activity,requireNotNull(serverRow).server,!serverRow.server.whitelists);"Назначение $target сохранено"},true)
            }
        },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))}
        subscriptionInfo?.let { info ->
            share.addView(activity.iconButton("info","Данные подписки").apply {
                tag="expressive-subscription-info"
                setOnClickListener {settle(Panel.NONE);info()}
            },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))
            manage.addView(activity.iconButton("edit","Редактировать подписку").apply {
                tag="expressive-subscription-edit"
                setOnClickListener {settle(Panel.NONE);editRow()}
            },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))
        }
        val visibility=subscriptionVisibility
        val manageIcon=if(visibility!=null) {
            if(visibility.first.startsWith("Показать"))"eye" else "eye-off"
        }else if(subscriptionShare==null)"ping" else "refresh"
        manage.addView(activity.iconButton(manageIcon,visibility?.first?:if(subscriptionShare==null)"Пинг подключения"else"Обновить подписку").apply {
            tag=if(visibility!=null)"subscription-visibility-$entryId"else"server-ping-$entryId"
            isEnabled=visibility!=null||pingEnabled
            if(subscriptionShare==null)PingDeadline.bind(activity,this)
            setOnClickListener {settle(Panel.NONE);if(visibility==null)ping.run()else visibility.second()}
        },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))
        manage.addView(activity.iconButton("trash",if(subscriptionShare==null)"Удалить подключение"else"Удалить подписку").apply {
            tag="server-delete-$entryId";setOnClickListener {settle(Panel.NONE);delete.run()}
        },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))
        area.addView(share,0,LayoutParams(activity.dp(shareWidth).let {if(width>0)it.coerceAtMost(width)else it},-1,Gravity.LEFT))
        area.addView(manage,1,LayoutParams(activity.dp(manageWidth),-1,Gravity.RIGHT))
        AppTypography.applyTree(share)
        AppTypography.applyTree(manage)
        MathTextMotion.bindTree(share)
        MathTextMotion.bindTree(manage)
    }
    private fun revealWidth(value:Panel)=if(value==Panel.NONE)0f else activity.dp(if(value==Panel.SHARE)shareWidth else manageWidth).coerceAtMost(area.width).toFloat()
    private fun position(value:Panel)=when(value){Panel.NONE->0f;Panel.SHARE->revealWidth(value);Panel.MANAGE->-revealWidth(value)}
    private fun settle(value:Panel,animate:Boolean=true) {
        panel=value;row.animate().cancel()
        if(value!=Panel.NONE)prepareTrays()
        share.visibility=if(value==Panel.SHARE)View.VISIBLE else View.INVISIBLE
        manage.visibility=if(value==Panel.MANAGE)View.VISIBLE else View.INVISIBLE
        for(tray in listOf(share,manage))tray.importantForAccessibility=if(tray.visibility==View.VISIBLE)View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val x=position(value)
        if(animate&&android.animation.ValueAnimator.areAnimatorsEnabled())row.animate().translationX(x).setDuration(140).setUpdateListener {area.invalidate()}.start()else row.translationX=x
        area.invalidate()
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        val corners=expressiveCorners?:ServerRowShape.corners(resources.displayMetrics.density,w,h,lastInGroup)
        selection.cornerRadii=corners
        cornerPath.reset();cornerPath.addRoundRect(RectF(0f,0f,w.toFloat(),h.toFloat()),corners,Path.Direction.CW)
        share.layoutParams?.let {params->
            val trayWidth=activity.dp(shareWidth).coerceAtMost(w)
            if(params.width!=trayWidth){params.width=trayWidth;share.layoutParams=params}
        }
    }
    override fun dispatchDraw(canvas:Canvas) {
        val save=canvas.save()
        try {if(lastInGroup||expressiveCorners!=null)canvas.clipPath(cornerPath);super.dispatchDraw(canvas)}finally{canvas.restoreToCount(save)}
    }
    private fun begin(event:MotionEvent) {
        downX=event.x;downY=event.y;startPanel=panel;dragging=false;vertical=false
        // A tap on the still-covering foreground during animation closes it.
        closeTap=panel!=Panel.NONE&&when(panel) {
            Panel.SHARE->event.x>minOf(revealWidth(panel),row.translationX)
            Panel.MANAGE->event.x<maxOf(area.width-revealWidth(panel),area.width+row.translationX)
            else->false
        }
    }
    override fun onInterceptTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN){begin(event);return closeTap}
        if(event.pointerCount>1){settle(startPanel);dragging=false;vertical=true;return true}
        if(event.actionMasked==MotionEvent.ACTION_MOVE&&!vertical) {
            val dx=event.x-downX;val dy=event.y-downY
            if(abs(dy)>slop&&abs(dy)>=abs(dx))vertical=true
            if(!vertical&&ServerSwipeGesture.horizontal(dx,dy,slop)){dragging=true;parent.requestDisallowInterceptTouchEvent(true);return true}
        }
        return super.onInterceptTouchEvent(event)
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN){begin(event);return true}
        val dx=event.x-downX;val dy=event.y-downY
        if(event.pointerCount>1||!dx.isFinite()||!dy.isFinite()){settle(startPanel);dragging=false;vertical=true;return true}
        if(event.actionMasked==MotionEvent.ACTION_MOVE&&!vertical) {
            if(abs(dy)>slop&&abs(dy)>=abs(dx))vertical=true
            if(!vertical&&ServerSwipeGesture.horizontal(dx,dy,slop)){dragging=true;parent.requestDisallowInterceptTouchEvent(true)}
            if(dragging) {
                prepareTrays()
                row.animate().cancel()
                row.translationX=(position(startPanel)+dx).coerceIn(-revealWidth(Panel.MANAGE),revealWidth(Panel.SHARE))
                share.visibility=if(row.translationX>0)View.VISIBLE else View.INVISIBLE
                manage.visibility=if(row.translationX<0)View.VISIBLE else View.INVISIBLE
                area.invalidate()
            }
        }
        if(event.actionMasked==MotionEvent.ACTION_UP||event.actionMasked==MotionEvent.ACTION_CANCEL) {
            val action=if(dragging)ServerSwipeGesture.finish(startPanel,dx,dy,activity.dp(64).toFloat(),event.actionMasked==MotionEvent.ACTION_CANCEL)else ServerSwipeGesture.Action.NONE
            settle(when(action) {
                ServerSwipeGesture.Action.SHARE->Panel.SHARE
                ServerSwipeGesture.Action.MANAGE->Panel.MANAGE
                ServerSwipeGesture.Action.CLOSE->Panel.NONE
                ServerSwipeGesture.Action.NONE->if(closeTap&&!dragging&&event.actionMasked==MotionEvent.ACTION_UP&&!vertical)Panel.NONE else startPanel
            })
            dragging=false;parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(shareAccessibility,(if(subscriptionInfo!=null)"Поделиться или посмотреть данные подписки"else"Поделиться")+"${sectionAction?.let {" или перенести в $it"}.orEmpty()}"))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(manageAccessibility,manageLabel))
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(editAccessibility,if(subscriptionInfo!=null)"Редактировать подписку"else"Редактировать подключение"))
    }
    override fun performAccessibilityAction(action:Int,args:Bundle?):Boolean=when(action) {
        shareAccessibility->{settle(if(panel==Panel.SHARE)Panel.NONE else Panel.SHARE);true}
        manageAccessibility->{settle(if(panel==Panel.MANAGE)Panel.NONE else Panel.MANAGE);true}
        editAccessibility->{settle(Panel.NONE);editRow();true}
        else->super.performAccessibilityAction(action,args)
    }
    override fun onDetachedFromWindow(){row.animate().cancel();super.onDetachedFromWindow()}
}
