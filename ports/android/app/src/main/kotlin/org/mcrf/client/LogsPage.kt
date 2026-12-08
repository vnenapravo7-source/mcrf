package org.mcrf.client

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.SystemClock
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

class LogsPage(private val activity:MainActivity) {
    private enum class Tab(val title:String) { JOURNAL("Журнал"), CONNECTIONS("Соединения"), STATISTICS("Статистика") }
    private var historyDialog:AlertDialog?=null
    fun build(page:LinearLayout,showStatistics:Boolean=false)=with(activity) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val log = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(log, LinearLayout.LayoutParams(-1, 0, 1f))
        buildJournal(log)
        val refreshLog = pageRefresh
        var statistics: ScrollView? = null
        var refreshStatistics: (() -> Unit)? = null
        var activeConnections: LiveConnectionsPage? = null
        val selector=TrafficCaptureSegments(this,Tab.entries.map(Tab::title)).apply {
            tag="logs-mode"
            changed={position->
                val selected=Tab.entries[position]
                if(selected==Tab.STATISTICS&&statistics==null) {
                    val stats=LinearLayout(this@with).apply {orientation=LinearLayout.VERTICAL}
                    val scroll=ScrollView(this@with).apply {
                        tag="logs-statistics"
                        isFillViewport=true
                        addView(stats)
                    }
                    statistics=scroll
                    body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
                    refreshStatistics=DashboardUi.traffic(this@with,stats,includeLogPreview=false)
                    AppTypography.applyTree(stats)
                }
                if(selected==Tab.CONNECTIONS&&activeConnections==null) {
                    activeConnections=LiveConnectionsPage(activity).also {
                        body.addView(it.view,LinearLayout.LayoutParams(-1,0,1f))
                        AppTypography.applyTree(it.view)
                    }
                }
                log.visibility=if(selected==Tab.JOURNAL)View.VISIBLE else View.GONE
                statistics?.visibility=if(selected==Tab.STATISTICS)View.VISIBLE else View.GONE
                activeConnections?.setSelected(selected==Tab.CONNECTIONS)
                if(selected==Tab.JOURNAL)refreshLog?.invoke()
                if(selected==Tab.STATISTICS)refreshStatistics?.invoke()
            }
        }
        page.addView(selector,space(0,12))
        page.addView(body,LinearLayout.LayoutParams(-1,0,1f))
        if(showStatistics)selector.setSelection(Tab.STATISTICS.ordinal)
        pageRefresh={
            when(Tab.entries[selector.selectedItemPosition]) {
                Tab.JOURNAL->refreshLog?.invoke()
                Tab.CONNECTIONS->activeConnections?.refresh()
                Tab.STATISTICS->refreshStatistics?.invoke()
            }
            Unit
        }
    }

    private fun buildJournal(page:LinearLayout)=with(activity) {
        var all=emptyList<LogEntries.Entry>()
        var expanded=false
        var timeline=emptyList<LogTimeline.Group>()
        var shown=emptyList<LogTimeline.DisplayRow>()
        var reading=false;var lastRead=0L;var loaded=false
        var engineInfo="Движки: сведения ещё не прочитаны.";var inventoryReadAt:Long?=null
        val engineTags=EngineLogInventory.kinds.map {it.uppercase(java.util.Locale.ROOT)}.sorted()
        val group=picker((LogEntries.Group.entries.map {it.label}+engineTags).toTypedArray(),0).apply {
            tag="logs-filter";contentDescription="Фильтр логов"
        }
        fun selectedEngine()=engineTags.getOrNull(group.selectedItemPosition-LogEntries.Group.entries.size)
        fun selection()=LogEntries.Group.entries.getOrElse(group.selectedItemPosition){LogEntries.Group.RAW_ENGINE}
        fun systemInfo()="MCRF ${BuildConfig.VERSION_NAME} · versionCode=${BuildConfig.VERSION_CODE}\nAndroid ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}\n${Build.MANUFACTURER} ${Build.MODEL}\nABI: ${Build.SUPPORTED_ABIS.joinToString()}\n${EngineLogInventory.snapshotAge(SystemClock.elapsedRealtime(),inventoryReadAt)}\n$engineInfo"
        val count=text("Читаем логи…",11,Loft.MUTED)
        fun tone(dark:Int,light:Int)=if(Loft.dark)dark else light
        val amber=tone(0xffe8c470.toInt(),0xff805200.toInt())
        val violet=tone(0xffcfb8ff.toInt(),0xff6535a1.toInt())
        fun labelChip(value:String,size:Int,color:Int,filled:Boolean)=text(value,size,color).apply {
            maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            if(filled){
                background=android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius=dp(5).toFloat()
                    setColor(SurfacePalette.withAlpha(color,if(Loft.dark)34 else 27))
                }
                setPadding(dp(5),dp(2),dp(5),dp(2))
            }
        }
        fun levelLabel(level:LogEntries.Level,size:Int):TextView {
            val color=when(level){
                LogEntries.Level.SUCCESS->tone(0xff86d9aa.toInt(),0xff176240.toInt())
                LogEntries.Level.ERROR->tone(0xffffa5a2.toInt(),0xff9e2f35.toInt())
                LogEntries.Level.WARNING,LogEntries.Level.INFO->amber
                LogEntries.Level.DEBUG->Loft.MUTED
            }
            return labelChip(level.label,size,color,true).apply {tag="log-level-${level.name}"}
        }
        fun kindLabel(kind:LogEntries.Kind,size:Int,filled:Boolean=kind==LogEntries.Kind.ANUBIS):TextView {
            val color=when(kind){
                LogEntries.Kind.ANUBIS->violet
                LogEntries.Kind.CONNECTION->tone(0xffb7c9ff.toInt(),0xff384f8a.toInt())
                LogEntries.Kind.DNS->tone(0xff99d6eb.toInt(),0xff245b70.toInt())
                LogEntries.Kind.ENGINE->tone(0xffadd0fa.toInt(),0xff31588d.toInt())
                LogEntries.Kind.ROUTING->tone(0xff84d6d0.toInt(),0xff2a6966.toInt())
                LogEntries.Kind.SERVERS->tone(0xff9bd4ac.toInt(),0xff2f6140.toInt())
                LogEntries.Kind.SUBSCRIPTIONS->amber
                LogEntries.Kind.TELEGRAM->tone(0xff9bd8ff.toInt(),0xff265e85.toInt())
                LogEntries.Kind.SYSTEM->Loft.MUTED
            }
            return labelChip(kind.label,size,color,filled).apply {tag="log-kind-${kind.name}"}
        }
        fun headingLabels(item:LogEntries.Entry,size:Int)=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            addView(LinearLayout(this@with).apply {
                gravity=Gravity.CENTER_VERTICAL
                addView(kindLabel(item.kind,size,filled=true),LinearLayout.LayoutParams(-2,-2).apply {marginEnd=dp(6)})
                addView(levelLabel(item.level,size),LinearLayout.LayoutParams(-2,-2))
            })
            EngineOutputJournal.engineTag(item.source,LogEntries.detailParts(item.details).second)?.let {
                addView(labelChip(it,size,Loft.ACCENT,true).apply {tag="log-engine-tag"},
                    LinearLayout.LayoutParams(-2,-2).apply {topMargin=dp(3)})
            }
        }
        val rows=object:BaseAdapter(){
            override fun getCount()=shown.size
            override fun getItem(position:Int)=shown[position]
            override fun getItemId(position:Int)=position.toLong()
            override fun getView(position:Int,recycled:View?,parent:ViewGroup):View {
                val selected=shown[position]
                selected.detail?.let {detail->
                    val (metadata,body)=LogEntries.detailParts(detail.details)
                    return LinearLayout(this@with).apply {
                        orientation=LinearLayout.VERTICAL
                        tag="logs-inline-details"
                        setPadding(dp(16),dp(8),dp(8),dp(8))
                        if(metadata!=null)addView(text(metadata,11,Loft.ACCENT),space(0,4))
                        addView(text(body,12,Loft.INK).apply {
                            breakStrategy=android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                            setLineSpacing(dp(2).toFloat(),1f)
                        })
                    }
                }
                val item=selected.group.summary
                val rawEngine=selection()==LogEntries.Group.RAW_ENGINE
                val row=LinearLayout(this@with).apply {
                    gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(10),dp(8),dp(10));minimumHeight=dp(58)
                    orientation=LinearLayout.VERTICAL
                }
                val message=if(rawEngine)LogEntries.detailParts(item.details).second else item.message
                row.addView(text(message,13,Loft.INK).apply {
                    breakStrategy=android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                    if(!rawEngine){
                        maxLines=2
                        ellipsize=android.text.TextUtils.TruncateAt.END
                    }
                })
                val whenText=if(item.timestamp.length>=19)item.timestamp.substring(11)+" · "+item.timestamp.substring(5,10) else item.timestamp
                row.addView(headingLabels(item,11),space(5,0))
                row.addView(text(whenText,10,Loft.MUTED),space(3,0))
                row.contentDescription="$message, ${item.kind.label}, ${item.level.label}, ${item.timestamp}, открыть подробности"
                return row
            }
        }
        val table=ListView(this).apply {tag="logs-table";contentDescription="Таблица логов";adapter=rows;divider=ColorDrawable(Loft.LINE);dividerHeight=dp(1);setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnItemClickListener {_,_,position,_->
                val selected=shown[position].group
                val item=selected.summary
                val rawEngine=selection()==LogEntries.Group.RAW_ENGINE
                val header=LinearLayout(this@with).apply {
                    orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(18),dp(20),dp(12))
                    addView(headingLabels(item,12))
                    addView(text(if(rawEngine)item.source else item.message,18,Loft.INK).apply {setTypeface(typeface,Typeface.BOLD)},space(5,0))
                }
                val details=ListView(this@with).apply {
                    tag="logs-group-details"
                    setPadding(dp(16),0,dp(16),dp(12))
                    divider=ColorDrawable(Loft.LINE);dividerHeight=dp(1)
                    val events=selected.events.asReversed()
                    adapter=object:BaseAdapter() {
                        override fun getCount()=events.size
                        override fun getItem(index:Int)=events[index]
                        override fun getItemId(index:Int)=index.toLong()
                        override fun getView(index:Int,recycled:View?,parent:ViewGroup):View =
                            LinearLayout(this@with).apply {
                                val event=events[index]
                                val (metadata,body)=LogEntries.detailParts(event.details)
                                val detail=if(EngineOutputJournal.isOutput(event.source,body))body else LogMessagePresentation.detail(body)
                                orientation=LinearLayout.VERTICAL;setPadding(dp(6),dp(10),dp(6),dp(10))
                                if(metadata!=null)addView(text(metadata,11,Loft.ACCENT),space(0,4))
                                addView(text(detail,12,Loft.INK).apply {
                                    setTextIsSelectable(true);setLineSpacing(dp(2).toFloat(),1f)
                                })
                            }
                    }
                }
                ThemedDialogBuilder(this@with,maxHeightFraction=.78f,compactActions=true)
                    .setCustomTitle(header).setView(details)
                    .setNegativeButton("Закрыть",null).setPositiveButton("Копировать") {_,_->
                        val payload=if(rawEngine)LogEntries.exportSelection(selected.events,LogEntries.Group.RAW_ENGINE,"")
                            else LogEntries.export(selected.events,systemInfo())
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MCRF · логи",payload))
                        toast("Подробности скопированы")
                    }.show()
            }
        }
        fun filter() {
            val selected=selection()
            val rawEngine=selected==LogEntries.Group.RAW_ENGINE
            val requestedEngine=selectedEngine()
            val groups=if(rawEngine)LogEntries.filter(all,selected).filter {
                requestedEngine==null||EngineOutputJournal.engineTag(it.source,LogEntries.detailParts(it.details).second)==requestedEngine
            }.map {LogTimeline.Group(it,listOf(it))}
                else timeline.filter {it.matches(selected)}
            val next=LogTimeline.displayRows(groups,expanded&&!rawEngine)
            if(shown!=next) {
                val first=table.firstVisiblePosition
                val top=table.getChildAt(0)?.top
                val anchor=shown.getOrNull(first)?.group?.summary
                shown=next
                rows.notifyDataSetChanged()
                if(first>0&&top!=null&&anchor!=null) {
                    val newPosition=next.indexOfFirst {it.group.summary==anchor}
                    if(newPosition>=0)table.setSelectionFromTop(newPosition,top)
                }
            }
            val caption=when {
                rawEngine&&groups.isEmpty()->"Сохранённых строк вывода движков пока нет"
                rawEngine->"Строк вывода движков: ${groups.size}"
                groups.isEmpty()->"Событий пока нет"
                else->"Групп событий: ${groups.size}"
            }
            if(count.text.toString()!=caption)count.text=caption
        }
        fun reload(){if(reading)return;reading=true;lastRead=SystemClock.elapsedRealtime();val executor=Executors.newSingleThreadExecutor()
            val needsInventory=EngineLogInventory.refreshDue(SystemClock.elapsedRealtime(),inventoryReadAt)
            val previous=all
            val wasLoaded=loaded
            executor.execute {try {
                val inventory=if(needsInventory)EngineLogInventory.read(applicationContext)else null
                val readAt=SystemClock.elapsedRealtime()
                val fresh=LogEntries.read(ClientEvents.read(this@with))
                val grouped=if(!wasLoaded||fresh!=previous)LogTimeline.build(fresh)else null
                runOnUiThread {
                    reading=false
                    inventory?.let {engineInfo=it;inventoryReadAt=readAt}
                    if(!isDestroyed&&page.isAttachedToWindow&&grouped!=null){loaded=true;all=fresh;timeline=grouped;filter()}
                }
            }
                catch(_:Exception){runOnUiThread {reading=false;loaded=false;count.text="Не удалось прочитать логи"}}
                finally{executor.shutdown()}}
        }
        var exporting=false
        val exportSnapshot=LogExportSnapshot()
        fun exportLogs(destination:LogExportSnapshot.Destination,ready:(String)->Unit) {
            if(exporting)return
            exporting=true
            val selectedGroup=selection()
            val selectedEngine=selectedEngine()
            val system=systemInfo()
            val executor=Executors.newSingleThreadExecutor()
            executor.execute {
                try {
                    val at=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date())
                    val settings=if(selectedGroup==LogEntries.Group.RAW_ENGINE)"" else
                        SettingsLogSnapshot.read(applicationContext).joinToString("\n")
                    val raw=ClientEvents.read(this@with)
                    val payload=exportSnapshot.payload(raw,selectedGroup,system,settings,at,destination,selectedEngine)
                    runOnUiThread {exporting=false;if(!isDestroyed)ready(payload)}
                } catch(_:Exception) {runOnUiThread {exporting=false;if(!isDestroyed)toast("Не удалось подготовить логи")}}
                finally {executor.shutdown()}
            }
        }
        val actions=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL;tag="logs-actions"}
        actions.addView(group,LinearLayout.LayoutParams(0,dp(48),1f).apply {rightMargin=dp(8)})
        actions.addView(iconButton("copy","Копировать логи").apply {
            tag="logs-copy"
            setOnClickListener {
                val rawEngine=selection()==LogEntries.Group.RAW_ENGINE
                exportLogs(LogExportSnapshot.Destination.CLIPBOARD) {payload->
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("MCRF · логи",payload))
                    toast(if(rawEngine)"Вывод движков скопирован" else "Логи и информация о системе скопированы")
                }
            }
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        actions.addView(iconButton("file","Поделиться файлом логов").apply {
            tag="logs-share-file"
            setOnClickListener {exportLogs(LogExportSnapshot.Destination.TXT) {payload->
                runCatching {
                    val now = System.currentTimeMillis()
                    cacheDir.listFiles()?.filter {
                        it.name.matches(Regex("mcrf-logs-[0-9a-f-]{36}[.]txt")) &&
                            now - it.lastModified() > 24 * 60 * 60 * 1000L
                    }?.forEach { it.delete() }
                    val file = java.io.File(cacheDir, "mcrf-logs-${java.util.UUID.randomUUID()}.txt")
                    file.writeText(payload, Charsets.UTF_8)
                    val uri = android.net.Uri.parse("content://$packageName.engine-package/${file.name}")
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("MCRF-logs.txt", uri)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(android.content.Intent.createChooser(send, "Поделиться файлом логов"))
                }.onFailure { toast("Не удалось подготовить файл логов") }
            }}
        },LinearLayout.LayoutParams(dp(48),dp(48)))
        page.addView(actions,space(0,16))
        val displayOptions=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL}
        displayOptions.addView(LogRetentionUi.button(activity),LinearLayout.LayoutParams(-2,dp(48)).apply {
            marginEnd=dp(8)
        })
        displayOptions.addView(android.widget.CheckBox(this).apply {
            tag="logs-details"
            text="Подробно"
            setTextColor(Loft.INK)
            minHeight=dp(48)
            setOnCheckedChangeListener {_,checked->expanded=checked;filter()}
        },LinearLayout.LayoutParams(0,-2,1f))
        page.addView(displayOptions,space(0,4))
        page.addView(count,space(0,18))
        val frame=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="logs-frame";setPadding(dp(12),dp(8),dp(12),dp(8));background=Loft.glass(this@with);clipToOutline=true}
        frame.addView(table,LinearLayout.LayoutParams(-1,0,1f))
        table.setPadding(0,0,dp(3),dp(12));table.clipToPadding=true
        page.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        group.onItemSelectedListener=selectedListener {exportSnapshot.clearPair();filter()}
        pageRefresh={if(SystemClock.elapsedRealtime()-lastRead>=3000)reload()}
        reload()
    }

    fun showLocalDiagnostics(section:String="history") = with(activity) {
        require(section in setOf("history","journal"))
        if(section=="journal") {
            openTrafficCapture()
            return@with
        }
        if(historyDialog?.isShowing==true)return@with
        val content=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        val scroll=object:ScrollView(this) {
            override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
                val cap=(resources.displayMetrics.heightPixels*.58f).toInt()
                super.onMeasure(widthMeasureSpec,View.MeasureSpec.makeMeasureSpec(
                    minOf(cap,View.MeasureSpec.getSize(heightMeasureSpec).takeIf {it>0}?:cap),View.MeasureSpec.AT_MOST))
            }
        }.apply {isFillViewport=false;addView(content)}
        val status=text("Загружаем историю…",13,Loft.MUTED)
        content.addView(status,space(0,12))
        val worker=Executors.newSingleThreadExecutor()
        val title=text("История изменений · Beta",20,Loft.INK).apply {
            tag="history-title";gravity=Gravity.START;setPadding(dp(20),dp(20),dp(20),dp(12));setAccessibilityHeading(true)
        }
        val dialog=ThemedDialogBuilder(this).setCustomTitle(title).setView(scroll)
            .setNeutralButton("Откатить восстановление",null).setNegativeButton("Закрыть",null).create()
        historyDialog=dialog
        val closed=java.util.concurrent.atomic.AtomicBoolean(false)
        fun background(action:()->Unit){if(!closed.get())worker.execute {if(!closed.get())action()}}
        content.addView(text("Изменения серверов, правил и настроек. Снимки зашифрованы и хранятся только на устройстве.",12,Loft.MUTED),space(0,12))
        val historyRows=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        content.addView(historyRows)
        content.addView(button("Удалить историю изменений",false).apply {setOnClickListener {
            ThemedDialogBuilder(this@with).setTitle("Удалить историю?").setMessage("Будут удалены только локальные снимки; текущие настройки останутся.")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->background {try{ChangeHistoryStore.local(applicationContext).delete();runOnUiThread {if(!closed.get()){historyRows.removeAllViews();dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=false;status.visibility=View.VISIBLE;status.text="История удалена. Новые изменения будут записываться."}}}catch(_:Exception){runOnUiThread {if(!closed.get())toast("Не удалось удалить историю.")}}}}.show()
        }},space(8,8))
        dialog.setOnDismissListener {closed.set(true);worker.shutdownNow();if(historyDialog===dialog)historyDialog=null}
        dialog.show()
        // Android's neutral action occupies the left side of the dialog footer.
        val undo=dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {tag="history-undo-restore";isEnabled=false}
        undo.setOnClickListener {
            if(active()||working()){toast("Сначала отключите соединение и дождитесь завершения операций.");return@setOnClickListener}
            undo.isEnabled=false
            background {try {
                val history=ChangeHistoryStore.local(applicationContext)
                val request=history.prepareUndo(ChangeHistoryStore.snapshotLocal(applicationContext))
                history.validateRestore(request,{ChangeHistoryStore.snapshotLocal(applicationContext)},{ChangeHistoryStore.validateLocal(applicationContext,it)})
                runOnUiThread {if(!closed.get()&&!isDestroyed){
                    undo.isEnabled=true
                    ChangePreviewUi.show(this@with,"Откатить восстановление?",request.preview) {
                        if(!closed.get()&&!active()&&!working()) {
                            var restored=false
                            run(MainActivity.Operation {
                                check(!active()) {"Сначала отключите соединение."}
                                restored=ChangeHistoryStore.restoreLocal(applicationContext,request){true}
                                "Восстановление отменено. Предыдущие подключения и маршруты возвращены."
                            },false,Runnable {if(restored){dialog.dismiss();recreate()}})
                        }
                    }
                }}
            }catch(_:Exception){runOnUiThread {if(!closed.get()){
                undo.isEnabled=true;status.visibility=View.VISIBLE
                status.text="Не удалось проверить обратную точку. Данные не изменены. Проверьте доступность движков и повторите."
            }}}}
        }
        dialog.window?.setLayout(minOf(dp(560),resources.displayMetrics.widthPixels-dp(32)),ViewGroup.LayoutParams.WRAP_CONTENT)
        background {
            try {
                val history=ChangeHistoryStore.local(applicationContext)
                val undoAvailable=history.hasUndo()
                val summaries=history.summaries(ChangeHistoryStore.snapshotLocal(applicationContext))
                runOnUiThread {if(!closed.get()&&!isDestroyed){
                    undo.isEnabled=undoAvailable
                    status.visibility=if(summaries.isEmpty())View.VISIBLE else View.GONE
                    status.text="Значимых изменений пока нет. Новые изменения появятся здесь."
                    summaries.forEachIndexed {index,summary->historyRows.addView(card().apply {
                        tag="history-restore-card";setPadding(dp(16),dp(16),dp(16),dp(16))
                        background=CompactUi.historyBackground(this@with,index,radiusDp=20)
                        addView(text(evidenceTime(summary.timestamp),16,Loft.INK),space(0,8))
                        val validation=text("Не проверено",12,Loft.MUTED).apply {tag="history-validation-status"}
                        addView(validation,space(0,8))
                        var checkedRequest:ChangeHistoryStore.RestoreRequest?=null
                        val restore=button("Восстановить",false).apply {minimumHeight=dp(48);isEnabled=false}
                        val actions=LinearLayout(this@with)
                        addView(actions)
                        actions.addView(button("Проверить",false).apply {
                            contentDescription="Проверить точку восстановления"
                            minimumHeight=dp(48);isEnabled=summary.changedStores.isNotEmpty()
                            setOnClickListener {
                                if(active()||working()){toast("Сначала отключите соединение и дождитесь завершения операций.");return@setOnClickListener}
                                isEnabled=false;restore.isEnabled=false;checkedRequest=null;validation.text="Проверяем…"
                                background {try {
                                    val request=history.prepareRestore(summary.id,ChangeHistoryStore.snapshotLocal(applicationContext))
                                    history.validateRestore(request,{ChangeHistoryStore.snapshotLocal(applicationContext)},{ChangeHistoryStore.validateLocal(applicationContext,it)})
                                    runOnUiThread {if(!closed.get()){checkedRequest=request;validation.text="Проверка пройдена";restore.isEnabled=true;isEnabled=true}}
                                }catch(error:Exception){runOnUiThread {if(!closed.get()){
                                    validation.text=if(error.message?.startsWith("Настройки изменились")==true)"Настройки изменились. Повторите проверку."
                                        else "Снимок или его движок недоступен для восстановления. Настройки не изменены."
                                    isEnabled=true
                                }}}}
                            }
                        },LinearLayout.LayoutParams(0,-2,1f).apply {marginEnd=dp(8)})
                        restore.setOnClickListener {
                            if(active()||working()){toast("Сначала отключите соединение и дождитесь завершения операций.");return@setOnClickListener}
                            background {try{
                                val request=checkedRequest?:error("Сначала проверьте точку восстановления.")
                                runOnUiThread {if(!closed.get())ChangePreviewUi.show(this@with,"Восстановить снимок?",request.preview) {
                                        if(!closed.get()&&!active()&&!working()){
                                            var restored=false
                                            run(MainActivity.Operation {
                                                check(!active()) {"Сначала отключите соединение."}
                                                restored=ChangeHistoryStore.restoreLocal(applicationContext,request){true}
                                                "Снимок восстановлен."
                                            },false,Runnable {if(restored){dialog.dismiss();recreate()}})
                                        }
                                    }}
                            }catch(_:Exception){runOnUiThread {if(!closed.get())toast("Снимок недоступен или настройки изменились.")}}}
                        }
                        actions.addView(restore,LinearLayout.LayoutParams(0,-2,1f))
                        addView(text("Состав точки: ${summary.changedStores.joinToString {storeLabel(it)}.ifEmpty {"текущие настройки"}}",12,Loft.MUTED),space(8,8))
                        val groups=historyGroups(summary.changes)
                        if(groups.isEmpty())addView(text("Нет изменений конфигурации",13,Loft.MUTED),space(0,8))
                        else groups.forEach {(title,items)->addView(LinearLayout(this@with).apply {
                            orientation=LinearLayout.VERTICAL
                            background=Loft.fieldBackground(this@with)
                            setPadding(dp(12),dp(9),dp(12),dp(9))
                            addView(text(title,12,Loft.MUTED),space(0,4))
                            addView(text(items.joinToString("\n") {"• $it"},13,Loft.INK))
                        },space(0,6))}
                    },space(0,8))}
                }}
            }catch(_:Exception){runOnUiThread {if(!closed.get()){status.visibility=View.VISIBLE;status.text="Не удалось прочитать историю. Текущие настройки сохранены; историю можно удалить и начать заново."}}}
        }
    }
    private fun evidenceTime(at:Long)=java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.ROOT).format(java.util.Date(at))
    private fun historyGroups(changes:List<String>):List<Pair<String,List<String>>> {
        val groups=linkedMapOf<String,MutableList<String>>()
        changes.forEach {change->
            val title=when {
                change.startsWith("Маршруты ·")||change.startsWith("Маршрутизация")||change.startsWith("Правила ·")||change.startsWith("Группы маршрутов ·")->"Маршруты"
                change.startsWith("Сервер")||change.startsWith("Подключения")||change.startsWith("Подписки")||change.startsWith("Сохранённые серверы")||change.startsWith("Пул автовыбора")||change.startsWith("Параметры серверов")||change.startsWith("Профиль подключения")->"Подключения"
                change.startsWith("Оформление ·")->"Оформление"
                change.startsWith("DNS ·")||change.startsWith("VPN и прокси ·")->"Сеть и DNS"
                else->"Настройки"
            }
            groups.getOrPut(title){mutableListOf()}.add(change)
        }
        return groups.map {it.key to it.value.toList()}
    }
    private fun storeLabel(name:String)=when(name){"profile.enc"->"профиль";"connections.enc"->"подключения";"routing.enc"->"маршруты";"preferences.enc"->"настройки";else->"неизвестная область"}
}
