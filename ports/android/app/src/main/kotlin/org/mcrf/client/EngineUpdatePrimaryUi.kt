package org.mcrf.client

import android.app.AlertDialog
import android.widget.LinearLayout
import android.view.View

/** Main supplies the strict ClientPrimaryCore snapshot validator and selection store. */
object EngineUpdatePrimaryUi {
    @Volatile private var lastPublishedAlternatives=emptySet<String>()
    private val catalogueWorker=java.util.concurrent.Executors.newSingleThreadExecutor {task->
        Thread(task,"primary-catalogue")
    }
    private fun compareTransports(activity:MainActivity) = with(activity) {
        val content=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(dp(12),dp(8),dp(12),dp(12))
        }
        val table=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
        fun line(parent:LinearLayout,title:String,cells:List<Pair<String,Int>>,header:Boolean=false) {
            parent.addView(LinearLayout(this@with).apply {
                gravity=android.view.Gravity.CENTER_VERTICAL
                minimumHeight=dp(44)
                val titleView=text(title,13,Loft.INK)
                if(header)titleView.isAccessibilityHeading=true
                addView(titleView,LinearLayout.LayoutParams(0,-2,1.8f))
                cells.forEachIndexed { index,(label,color) ->
                    addView(text(label,12,color).apply {
                        gravity=android.view.Gravity.CENTER
                        contentDescription=if(header)label else "${PrimaryCorePresentation.comparisonColumns[index]}, $title: $label"
                    },LinearLayout.LayoutParams(0,-2,1f))
                }
            })
        }
        line(content,"Транспорт",PrimaryCorePresentation.comparisonColumns.map {it to Loft.INK},header=true)
        PrimaryCorePresentation.transportComparison.forEach { row ->
            line(table,row.label,row.support.map { state ->
                state.label to when(state) {
                    PrimaryCorePresentation.Support.BUILT_IN -> Loft.SUCCESS
                    PrimaryCorePresentation.Support.ABSENT, PrimaryCorePresentation.Support.ADD_ON -> Loft.ERROR
                }
            })
        }
        table.addView(text("Поддержка основными движками в MCRF 2.1.0. «Нет*» — нужен дополнительный движок. У Xray набор параметров XHTTP ограничен.",12,Loft.MUTED))
        content.addView(CompactUi.scroll(this,table,.57f))
        ThemedDialogBuilder(this).setTitle("Сравнение движков")
            .setView(content).setPositiveButton("Закрыть",null).show()
    }

    private fun label(kind:String)=ClientPrimaryCorePolicy.Core.parse(EngineUpdatePrimary.choiceId(kind)).label
    private fun displayedAsInstalled(activity:MainActivity,kind:String):Boolean =
        if(kind==ClientXrayPrimaryIdentity.KIND)runCatching {ClientXrayPrimaryReceipt.displayInfo(activity)}.isSuccess
        else EnginePackages.missing(activity,setOf(kind)).isEmpty()
    interface Host {
        fun selected():String?
        fun validateFullSnapshot(choiceId:String):List<String>
        fun selectValidated(choiceId:String)
        fun selectValidated(choiceId:String,onSelected:()->Unit) {
            selectValidated(choiceId)
            if(selected()==choiceId)onSelected()
        }
        fun confirmationRequired():Boolean=false
    }
    private fun confirm(activity:MainActivity,kind:String,accept:(Boolean)->Unit)=with(activity) {
        val singBoxInstalled=try {packageManager.getApplicationInfo(EngineModules.packageName("sing-box"),0);true}
            catch(_:android.content.pm.PackageManager.NameNotFoundException){false}
        val offer=PrimaryCorePresentation.offerWgAddon(kind,EnginePackages.missing(this,setOf(WgAddonPolicy.KIND)).isEmpty())
        val content=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(4),dp(20),0)
            addView(text(PrimaryCorePresentation.confirmation(kind),13,Loft.MUTED),space(0,8))
        }
        val addon=android.widget.CheckBox(this).apply {
            text="Добавить WireGuard / AmneziaWG";textSize=13f;setTextColor(Loft.INK)
            minimumHeight=dp(48);isChecked=!singBoxInstalled;tag="primary-install-wg-addon"
        }
        if(offer)content.addView(addon)
        ThemedDialogBuilder(this).setTitle("Выбрать ${label(kind)}?")
            .setView(content).setNegativeButton("Отмена",null)
            .setPositiveButton("Выбрать"){_,_->accept(offer&&addon.isChecked)}.show()
    }
    fun requireSwitch(kind:String,installed:Boolean,active:Boolean,failures:List<String>) {
        require(kind in EngineUpdatePrimary.kinds&&installed){"Сначала установи выбранный основной движок."}
        require(!active){"Останови соединение и замер перед сменой движка."}
        require(failures.isEmpty()){failures.joinToString("\n").take(2000)}
    }
    /** Also used for first-launch chooser: null selection stays null until explicit choice succeeds. */
    fun view(activity:MainActivity,host:Host?=null,firstLaunch:Boolean=false):LinearLayout =
        updatesView(activity,host,firstLaunch,showHeading=false)

    internal fun updatesView(activity:MainActivity,host:Host?,firstLaunch:Boolean=false,onDraft:((()->Unit)->Unit)?=null,optionalOnboarding:Boolean=false,showHeading:Boolean=true):LinearLayout=with(activity) {
        val body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="primary-core-chooser"}
        if(showHeading)body.addView(text("Основной движок",18,settingsHeadingColor()).apply {
            adaptWallpaperText(this,currentTextColor)
        },space(0,8))
        val chosen=host?.selected()?:ClientPrimarySelection.selected(this)
        if(!optionalOnboarding)body.addView(text(if(chosen==null)"Выбери движок для основного трафика." else "Основной трафик обслуживает выбранный движок.",12,settingsHeadingColor(Loft.MUTED)),space(0,8))
        if(optionalOnboarding)body.addView(text(
            "Если вы будете пользоваться только неклассическими подключениями (обход БС, OpenFlux и т. д.), основной движок не нужен.",
            13,Loft.INK).apply {tag="primary-onboarding-optional-hint"},space(0,12))
        val addonInstalled=EnginePackages.missing(this,setOf(WgAddonPolicy.KIND)).isEmpty()
        val addon=android.widget.CheckBox(this).apply {
            text="Добавить WireGuard / AmneziaWG";textSize=13f;setTextColor(Loft.INK);minimumHeight=dp(48)
            tag="primary-install-wg-addon"
            isChecked=!optionalOnboarding&&EnginePackages.missing(this@with,setOf("sing-box")).isNotEmpty()
            visibility=if(firstLaunch&&chosen=="steer"&&!addonInstalled)android.view.View.VISIBLE else android.view.View.GONE
        }
        var selectionChanged:()->Unit={}
        fun choose(kind:String) {
            if (working()) return
            val id=EngineUpdatePrimary.choiceId(kind)
            if(!displayedAsInstalled(this,kind)){
                if(firstLaunch)installPrimaryEngine(kind)else installEngine(kind)
                return
            }
            if(host==null||!firstLaunch&&host.selected()==id&&!host.confirmationRequired())return
            val applyChoice:(Boolean)->Unit={installAddon->
                    try {
                        requireSwitch(kind,displayedAsInstalled(this,kind),active()||ProbeCoordinator.measurements!=null,host.validateFullSnapshot(id))
                        host.selectValidated(id) {
                            selectionChanged()
                            if(installAddon)installEngine(WgAddonPolicy.KIND)
                        }
                    }catch(e:Exception){alert("Основной движок",e.message?:"Не удалось подтвердить совместимость.")}
                }
            if(firstLaunch&&onDraft!=null)applyChoice(PrimaryCorePresentation.offerWgAddon(kind,addonInstalled)&&addon.isChecked)
            else confirm(this,kind,applyChoice)
        }
        var draft=chosen?.let(ClientPrimaryCorePolicy.Core::parse)?.kind ?: "sing-box"
        val drafting=firstLaunch&&onDraft!=null&&!optionalOnboarding
        val choiceCards=linkedMapOf<String,LinearLayout>()
        val choiceStatus=linkedMapOf<String,android.widget.TextView>()
        val choiceActions=linkedMapOf<String,android.widget.Button>()
        val pendingLabels=linkedMapOf<String,View>()
        val alternativeKinds=EngineUpdatePrimary.kinds.filter {ClientPrimaryCorePolicy.Core.parse(EngineUpdatePrimary.choiceId(it)).isAlternative()}.toSet()
        var publishedAlternatives=lastPublishedAlternatives
        fun refreshSelection(){
            val current=if(drafting)draft else (host?.selected()?:chosen)?.let(ClientPrimaryCorePolicy.Core::parse)?.kind
            choiceCards.forEach { (kind,card) ->
                val selected=kind==current
                card.isSelected=selected
                card.background=choiceSurface(activity,selected)
                val pending=kind in alternativeKinds&&kind !in publishedAlternatives
                if(android.os.Build.VERSION.SDK_INT>=31){
                    card.setRenderEffect(if(pending)android.graphics.RenderEffect.createBlurEffect(
                        dp(4).toFloat(),dp(4).toFloat(),android.graphics.Shader.TileMode.CLAMP)else null)
                }
                card.alpha=if(pending).52f else 1f
                card.importantForAccessibility=if(pending)View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                pendingLabels[kind]?.visibility=if(pending)View.VISIBLE else View.GONE
                val installed=displayedAsInstalled(activity,kind)
                choiceStatus.getValue(kind).text=when {
                    selected&&drafting -> "Выбран для подтверждения"
                    selected -> "Основной"
                    installed -> "Установлен"
                    else -> "Не установлен"
                }
                choiceActions.getValue(kind).apply {
                    text=when {
                        !installed -> if(drafting&&selected)"Выбран" else "Скачать"
                        selected -> if(drafting)"Выбран" else "Основной"
                        else -> "Выбрать"
                    }
                    isEnabled=!pending&&(!installed||host!=null)&&(drafting||!selected||host?.confirmationRequired()==true)
                    contentDescription="$text · ${label(kind)}"
                }
            }
            if(firstLaunch)addon.visibility=if(PrimaryCorePresentation.offerWgAddon(draft,addonInstalled))
                android.view.View.VISIBLE else android.view.View.GONE
        }
        fun tapChoice(kind:String) {
            if(working()||kind in alternativeKinds&&kind !in publishedAlternatives)return
            if(drafting){
                draft=kind
                refreshSelection()
            }else choose(kind)
        }
        onDraft?.invoke {choose(draft)}
        if(firstLaunch&&onDraft!=null) {
            if(!optionalOnboarding)body.addView(text("Подтвердите выбор кнопкой «Выбрать». Проверим совместимость сохранённых подключений и настроек.",12,Loft.MUTED),space(0,8))
            body.addView(addon,space(0,8))
        }
        val cards=LinearLayout(this).apply {tag="primary-core-summary";orientation=LinearLayout.VERTICAL}
        val fontScale=resources.configuration.fontScale
        val columns=if(contentWidthDp()<350||fontScale>1.3f)2 else 3
        val cardHeight=dp(150+((fontScale-1f).coerceAtLeast(0f)*100).toInt())
        EngineUpdatePrimary.kinds.chunked(columns).forEachIndexed {rowIndex,kinds->
            val row=LinearLayout(this).apply {orientation=LinearLayout.HORIZONTAL;isBaselineAligned=false}
            kinds.forEachIndexed {index,kind->
                val label=label(kind)
                val info=LinearLayout(this).apply {
                    orientation=LinearLayout.VERTICAL;tag="primary-choice-card-$kind"
                    setPadding(dp(6),dp(8),dp(6),dp(4))
                }
                choiceCards[kind]=info
                fun showDetails():Boolean {
                    val dialog=ThemedDialogBuilder(this@with).setTitle(label)
                        .setMessage(PrimaryCorePresentation.details(kind)+"\n\n"+EngineStorage.description(this@with,kind))
                        .setPositiveButton("Закрыть",null)
                    if(!firstLaunch&&displayedAsInstalled(this@with,kind))
                        dialog.setNeutralButton("Удалить") {_,_->EngineStorage.remove(this@with,kind)}
                    dialog.show()
                    return true
                }
                info.addView(text(label,14,Loft.INK).apply {
                    tag="primary-choice-title-$kind";gravity=android.view.Gravity.CENTER
                    isAccessibilityHeading=true;setOnLongClickListener {showDetails()}
                },LinearLayout.LayoutParams(-1,-2))
                val status=text("",11,Loft.MUTED).apply {
                    tag="primary-choice-status-$kind";gravity=android.view.Gravity.CENTER
                }
                choiceStatus[kind]=status
                info.addView(status,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(4)})
                val summary=PrimaryCorePresentation.cardSummary(kind)
                val brief=if(summary==null)"Отдельный модуль" else "+ ${summary.first}\n− ${summary.second}"
                info.addView(text(brief,11,Loft.INK).apply {
                    tag="primary-choice-details-$kind";gravity=android.view.Gravity.CENTER
                    if(summary!=null)contentDescription="Плюс. ${summary.first}. Минус. ${summary.second}."
                    setOnLongClickListener {showDetails()}
                },LinearLayout.LayoutParams(-1,0,1f))
                info.addView(button("Выбрать",false).apply {
                    tag="primary-choice-action-$kind";textSize=12f
                    minimumWidth=0;minWidth=0;setPadding(dp(2),0,dp(2),0)
                    setOnClickListener {tapChoice(kind)};setOnLongClickListener {showDetails()}
                    choiceActions[kind]=this
                },LinearLayout.LayoutParams(-1,dp(48)))
                val cell=android.widget.FrameLayout(this).apply {
                    addView(info,android.widget.FrameLayout.LayoutParams(-1,-1))
                    if(kind in alternativeKinds){
                        val pending=text("Скоро",12,Loft.INK).apply {
                            gravity=android.view.Gravity.CENTER;contentDescription="$label · пакет ещё не опубликован"
                            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        }
                        pendingLabels[kind]=pending
                        addView(pending,android.widget.FrameLayout.LayoutParams(-1,-1))
                    }
                }
                row.addView(cell,LinearLayout.LayoutParams(0,-1,1f).apply {if(index>0)marginStart=dp(6)})
            }
            cards.addView(row,LinearLayout.LayoutParams(-1,cardHeight).apply {if(rowIndex>0)topMargin=dp(6)})
        }
        body.addView(button("Сравнить транспорты",false).apply {
            setOnClickListener {compareTransports(this@with)}
        },space(0,8))
        body.addView(cards,space(0,8))
        selectionChanged=::refreshSelection
        refreshSelection()
        body.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            private var generation=0
            override fun onViewAttachedToWindow(view:View) {
                val request=++generation
                catalogueWorker.execute {
                    val available=runCatching {
                        val abi=EnginePackage.abi(android.os.Build.SUPPORTED_ABIS.toList(),android.os.Process.is64Bit())
                        val releases=EnginePackages.catalogue(false)
                        alternativeKinds.filterTo(linkedSetOf()) {kind->
                            runCatching {EnginePackage.find(releases,abi,kind)}.isSuccess
                        }
                    }.getOrNull()
                    if(available!=null)lastPublishedAlternatives=available
                    AndroidDeployIo.main.post {
                        if(available!=null&&request==generation&&view.isAttachedToWindow){
                            publishedAlternatives=available
                            refreshSelection()
                        }
                    }
                }
            }
            override fun onViewDetachedFromWindow(view:View) {generation++}
        })
        if(!firstLaunch&&UsageFeatures.visible(ClientSettingsNavigation.XRAY,UsageFeaturesUi.selected(this)))
            addFallbackControls(this,body,chosen)
        body
    }

    private fun choiceSurface(activity:MainActivity,chosen:Boolean) =
        if(chosen)activity.flat(Loft.mix(Loft.dialogSurface(),Loft.ACCENT,.13f),12,Loft.ACCENT)
        else Loft.glass(activity,12)

    private fun addFallbackControls(activity:MainActivity,body:LinearLayout,selected:String?)=with(activity) {
        val primary=selected?.let(ClientPrimaryCorePolicy.Core::parse)
        if(primary==null) {
            body.addView(text("Выбери основной движок, чтобы настроить запасные.",12,Loft.MUTED),space(0,8))
            return@with
        }
        val reserves=ClientPrimaryCorePolicy.Core.values().filter { it!=primary }
        val summary=text("",13,Loft.INK)
        fun refreshOrder() {
            val saved=prefs.getString(PrimaryFallbackPolicy.ORDER_KEY,"").orEmpty()
            val lines=PrimaryFallbackPolicy.order(primary.id,saved).mapIndexed { index,id->
                val engine=ClientPrimaryCorePolicy.Core.parse(id)
                val installed=displayedAsInstalled(activity,engine.kind)
                val role=if(index==0)"Основной"else"Запасной"
                "P${index+1} · $role · ${engine.label}"+if(installed)""else" (не установлен)"
            }
            summary.text=if(lines.size==1)lines.single()+"\nЗапасные движки не выбраны." else lines.joinToString("\n")
        }
        val order=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            tag="primary-fallback-order"
            addView(summary,space(0,6))
            addView(button("Настроить порядок",false).apply {
                tag="primary-fallback-configure"
                setOnClickListener {
                    PrimaryFallbackOrderUi.show(activity,primary,reserves,::refreshOrder)
                }
            },space(0,6))
            addView(text("При ошибке запуска или сбое контрольных HTTPS-запросов VPN попробует установленные совместимые движки по порядку. Новый порядок применяется при следующем подключении. Для WG/AWG переключение отключено.",12,Loft.MUTED))
        }
        refreshOrder()
        val fallback=android.widget.Switch(this).apply {
            text="Переключать движок при сбое";tag="primary-fallback-switch";tune(this)
            isChecked=prefs.getBoolean(PrimaryFallbackPolicy.KEY,false)
        }
        var restoring=false
        fallback.setOnCheckedChangeListener {_,checked->
            if(restoring)return@setOnCheckedChangeListener
            if(!prefs.edit().putBoolean(PrimaryFallbackPolicy.KEY,checked).commit()) {
                restoring=true;fallback.isChecked=!checked;restoring=false
                alert("Движки","Не удалось сохранить настройку.")
            }
        }
        body.addView(fallback,space(0,4))
        body.addView(order,space(0,12))
    }
}
