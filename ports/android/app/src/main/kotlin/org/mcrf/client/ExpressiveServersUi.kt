package org.mcrf.client

import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Material 3 presentation of the shared server catalogue and subscription actions. */
internal object ExpressiveServersUi {
    data class QuickAction(val icon:String,val label:String,val tag:String,val run:(View)->Unit)

    /** One frame budget for the entire page, even when many subscription groups are expanded. */
    class RowBatches(private val page:LinearLayout,private val preview:Boolean) {
        private class Job(val body:LinearLayout,var next:Int,val count:Int,val append:(Int)->Unit)
        private val jobs=ArrayDeque<Job>()
        private var scheduled=false
        private val frame=object:Runnable {
            override fun run() {
                if(!page.isAttachedToWindow) {
                    jobs.clear()
                    scheduled=false
                    return
                }
                val started=android.os.SystemClock.uptimeMillis()
                var remaining=12
                do {
                    val job=jobs.removeFirst()
                    if(job.body.isAttachedToWindow) {
                        job.append(job.next++)
                        if(job.next<job.count)jobs.addLast(job)
                    }
                }while(jobs.isNotEmpty()&&--remaining>0&&android.os.SystemClock.uptimeMillis()-started<4)
                if(jobs.isNotEmpty())page.postOnAnimation(this) else scheduled=false
            }
        }

        fun appendRows(body:LinearLayout,count:Int,firstRows:Int,append:(Int)->Unit) {
            val firstBatch=firstRows.coerceIn(0,count)
            repeat(firstBatch,append)
            if(preview||firstBatch==count)return
            jobs.addLast(Job(body,firstBatch,count,append))
            if(scheduled)return
            scheduled=true
            if(page.isAttachedToWindow)page.postOnAnimation(frame)
            else page.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view:View) {
                    view.removeOnAttachStateChangeListener(this)
                    view.postOnAnimation(frame)
                }
                override fun onViewDetachedFromWindow(view:View)=Unit
            })
        }
    }

    fun corners(activity:MainActivity,first:Boolean,last:Boolean):FloatArray {
        val top=activity.dp(if(first)28 else 4).toFloat()
        val bottom=activity.dp(if(last)28 else 4).toFloat()
        return floatArrayOf(top,top,top,top,bottom,bottom,bottom,bottom)
    }

    data class SubscriptionActions(val info:()->Unit,val edit:()->Unit,val share:(View)->Unit,val visibility:Pair<String,()->Unit>,val delete:()->Unit)

    fun header(activity:MainActivity,page:LinearLayout,title:String,subscription:org.json.JSONObject?,count:Int,
        chooseGroup:(View)->Unit,paste:()->Unit,refresh:()->Unit,subscriptionActions:SubscriptionActions?,
        ping:()->Unit,sort:(View)->Unit,refreshSettings:(View)->Boolean,compare:(()->Unit)?,
        quickActions:List<QuickAction>):(Map<String,Long?>,Boolean)->Unit=with(activity) {
        val toolSize=dp(48)
        val toolGap=dp(4)
        fun tool(glyph:Drawable?,label:String,id:String,action:(View)->Unit)=ImageButton(this).apply {
            tag=id
            contentDescription=label
            minimumWidth=toolSize;minimumHeight=toolSize
            setPadding(0,0,0,0)
            scaleType=ImageView.ScaleType.CENTER
            backgroundTintList=null
            stateListAnimator=null
            background=android.graphics.drawable.InsetDrawable(
                DashboardUi.clickableSurface(activity,ExpressiveBackdrop.withOpacity(Loft.INK,5),18),
                dp(2),dp(4),dp(2),dp(4))
            setImageDrawable(glyph?.mutate()?.apply {setTint(Loft.INK)})
            setOnClickListener {DashboardUi.selectionFeedback(it);action(it)}
        }
        val header=LinearLayout(this).apply {
            tag="expressive-servers-header"
            orientation=LinearLayout.VERTICAL
            setPaddingRelative(dp(14),dp(16),dp(14),dp(16))
            background=DashboardUi.cardSurface(activity)
        }
        val chooser=LinearLayout(this).apply {
            tag="expressive-server-groups"
            gravity=Gravity.CENTER_VERTICAL
            minimumHeight=dp(if(subscription!=null)64 else 48)
            if(subscription!=null)setPaddingRelative(dp(8),dp(6),dp(8),dp(6))
            isFocusable=true
            contentDescription="Группы подключений. Текущая группа: $title. Подключений: $count"
            setOnClickListener {DashboardUi.selectionFeedback(it);chooseGroup(it)}
            background=DashboardUi.clickableSurface(activity,android.graphics.Color.TRANSPARENT,20)
            addView(LinearLayout(this@with).apply {
                orientation=LinearLayout.VERTICAL
                val updated=subscription?.optLong("updatedAt",0L)?.takeIf {it>0}
                addView(text(title,16,Loft.INK).apply {
                    tag="expressive-subscription-title"
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                    typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
                })
                val meta=subscription?.optJSONObject("metadata")
                val summary=mutableListOf("Подключений: $count")
                if(meta!=null&&(meta.has("upload")||meta.has("download"))) {
                    val down=meta.optLong("download").coerceAtLeast(0)
                    val up=meta.optLong("upload").coerceIn(0,Long.MAX_VALUE-down)
                    val limit=meta.optLong("total")
                    val capacity=when {
                        limit>0->" / ${TrafficState.bytes(limit)}"
                        meta.has("total")->" / безлимит"
                        else->""
                    }
                    summary.add(TrafficState.bytes(down+up)+capacity)
                }
                val expiry=meta?.optLong("expire")?:0
                if(expiry in 1..Long.MAX_VALUE/1000)summary.add("до ${SimpleDateFormat("dd.MM.yyyy",Locale.ROOT).format(Date(expiry*1000))}")
                addView(text(summary.joinToString("  ·  "),13,Loft.MUTED),space(4,0))
                if(updated!=null)addView(text("Обновлено в ${SimpleDateFormat("HH:mm",Locale.ROOT).format(Date(updated))}",12,Loft.MUTED),space(4,0))
            },LinearLayout.LayoutParams(0,-2,1f))
        }
        if(subscription!=null&&subscriptionActions!=null) {
            header.addView(ServerSwipeRow(this,chooser,subscription.getString("id"),Runnable(subscriptionActions.delete),emptyList(),
                Runnable(refresh),subscriptionShare={subscriptionActions.share(chooser)},editSubscription=subscriptionActions.edit,
                subscriptionVisibility=subscriptionActions.visibility,longPressEdit=false,subscriptionInfo=subscriptionActions.info))
        }else header.addView(chooser,space(0,12))
        if(subscription==null||EdgePanelAppearance.homeControls(prefs)){
            fun actionTool(action:QuickAction)=tool(icon(action.icon,Loft.INK),action.label,action.tag,action.run)
            val buttons=listOf(
                tool(getDrawable(R.drawable.melodico_content_paste),"Вставить из буфера","server-action-clipboard"){paste()}.apply {
                    addConnectionOptionsTo(this)
                },
                tool(getDrawable(R.drawable.melodico_renew),"Обновить подписки","expressive-subscription-refresh"){refresh()}.apply {
                    setOnLongClickListener {refreshSettings(it)}
                },
            )+buildList {
                if(compare!=null)add(QuickAction("diagnostic-test","A/B · Сравнить транспорты","expressive-server-compare"){compare()})
                addAll(quickActions)
            }.map(::actionTool)
            header.addView(HorizontalScrollView(this).apply {
                isFillViewport=true
                isHorizontalScrollBarEnabled=false
                isHorizontalFadingEdgeEnabled=true
                setFadingEdgeLength(dp(12))
                overScrollMode=View.OVER_SCROLL_NEVER
                addView(LinearLayout(this@with).apply {
                    tag="expressive-server-primary-actions"
                    gravity=Gravity.CENTER
                    buttons.forEachIndexed {index,button->
                        addView(button,LinearLayout.LayoutParams(toolSize,toolSize).apply {if(index>0)marginStart=toolGap})
                    }
                })
            })
        }
        page.addView(header,space(0,12))
        val pingLabel=TextView(this).apply {
            tag="expressive-server-ping-status"
            textSize=14f
            gravity=Gravity.CENTER
            setTextColor(Loft.MUTED)
            setPaddingRelative(dp(12),dp(8),dp(12),dp(8))
            minHeight=dp(48)
            background=DashboardUi.clickableSurface(activity,DashboardUi.cardColor(activity),12)
            isFocusable=true
            setOnClickListener {DashboardUi.selectionFeedback(it);ping()}
            PingDeadline.bind(activity,this)
        }
        page.addView(LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(text(count.toString(),14,Loft.INK).apply {
                gravity=Gravity.CENTER
                setPaddingRelative(dp(10),0,dp(10),0)
                minHeight=dp(48);minimumWidth=dp(48)
                contentDescription="Подключений: $count"
                background=DashboardUi.surface(activity,DashboardUi.cardColor(activity),8)
            },LinearLayout.LayoutParams(-2,-2).apply {marginEnd=dp(4)})
            addView(pingLabel,LinearLayout.LayoutParams(0,-2,1f).apply {marginEnd=dp(4)})
            addView(FrameLayout(this@with).apply {
                tag="expressive-server-sort"
                contentDescription="Сортировка подключений"
                isFocusable=true
                background=DashboardUi.clickableSurface(activity,DashboardUi.cardColor(activity),8)
                addView(DashboardUi.icon(activity,R.drawable.melodico_sort,Loft.INK,24),
                    FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
                setOnClickListener {DashboardUi.selectionFeedback(it);sort(it)}
            },LinearLayout.LayoutParams(dp(48),dp(48)))
        },space(0,18))
        return@with {delays,running->
            val checked=delays.values.count {it!=null}
            val valid=delays.values.count {it!=null&&it>=0}
            pingLabel.isEnabled=count>0||running
            val caption=if(running)"Остановить проверку"else if(checked==0)"Проверить пинг" else "Проверить пинг · $valid из $checked"
            if(pingLabel.text.toString()!=caption)pingLabel.text=caption

        }
    }

    fun empty(activity:MainActivity,page:LinearLayout,hidden:Boolean)=with(activity) {
        page.addView(LinearLayout(this).apply {
            tag="servers-empty"
            orientation=LinearLayout.VERTICAL
            gravity=Gravity.CENTER_HORIZONTAL
            setPaddingRelative(dp(16),dp(36),dp(16),dp(36))
            addView(text(if(hidden)"Серверы подписки скрыты"else"Пока нет серверов",19,Loft.INK).apply {gravity=Gravity.CENTER})
            addView(text(if(hidden)"Смахните строку подписки влево и нажмите «Показать серверы подписки»."else"Добавьте ссылку или вставьте её из буфера.",14,Loft.MUTED).apply {
                gravity=Gravity.CENTER
            },space(8,0))
        },space(0,10))
    }
}
