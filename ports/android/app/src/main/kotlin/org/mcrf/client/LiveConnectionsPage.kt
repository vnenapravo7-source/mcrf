package org.mcrf.client

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import java.util.concurrent.Executors

internal class LiveConnectionsPage(private val activity:MainActivity) {
    private var scope:LiveConnectionSession?=null
    private var selected=false
    private var selectionRevision=0L
    private var reading=false
    private var nextRead=0L
    private var nextTelegramRead=0L
    private data class DisplayRow(val row:LiveConnectionSnapshot.Row,val telegram:Boolean)
    private var primaryRows=emptyList<LiveConnectionSnapshot.Row>()
    private var rows=emptyList<DisplayRow>()
    private var lastSnapshot:LiveConnectionSnapshot?=null
    private val status=activity.text("Проверяем текущий сеанс…",12,Loft.MUTED).apply {tag="logs-live-status"}
    private val telegramStatus=activity.text("",12,Loft.MUTED).apply {visibility=View.GONE}
    private val telegram=TelegramBridge(activity,::refreshTelegram)
    private val adapter=object:BaseAdapter(){
        override fun getCount()=rows.size
        override fun getItem(position:Int)=rows[position]
        override fun getItemId(position:Int)=position.toLong()
        override fun getView(position:Int,recycled:View?,parent:ViewGroup):View=with(activity){
            val item=rows[position]
            val row=item.row
            LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setPadding(dp(8),dp(8),dp(8),dp(8))
                addView(text(row.destination,13,Loft.INK))
                val protocol=row.network.uppercase(java.util.Locale.ROOT)
                val metrics=if(row.sent!=null&&row.received!=null) {
                    val sent=Formatter.formatFileSize(this@with,row.sent)
                    val received=Formatter.formatFileSize(this@with,row.received)
                    "$protocol · отправлено $sent · получено $received"
                } else "$protocol · объём трафика недоступен"
                addView(text(if(item.telegram)"TG WS · $metrics" else metrics,11,Loft.MUTED),space(4,0))
            }
        }
    }
    private val list=ListView(activity).apply {
        tag="logs-live-table"
        contentDescription="Открытые соединения текущего сеанса"
        adapter=this@LiveConnectionsPage.adapter
        divider=ColorDrawable(Loft.LINE)
        dividerHeight=activity.dp(1)
        setBackgroundColor(Color.TRANSPARENT)
    }
    val view=with(activity) {
        LinearLayout(this).apply {
            tag="logs-live"
            orientation=LinearLayout.VERTICAL
            addView(status,space(0,12))
            addView(telegramStatus,space(0,8))
            addView(list,LinearLayout.LayoutParams(-1,0,1f))
            addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view:View) {if(this@LiveConnectionsPage.selected)telegram.bind()}
                override fun onViewDetachedFromWindow(view:View) {telegram.unbind();nextTelegramRead=0L}
            })
        }
    }

    fun setSelected(value:Boolean) {
        if(selected!=value)selectionRevision++
        selected=value
        view.visibility=if(value)View.VISIBLE else View.GONE
        if(value){if(view.isAttachedToWindow)telegram.bind();refresh()} else {
            telegram.unbind()
            nextTelegramRead=0L
            telegramStatus.visibility=View.GONE
            scope=null
            nextRead=0
            lastSnapshot=null
            showRows(emptyList())
        }
    }

    fun refresh() {
        if(!selected||!view.isShown||view.windowVisibility!=View.VISIBLE||activity.isDestroyed)return
        refreshTelegram()
        val current=McrfVpnService.liveConnectionSession()
        if(current!=scope){
            scope=current
            nextRead=0
            lastSnapshot=null
            showRows(emptyList())
            status.text="Проверяем текущий сеанс…"
        }
        if(current==null) {
            render(LiveConnectionSnapshot.Inactive)
            return
        }
        val now=SystemClock.elapsedRealtime()
        if(reading||now<nextRead)return
        reading=true
        nextRead=now+3000
        val revision=selectionRevision
        val worker=Executors.newSingleThreadExecutor()
        worker.execute {
            val snapshot=try {McrfVpnService.activeConnections(current)}catch(_:Exception){LiveConnectionSnapshot.Unavailable}
            worker.shutdown()
            activity.runOnUiThread {
                reading=false
                if(!selected||!view.isShown||view.windowVisibility!=View.VISIBLE||activity.isDestroyed)return@runOnUiThread
                if(revision!=selectionRevision||scope!=current||McrfVpnService.liveConnectionSession()!=current) {
                    refresh()
                    return@runOnUiThread
                }
                render(snapshot)
                if(snapshot==LiveConnectionSnapshot.Unsupported)nextRead=SystemClock.elapsedRealtime()+10000
            }
        }
    }

    private fun render(snapshot:LiveConnectionSnapshot) {
        if(snapshot==lastSnapshot)return
        lastSnapshot=snapshot
        val available=snapshot as? LiveConnectionSnapshot.Available
        showRows(available?.rows.orEmpty())
        status.text=when(snapshot){
            LiveConnectionSnapshot.Inactive->"Нет активного сеанса MCRF"
            LiveConnectionSnapshot.Unsupported->"Текущий движок не предоставляет список активных соединений"
            LiveConnectionSnapshot.Unavailable->"Не удалось получить текущий список соединений"
            is LiveConnectionSnapshot.Available->when {
                snapshot.protectedTcp->"Открытых TCP-соединений БС: ${snapshot.rows.size} · без UDP" +
                    if(snapshot.truncated)" · список неполный" else ""
                snapshot.observedTcp->"TCP с подтверждённым обменом за последние 2 мин: ${snapshot.rows.size}" +
                    if(snapshot.truncated)" · список неполный" else ""
                snapshot.truncated->"Показано открытых соединений: ${snapshot.rows.size} · список неполный"
                snapshot.rows.isEmpty()->"Открытых соединений сейчас нет"
                else->"Открытых соединений: ${snapshot.rows.size}"
            }
        }
    }

    private fun showRows(value:List<LiveConnectionSnapshot.Row>) {
        primaryRows=value
        val telegramRows=(telegram.liveSnapshot as? LiveConnectionSnapshot.Available)?.rows.orEmpty()
        val displayed=value.map {DisplayRow(it,false)}+telegramRows.map {DisplayRow(it,true)}
        if(rows!=displayed) {
            rows=displayed
            adapter.notifyDataSetChanged()
        }
    }

    private fun refreshTelegram() {
        if(!selected||activity.isDestroyed)return
        val snapshot=telegram.liveSnapshot
        telegramStatus.visibility=if(telegram.state.wanted)View.VISIBLE else View.GONE
        telegramStatus.text=when(snapshot) {
            LiveConnectionSnapshot.Inactive->"TG WS · ожидает соединения"
            LiveConnectionSnapshot.Unsupported->"TG WS · этот модуль не предоставляет снимки"
            LiveConnectionSnapshot.Unavailable->"TG WS · снимок недоступен"
            is LiveConnectionSnapshot.Available->"TG WS · TCP-соединения: ${snapshot.rows.size}" +
                if(snapshot.truncated)" · список неполный" else ""
        }
        showRows(primaryRows)
        val now=SystemClock.elapsedRealtime()
        if(view.isShown&&view.windowVisibility==View.VISIBLE&&telegram.state.running&&now>=nextTelegramRead) {
            nextTelegramRead=now+3000
            telegram.requestLive()
        }
    }
}
